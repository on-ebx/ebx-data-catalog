package com.on.ebx.catalog.ebx;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.DQIssue;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleOccurrence;
import com.on.ebx.catalog.core.CatalogPaths.PipelineGateCheck;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * 2026-11-27, active metadata: the pipeline gate, a circuit breaker. A pipeline asks the catalog before it runs on an asset
 * ({@code GET /v1/gate?asset=}). The catalog answers from what it knows of the asset now: a high or critical quality rule
 * below acceptable, a score under the gate's minimum, a freshness or volume anomaly, an urgent ticket still open. The asset's
 * gate mode decides what the pipeline hears: OFF passes (the reasons are still given), WARN passes with the reasons, BLOCK
 * stops it. Every check is logged; a block raises an alert and fires the automation rules listening for it.
 */
public final class PipelineGate
{
	private PipelineGate()
	{
	}

	/** What the catalog would answer now. */
	public static final class Verdict
	{
		public String verdict = "PASS";
		public String mode = "OFF";
		public BigDecimal score;
		public final List<String> reasons = new ArrayList<String>();
		/** Reasons that count in the verdict and are not listed: a rule or a ticket the reader of this answer may not read. */
		public int reasonsNotVisible;
		public Long checkId;

		public String reasonsText()
		{
			return String.join("\n", this.reasons);
		}
	}

	/** Evaluates the asset without writing anything; the reasons are written in the deployment's language (they are stored with a check). */
	public static Verdict evaluate(final Adaptation pDataset, final Adaptation pAsset)
	{
		return PipelineGate.evaluate(pDataset, pAsset, CatalogLocales.deployment());
	}

	/** Evaluates the asset without writing anything, the reasons written in {@code pLocale} (a screen: its reader's language). */
	public static Verdict evaluate(final Adaptation pDataset, final Adaptation pAsset, final java.util.Locale pLocale)
	{
		return PipelineGate.evaluate(pDataset, pAsset, pLocale, null);
	}

	/**
	 * The same verdict, mode and score, with the reasons a reader may be told (2026-12-01): a rule or a ticket {@code pReader} may not
	 * read still counts in the verdict and is counted in {@link Verdict#reasonsNotVisible} instead of being named. Null: the module.
	 */
	public static Verdict evaluate(final Adaptation pDataset, final Adaptation pAsset, final java.util.Locale pLocale, final com.orchestranetworks.service.Session pReader)
	{
		final Verdict v = new Verdict();
		final String mode = PipelineGate.has(pAsset, Asset.GATE_MODE) ? pAsset.getString(Asset.GATE_MODE) : null;
		v.mode = mode == null ? "OFF" : mode;
		v.score = PipelineGate.has(pAsset, Asset.DQ_SCORE) ? (BigDecimal) pAsset.get(Asset.DQ_SCORE) : null;
		final String assetKey = pAsset.getOccurrencePrimaryKey().format();
		// quality rules that matter, below acceptable
		if (DQOperations.hasTable(pDataset, CatalogPaths.DQ_RULE_OCCURRENCE))
		{
			final Request q = pDataset.getTable(CatalogPaths.DQ_RULE_OCCURRENCE).createRequest();
			q.setXPathFilter("./asset='" + DQOperations.q(assetKey) + "' and ./status='BAD' and (./criticality='HIGH' or ./criticality='CRITICAL')");
			final RequestResult r = q.execute();
			try
			{
				for (Adaptation o; (o = r.nextAdaptation()) != null;)
				{
					if (PipelineGate.hidden(pReader, o))
					{
						v.reasonsNotVisible++;
						continue;
					}
					final String criticality = o.getString(DQRuleOccurrence.CRITICALITY);
					v.reasons.add(PipelineGate.t(pLocale, "dq.gate.reason.rule", o.getString(DQRuleOccurrence.NAME), DQOperations.pct((BigDecimal) o.get(DQRuleOccurrence.SCORE)),
						String.valueOf(o.get(DQRuleOccurrence.ACCEPTABLE)), "CRITICAL".equals(criticality) ? PipelineGate.t(pLocale, "dq.gate.reason.critical")
							: "HIGH".equals(criticality) ? PipelineGate.t(pLocale, "dq.gate.reason.high") : String.valueOf(criticality).toLowerCase()));
				}
			}
			finally
			{
				r.close();
			}
		}
		// the gate's own minimum score
		final BigDecimal min = PipelineGate.has(pAsset, Asset.GATE_MIN_SCORE) ? (BigDecimal) pAsset.get(Asset.GATE_MIN_SCORE) : null;
		if (min != null && v.score != null && v.score.compareTo(min) < 0)
		{
			v.reasons.add(PipelineGate.t(pLocale, "dq.gate.reason.minScore", DQOperations.pct(v.score), min.stripTrailingZeros().toPlainString()));
		}
		// observability
		if (PipelineGate.has(pAsset, Asset.OBS_STATUS) && "ANOMALY".equals(pAsset.getString(Asset.OBS_STATUS)))
		{
			final String m = pAsset.getString(Asset.OBS_MESSAGE);
			v.reasons.add(m == null ? PipelineGate.t(pLocale, "dq.gate.reason.anomaly") : PipelineGate.t(pLocale, "dq.gate.reason.anomalyWith", DQOperations.cut(m, 300)));
		}
		// urgent tickets
		if (DQOperations.hasTable(pDataset, CatalogPaths.DQ_ISSUE))
		{
			final Request q = pDataset.getTable(CatalogPaths.DQ_ISSUE).createRequest();
			q.setXPathFilter("./asset='" + DQOperations.q(assetKey) + "' and ./priority='P1' and (./status='OPEN' or ./status='IN_PROGRESS')");
			final RequestResult r = q.execute();
			try
			{
				for (Adaptation i; (i = r.nextAdaptation()) != null;)
				{
					if (PipelineGate.hidden(pReader, i))
					{
						v.reasonsNotVisible++;
						continue;
					}
					v.reasons.add(PipelineGate.t(pLocale, "dq.gate.reason.ticket", i.getOccurrencePrimaryKey().format(), i.getString(DQIssue.TITLE)));
				}
			}
			finally
			{
				r.close();
			}
		}
		if (!v.reasons.isEmpty() || v.reasonsNotVisible > 0)
		{
			v.verdict = "BLOCK".equals(v.mode) ? "BLOCK" : "WARN".equals(v.mode) ? "WARN" : "PASS";
		}
		return v;
	}

	private static boolean hidden(final com.orchestranetworks.service.Session pReader, final Adaptation pRecord)
	{
		return pReader != null && !pReader.isSystemUser() && pReader.getPermissions().getAdaptationAccessPermission(pRecord).isHidden();
	}

	/** Evaluates, logs the check, stamps the asset; a block raises an alert and fires the automation rules. Privileged. */
	/**
	 * Minutes during which the same answer to the same job on the same asset is not written again (default 15; 0 writes every call).
	 * the gate is a GET that a job may call at every run or in a loop; before, each call wrote a check row,
	 * rewrote the asset and fired the automation rules.
	 */
	public static final String PROP_RECORD_MINUTES = "ebx.catalog.gate.recordMinutes";

	static int recordMinutes()
	{
		try
		{
			return Math.max(0, Integer.parseInt(System.getProperty(PipelineGate.PROP_RECORD_MINUTES, "15").trim()));
		}
		catch (final NumberFormatException ex)
		{
			return 15;
		}
	}

	/**
	 * Whether a check is written (pure, tested): always when nothing was recorded for this job on this asset, when the verdict or the
	 * mode differs from the last one recorded, or when that one is older than {@code pMinutes}; never otherwise.
	 */
	static boolean records(final String pLastVerdict, final String pLastMode, final Date pLastAt, final String pVerdict, final String pMode, final Date pNow,
		final int pMinutes)
	{
		if (pMinutes <= 0 || pLastAt == null)
		{
			return true;
		}
		if (!java.util.Objects.equals(pLastVerdict, pVerdict) || !java.util.Objects.equals(pLastMode, pMode))
		{
			return true;
		}
		return pNow.getTime() - pLastAt.getTime() >= pMinutes * 60000L;
	}

	/**
	 * The last check recorded on this asset, whatever the job, or null. 2026-12-01: it was per job, and the job is a free text of the
	 * caller: a new name at each call wrote a row, rewrote the asset and fired the automation rules each time.
	 */
	private static Adaptation lastCheck(final Adaptation pDataset, final Adaptation pAsset, final String pJob)
	{
		if (!DQOperations.hasTable(pDataset, CatalogPaths.PIPELINE_GATE_CHECK))
		{
			return null;
		}
		final String job = DQOperations.cut(pJob, 255);
		final Request q = pDataset.getTable(CatalogPaths.PIPELINE_GATE_CHECK).createRequest();
		q.setXPathFilter("./asset='" + DQOperations.q(pAsset.getOccurrencePrimaryKey().format()) + "'");
		q.setSortCriteria(new com.onwbp.adaptation.RequestSortCriteria().add(PipelineGateCheck.CHECKED_AT, false));
		final RequestResult r = q.execute();
		try
		{
			return r.nextAdaptation();
		}
		finally
		{
			r.close();
		}
	}

	public static Verdict check(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset, final String pJob, final String pCaller)
		throws OperationException
	{
		final Verdict v = PipelineGate.evaluate(pDataset, pAsset);
		final Adaptation last = PipelineGate.lastCheck(pDataset, pAsset, pJob);
		if (last != null && !PipelineGate.records(last.getString(PipelineGateCheck.VERDICT), last.getString(PipelineGateCheck.MODE), last.getDate(PipelineGateCheck.CHECKED_AT),
			v.verdict, v.mode, new Date(), PipelineGate.recordMinutes()))
		{
			// the same answer as a few minutes ago: answered, not written again (no row, no asset update, no alert, no automation)
			final Object lastId = last.get(PipelineGateCheck.ID);
			v.checkId = lastId instanceof Number ? Long.valueOf(((Number) lastId).longValue()) : null;
			return v;
		}
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				final Date now = new Date();
				if (DQOperations.hasTable(pDataset, CatalogPaths.PIPELINE_GATE_CHECK))
				{
					final AdaptationTable checks = pDataset.getTable(CatalogPaths.PIPELINE_GATE_CHECK);
					final ValueContextForUpdate row = pContext.getContextForNewOccurrence(checks);
					row.setValue(pAsset.getOccurrencePrimaryKey().format(), PipelineGateCheck.ASSET);
					row.setValue(DQOperations.cut(pJob, 255), PipelineGateCheck.JOB);
					row.setValue(now, PipelineGateCheck.CHECKED_AT);
					row.setValue(v.verdict, PipelineGateCheck.VERDICT);
					row.setValue(v.mode, PipelineGateCheck.MODE);
					row.setValue(v.score, PipelineGateCheck.SCORE);
					row.setValue(v.reasons.isEmpty() ? CatalogLocales.text("dq.gate.healthy") : DQOperations.cut(v.reasonsText(), 4000),
						PipelineGateCheck.REASONS);
					row.setValue(DQOperations.cut(pCaller, 120), PipelineGateCheck.CALLER);
					final Adaptation created = pContext.doCreateOccurrence(row, checks);
					final Object id = created.get(PipelineGateCheck.ID);
					v.checkId = id instanceof Number ? Long.valueOf(((Number) id).longValue()) : null;
				}
				if (PipelineGate.has(pAsset, Asset.GATE_VERDICT))
				{
					final ValueContextForUpdate u = pContext.getContext(pAsset.getAdaptationName());
					u.setValue(v.verdict, Asset.GATE_VERDICT);
					u.setValue(now, Asset.GATE_CHECKED_AT);
					pContext.doModifyContent(pAsset, u);
				}
				if ("BLOCK".equals(v.verdict))
				{
					final String name = PipelineGate.name(pAsset);
					// once a day per asset, the alert and the automation rules alike (2026-12-01: the rules fired at every recorded check,
					// so a pipeline that polls a blocked gate had the owners notified every few minutes)
					final boolean first = !DQOperations.hasTable(pDataset, CatalogPaths.ALERT) || !PipelineGate.blockedToday(pDataset, pAsset);
					if (first && DQOperations.hasTable(pDataset, CatalogPaths.ALERT))
					{
						CatalogAlerts.create(pContext, pDataset, "GATE_BLOCKED", "WARNING", pAsset, null, com.on.ebx.catalog.core.CatalogKeys.day(new Date()),
							// a code and its arguments, rendered in the reader's language (CatalogAlerts.render); the reasons are the stored ones
							CatalogAlerts.title("alert.gate.title.blocked", name),
							CatalogAlerts.code("alert.gate.blocked", pJob == null || pJob.isEmpty() ? CatalogAlerts.code("alert.gate.aPipeline") : CatalogAlerts.free(DQOperations.cut(pJob, 255)),
								CatalogAlerts.free(DQOperations.cut(name, 255)), CatalogAlerts.free(DQOperations.cut(v.reasonsText(), 1500))),
							Automation.ownersOf(pDataset, pAsset));
					}
					if (first)
					{
						Automation.fire(pContext, pDataset, Automation.Event.of("GATE_BLOCKED", pAsset)
							.subject(CatalogLocales.text("dq.gate.subject", pJob == null || pJob.trim().isEmpty() ? CatalogLocales.text("dq.gate.aPipeline") : pJob, name)));
					}
				}
			}
		});
		return v;
	}

	private static boolean blockedToday(final Adaptation pDataset, final Adaptation pAsset)
	{
		final Request q = pDataset.getTable(CatalogPaths.ALERT).createRequest();
		q.setXPathFilter("./kind='GATE_BLOCKED' and ./asset='" + DQOperations.q(pAsset.getOccurrencePrimaryKey().format()) + "' and date-greater-than(./createdAt, '"
			+ new java.text.SimpleDateFormat("yyyy-MM-dd'T'00:00:00", java.util.Locale.ENGLISH).format(new Date()) + "')");
		final RequestResult r = q.execute();
		try
		{
			return r.nextAdaptation() != null;
		}
		finally
		{
			r.close();
		}
	}

	/** True when {@code pAsset} is not an asset id and names the table of several sources (a DEV and a PROD source of one database). */
	public static boolean ambiguous(final Adaptation pDataset, final String pAsset)
	{
		if (pAsset == null || pAsset.trim().isEmpty() || CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, pAsset.trim()) != null)
		{
			return false;
		}
		final Request q = pDataset.getTable(CatalogPaths.ASSET).createRequest();
		q.setXPathFilter("./qualifiedName='" + DQOperations.q(pAsset.trim()) + "'");
		final RequestResult r = q.execute();
		try
		{
			return r.nextAdaptation() != null && r.nextAdaptation() != null;
		}
		finally
		{
			r.close();
		}
	}

	/** The asset of a gate call: its id, or its qualified name when one asset only carries it (see {@link #ambiguous}). */
	public static Adaptation find(final Adaptation pDataset, final String pAsset)
	{
		if (pAsset == null || pAsset.trim().isEmpty())
		{
			return null;
		}
		final String a = pAsset.trim();
		final Adaptation byKey = CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, a);
		if (byKey != null)
		{
			return byKey;
		}
		final Request q = pDataset.getTable(CatalogPaths.ASSET).createRequest();
		q.setXPathFilter("./qualifiedName='" + DQOperations.q(a) + "'");
		final RequestResult r = q.execute();
		try
		{
			return r.nextAdaptation();
		}
		finally
		{
			r.close();
		}
	}

	private static String t(final java.util.Locale pLocale, final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, pKey, pArgs);
	}

	static String name(final Adaptation pAsset)
	{
		final String b = pAsset.getString(Asset.BUSINESS_NAME);
		return b != null && !b.trim().isEmpty() ? b : pAsset.getString(Asset.QUALIFIED_NAME);
	}

	static boolean has(final Adaptation pRecord, final com.orchestranetworks.schema.Path pPath)
	{
		return pRecord.getSchemaNode().getNode(pPath) != null;
	}

}
