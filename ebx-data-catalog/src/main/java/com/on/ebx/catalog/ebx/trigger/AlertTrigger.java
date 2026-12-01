package com.on.ebx.catalog.ebx.trigger;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogAlerts;
import com.on.ebx.catalog.ebx.CatalogFlows;
import com.on.ebx.catalog.ebx.ProcessWorkflows;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ProcessInstanceKey;
import com.orchestranetworks.workflow.ProcessLauncher;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * Declared on {@code /root/Alert}. A new alert launches the dispatch workflow (the publication chosen
 * for the alert's scope in {@code ProcessWorkflow}, lot 23, else {@code -Debx.catalog.alertWorkflow},
 * else {@code CatalogAlertDispatch}), whose shipped single step is
 * the ebx-connectors script task running the outbound mapping "Catalog alert: &lt;channel&gt;" on
 * the alert record — the message leaves through the chat-webhook connector. The workflow is the
 * bridge between the two modules: no ebx-connectors Java class is touched here. When the
 * publication does not exist the alert simply stays NEW and the reason is logged.
 */
public final class AlertTrigger extends TableTrigger
{
	public static final String WORKFLOW_PROPERTY = "ebx.catalog.alertWorkflow";
	public static final String DEFAULT_WORKFLOW = "CatalogAlertDispatch";

	private String enabled = "true";

	/** The label of the dispatch workflow instance, the coded alert title rendered in each locale of the bundles (L7b, D2-12). */
	static com.onwbp.base.text.UserMessage workflowLabel(final String pStoredTitle)
	{
		final com.onwbp.base.text.UserMessageLocalized message = new com.onwbp.base.text.UserMessageLocalized();
		for (final java.util.Locale locale : com.on.ebx.catalog.ebx.ui.Messages.LOCALES)
		{
			message.setMessage(locale, com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, locale, "workflow.label.alert",
				com.on.ebx.catalog.ebx.CatalogAlerts.render(pStoredTitle, locale)));
		}
		return message;
	}

	/** L7c: the plain texts of an alert, in the default locale of the instance, written into the row being saved. */
	static void fillTexts(final com.orchestranetworks.service.ValueContextForUpdate pRow, final java.util.Locale pLocale)
	{
		pRow.setValue(CatalogAlerts.plainText((String) pRow.getValue(CatalogPaths.Alert.TITLE), pLocale, 255), CatalogPaths.Alert.TITLE_TEXT);
		pRow.setValue(CatalogAlerts.plainText((String) pRow.getValue(CatalogPaths.Alert.MESSAGE), pLocale, 4000), CatalogPaths.Alert.MESSAGE_TEXT);
	}

	/** L7c: the instance's default locale; the JVM's when the repository cannot say. */
	static java.util.Locale instanceLocale(final com.onwbp.adaptation.Adaptation pAnyRow)
	{
		final java.util.Locale locale = pAnyRow == null ? null : pAnyRow.getHome().getRepository().getDefaultLocale();
		return locale != null ? locale : java.util.Locale.getDefault();
	}

	/** L7c: a changed title or message refreshes its plain text, so the mapping never sends a stale or coded one. */
	@Override
	public void handleBeforeModify(final com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (pContext.getChanges().getChange(CatalogPaths.Alert.TITLE) != null || pContext.getChanges().getChange(CatalogPaths.Alert.MESSAGE) != null)
		{
			AlertTrigger.fillTexts(pContext.getOccurrenceContextForUpdate(), AlertTrigger.instanceLocale(pContext.getAdaptationOccurrence()));
		}
	}

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	/** Audit D-07: an alert created without its key (by hand, over REST) gets kind|subject|creation instant. */
	@Override
	public void handleBeforeCreate(final com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		KeyDefaults.fill(pContext);
		final Adaptation container = pContext.getTable().getContainerAdaptation();
		AlertTrigger.fillTexts(pContext.getOccurrenceContextForUpdate(), AlertTrigger.instanceLocale(container));
	}

	/** The body of {@link #handleAfterCreate}, run with all privileges (ModuleWrites). */
	void afterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final Adaptation alert = pContext.getAdaptationOccurrence();
		if (!"NEW".equals(alert.getString(CatalogPaths.Alert.STATUS)))
		{
			return;
		}
		final LoggingCategory log = LoggingCategory.getKernel();
		String chosen = "not resolved";
		try
		{
			final ProcessWorkflows.Choice workflow = ProcessWorkflows.forAlert(ProcessWorkflows.ALERT_DISPATCH, alert);
			final String publication = workflow.publication;
			chosen = "'" + publication + "', " + workflow.origin;
			// second pass of 2026-10-14: an alert written by someone who may not launch its dispatch workflow stays NEW (logged once)
			if (!com.on.ebx.catalog.ebx.ProcessWorkflows.mayLaunchFromTrigger(pContext.getProcedureContext(), publication, "dispatch of alert " + alert.getOccurrencePrimaryKey().format()))
			{
				return;
			}
			final WorkflowEngine engine = WorkflowEngine.getFromProcedureContext(pContext.getProcedureContext());
			final ProcessLauncher launcher = engine.getProcessLauncher(PublishedProcessKey.forName(publication));
			ProcessWorkflows.input(launcher, "mappings", CatalogFlows.ALERT_FLOW_LABEL);
			ProcessWorkflows.input(launcher, "dataspace", alert.getHome().getKey().getName());
			ProcessWorkflows.input(launcher, "dataset", alert.getContainer().getAdaptationName().getStringName());
			ProcessWorkflows.input(launcher, "xpath", com.on.ebx.catalog.core.CatalogKeys.recordXPath(CatalogPaths.ALERT.format(), CatalogPaths.Alert.ALERT_KEY.format(),
				alert.getOccurrencePrimaryKey().format()));
			launcher.setLabel(AlertTrigger.workflowLabel(String.valueOf(alert.getString(CatalogPaths.Alert.TITLE))));
			final ProcessInstanceKey key = launcher.launchProcess();
			final ValueContextForUpdate update = pContext.getProcedureContext().getContext(alert.getAdaptationName());
			update.setValue("DISPATCHED", CatalogPaths.Alert.STATUS);
			update.setValue(key.format(), CatalogPaths.Alert.WORKFLOW_INSTANCE);
			pContext.getProcedureContext().doModifyContent(alert, update);
		}
		catch (final Exception ex)
		{
			log.warn("[data-catalog] alert " + alert.getOccurrencePrimaryKey().format() + " not dispatched (publication " + chosen + "): "
				+ (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
		}
	}

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterCreate(pContext));
	}

	/** Audit D-09 (tables): a steward modifies some fields of an alert, only ADMINISTER deletes one. */
	@Override
	public void handleBeforeDelete(final com.orchestranetworks.schema.trigger.BeforeDeleteOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.CatalogTableRights.refuseDelete(pContext.getSession(), pContext.getTable().getTablePath());
	}

	/** Data quality round 2: a steward's answer on a volume or freshness anomaly teaches the observability of the asset. */
	@Override
	public void handleAfterModify(final com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled)
			|| pContext.getAdaptationOccurrence().getSchemaNode().getNode(com.on.ebx.catalog.core.CatalogPaths.Alert.FEEDBACK) == null
			|| pContext.getChanges().getChange(com.on.ebx.catalog.core.CatalogPaths.Alert.FEEDBACK) == null)
		{
			return;
		}
		com.on.ebx.catalog.ebx.DQObservability.learn(pContext.getProcedureContext(), pContext.getAdaptationOccurrence().getContainer(), pContext.getAdaptationOccurrence());
	}
}
