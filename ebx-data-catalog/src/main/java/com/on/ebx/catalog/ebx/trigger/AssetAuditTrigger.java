package com.on.ebx.catalog.ebx.trigger;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.AssetAuditLog;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.Person;
import com.onwbp.adaptation.*;
import com.orchestranetworks.schema.*;
import com.orchestranetworks.schema.trigger.*;
import com.orchestranetworks.service.*;
import java.util.*;

/**
 * Combined trigger for /root/Asset.
 *
 * 1. Everything CustomAttributeValueTrigger does (delegated) — key defaults and custom-attribute
 *    validation before create/modify, trust-score recompute after modify, delete refusal.
 *
 * 2. Field-change audit log — captures changes in beforeModify via a ThreadLocal
 *    and writes one AssetAuditLog row per meaningful change in afterModify. No screen
 *    reads the log yet (administrators read the table); its rows are purged by age
 *    with the rest of the module's history ({@code ebx.catalog.retention.assetAuditLogDays}).
 *
 * Fields excluded from audit (noisy / system-written / high-frequency):
 *   lastSeen, firstSeen, trustScore, lastRefreshedAt, rowCount, queryCount30d,
 *   tagReviewInstance, tagReviewOpenedAt, lastLoadAt, sourceMetadataObservedAt
 *
 * Lot 2026-09-19.
 */
public final class AssetAuditTrigger extends TableTrigger
{
	/** Paths that change on every scan / load — excluded to avoid log noise. */
	private static final Set<String> EXCLUDED = new HashSet<String>(Arrays.asList(
		"./lastSeen", "./firstSeen", "./trustScore", "./lastRefreshedAt",
		"./rowCount", "./queryCount30d", "./tagReviewInstance", "./tagReviewOpenedAt",
		"./lastLoadAt", "./lastLoadRowsWritten", "./lastLoadEventAt",
		"./lastLoadStatus", "./lastLoadRun", "./sourceMetadataObservedAt"
	));

	/** Snapshot of field changes captured in beforeModify, drained in afterModify. */
	private static final ThreadLocal<List<String[]>> PENDING =
		new ThreadLocal<List<String[]>>();

	/** Paths we care about auditing — must match what is in TABLES in build_xsd.py for Asset. */
	private static final List<Path> AUDIT_PATHS = Arrays.asList(
		Asset.BUSINESS_NAME, Asset.DESCRIPTION, Asset.OWNER, Asset.STEWARD,
		Asset.TECHNICAL_EXPERT, Asset.DOMAIN, Asset.SENSITIVITY, Asset.STATUS,
		Asset.TAGS, Asset.REFRESH_FREQUENCY, Asset.SLA_DESCRIPTION,
		Asset.URL, Asset.WATCHERS
	);

	private boolean enabled = true;

	public boolean isEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final boolean pEnabled)
	{
		this.enabled = pEnabled;
	}

	@Override
	public void setup(final TriggerSetupContext pContext) {}

	// ── Before hooks ────────────────────────────────────────────────────────
	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		new CustomAttributeValueTrigger().handleBeforeCreate(pContext);
		// asset approval: with the setting on, an asset brought in by a scan waits for a steward
		try
		{
			final com.orchestranetworks.instance.ValueContext vc = pContext.getOccurrenceContext();
			if (vc.getValue(Asset.APPROVAL_STATUS) == null || "APPROVED".equals(vc.getValue(Asset.APPROVAL_STATUS)))
			{
				if (com.on.ebx.catalog.ebx.CatalogCuration.approvalRequired(pContext.getTable().getContainerAdaptation()))
				{
					pContext.getOccurrenceContextForUpdate().setValue("PENDING", Asset.APPROVAL_STATUS);
				}
			}
		}
		catch (final RuntimeException notInstalled)
		{
			// model without the approval fields: nothing to do
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		CustomAttributeValueTrigger.beforeModify(pContext);
		if (!this.enabled)
		{
			return;
		}
		// Capture changes for the audit log
		final List<String[]> snapshot = new ArrayList<String[]>();
		for (final Path p : AUDIT_PATHS)
		{
			final ValueChange vc = pContext.getChanges().getChange(p);
			if (vc == null) continue;
			final Object before = vc.getValueBefore();
			final Object after  = vc.getValueAfter();
			final String beforeStr = before == null ? "" : String.valueOf(before);
			final String afterStr  = after  == null ? "" : String.valueOf(after);
			if (beforeStr.equals(afterStr)) continue;
			final SchemaNode node = pContext.getAdaptationOccurrence().getSchemaNode().getNode(p);
			// review of #16: stored, so in the instance's language rather than English
			final String label = node != null ? node.getLabel(AssetAuditTrigger.locale(pContext.getAdaptationOccurrence())) : p.format();
			// [0]=path, [1]=label, [2]=before, [3]=after
			snapshot.add(new String[] { p.format(), label, cap(beforeStr, 4000), cap(afterStr, 4000) });
		}
		PENDING.set(snapshot.isEmpty() ? null : snapshot);
	}

	// ── After hooks ─────────────────────────────────────────────────────────
	@Override
	public void handleBeforeDelete(final BeforeDeleteOccurrenceContext pContext) throws OperationException
	{
		new CustomAttributeValueTrigger().handleBeforeDelete(pContext);
	}

	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		// keep the base trigger's after-modify (audit D2-03: recompute the stored trust score on a scored field change)
		new CustomAttributeValueTrigger().handleAfterModify(pContext);
		final List<String[]> snapshot = PENDING.get();
		PENDING.remove();
		if (!this.enabled || snapshot == null || snapshot.isEmpty()) return;
		final Adaptation record = pContext.getAdaptationOccurrence();
		final Session session = pContext.getProcedureContext().getSession();
		final String user = getUser(session, record.getContainer());
		for (final String[] change : snapshot)
		{
			appendAuditRow(pContext.getProcedureContext(), record,
				user, change[0], change[1], change[2], change[3], AssetAuditLog.TYPE_UPDATE);
		}
	}

	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if (!this.enabled) return;
		final Adaptation record = pContext.getAdaptationOccurrence();
		final Session session = pContext.getProcedureContext().getSession();
		final SchemaNode qualified = record.getSchemaNode().getNode(Asset.QUALIFIED_NAME);
		appendAuditRow(pContext.getProcedureContext(), record,
			getUser(session, record.getContainer()),
			Asset.QUALIFIED_NAME.format(), qualified == null ? Asset.QUALIFIED_NAME.format() : qualified.getLabel(AssetAuditTrigger.locale(record)), "",
			getString(record, Asset.QUALIFIED_NAME), AssetAuditLog.TYPE_CREATE);
	}

	// ─────────────────────────────────────────────────────────────────────────
	private static void appendAuditRow(
		final ProcedureContext pCtx,
		final Adaptation record,
		final String user,
		final String fieldPath,
		final String fieldLabel,
		final String previousValue,
		final String newValue,
		final String changeType)
	{
		try
		{
			final Adaptation data = record.getContainer();
			final AdaptationTable logTable = data.getTable(CatalogPaths.ASSET_AUDIT_LOG);
			if (logTable == null) return;
			final ValueContextForUpdate ctx = pCtx.getContextForNewOccurrence(logTable);
			ctx.setValue(record.getOccurrencePrimaryKey().format(), AssetAuditLog.ASSET);
			ctx.setValue(user, AssetAuditLog.CHANGED_BY);
			ctx.setValue(new Date(), AssetAuditLog.CHANGED_AT);
			ctx.setValue(fieldPath, AssetAuditLog.FIELD_PATH);
			ctx.setValue(fieldLabel, AssetAuditLog.FIELD_LABEL);
			ctx.setValue(previousValue, AssetAuditLog.PREVIOUS_VALUE);
			ctx.setValue(newValue, AssetAuditLog.NEW_VALUE);
			ctx.setValue(changeType, AssetAuditLog.CHANGE_TYPE);
			com.on.ebx.catalog.ebx.ModuleWrites.privileged(pCtx, () -> pCtx.doCreateOccurrence(ctx, logTable));
		} catch (final OperationException ex)
		{
			// Audit failures must not block the primary save
			com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] asset audit: row not written: " + ex.getMessage());
		}
	}

	/**
	 * Who changed the asset: the display name of the Person whose EBX profile is this user, else the user's login. Review of #16: one
	 * keyed request (not the whole Person table at every save), compared with the profile as EBX formats it ({@code U<login>}), and
	 * closed.
	 */
	private static String getUser(final Session session, final Adaptation data)
	{
		if (session == null || session.getUserReference() == null) return "system";
		final String login = session.getUserReference().getUserId();
		try
		{
			final AdaptationTable personTable = data.getTable(CatalogPaths.PERSON);
			if (personTable != null && personTable.getTableOccurrenceRootNode().getNode(Person.EBX_PROFILE) != null)
			{
				final Request req = personTable.createRequest();
				req.setXPathFilter(Person.EBX_PROFILE.format() + "='" + session.getUserReference().format().replace("'", "''") + "'");
				final RequestResult rows = req.execute();
				try
				{
					final Adaptation person = rows.nextAdaptation();
					final String name = person == null ? "" : getString(person, Person.DISPLAY_NAME);
					if (!name.isEmpty()) return name;
				}
				finally
				{
					rows.close();
				}
			}
		} catch (final RuntimeException ignored) {}
		return login;
	}

	/** The instance's language, for labels stored in the log. */
	private static Locale locale(final Adaptation pRecord)
	{
		final Locale l = pRecord == null ? null : pRecord.getHome().getRepository().getDefaultLocale();
		return l == null ? Locale.getDefault() : l;
	}

	private static String getString(final Adaptation r, final Path p)
	{
		try
		{
			final Object v = r.get(p);
			return v == null ? "" : String.valueOf(v);
		} catch (final RuntimeException e) { return ""; }
	}

	private static String cap(final String value, final int max)
	{
		if (value == null) return "";
		return value.length() > max ? value.substring(0, max - 1) + "\u2026" : value;
	}
}
