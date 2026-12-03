package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.StructureChange;
import com.on.ebx.catalog.core.CatalogPaths.StructureChangeItem;
import com.on.ebx.catalog.core.PlannedStructures;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * 2026-12-03, planned structures (lots 1 and 2 of catalog-planned-structures/CADRAGE.md): the life of a {@code StructureChange}.
 * A steward prepares it (title, source, why, and its tables and columns as {@code StructureChangeItem} rows); another steward
 * approves it, and only when it has no problem left ({@link PlannedStructures#problems}); a steward marks it delivered once its
 * DDL is in the hands of the team that owns the platform. The catalog writes the DDL, the dbt schema and the ODCS contract; it never
 * runs the DDL. Rule of the module (2026-12-01): what a second person approves is always someone else's work, so changing the
 * change or one of its rows by hand makes the editor its author and sends it back to draft (the triggers).
 */
public final class StructureChanges
{
	private StructureChanges()
	{
	}

	/** Rows of one change, at most this many (a change is a handful of tables, not a database). */
	public static final int ITEMS_MAX = 2000;

	/** The rows of a change, read under {@code pSession} when one is given (a row EBX hides from the reader is left out). */
	public static List<Adaptation> rows(final Adaptation pDataset, final String pChangeId, final Session pSession)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final Request q = pDataset.getTable(CatalogPaths.STRUCTURE_CHANGE_ITEM).createRequest();
		if (pSession != null)
		{
			q.setSession(pSession);
		}
		q.setXPathFilter("./change='" + pChangeId.replace("'", "''") + "'");
		final RequestResult r = q.execute();
		try
		{
			for (Adaptation a; (a = r.nextAdaptation()) != null && out.size() < StructureChanges.ITEMS_MAX;)
			{
				out.add(a);
			}
		}
		finally
		{
			r.close();
		}
		return out;
	}

	/** The change as the generators read it. */
	public static PlannedStructures.Change change(final Adaptation pDataset, final Adaptation pChange)
	{
		final PlannedStructures.Change c = new PlannedStructures.Change();
		c.id = pChange.getOccurrencePrimaryKey().format();
		c.title = pChange.getString(StructureChange.TITLE);
		c.reason = pChange.getString(StructureChange.REASON);
		c.status = pChange.getString(StructureChange.STATUS);
		c.sourceId = pChange.getString(StructureChange.SOURCE);
		c.preparedBy = pChange.getString(StructureChange.PREPARED_BY);
		c.approvedBy = "REJECTED".equals(c.status) ? null : pChange.getString(StructureChange.APPROVED_BY);
		final Adaptation source = CatalogRecords.byKey(pDataset, CatalogPaths.SOURCE, c.sourceId);
		c.sourceLabel = source == null ? c.sourceId : source.getString(CatalogPaths.Source.LABEL);
		c.platform = source == null ? null : source.getString(CatalogPaths.Source.PLATFORM);
		return c;
	}

	/** The rows as the generators read them. */
	public static List<PlannedStructures.Item> items(final List<Adaptation> pRows)
	{
		final List<PlannedStructures.Item> out = new ArrayList<PlannedStructures.Item>();
		for (final Adaptation r : pRows)
		{
			final PlannedStructures.Item i = new PlannedStructures.Item();
			i.operation = StructureChanges.text(r, StructureChangeItem.OPERATION, "ADD_COLUMN");
			i.schema = StructureChanges.text(r, StructureChangeItem.SCHEMA_NAME, null);
			i.table = StructureChanges.text(r, StructureChangeItem.TABLE_NAME, null);
			i.column = StructureChanges.text(r, StructureChangeItem.COLUMN_NAME, null);
			i.position = StructureChanges.integer(r, StructureChangeItem.POSITION);
			i.dataType = StructureChanges.text(r, StructureChangeItem.DATA_TYPE, null);
			i.length = StructureChanges.integer(r, StructureChangeItem.LENGTH);
			i.precision = StructureChanges.integer(r, StructureChangeItem.PRECISION);
			i.scale = StructureChanges.integer(r, StructureChangeItem.SCALE);
			i.nativeType = StructureChanges.text(r, StructureChangeItem.NATIVE_TYPE, null);
			i.nullable = !Boolean.FALSE.equals(r.get(StructureChangeItem.NULLABLE));
			i.primaryKey = Boolean.TRUE.equals(r.get(StructureChangeItem.PRIMARY_KEY));
			i.referencedTable = StructureChanges.text(r, StructureChangeItem.REFERENCED_TABLE, null);
			i.referencedColumn = StructureChanges.text(r, StructureChangeItem.REFERENCED_COLUMN, null);
			i.businessName = StructureChanges.text(r, StructureChangeItem.BUSINESS_NAME, null);
			i.description = StructureChanges.text(r, StructureChangeItem.DESCRIPTION, null);
			i.glossaryTerm = StructureChanges.text(r, StructureChangeItem.GLOSSARY_TERM, null);
			i.sensitivity = StructureChanges.text(r, StructureChangeItem.SENSITIVITY, null);
			i.owner = StructureChanges.text(r, StructureChangeItem.OWNER, null);
			out.add(i);
		}
		return out;
	}

	private static String text(final Adaptation pRecord, final Path pPath, final String pDefault)
	{
		final Object v = pRecord.get(pPath);
		return v == null || String.valueOf(v).trim().isEmpty() ? pDefault : String.valueOf(v).trim();
	}

	private static Integer integer(final Adaptation pRecord, final Path pPath)
	{
		final Object v = pRecord.get(pPath);
		return v instanceof Number ? Integer.valueOf(((Number) v).intValue()) : null;
	}

	/** What blocks the approval of a change, in English (the generators' sentences). */
	public static List<String> problems(final Adaptation pDataset, final Adaptation pChange)
	{
		final PlannedStructures.Change c = StructureChanges.change(pDataset, pChange);
		return PlannedStructures.problems(PlannedStructures.dialect(c.platform), StructureChanges.items(StructureChanges.rows(pDataset, c.id, null)));
	}

	/** The DDL of a change, one line per entry, joined. */
	public static String ddl(final Adaptation pDataset, final Adaptation pChange, final Session pSession)
	{
		final PlannedStructures.Change c = StructureChanges.change(pDataset, pChange);
		return String.join("\n", PlannedStructures.ddl(c, StructureChanges.items(StructureChanges.rows(pDataset, c.id, pSession)))) + "\n";
	}

	/** The dbt schema of a change. */
	public static String dbt(final Adaptation pDataset, final Adaptation pChange, final Session pSession)
	{
		final PlannedStructures.Change c = StructureChanges.change(pDataset, pChange);
		return PlannedStructures.dbtSchema(c, StructureChanges.items(StructureChanges.rows(pDataset, c.id, pSession)));
	}

	/** The ODCS contract of a change. */
	public static ObjectNode contract(final Adaptation pDataset, final Adaptation pChange, final Session pSession)
	{
		final PlannedStructures.Change c = StructureChanges.change(pDataset, pChange);
		return PlannedStructures.contract(c, StructureChanges.items(StructureChanges.rows(pDataset, c.id, pSession)));
	}

	/**
	 * Pure: why {@code pUser} may not decide a change prepared by {@code pPreparedBy}, as the bundle key of the reason
	 * ({@code structure.refusal.*}), or null when they may.
	 */
	static String refusal(final String pUser, final String pPreparedBy, final boolean pSteward)
	{
		if (pUser == null || pUser.trim().isEmpty())
		{
			return "structure.refusal.anonymous";
		}
		if (!pSteward)
		{
			return "structure.refusal.notSteward";
		}
		if (pPreparedBy != null && pUser.trim().equalsIgnoreCase(pPreparedBy.trim()))
		{
			return "structure.refusal.own";
		}
		return null;
	}

	/** Approves or rejects a change that waits for approval: by a steward other than its author, and an approval only without problems. */
	public static String decide(final ProcedureContext pContext, final Adaptation pChange, final boolean pApprove, final String pUser) throws OperationException
	{
		final String key = pChange.getOccurrencePrimaryKey().format();
		if (!"DRAFT".equals(pChange.getString(StructureChange.STATUS)))
		{
			return StructureChanges.t(pContext, "structure.notWaiting", key);
		}
		final String refused = StructureChanges.refusal(pUser, pChange.getString(StructureChange.PREPARED_BY), CatalogRights.has(pContext.getSession(), CatalogRights.Right.STEWARD));
		if (refused != null)
		{
			return StructureChanges.t(pContext, pApprove ? "structure.notApproved" : "structure.notRejected", key, StructureChanges.t(pContext, refused));
		}
		if (pApprove)
		{
			final List<String> problems = StructureChanges.problems(pChange.getContainer(), pChange);
			if (!problems.isEmpty())
			{
				return StructureChanges.t(pContext, "structure.notApproved", key,
					StructureChanges.t(pContext, "structure.refusal.problems", Integer.valueOf(problems.size()), problems.get(0)));
			}
		}
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				final ValueContextForUpdate u = pContext.getContext(pChange.getAdaptationName());
				u.setValue(pApprove ? "APPROVED" : "REJECTED", StructureChange.STATUS);
				u.setValue(DQOperations.cut(pUser, 120), StructureChange.APPROVED_BY);
				u.setValue(new Date(), StructureChange.APPROVED_AT);
				pContext.doModifyContent(pChange, u);
			}
		});
		return StructureChanges.t(pContext, pApprove ? "structure.approved" : "structure.rejected", key);
	}

	/** Marks an approved change as delivered to the platform team (a steward; its author may: delivering is not deciding). */
	public static String deliver(final ProcedureContext pContext, final Adaptation pChange, final String pUser) throws OperationException
	{
		final String key = pChange.getOccurrencePrimaryKey().format();
		if (!"APPROVED".equals(pChange.getString(StructureChange.STATUS)))
		{
			return StructureChanges.t(pContext, "structure.notApprovedYet", key);
		}
		if (pUser == null || !CatalogRights.has(pContext.getSession(), CatalogRights.Right.STEWARD))
		{
			return StructureChanges.t(pContext, "structure.notDelivered", key, StructureChanges.t(pContext, "structure.refusal.notSteward"));
		}
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				final ValueContextForUpdate u = pContext.getContext(pChange.getAdaptationName());
				u.setValue("DELIVERED", StructureChange.STATUS);
				u.setValue(DQOperations.cut(pUser, 120), StructureChange.DELIVERED_BY);
				u.setValue(new Date(), StructureChange.DELIVERED_AT);
				pContext.doModifyContent(pChange, u);
			}
		});
		return StructureChanges.t(pContext, "structure.delivered", key);
	}

	/** A change goes back to draft with {@code pUser} as its author (an edit by hand of the change or of one of its rows). */
	public static void backToDraft(final ProcedureContext pContext, final Adaptation pChange, final String pUser) throws OperationException
	{
		final String status = pChange.getString(StructureChange.STATUS);
		final String author = pChange.getString(StructureChange.PREPARED_BY);
		if ("DRAFT".equals(status) && (pUser == null || pUser.equalsIgnoreCase(author == null ? "" : author.trim())))
		{
			return;
		}
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				final ValueContextForUpdate u = pContext.getContext(pChange.getAdaptationName());
				u.setValue("DRAFT", StructureChange.STATUS);
				u.setValue(null, StructureChange.APPROVED_BY);
				u.setValue(null, StructureChange.APPROVED_AT);
				u.setValue(null, StructureChange.DELIVERED_BY);
				u.setValue(null, StructureChange.DELIVERED_AT);
				if (pUser != null)
				{
					u.setValue(DQOperations.cut(pUser, 120), StructureChange.PREPARED_BY);
					u.setValue(new Date(), StructureChange.PREPARED_AT);
				}
				pContext.doModifyContent(pChange, u);
			}
		});
	}

	/** Deletes the rows of a deleted change (EBX deletes a record other rows point to without a word). */
	public static int deleteRows(final ProcedureContext pContext, final Adaptation pDataset, final String pChangeId) throws OperationException
	{
		final List<Adaptation> rows = StructureChanges.rows(pDataset, pChangeId, null);
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				for (final Adaptation r : rows)
				{
					pContext.doDelete(r.getAdaptationName(), false);
				}
			}
		});
		return rows.size();
	}

	static String t(final ProcedureContext pContext, final String pKey, final Object... pArgs)
	{
		final Session session = pContext == null ? null : pContext.getSession();
		final Locale locale = session == null || session.getLocale() == null ? CatalogLocales.deployment() : session.getLocale();
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, locale, pKey, pArgs);
	}

	/** The login of a session, or null. */
	public static String user(final Session pSession)
	{
		return pSession == null || pSession.getUserReference() == null ? null : pSession.getUserReference().getUserId();
	}
}
