package com.on.ebx.catalog.ebx.scheduler;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogAlerts;
import com.on.ebx.catalog.ebx.CatalogInstaller;
import com.on.ebx.catalog.ebx.OutputPorts;
import com.on.ebx.catalog.ebx.People;
import com.on.ebx.catalog.ebx.PortSla;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.scheduler.ScheduledExecutionContext;
import com.orchestranetworks.scheduler.ScheduledTask;
import com.orchestranetworks.scheduler.ScheduledTaskInterruption;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Scheduled task (Administration → Task scheduler, class name below; not declared in {@code module.xml}
 * — like {@link AccessRevocationTask}, an EBX scheduled task needs no declaration there). Lot 26
 * (2026-09-21): at each run, sweeps every {@code OutputPort} and, port by port,
 * hands its plain values to the pure {@link PortSla#decide} — this class only reads the ports, carries
 * out the verdict, and reports what happened; the decision itself lives entirely in {@code PortSla}
 * ({@code PortSlaTest} exercises it without a repository).
 * <p>
 * {@code OutputPorts.java} is read-only for this lot: several of its helpers used by other callers in
 * the same package ({@code product}, {@code rows}, {@code q}) are package-private, so this class — in
 * the sibling {@code ebx.scheduler} package, like {@link AccessRevocationTask} — only calls its public
 * API ({@code problem}, {@code launchPublication}) and keeps its own small copies of the rest, the same
 * way {@code PortPublishedBean} and {@code OutputPorts} itself each keep their own {@code q}/{@code first}.
 */
public final class PortSlaTask extends ScheduledTask
{
	private String leadPercent = String.valueOf(PortSla.DEFAULT_LEAD_PERCENT);
	private String retryMinutes = String.valueOf(PortSla.DEFAULT_RETRY_MINUTES);
	private String dryRun = "false";

	@Override
	public void execute(final ScheduledExecutionContext pContext) throws OperationException, ScheduledTaskInterruption
	{
		final Repository repository = pContext.getRepository();
		final Session session = pContext.getSession();
		final Adaptation dataset = CatalogInstaller.dataset(repository);
		if (dataset == null)
		{
			throw OperationException.createError("Dataset DataCatalog not found");
		}
		if (dataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) == null)
		{
			pContext.addExecutionInformation("Model has no OutputPort table yet: nothing to sweep");
			return;
		}
		final int lead = PortSlaTask.intProperty(this.leadPercent, PortSla.DEFAULT_LEAD_PERCENT);
		final int retry = PortSlaTask.intProperty(this.retryMinutes, PortSla.DEFAULT_RETRY_MINUTES);
		final boolean simulate = "true".equalsIgnoreCase(this.dryRun);
		final Date now = new Date();

		int lookedAt = 0, launched = 0, alertsRaised = 0, launchFailures = 0, wouldPublish = 0, wouldAlert = 0, skipped = 0;
		final List<String> notes = new ArrayList<String>();
		// audit D2-11: the SLA alerts are read once for the whole sweep, not once per port
		final LatestAlerts latestAlerts = new LatestAlerts(PortSlaTask.alertSource(dataset));

		for (final Adaptation port : PortSlaTask.rows(dataset.getTable(CatalogPaths.OUTPUT_PORT).createRequest()))
		{
			lookedAt++;
			final String code = port.getString(CatalogPaths.OutputPort.CODE);
			final String kind = port.getString(CatalogPaths.OutputPort.KIND);
			final String status = port.getString(CatalogPaths.OutputPort.STATUS);
			final boolean autoPublish = Boolean.TRUE.equals(port.get(CatalogPaths.OutputPort.AUTO_PUBLISH));
			final Date lastPublishedAt = (Date) port.get(CatalogPaths.OutputPort.LAST_PUBLISHED_AT);
			final Object lagValue = port.get(CatalogPaths.OutputPort.MAX_LAG_MINUTES);
			final Integer maxLagMinutes = lagValue instanceof Number ? Integer.valueOf(((Number) lagValue).intValue()) : null;
			final Date slaLaunchedAt = (Date) port.get(CatalogPaths.OutputPort.SLA_LAUNCHED_AT);
			final String lastStatus = port.getString(CatalogPaths.OutputPort.LAST_STATUS);
			final String lastMessage = port.getString(CatalogPaths.OutputPort.LAST_MESSAGE);

			// OutputPorts.problem reads the Connectors dataset (PortCoverage): only worth it once the port
			// is otherwise in scope (ACTIVE, non-NATIVE, a maximum lag configured) — PortSla.decide makes
			// the same "not concerned" call, this just avoids paying for the lookup when it cannot matter.
			final boolean maybeConcerned = !"NATIVE".equals(kind) && "ACTIVE".equals(status) && maxLagMinutes != null && maxLagMinutes.intValue() > 0;
			final String problem = maybeConcerned ? OutputPorts.problem(port) : null;

			final PortSla.Decision decision = PortSla.decide(kind, status, autoPublish, lastPublishedAt, maxLagMinutes, slaLaunchedAt, lastStatus,
				problem, now, lead, retry);

			if (!decision.publish && !decision.alert)
			{
				skipped++;
				continue;
			}

			boolean alertNow = decision.alert;
			String severity = decision.severity;
			String failureNote = null;

			if (decision.publish)
			{
				if (simulate)
				{
					wouldPublish++;
				}
				else
				{
					try
					{
						// stamped first: a launch whose stamp then failed would be launched again at every sweep
						PortSlaTask.stampLaunch(session, dataset, port, now);
						OutputPorts.launchPublication(repository, session, port, false);
						launched++;
					}
					catch (final OperationException ex)
					{
						launchFailures++;
						alertNow = true;
						severity = "CRITICAL";
						failureNote = ex.getMessage();
					}
					catch (final RuntimeException ex)
					{
						// a launch failure must not stop the sweep of the other ports
						launchFailures++;
						alertNow = true;
						severity = "CRITICAL";
						failureNote = ex.getMessage() == null ? ex.toString() : ex.getMessage();
					}
				}
			}

			if (alertNow)
			{
				if (simulate)
				{
					wouldAlert++;
				}
				else
				{
					try
					{
						if (PortSlaTask.raiseAlertIfNeeded(session, dataset, port, latestAlerts, code, severity, problem, lastMessage, lastPublishedAt, maxLagMinutes,
							now, decision.publish, failureNote))
						{
							alertsRaised++;
						}
					}
					catch (final OperationException ex)
					{
						launchFailures++;
						notes.add(code + ": SLA alert not created: " + ex.getMessage());
					}
				}
			}
			notes.add(code + ": " + decision.reason + (failureNote != null ? " Launch failed: " + failureNote : ""));
		}

		final StringBuilder info = new StringBuilder();
		info.append(lookedAt).append(" port(s) looked at, ");
		if (simulate)
		{
			info.append(wouldPublish).append(" would be published, ").append(wouldAlert).append(" would be alerted, ");
		}
		else
		{
			info.append(launched).append(" published, ").append(alertsRaised).append(" alert(s) raised, ").append(launchFailures).append(" failure(s), ");
		}
		info.append(skipped).append(" not concerned or not due");
		for (final String note : notes)
		{
			info.append("\n- ").append(note);
		}
		pContext.addExecutionInformation(info.toString());
	}

	// ------------------------------------------------------------------ writes

	/** Stamps {@code slaLaunchedAt = now} on the port, so the retry gap prevents a launch storm. */
	static void stampLaunch(final Session pSession, final Adaptation pDataset, final Adaptation pPort, final Date pNow) throws OperationException
	{
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(true);
				final ValueContextForUpdate row = pProcedure.getContext(pPort.getAdaptationName());
				row.setValue(pNow, CatalogPaths.OutputPort.SLA_LAUNCHED_AT);
				pProcedure.doModifyContent(pPort, row);
			}
		});
		if (result.hasFailed())
		{
			throw OperationException.createError("Output port " + pPort.getString(CatalogPaths.OutputPort.CODE) + ": slaLaunchedAt not recorded: "
				+ result.getExceptionFullMessage(Locale.ENGLISH));
		}
	}

	/**
	 * Creates the {@code SLA} alert for the port, unless one already covers the current breach
	 * ({@link PortSla#alreadyAlerted}). Returns whether an alert was actually created.
	 */
	static boolean raiseAlertIfNeeded(final Session pSession, final Adaptation pDataset, final Adaptation pPort, final LatestAlerts pLatest,
		final String pCode, final String pSeverity, final String pProblem, final String pLastMessage, final Date pLastPublishedAt, final Integer pMaxLagMinutes,
		final Date pNow, final boolean pLaunched, final String pFailureNote) throws OperationException
	{
		final Date mostRecent = pLatest.mostRecent(pPort.getOccurrencePrimaryKey().format());
		if (PortSla.alreadyAlerted(mostRecent, pLastPublishedAt, pMaxLagMinutes))
		{
			return false;
		}
		final Adaptation product = PortSlaTask.product(pDataset, pPort);
		// audit D2-12: a code and its arguments, rendered in the reader's language (CatalogAlerts.render)
		final String title = CatalogAlerts.code(pLastPublishedAt == null ? "alert.sla.title.never" : "alert.sla.title.late", pCode);
		final String message = PortSlaTask.buildMessage(product, pPort, pLastPublishedAt, pMaxLagMinutes, pNow, pProblem, pLastMessage, pLaunched,
			pFailureNote);
		final String recipients = PortSlaTask.recipients(pDataset, product);
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(true);
				// audit D-07: one alert per port and breach, a breach being identified by the last publication it follows
				CatalogAlerts.create(pProcedure, pDataset, "SLA", pSeverity, null, null, pPort,
					pLastPublishedAt == null ? "NEVER" : com.on.ebx.catalog.core.CatalogKeys.instant(pLastPublishedAt), title, message, recipients);
			}
		});
		if (result.hasFailed())
		{
			throw OperationException.createError("Output port " + pCode + ": SLA alert not created: " + result.getExceptionFullMessage(Locale.ENGLISH));
		}
		return true;
	}

	// ------------------------------------------------------------------ message, recipients

	/** Longest free text (a failure, a blocking problem, a run message) carried in the code of an alert. */
	static final int FREE_TEXT_MAX = 500;

	private static String free(final String pText)
	{
		final String t = pText == null ? "" : pText.trim();
		return t.length() <= PortSlaTask.FREE_TEXT_MAX ? t : t.substring(0, PortSlaTask.FREE_TEXT_MAX - 1) + "\u2026";
	}

	/** The message of the alert, as coded lines ({@link CatalogAlerts#lines}) rendered at display. */
	static String buildMessage(final Adaptation pProduct, final Adaptation pPort, final Date pLastPublishedAt, final Integer pMaxLagMinutes,
		final Date pNow, final String pProblem, final String pLastMessage, final boolean pLaunched, final String pFailureNote)
	{
		final String portCode = pPort.getString(CatalogPaths.OutputPort.CODE);
		return PortSlaTask.messageLines(pProduct == null ? null : pProduct.getString(CatalogPaths.DataProduct.NAME),
			pProduct == null ? null : pProduct.getString(CatalogPaths.DataProduct.CODE), portCode, pLastPublishedAt, pMaxLagMinutes, pNow, pProblem,
			pLastMessage, pLaunched, pFailureNote);
	}

	/** Pure part of {@link #buildMessage}: plain values in, coded text out (for {@code PortSlaTest}). */
	public static String messageLines(final String pProductName, final String pProductCode, final String pPortCode, final Date pLastPublishedAt,
		final Integer pMaxLagMinutes, final Date pNow, final String pProblem, final String pLastMessage, final boolean pLaunched,
		final String pFailureNote)
	{
		final List<String> lines = new ArrayList<String>();
		lines.add(pProductName == null ? CatalogAlerts.code("alert.sla.line.port", pPortCode)
			: CatalogAlerts.code("alert.sla.line.productPort", pProductName, pProductCode, pPortCode));
		final String lag = String.valueOf(pMaxLagMinutes);
		if (pLastPublishedAt == null)
		{
			lines.add(CatalogAlerts.code("alert.sla.line.never", lag));
		}
		else
		{
			lines.add(CatalogAlerts.code("alert.sla.line.published", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH).format(pLastPublishedAt),
				PortSlaTask.durationCode((pNow.getTime() - pLastPublishedAt.getTime()) / 60000L), lag));
		}
		if (pFailureNote != null)
		{
			lines.add(CatalogAlerts.code("alert.sla.line.failed", PortSlaTask.free(pFailureNote)));
		}
		else
		{
			lines.add(CatalogAlerts.code(pLaunched ? "alert.sla.line.launched" : "alert.sla.line.notLaunched"));
		}
		if (pProblem != null)
		{
			lines.add(CatalogAlerts.code("alert.sla.line.problem", PortSlaTask.free(pProblem)));
		}
		else if (pLastMessage != null && !pLastMessage.trim().isEmpty())
		{
			lines.add(CatalogAlerts.code("alert.sla.line.lastMessage", PortSlaTask.free(pLastMessage)));
		}
		return CatalogAlerts.lines(lines);
	}

	/** {@link #humanDuration} as a coded text: the same unit rule, the unit written in the reader's language. */
	static String durationCode(final long pMinutes)
	{
		if (pMinutes < 60)
		{
			return CatalogAlerts.code("alert.sla.duration.minutes", String.valueOf(pMinutes));
		}
		if (pMinutes < 60L * 24)
		{
			return CatalogAlerts.code("alert.sla.duration.hours", String.valueOf(pMinutes / 60));
		}
		return CatalogAlerts.code("alert.sla.duration.days", String.valueOf(pMinutes / (60 * 24)));
	}

	/** How late, in the biggest whole unit that stays readable: minutes, hours, then days. Pure, for {@code PortSlaTest}. */
	static String humanDuration(final long pMinutes)
	{
		if (pMinutes < 60)
		{
			return pMinutes + " minute(s)";
		}
		if (pMinutes < 60L * 24)
		{
			return pMinutes / 60 + " hour(s)";
		}
		return pMinutes / (60 * 24) + " day(s)";
	}

	/** Owner and technical expert of the product, comma-separated, deduplicated — same pattern as {@code Lineage.recipients}. */
	static String recipients(final Adaptation pDataset, final Adaptation pProduct)
	{
		if (pProduct == null)
		{
			return "";
		}
		final Set<String> people = new LinkedHashSet<String>();
		for (final com.orchestranetworks.schema.Path path : new com.orchestranetworks.schema.Path[] { CatalogPaths.DataProduct.OWNER,
			CatalogPaths.DataProduct.TECHNICAL_EXPERT })
		{
			final String code = pProduct.getString(path);
			if (code != null && !code.trim().isEmpty())
			{
				people.add(People.contact(pDataset, code).trim());
			}
		}
		final StringBuilder sb = new StringBuilder();
		for (final String person : people)
		{
			sb.append(sb.length() > 0 ? ", " : "").append(person);
		}
		return sb.toString();
	}

	// ------------------------------------------------------------------ small EBX-reading helpers
	// (OutputPorts.java is read-only for this lot; its equivalents of these are package-private to
	// com.on.ebx.catalog.ebx, so this sibling package keeps its own copies, the same way
	// PortPublishedBean already keeps its own q()/first() instead of reusing OutputPorts'.)

	static Adaptation product(final Adaptation pDataset, final Adaptation pPort)
	{
		final String id = pPort.getString(CatalogPaths.OutputPort.DATA_PRODUCT);
		return id == null ? null : pDataset.getTable(CatalogPaths.DATA_PRODUCT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(id));
	}

	/** Where the SLA alerts are read from: one call gives the most recent {@code createdAt} per output port key. */
	public interface AlertSource
	{
		Map<String, Date> mostRecentByPort();
	}

	/**
	 * The most recent {@code SLA} alert of each port, read ONCE on first use (audit D2-11: it used to be one sorted request on
	 * {@code Alert} per concerned port, O(ports x alerts) at every cron run).
	 */
	public static final class LatestAlerts
	{
		private final AlertSource source;
		private Map<String, Date> byPort;

		public LatestAlerts(final AlertSource pSource)
		{
			this.source = pSource;
		}

		public Date mostRecent(final String pPortKey)
		{
			if (this.byPort == null)
			{
				this.byPort = this.source.mostRecentByPort();
			}
			return this.byPort.get(pPortKey);
		}
	}

	static AlertSource alertSource(final Adaptation pDataset)
	{
		return new AlertSource()
		{
			@Override
			public Map<String, Date> mostRecentByPort()
			{
				final Map<String, Date> out = new HashMap<String, Date>();
				final Request request = pDataset.getTable(CatalogPaths.ALERT).createRequest();
				request.setXPathFilter("./kind='SLA'");
				for (final Adaptation row : PortSlaTask.rows(request))
				{
					final String port = row.getString(CatalogPaths.Alert.OUTPUT_PORT);
					final Date at = (Date) row.get(CatalogPaths.Alert.CREATED_AT);
					if (port == null || at == null) continue;
					final Date known = out.get(port);
					if (known == null || known.before(at)) out.put(port, at);
				}
				return out;
			}
		};
	}

	static String q(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	static Adaptation first(final Request pRequest)
	{
		final RequestResult rows = pRequest.execute();
		try
		{
			return rows.nextAdaptation();
		}
		finally
		{
			rows.close();
		}
	}

	static List<Adaptation> rows(final Request pRequest)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final RequestResult rows = pRequest.execute();
		try
		{
			for (Adaptation r = rows.nextAdaptation(); r != null; r = rows.nextAdaptation())
			{
				out.add(r);
			}
		}
		finally
		{
			rows.close();
		}
		return out;
	}

	static int intProperty(final String pValue, final int pDefault)
	{
		if (pValue == null || pValue.trim().isEmpty())
		{
			return pDefault;
		}
		try
		{
			return Integer.parseInt(pValue.trim());
		}
		catch (final NumberFormatException ex)
		{
			return pDefault;
		}
	}

	// ------------------------------------------------------------------ properties

	public String getLeadPercent()
	{
		return this.leadPercent;
	}

	public void setLeadPercent(final String pLeadPercent)
	{
		this.leadPercent = pLeadPercent;
	}

	public String getRetryMinutes()
	{
		return this.retryMinutes;
	}

	public void setRetryMinutes(final String pRetryMinutes)
	{
		this.retryMinutes = pRetryMinutes;
	}

	public String getDryRun()
	{
		return this.dryRun;
	}

	public void setDryRun(final String pDryRun)
	{
		this.dryRun = pDryRun;
	}
}
