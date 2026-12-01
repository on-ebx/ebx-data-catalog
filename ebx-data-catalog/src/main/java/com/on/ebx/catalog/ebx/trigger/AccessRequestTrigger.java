package com.on.ebx.catalog.ebx.trigger;

import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.AccessRequests;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.on.ebx.catalog.ebx.ProcessWorkflows;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.schema.trigger.ValueChange;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ProcessInstanceKey;
import com.orchestranetworks.workflow.ProcessLauncher;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * Declared on {@code /root/AccessRequest}. Defaults the request date and the account on creation,
 * refuses an account that is not a plain identifier (it goes as is into the grant statement) and a
 * request filed for someone else by anyone but an administrator, then launches the approval workflow for every PENDING request: the publication chosen for the
 * request's scope in {@code ProcessWorkflow} (lot 23), else {@code -Debx.catalog.accessWorkflow}, else
 * {@code CatalogAccessRequest}. A request whose workflow cannot be launched (publication missing) becomes
 * NOT_ROUTED, with the cause in its decision comment, instead of staying "pending" with nobody asked; setting
 * it back to PENDING routes it again. A status set by hand to GRANTED or REVOKED still gets its timestamps.
 */
public final class AccessRequestTrigger extends TableTrigger
{
	public static final String WORKFLOW_PROPERTY = "ebx.catalog.accessWorkflow";
	public static final String DEFAULT_WORKFLOW = "CatalogAccessRequest";

	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		if (row.getValue(CatalogPaths.AccessRequest.REQUESTED_AT) == null)
		{
			row.setValue(new Date(), CatalogPaths.AccessRequest.REQUESTED_AT);
		}
		final Session session = pContext.getSession();
		final String sessionUser = session == null || session.getUserReference() == null ? null : session.getUserReference().getUserId();
		final String requester = (String) row.getValue(CatalogPaths.AccessRequest.REQUESTER);
		final boolean privileged = CatalogRights.mayFileForOthers(session);
		// audit D2-17: an administrator (not the system user: a workflow, an import) names a person the directory knows
		final boolean other = requester != null && !requester.trim().isEmpty() && !requester.trim().equals(sessionUser == null ? "" : sessionUser.trim());
		AccessRequestTrigger.refuseKey(AccessRequests.requesterProblem(requester, sessionUser, privileged,
			!other || session == null || session.isSystemUser() || AccessRequests.directoryKnows(requester)), sessionUser, requester);
		// audit D2-08: the duration is bounded here too, whoever files (REST, import, form): the revocation date comes from it
		final Object duration = row.getValue(CatalogPaths.AccessRequest.DURATION_DAYS);
		AccessRequestTrigger.refuseKey(AccessRequests.durationProblem(duration instanceof Number ? Long.valueOf(((Number) duration).longValue()) : null,
			AccessRequests.maxDurationDays()), String.valueOf(duration), Integer.valueOf(AccessRequests.maxDurationDays()));
		// audit D-09 (tables): a consumer creates the request; its decision and life are the workflow's
		String decided = null;
		for (final com.orchestranetworks.schema.Path field : AccessRequests.DECISION_FIELDS)
		{
			final Object value = row.getNode(field) == null ? null : row.getValue(field);
			if (decided == null && value != null && !String.valueOf(value).trim().isEmpty())
			{
				decided = field.format();
			}
		}
		final Object status = row.getValue(CatalogPaths.AccessRequest.STATUS);
		AccessRequestTrigger.refuse(AccessRequests.creationProblem(status == null ? null : String.valueOf(status), decided, CatalogRights.mayFileForOthers(session)));
		if (row.getNode(CatalogPaths.AccessRequest.REQUESTED_BY) != null)
		{
			// never taken from the input: it says who was signed in
			row.setValue(AccessRequests.filedBy(requester, sessionUser, session == null || session.isSystemUser()), CatalogPaths.AccessRequest.REQUESTED_BY);
		}
		final Object dbUser = row.getValue(CatalogPaths.AccessRequest.DB_USER);
		if (dbUser == null || String.valueOf(dbUser).trim().isEmpty())
		{
			row.setValue(AccessRequests.defaultDbUser(requester), CatalogPaths.AccessRequest.DB_USER);
		}
		else
		{
			AccessRequestTrigger.refuse(AccessRequests.dbUserProblem(String.valueOf(dbUser)));
		}
		if (row.getValue(CatalogPaths.AccessRequest.STATUS) == null)
		{
			row.setValue("PENDING", CatalogPaths.AccessRequest.STATUS);
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		final ValueChange account = pContext.getChanges().getChange(CatalogPaths.AccessRequest.DB_USER);
		if (account != null && account.getValueAfter() != null)
		{
			AccessRequestTrigger.refuse(AccessRequests.dbUserProblem(String.valueOf(account.getValueAfter())));
		}
		final ValueChange requester = pContext.getChanges().getChange(CatalogPaths.AccessRequest.REQUESTER);
		if (requester != null && !CatalogRights.mayFileForOthers(pContext.getSession()))
		{
			throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.accessRequest.requester"));
		}
		final ValueChange change = pContext.getChanges().getChange(CatalogPaths.AccessRequest.STATUS);
		if (change == null || change.getValueAfter() == null)
		{
			return;
		}
		final String status = String.valueOf(change.getValueAfter());
		if ("GRANTED".equals(status) && row.getValue(CatalogPaths.AccessRequest.GRANTED_AT) == null
			|| ("REVOKED".equals(status) || "EXPIRED".equals(status)) && row.getValue(CatalogPaths.AccessRequest.REVOKED_AT) == null)
		{
			AccessRequests.transition(row, status, null, null);
		}
	}

	/** The body of {@link #handleAfterCreate}, run with all privileges (ModuleWrites). */
	void afterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final Adaptation request = pContext.getAdaptationOccurrence();
		if (!"PENDING".equals(request.getString(CatalogPaths.AccessRequest.STATUS)))
		{
			return;
		}
		AccessRequestTrigger.route(pContext.getProcedureContext(), request);
	}

	/** A request that could not be routed is routed again when someone sets it back to PENDING (the workflow has been published since). */
	/** The body of {@link #handleAfterModify}, run with all privileges (ModuleWrites). */
	void afterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		AccessRequestTrigger.closeDecisionAlerts(pContext);
		final ValueChange status = pContext.getChanges().getChange(CatalogPaths.AccessRequest.STATUS);
		if (status != null && AccessRequests.NOT_ROUTED.equals(status.getValueBefore()) && "PENDING".equals(status.getValueAfter()))
		{
			AccessRequestTrigger.route(pContext.getProcedureContext(), pContext.getAdaptationOccurrence());
		}
	}

	/**
	 * Launches the approval workflow of a PENDING request and records its instance. When it cannot be launched,
	 * the request says so (status NOT_ROUTED, cause in the decision comment): its creation is not undone, but it
	 * must not read as waiting for an approver nobody asked.
	 */
	static void route(final ProcedureContext pProcedure, final Adaptation pRequest)
	{
		final Adaptation request = pRequest;
		final ProcessWorkflows.Choice workflow = ProcessWorkflows.forRequest(ProcessWorkflows.ACCESS_REQUEST, request, null);
		final String publication = workflow.publication;
		final String id = request.getOccurrencePrimaryKey().format();
		try
		{
			// second pass of 2026-10-14: a request written by someone who may not launch its approval workflow is not routed (NOT_ROUTED, cause on the row)
			final String refusal = com.on.ebx.catalog.ebx.ProcessWorkflows.launchRefusal(pProcedure, publication);
			if (refusal != null)
			{
				throw OperationException.createError(refusal);
			}
			final WorkflowEngine engine = WorkflowEngine.getFromProcedureContext(pProcedure);
			final ProcessLauncher launcher = engine.getProcessLauncher(PublishedProcessKey.forName(publication));
			ProcessWorkflows.input(launcher, "requestId", id);
			ProcessWorkflows.input(launcher, "dataspace", request.getHome().getKey().getName());
			ProcessWorkflows.input(launcher, "dataset", request.getContainer().getAdaptationName().getStringName());
			ProcessWorkflows.input(launcher, "xpath", "/root/AccessRequest[./id=" + id + "]");
			ProcessWorkflows.input(launcher, "requester", request.getString(CatalogPaths.AccessRequest.REQUESTER));
			ProcessWorkflows.input(launcher, "requestLabel", AccessRequests.label(request));
			launcher.setLabel(com.on.ebx.catalog.ebx.ui.Messages.localized(com.on.ebx.catalog.ebx.ui.Messages.class, "workflow.label.accessRequest", String.valueOf(id), AccessRequests.label(request)));
			final ProcessInstanceKey key = launcher.launchProcess();
			final ValueContextForUpdate update = pProcedure.getContext(request.getAdaptationName());
			update.setValue(key.format(), CatalogPaths.AccessRequest.WORKFLOW_INSTANCE);
			final String comment = request.getString(CatalogPaths.AccessRequest.DECISION_COMMENT);
			if (comment != null && comment.startsWith("Not routed:"))
			{
				update.setValue(null, CatalogPaths.AccessRequest.DECISION_COMMENT); // the note of an earlier failed routing
			}
			pProcedure.doModifyContent(request, update);
		}
		catch (final Exception ex)
		{
			final String cause = ex.getMessage() == null ? ex.toString() : ex.getMessage();
			LoggingCategory.getKernel().warn("[data-catalog] access request #" + id + " not routed (publication '" + publication + "', " + workflow.origin + "): " + cause);
			try
			{
				final ValueContextForUpdate update = pProcedure.getContext(request.getAdaptationName());
				update.setValue(AccessRequests.NOT_ROUTED, CatalogPaths.AccessRequest.STATUS);
				update.setValue(AccessRequests.notRoutedComment(publication, workflow.origin, cause), CatalogPaths.AccessRequest.DECISION_COMMENT);
				pProcedure.doModifyContent(request, update);
			}
			catch (final Exception notRecorded)
			{
				LoggingCategory.getKernel().warn("[data-catalog] access request #" + id + ": the routing failure could not be recorded on the request: "
					+ (notRecorded.getMessage() == null ? notRecorded.toString() : notRecorded.getMessage()));
			}
		}
	}

	/** Refuses with the bundle text of {@code pKey} (audit D2-12: in the language of the user who filed); {@code pArgs} fill {0}, {1}. */
	private static void refuseKey(final String pKey, final Object... pArgs) throws OperationException
	{
		if (pKey != null)
		{
			throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, pKey, pArgs));
		}
	}

	private static void refuse(final String pProblem) throws OperationException
	{
		if (pProblem != null)
		{
			throw OperationException.createError(pProblem);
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

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterModify(pContext));
	}

	/**
	 * 2026-11-26: once a request is decided, the alert that asked for the decision is closed (it went on saying the request
	 * needed a decision, and the asset counted it as open).
	 */
	private static void closeDecisionAlerts(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		final ValueChange change = pContext.getChanges().getChange(CatalogPaths.AccessRequest.STATUS);
		if (change == null || !"PENDING".equals(change.getValueBefore()) || "PENDING".equals(change.getValueAfter()))
		{
			return;
		}
		final com.onwbp.adaptation.Adaptation request = pContext.getAdaptationOccurrence();
		final com.onwbp.adaptation.Adaptation dataset = request.getContainer();
		final com.onwbp.adaptation.Request q = dataset.getTable(CatalogPaths.ALERT).createRequest();
		q.setXPathFilter("./kind='ACCESS' and ./status!='ACKNOWLEDGED'");
		// the alert key is ACCESS|subject|request <id>|<responsible>|<route> (Stewardship.notifyByAlert, audit D-07)
		final String marker = "|request " + request.getOccurrencePrimaryKey().format() + "|";
		final java.util.List<com.onwbp.adaptation.Adaptation> alerts = new java.util.ArrayList<com.onwbp.adaptation.Adaptation>();
		final com.onwbp.adaptation.RequestResult r = q.execute();
		try
		{
			for (com.onwbp.adaptation.Adaptation a; (a = r.nextAdaptation()) != null;)
			{
				if (String.valueOf(a.getString(CatalogPaths.Alert.ALERT_KEY)).contains(marker))
				{
					alerts.add(a);
				}
			}
		}
		finally
		{
			r.close();
		}
		final com.orchestranetworks.service.ProcedureContext ctx = pContext.getProcedureContext();
		for (final com.onwbp.adaptation.Adaptation a : alerts)
		{
			final com.orchestranetworks.service.ValueContextForUpdate u = ctx.getContext(a.getAdaptationName());
			u.setValue("ACKNOWLEDGED", CatalogPaths.Alert.STATUS);
			u.setValue("decision: " + change.getValueAfter(), CatalogPaths.Alert.ACKNOWLEDGED_BY);
			u.setValue(new java.util.Date(), CatalogPaths.Alert.ACKNOWLEDGED_AT);
			ctx.doModifyContent(a, u);
		}
	}
}
