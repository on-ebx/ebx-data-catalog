package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.AutomationRule;
import com.on.ebx.catalog.core.CatalogPaths.AutomationRun;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleOccurrence;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * 2026-11-27, active metadata: automation rules that stewards write. When an event happens in the catalog (a column is
 * classified or gets a term, a quality rule turns bad or recovers, an anomaly is raised, a pipeline gate blocks) and the
 * rule's conditions match (classification, term, domain, criticality), the catalog acts: notifies people and the asset's
 * owner and steward, opens a quality ticket, sets the pipeline gate, prepares a push of the metadata to the platform (which
 * a steward still approves). Each firing is logged in the automation log. Rules never fire from inside another rule's
 * actions, so a rule cannot loop.
 */
public final class Automation
{
	private static final ThreadLocal<Boolean> FIRING = new ThreadLocal<Boolean>();
	private static final List<String> CRITICALITY = Arrays.asList("LOW", "MEDIUM", "HIGH", "CRITICAL");

	private Automation()
	{
	}

	/** What happened, and on what. */
	public static final class Event
	{
		final String kind;
		Adaptation asset;
		Adaptation column;
		Adaptation occurrence;
		String sensitivity;
		String term;
		String subject;

		private Event(final String pKind)
		{
			this.kind = pKind;
		}

		public static Event of(final String pKind, final Adaptation pAsset)
		{
			final Event e = new Event(pKind);
			e.asset = pAsset;
			return e;
		}

		public Event column(final Adaptation pColumn)
		{
			this.column = pColumn;
			if (pColumn != null)
			{
				this.sensitivity = pColumn.getString(CatalogPaths.Column.SENSITIVITY);
				this.term = pColumn.getString(CatalogPaths.Column.GLOSSARY_TERM);
			}
			return this;
		}

		public Event occurrence(final Adaptation pOccurrence)
		{
			this.occurrence = pOccurrence;
			return this;
		}

		public Event subject(final String pSubject)
		{
			this.subject = pSubject;
			return this;
		}
	}

	/** Fires every active rule listening for the event whose conditions match. Never throws: a rule that fails is logged. */
	public static int fire(final ProcedureContext pContext, final Adaptation pDataset, final Event pEvent)
	{
		if (Boolean.TRUE.equals(Automation.FIRING.get()) || !DQOperations.hasTable(pDataset, CatalogPaths.AUTOMATION_RULE))
		{
			return 0;
		}
		final List<Adaptation> rules = new ArrayList<Adaptation>();
		final Request q = pDataset.getTable(CatalogPaths.AUTOMATION_RULE).createRequest();
		q.setXPathFilter("./event='" + pEvent.kind + "' and ./active=true()");
		final RequestResult r = q.execute();
		try
		{
			for (Adaptation rule; (rule = r.nextAdaptation()) != null;)
			{
				rules.add(rule);
			}
		}
		finally
		{
			r.close();
		}
		int fired = 0;
		Automation.FIRING.set(Boolean.TRUE);
		try
		{
			for (final Adaptation rule : rules)
			{
				if (!Automation.matches(pDataset, rule, pEvent))
				{
					continue;
				}
				final Adaptation[] ruleRef = { rule };
				try
				{
					ModuleWrites.privileged(pContext, new ModuleWrites.Body()
					{
						@Override
						public void run() throws OperationException
						{
							Automation.act(pContext, pDataset, ruleRef[0], pEvent);
						}
					});
					fired++;
				}
				catch (final OperationException | RuntimeException ex)
				{
					Automation.log(pContext, pDataset, rule, pEvent, Automation.t("automation.failed", String.valueOf(ex.getMessage())), "FAILED");
				}
			}
		}
		finally
		{
			Automation.FIRING.remove();
		}
		return fired;
	}

	static boolean matches(final Adaptation pDataset, final Adaptation pRule, final Event pEvent)
	{
		final List<String> sens = Automation.strings(pRule.get(AutomationRule.IF_SENSITIVITY));
		if (!sens.isEmpty() && (pEvent.sensitivity == null || !sens.contains(pEvent.sensitivity)))
		{
			return false;
		}
		final List<String> terms = Automation.strings(pRule.get(AutomationRule.IF_GLOSSARY_TERMS));
		if (!terms.isEmpty() && (pEvent.term == null || !terms.contains(pEvent.term)))
		{
			return false;
		}
		final String domain = pRule.getString(AutomationRule.IF_DOMAIN);
		if (domain != null && (pEvent.asset == null || !domain.equals(pEvent.asset.getString(Asset.DOMAIN))))
		{
			return false;
		}
		final String minCrit = pRule.getString(AutomationRule.IF_MIN_CRITICALITY);
		if (minCrit != null)
		{
			final String crit = pEvent.occurrence == null ? null : pEvent.occurrence.getString(DQRuleOccurrence.CRITICALITY);
			if (crit == null || Automation.CRITICALITY.indexOf(crit) < Automation.CRITICALITY.indexOf(minCrit))
			{
				return false;
			}
		}
		return true;
	}

	static void act(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pRule, final Event pEvent) throws OperationException
	{
		final List<String> done = new ArrayList<String>();
		boolean partly = false;
		final String about = Automation.about(pEvent);
		// set the pipeline gate
		final String gate = pRule.getString(AutomationRule.SET_GATE);
		if (gate != null && pEvent.asset != null && PipelineGate.has(pEvent.asset, Asset.GATE_MODE))
		{
			final Adaptation fresh = CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, pEvent.asset.getOccurrencePrimaryKey().format());
			if (fresh != null && !gate.equals(fresh.getString(Asset.GATE_MODE)))
			{
				final ValueContextForUpdate u = pContext.getContext(fresh.getAdaptationName());
				u.setValue(gate, Asset.GATE_MODE);
				pContext.doModifyContent(fresh, u);
				done.add(Automation.t("automation.gateSet", PipelineGate.name(fresh), gate));
			}
		}
		// open a quality ticket
		if (Boolean.TRUE.equals(pRule.get(AutomationRule.OPEN_TICKET)))
		{
			if (pEvent.occurrence == null || !DQOperations.hasTable(pDataset, CatalogPaths.DQ_ISSUE))
			{
				partly = true;
				done.add(Automation.t("automation.noTicket"));
			}
			else if (!DQOperations.openTickets(pDataset, pEvent.occurrence).isEmpty())
			{
				done.add(Automation.t("automation.ticketExists", pEvent.occurrence.getString(DQRuleOccurrence.NAME)));
			}
			else
			{
				final Object failed = pEvent.occurrence.get(DQRuleOccurrence.FAILED_ROWS);
				final Object total = pEvent.occurrence.get(DQRuleOccurrence.TOTAL_ROWS);
				final Adaptation issue = DQOperations.openIssue(pContext, pDataset, pEvent.occurrence, pEvent.column, pEvent.asset,
					(java.math.BigDecimal) pEvent.occurrence.get(DQRuleOccurrence.SCORE), failed instanceof Number ? ((Number) failed).longValue() : 0L,
					total instanceof Number ? ((Number) total).longValue() : 0L, "AUTO", "automation: " + pRule.getString(AutomationRule.CODE), null,
					DQOperations.settings(pDataset));
				done.add(Automation.t("automation.ticketOpened", issue.getOccurrencePrimaryKey().format()));
			}
		}
		// prepare a push of the metadata to the platform
		final List<String> kinds = Automation.strings(pRule.get(AutomationRule.PREPARE_PUSH));
		if (!kinds.isEmpty())
		{
			final Adaptation asset = pEvent.asset;
			final Adaptation source = asset == null ? null : CatalogRecords.byKey(pDataset, CatalogPaths.SOURCE, asset.getString(Asset.SOURCE));
			if (source == null || !DQOperations.hasTable(pDataset, CatalogPaths.METADATA_PUSH))
			{
				partly = true;
				done.add(Automation.t("automation.noPush"));
			}
			else
			{
				final Adaptation push = MetadataPushes.prepareIfNone(pContext, pDataset, source, asset, kinds, pRule.getString(AutomationRule.PUSH_ROLE), "AUTOMATION",
					pRule.getString(AutomationRule.CODE), Automation.firedBy(pContext, pRule));
				done.add(push == null ? Automation.t("automation.pushWaiting", PipelineGate.name(asset))
					: Automation.t("automation.pushPrepared", push.getOccurrencePrimaryKey().format(), source.getString(CatalogPaths.Source.LABEL)));
			}
		}
		// notify
		final Set<String> to = new LinkedHashSet<String>();
		for (final String person : Automation.strings(pRule.get(AutomationRule.NOTIFY)))
		{
			final String c = People.contact(pDataset, person);
			if (c != null && !c.isEmpty())
			{
				to.add(c);
			}
		}
		if (Boolean.TRUE.equals(pRule.get(AutomationRule.NOTIFY_OWNERS)) && pEvent.asset != null)
		{
			for (final String c : Automation.ownersOf(pDataset, pEvent.asset).split(","))
			{
				if (!c.trim().isEmpty())
				{
					to.add(c.trim());
				}
			}
		}
		if (!to.isEmpty() && DQOperations.hasTable(pDataset, CatalogPaths.ALERT))
		{
			CatalogAlerts.create(pContext, pDataset, "AUTOMATION", "INFO", pEvent.asset, pEvent.column,
				pRule.getOccurrencePrimaryKey().format() + "|" + System.currentTimeMillis(), DQOperations.cut(pRule.getString(AutomationRule.NAME) + ": " + about, 255),
				// the body: a code and its arguments, rendered in the reader's language (CatalogAlerts.render); what was done is the logged text
				CatalogAlerts.code("alert.automation.fired", CatalogAlerts.free(DQOperations.cut(pRule.getString(AutomationRule.NAME), 200)),
					CatalogAlerts.free(DQOperations.cut(about, 500)), CatalogAlerts.free(DQOperations.cut(String.join(" ", done), 1200))), String.join(",", to));
			done.add(Automation.t("automation.notified", String.join(", ", to)));
		}
		if (done.isEmpty())
		{
			done.add(Automation.t("automation.nothing"));
		}
		Automation.log(pContext, pDataset, pRule, pEvent, String.join("\n", done), partly ? "PARTLY" : "DONE");
		final Adaptation fresh = CatalogRecords.byKey(pDataset, CatalogPaths.AUTOMATION_RULE, pRule.getOccurrencePrimaryKey().format());
		if (fresh != null)
		{
			final ValueContextForUpdate u = pContext.getContext(fresh.getAdaptationName());
			final Object count = fresh.get(AutomationRule.FIRE_COUNT);
			u.setValue(Integer.valueOf((count instanceof Number ? ((Number) count).intValue() : 0) + 1), AutomationRule.FIRE_COUNT);
			u.setValue(new Date(), AutomationRule.LAST_FIRED_AT);
			pContext.doModifyContent(fresh, u);
		}
	}

	static void log(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pRule, final Event pEvent, final String pActions,
		final String pOutcome)
	{
		try
		{
			ModuleWrites.privileged(pContext, new ModuleWrites.Body()
			{
				@Override
				public void run() throws OperationException
				{
					final AdaptationTable runs = pDataset.getTable(CatalogPaths.AUTOMATION_RUN);
					final ValueContextForUpdate row = pContext.getContextForNewOccurrence(runs);
					row.setValue(pRule.getOccurrencePrimaryKey().format(), AutomationRun.RULE);
					row.setValue(pEvent.kind, AutomationRun.EVENT);
					row.setValue(new Date(), AutomationRun.FIRED_AT);
					row.setValue(pEvent.asset == null ? null : pEvent.asset.getOccurrencePrimaryKey().format(), AutomationRun.ASSET);
					row.setValue(pEvent.column == null ? null : pEvent.column.getOccurrencePrimaryKey().format(), AutomationRun.COLUMN);
					row.setValue(DQOperations.cut(Automation.about(pEvent), 500), AutomationRun.SUBJECT);
					row.setValue(DQOperations.cut(pActions, 4000), AutomationRun.ACTIONS);
					row.setValue(pOutcome, AutomationRun.OUTCOME);
					pContext.doCreateOccurrence(row, runs);
				}
			});
		}
		catch (final OperationException | RuntimeException ignored)
		{
			// the log is best effort; the actions are already done
		}
	}

	/** A text of the automation in the deployment's language: what a rule did is logged, and read later by anyone. */
	/**
	 * Who a push prepared by a rule is prepared by: the person whose action fired the rule (they may not approve it), or the rule itself
	 * when the module fired it (scheduled task, workflow). 2026-12-01: it was always the rule, so the person could approve alone.
	 */
	static String firedBy(final ProcedureContext pContext, final Adaptation pRule)
	{
		final com.orchestranetworks.service.Session session = pContext == null ? null : pContext.getSession();
		if (session != null && !session.isSystemUser() && session.getUserReference() != null)
		{
			return session.getUserReference().getUserId();
		}
		return "automation: " + pRule.getString(AutomationRule.CODE);
	}

	private static String t(final String pKey, final Object... pArgs)
	{
		return CatalogLocales.text(pKey, pArgs);
	}

	static String about(final Event pEvent)
	{
		if (pEvent.subject != null)
		{
			return pEvent.subject;
		}
		if (pEvent.column != null)
		{
			return Automation.t("automation.about.column", pEvent.column.getString(CatalogPaths.Column.NAME), pEvent.asset == null ? "?" : PipelineGate.name(pEvent.asset))
				+ (pEvent.sensitivity == null ? "" : " (" + pEvent.sensitivity.toLowerCase() + ")");
		}
		if (pEvent.occurrence != null)
		{
			return pEvent.occurrence.getString(DQRuleOccurrence.NAME);
		}
		return pEvent.asset == null ? pEvent.kind : PipelineGate.name(pEvent.asset);
	}

	/** The owner's and steward's contacts of an asset, comma-separated. */
	public static String ownersOf(final Adaptation pDataset, final Adaptation pAsset)
	{
		final Set<String> out = new LinkedHashSet<String>();
		for (final com.orchestranetworks.schema.Path p : new com.orchestranetworks.schema.Path[] { Asset.OWNER, Asset.STEWARD })
		{
			final String code = pAsset.getString(p);
			final String c = code == null ? null : People.contact(pDataset, code);
			if (c != null && !c.isEmpty())
			{
				out.add(c);
			}
		}
		return String.join(",", out);
	}

	static List<String> strings(final Object pValue)
	{
		final List<String> out = new ArrayList<String>();
		if (pValue instanceof List)
		{
			for (final Object o : (List<?>) pValue)
			{
				if (o != null && !String.valueOf(o).isEmpty())
				{
					out.add(String.valueOf(o));
				}
			}
		}
		else if (pValue != null && !String.valueOf(pValue).isEmpty())
		{
			out.add(String.valueOf(pValue));
		}
		return out;
	}
}
