package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * UX-004: the date and the provenance of a column's latest measurement. A profile snapshot carries its figures and the
 * moment they were taken ({@code profiledAt}); the snapshot trigger copies both on the column. A snapshot written
 * without {@code profiledAt} (a writer that left it out, or a value the engine refused as a field error, the 17
 * September timestamp defect of ebx-connectors) used to copy its figures with a null date: the Columns tab then showed
 * null rates, distinct values and history next to "Last profiled: never" and "not profiled". Now:
 * <ul>
 * <li>a snapshot created without {@code profiledAt} gets one ({@link #fillProfiledAt}), so that the figures always come
 * with their date;</li>
 * <li>the column takes {@code profiledAt}, else the profile date ({@link #measuredAt}), and never loses a date it had;</li>
 * <li>snapshots already stored without {@code profiledAt} are given one once per start ({@link #repairOnce}); the
 * snapshot trigger then brings their columns up to date;</li>
 * <li>the screens say how the figures were obtained ({@link #provenance}): exact (the source counted every row),
 * sampled (ON EBX read every record) or estimated (ON EBX read part of them).</li>
 * </ul>
 */
public final class ProfileDates
{
	private ProfileDates()
	{
	}

	/** How the latest figures of a column were obtained. */
	public enum Provenance
	{
		/** computed by the source on every row (an aggregate query: {@code method = FULL_SCAN}) */
		EXACT,
		/** computed by ON EBX on records it read, and it read all of them ({@code SAMPLE}, records read &ge; rows) */
		SAMPLED,
		/** computed by ON EBX on part of the records ({@code SAMPLE}, records read &lt; rows): estimates */
		ESTIMATED,
		/** a snapshot taken before the method was recorded */
		UNKNOWN
	}

	/** The provenance of a snapshot's figures from its method, records read and row count. Pure. */
	public static Provenance provenance(final String pMethod, final Object pSampleSize, final Object pRowCount)
	{
		if ("FULL_SCAN".equals(pMethod))
		{
			return Provenance.EXACT;
		}
		if (!"SAMPLE".equals(pMethod))
		{
			return Provenance.UNKNOWN;
		}
		final long read = pSampleSize instanceof Number ? ((Number) pSampleSize).longValue() : 0L;
		final long rows = pRowCount instanceof Number ? ((Number) pRowCount).longValue() : 0L;
		// same rule as the estimated-profile banner of the Columns tab: fewer records read than the table holds = estimates
		return read < rows ? Provenance.ESTIMATED : Provenance.SAMPLED;
	}

	/**
	 * The {@code profiledAt} of a snapshot created without one: the creation moment for a snapshot of today (or of no
	 * day), the start of its profile day otherwise; the given value when there is one. Pure.
	 */
	public static Date fillProfiledAt(final Date pProfiledAt, final Date pProfileDate, final Date pNow)
	{
		if (pProfiledAt != null)
		{
			return pProfiledAt;
		}
		if (pProfileDate == null || !CatalogRecords.dayOf(pProfileDate).before(CatalogRecords.dayOf(pNow)))
		{
			return pNow;
		}
		return CatalogRecords.dayOf(pProfileDate);
	}

	/** What a column records as its last measurement: the snapshot's {@code profiledAt}, else its profile date, else null (keep the column's value). Pure. */
	public static Date measuredAt(final Date pProfiledAt, final Date pProfileDate)
	{
		return pProfiledAt != null ? pProfiledAt : pProfileDate;
	}

	/** True when a column carries figures of a profile, whether its date was recorded or not. Pure. */
	public static boolean hasFigures(final Object pLastProfiledAt, final Object pNullRate, final Object pDistinct)
	{
		return pLastProfiledAt != null || pNullRate instanceof Number || pDistinct instanceof Number;
	}

	// ------------------------------------------------------------------ repair of stored rows

	/** At most this many snapshots repaired per start; the rest at the next one. */
	static final int MAX_REPAIRS = 5000;
	private static final AtomicBoolean REPAIRED = new AtomicBoolean(false);

	/**
	 * Once per server start: the snapshots stored without {@code profiledAt} get the start of their profile day; the
	 * snapshot trigger then copies date and figures on their column (the newest snapshot of a column wins, as always).
	 * Returns how many snapshots were repaired.
	 */
	public static int repairOnce(final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		if (pDataset == null || pDataset.getSchemaNode().getNode(CatalogPaths.PROFILE_SNAPSHOT) == null || !ProfileDates.REPAIRED.compareAndSet(false, true))
		{
			return 0;
		}
		// read once, outside the procedure: a lookup inside a procedure that already wrote the table refreshes its index
		final List<Adaptation> undated = new ArrayList<Adaptation>();
		final Request request = pDataset.getTable(CatalogPaths.PROFILE_SNAPSHOT).createRequest();
		request.setXPathFilter("osd:is-null(./profiledAt)");
		final RequestResult rows = request.execute();
		try
		{
			for (Adaptation row = rows.nextAdaptation(); row != null && undated.size() < ProfileDates.MAX_REPAIRS; row = rows.nextAdaptation())
			{
				if (row.get(CatalogPaths.ProfileSnapshot.PROFILE_DATE) instanceof Date)
				{
					undated.add(row);
				}
			}
		}
		finally
		{
			rows.close();
		}
		if (undated.isEmpty())
		{
			return 0;
		}
		final int[] done = new int[1];
		final ProgrammaticService service = ProgrammaticService.createForSession(pSession, pDataset.getHome());
		service.setSessionTrackingInfo("data-catalog:profile-dates");
		final ProcedureResult result = service.execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				for (final Adaptation snapshot : undated)
				{
					final Date day = (Date) snapshot.get(CatalogPaths.ProfileSnapshot.PROFILE_DATE);
					final ValueContextForUpdate update = pContext.getContext(snapshot.getAdaptationName());
					update.setValue(CatalogRecords.dayOf(day), CatalogPaths.ProfileSnapshot.PROFILED_AT);
					pContext.doModifyContent(snapshot, update);
					done[0]++;
				}
			}
		});
		if (result.hasFailed())
		{
			pLog.warn("[data-catalog] profile dates not repaired: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			return 0;
		}
		pLog.info("[data-catalog] " + done[0] + " profile snapshot(s) had no profiling time: given the start of their profile day, and their columns updated (UX-004)");
		return done[0];
	}
}
