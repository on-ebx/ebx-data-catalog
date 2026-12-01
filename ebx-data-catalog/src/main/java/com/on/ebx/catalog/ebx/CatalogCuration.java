package com.on.ebx.catalog.ebx;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.Column;
import com.on.ebx.catalog.core.CatalogPaths.ProfileSnapshot;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Curation actions: value frequencies and character patterns per column (profiling), certification of
 * an asset by a steward, and approval of assets a scan brings in.
 */
public final class CatalogCuration
{
	private CatalogCuration()
	{
	}

	static final int TOP = 20;

	// ---------------------------------------------------------------- value frequencies and patterns

	/** Pure: the character pattern of a value: A upper-case letter, a lower-case letter, 9 digit, other characters kept; at most 40. */
	public static String pattern(final String pValue)
	{
		if (pValue == null)
		{
			return null;
		}
		final StringBuilder b = new StringBuilder();
		for (int i = 0; i < pValue.length() && b.length() < 40; i++)
		{
			final char ch = pValue.charAt(i);
			b.append(Character.isDigit(ch) ? '9' : Character.isUpperCase(ch) ? 'A' : Character.isLetter(ch) ? 'a' : ch);
		}
		if (pValue.length() > 40)
		{
			b.append('…');
		}
		return b.toString();
	}

	/** Pure: the {@code pTop} most frequent entries, one line each "value\tcount", most frequent first, ties by value. */
	public static String top(final Map<String, Integer> pCounts, final int pTop)
	{
		final List<Map.Entry<String, Integer>> e = new ArrayList<Map.Entry<String, Integer>>(pCounts.entrySet());
		e.sort((a, b) -> b.getValue().intValue() != a.getValue().intValue() ? b.getValue() - a.getValue() : a.getKey().compareTo(b.getKey()));
		final StringBuilder out = new StringBuilder();
		for (int i = 0; i < e.size() && i < pTop; i++)
		{
			final String v = e.get(i).getKey().replace('\t', ' ').replace('\n', ' ');
			out.append(out.length() == 0 ? "" : "\n").append(v.length() > 120 ? v.substring(0, 120) + "…" : v).append('\t').append(e.get(i).getValue());
		}
		return out.toString();
	}

	/**
	 * Profiles every column of an asset whose source is this EBX instance: row and null counts, distinct values, the 20
	 * most frequent values and patterns, written as today's profile snapshot of each column. Returns how many columns; -1 when
	 * the asset is not a table of this instance, -2 when the user may not read that table.
	 * <p>
	 * the table is read with the permissions of the user who asks (dataspace, dataset, table, then the records
	 * through the session), a field that user may not read is not profiled at all, and the most frequent VALUES are stored only for a
	 * column classified Public or Internal, as in the preview and the failing-records file; any other column keeps its counts and
	 * its patterns (shapes of values, never a value).
	 */
	public static int profileValues(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset) throws OperationException
	{
		final AdaptationTable table = DQEngine.localTable(pDataset, pAsset);
		if (table == null)
		{
			return -1;
		}
		final com.orchestranetworks.service.Session session = pContext.getSession();
		if (!DQEngine.readableTable(session, table))
		{
			return -2;
		}
		final String assetKey = pAsset.getOccurrencePrimaryKey().format();
		final List<Adaptation> columns = new ArrayList<Adaptation>();
		final RequestResult cs = pDataset.getTable(CatalogPaths.COLUMN).createRequestResult("./asset='" + assetKey.replace("'", "''") + "'");
		try
		{
			for (Adaptation c; (c = cs.nextAdaptation()) != null;)
			{
				try
				{
					final Path field = Path.parse("./" + c.getString(Column.NAME));
					final SchemaNode node = table.getTableOccurrenceRootNode().getNode(field);
					if (node != null && node.isTerminalValue() && !session.getPermissions().getNodeAccessPermission(node, table.getContainerAdaptation()).isHidden())
					{
						columns.add(c);
					}
				}
				catch (final RuntimeException notAField)
				{
					// a column the table no longer has
				}
			}
		}
		finally
		{
			cs.close();
		}
		if (columns.isEmpty())
		{
			return 0;
		}
		final int n = columns.size();
		final List<Map<String, Integer>> values = new ArrayList<Map<String, Integer>>(), patterns = new ArrayList<Map<String, Integer>>();
		final long[] nulls = new long[n];
		for (int i = 0; i < n; i++)
		{
			values.add(new HashMap<String, Integer>());
			patterns.add(new HashMap<String, Integer>());
		}
		final Path[] fields = new Path[n];
		for (int i = 0; i < n; i++)
		{
			fields[i] = Path.parse("./" + columns.get(i).getString(Column.NAME));
		}
		long rows = 0;
		final long max = DQEngine.maxRecords();
		final boolean[] clear = new boolean[n];
		for (int i = 0; i < n; i++)
		{
			final String sensitivity = columns.get(i).getString(Column.SENSITIVITY);
			clear[i] = "PUBLIC".equals(sensitivity) || "INTERNAL".equals(sensitivity);
		}
		final SchemaNode[] nodes = new SchemaNode[n];
		final boolean[] dropped = new boolean[n];
		for (int i = 0; i < n && !session.isSystemUser(); i++)
		{
			nodes[i] = table.getTableOccurrenceRootNode().getNode(fields[i]);
		}
		final com.onwbp.adaptation.Request request = table.createRequest();
		request.setSession(session);
		final RequestResult rs = request.execute();
		try
		{
			for (Adaptation r; (r = rs.nextAdaptation()) != null && rows < max;)
			{
				rows++;
				for (int i = 0; i < n; i++)
				{
					if (dropped[i])
					{
						continue;
					}
					// an access rule can hide a field record by record: such a column is left out of this profile, like a column hidden
					// for the whole dataset (the system user is not checked)
					if (nodes[i] != null && session.getPermissions().getNodeAccessPermission(nodes[i], r).isHidden())
					{
						dropped[i] = true;
						continue;
					}
					final Object raw = r.get(fields[i]);
					final String v = raw == null ? null : raw instanceof List ? (((List<?>) raw).isEmpty() ? null : String.valueOf(((List<?>) raw).get(0))) : String.valueOf(raw);
					if (v == null || v.isEmpty())
					{
						nulls[i]++;
						continue;
					}
					final Map<String, Integer> vm = values.get(i);
					if (vm.size() < 50000 || vm.containsKey(v))
					{
						vm.merge(v, 1, Integer::sum);
					}
					patterns.get(i).merge(CatalogCuration.pattern(v), 1, Integer::sum);
				}
			}
		}
		finally
		{
			rs.close();
		}
		final long rowCount = rows;
		final Date now = new Date();
		final Calendar day = Calendar.getInstance();
		day.setTime(now);
		day.set(Calendar.HOUR_OF_DAY, 0);
		day.set(Calendar.MINUTE, 0);
		day.set(Calendar.SECOND, 0);
		day.set(Calendar.MILLISECOND, 0);
		final AdaptationTable snaps = pDataset.getTable(CatalogPaths.PROFILE_SNAPSHOT);
		ModuleWrites.privileged(pContext, () -> {
			for (int i = 0; i < n; i++)
			{
				if (dropped[i])
				{
					continue;
				}
				final Adaptation col = columns.get(i);
				final String columnKey = col.getString(Column.COLUMN_KEY);
				final Adaptation existing = CatalogCuration.snapshotOfDay(snaps, col.getOccurrencePrimaryKey().format(), day.getTime());
				final ValueContextForUpdate u = existing == null ? pContext.getContextForNewOccurrence(snaps) : pContext.getContext(existing.getAdaptationName());
				if (existing == null)
				{
					u.setValue(col.getOccurrencePrimaryKey().format(), ProfileSnapshot.COLUMN);
					u.setValue(pAsset.getOccurrencePrimaryKey().format(), ProfileSnapshot.ASSET);
					u.setValue(columnKey, ProfileSnapshot.COLUMN_KEY);
					u.setValue(day.getTime(), ProfileSnapshot.PROFILE_DATE);
					u.setValue(BigDecimal.valueOf(rowCount), ProfileSnapshot.ROW_COUNT);
					u.setValue(BigDecimal.valueOf(nulls[i]), ProfileSnapshot.NULL_COUNT);
					u.setValue(rowCount == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(nulls[i]).divide(BigDecimal.valueOf(rowCount), 4, RoundingMode.HALF_UP),
						ProfileSnapshot.NULL_RATE);
					u.setValue(BigDecimal.valueOf(values.get(i).size()), ProfileSnapshot.DISTINCT_COUNT);
					u.setValue(rowCount >= max ? "SAMPLE" : "FULL_SCAN", ProfileSnapshot.METHOD);
					u.setValue(BigDecimal.valueOf(rowCount), ProfileSnapshot.SAMPLE_SIZE);
				}
				u.setValue(now, ProfileSnapshot.PROFILED_AT);
				u.setValue(clear[i] ? CatalogCuration.top(values.get(i), CatalogCuration.TOP) : null, ProfileSnapshot.TOP_VALUES);
				u.setValue(CatalogCuration.top(patterns.get(i), CatalogCuration.TOP), ProfileSnapshot.PATTERNS);
				if (existing == null)
				{
					pContext.doCreateOccurrence(u, snaps);
				}
				else
				{
					pContext.doModifyContent(existing, u);
				}
			}
		});
		int profiled = 0;
		for (int i = 0; i < n; i++)
		{
			profiled += dropped[i] ? 0 : 1;
		}
		return profiled;
	}

	private static Adaptation snapshotOfDay(final AdaptationTable pSnaps, final String pColumn, final Date pDay)
	{
		final String d = new java.text.SimpleDateFormat("yyyy-MM-dd").format(pDay);
		final RequestResult rs = pSnaps.createRequestResult("./column='" + pColumn.replace("'", "''") + "' and date-equal(./profileDate, '" + d + "')");
		try
		{
			return rs.nextAdaptation();
		}
		finally
		{
			rs.close();
		}
	}

	// ---------------------------------------------------------------- certification and asset approval

	/**
	 * 2026-12-01: certification and the onboarding decision are a steward's actions, but the
	 * fields they write are not among the steward's fields of an asset ({@link CatalogTableRights}): written with the caller's rights
	 * they were refused to everyone but an administrator. Each action now checks the right here, on the server, then writes as the
	 * module ({@link ModuleWrites#privileged}), like the data quality actions.
	 */
	private static void steward(final ProcedureContext pContext) throws OperationException
	{
		if (!CatalogRights.has(pContext.getSession(), CatalogRights.Right.STEWARD))
		{
			final java.util.Locale locale = pContext.getSession() == null || pContext.getSession().getLocale() == null ? CatalogLocales.deployment() : pContext.getSession().getLocale();
			throw OperationException.createError(CatalogRights.refusal(
				com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, locale, "tools.right.curation"), CatalogRights.Right.STEWARD, locale));
		}
	}

	/** Certifies an asset (steward action), until {@code pUntil} when given. STEWARD is checked here; the write is the module's. */
	public static void certify(final ProcedureContext pContext, final Adaptation pAsset, final String pUser, final Date pUntil, final String pNote)
		throws OperationException
	{
		CatalogCuration.steward(pContext);
		ModuleWrites.privileged(pContext, () -> {
			final ValueContextForUpdate u = pContext.getContext(pAsset.getAdaptationName());
			u.setValue(Boolean.TRUE, Asset.CERTIFIED);
			u.setValue(pUser, Asset.CERTIFIED_BY);
			u.setValue(new Date(), Asset.CERTIFIED_AT);
			u.setValue(pUntil, Asset.CERTIFIED_UNTIL);
			if (pNote != null)
			{
				u.setValue(pNote, Asset.CERTIFICATION_NOTE);
			}
			pContext.doModifyContent(pAsset, u);
		});
	}

	/** Removes the certification of an asset (steward action). */
	public static void uncertify(final ProcedureContext pContext, final Adaptation pAsset) throws OperationException
	{
		CatalogCuration.steward(pContext);
		ModuleWrites.privileged(pContext, () -> {
			final ValueContextForUpdate u = pContext.getContext(pAsset.getAdaptationName());
			u.setValue(Boolean.FALSE, Asset.CERTIFIED);
			u.setValue(null, Asset.CERTIFIED_UNTIL);
			pContext.doModifyContent(pAsset, u);
		});
	}

	/** What {@link #decideApproval} did; the screen words it in its reader's language. */
	public enum Onboarding
	{
		APPROVED, REJECTED,
		/** The asset was not waiting for a decision: nothing written. */
		NOT_WAITING
	}

	/** Pure: only an asset whose approval status is PENDING takes a decision. */
	static boolean waiting(final String pApprovalStatus)
	{
		return "PENDING".equals(pApprovalStatus);
	}

	/**
	 * Approves or rejects an asset waiting for onboarding approval (steward action); a rejected asset is also marked deprecated. An
	 * asset that is not waiting is left as it is: the buttons now work for every steward, and Reject must not deprecate an asset
	 * nobody asked a decision about.
	 */
	public static Onboarding decideApproval(final ProcedureContext pContext, final Adaptation pAsset, final boolean pApprove, final String pUser) throws OperationException
	{
		CatalogCuration.steward(pContext);
		if (!CatalogCuration.waiting(pAsset.getSchemaNode().getNode(Asset.APPROVAL_STATUS) == null ? null : pAsset.getString(Asset.APPROVAL_STATUS)))
		{
			return Onboarding.NOT_WAITING;
		}
		ModuleWrites.privileged(pContext, () -> {
			final ValueContextForUpdate u = pContext.getContext(pAsset.getAdaptationName());
			u.setValue(pApprove ? "APPROVED" : "REJECTED", Asset.APPROVAL_STATUS);
			u.setValue(pUser, Asset.APPROVAL_DECIDED_BY);
			if (!pApprove)
			{
				u.setValue("DEPRECATED", Asset.STATUS);
			}
			pContext.doModifyContent(pAsset, u);
		});
		return pApprove ? Onboarding.APPROVED : Onboarding.REJECTED;
	}

	/** True when GovernanceSettings asks new assets to wait for a steward. */
	public static boolean approvalRequired(final Adaptation pDataset)
	{
		if (pDataset == null || pDataset.getSchemaNode().getNode(CatalogPaths.GOVERNANCE_SETTINGS) == null)
		{
			return false;
		}
		final Adaptation record = pDataset.getTable(CatalogPaths.GOVERNANCE_SETTINGS)
			.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(CatalogPaths.GovernanceSettings.DEFAULT_CODE));
		return record != null && Boolean.TRUE.equals(record.get(CatalogPaths.GovernanceSettings.ASSET_APPROVAL));
	}
}
