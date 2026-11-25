package com.on.ebx.catalog.ebx.scheduler;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.AccessRequests;
import com.on.ebx.catalog.ebx.ProcessWorkflows;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.scheduler.ScheduledExecutionContext;
import com.orchestranetworks.scheduler.ScheduledTask;
import com.orchestranetworks.scheduler.ScheduledTaskInterruption;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ProcessLauncher;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * Scheduled task (Administration → Task scheduler, class name below): launches the revocation
 * workflow (the publication chosen for the request's scope in {@code ProcessWorkflow}, lot 23; this
 * task's {@code publication}, when changed from its default {@code CatalogAccessRevoke}, comes before
 * the catalog-wide row) for every GRANTED access
 * request whose {@code revokeAt} is past. The workflow runs the source's revoke statement through
 * ebx-connectors and moves the request to REVOKED.
 * <p>
 * Each request is handled on its own: one that cannot be launched (its publication is missing) is reported
 * and the others go through. A launch is stamped on the request ({@code revocationLaunchedAt}); while the
 * request stays GRANTED — its workflow still running, or failed — it is launched again only after
 * {@code retryMinutes} (default one day), not at every run.
 */
public final class AccessRevocationTask extends ScheduledTask
{
	private String publication = "CatalogAccessRevoke";
	private String retryMinutes = String.valueOf(AccessRequests.DEFAULT_REVOCATION_RETRY_MINUTES);

	@Override
	public void execute(final ScheduledExecutionContext pContext) throws OperationException, ScheduledTaskInterruption
	{
		final Adaptation dataset = com.on.ebx.catalog.ebx.CatalogInstaller.dataset(pContext.getRepository());
		if (dataset == null)
		{
			throw OperationException.createError("Dataset DataCatalog not found");
		}
		final Session session = pContext.getSession();
		final List<Adaptation> expired = AccessRequests.expired(dataset);
		final boolean stamped = dataset.getTable(CatalogPaths.ACCESS_REQUEST).getTableOccurrenceRootNode().getNode(CatalogPaths.AccessRequest.REVOCATION_LAUNCHED_AT) != null;
		final int retry = AccessRevocationTask.intProperty(this.retryMinutes, AccessRequests.DEFAULT_REVOCATION_RETRY_MINUTES);
		final Date now = new Date();
		int launched = 0, waiting = 0, failures = 0;
		final List<String> notes = new ArrayList<String>();
		final WorkflowEngine engine = WorkflowEngine.getFromRepository(pContext.getRepository(), session);
		for (final Adaptation request : expired)
		{
			final String id = request.getOccurrencePrimaryKey().format();
			final Date launchedAt = stamped ? (Date) request.get(CatalogPaths.AccessRequest.REVOCATION_LAUNCHED_AT) : null;
			if (!AccessRequests.revocationDue((Date) request.get(CatalogPaths.AccessRequest.REVOKE_AT), launchedAt, now, retry))
			{
				waiting++;
				continue;
			}
			String chosen = null;
			try
			{
				chosen = ProcessWorkflows.forRequest(ProcessWorkflows.ACCESS_REVOKE, request, this.publication).publication;
				final ProcessLauncher launcher = engine.getProcessLauncher(PublishedProcessKey.forName(chosen));
				ProcessWorkflows.input(launcher, "requestId", id);
				ProcessWorkflows.input(launcher, "dataspace", CatalogPaths.DATASPACE);
				ProcessWorkflows.input(launcher, "dataset", CatalogPaths.DATASET);
				ProcessWorkflows.input(launcher, "xpath", "/root/AccessRequest[./id=" + id + "]");
				launcher.setLabel(com.on.ebx.catalog.ebx.ui.Messages.localized(com.on.ebx.catalog.ebx.ui.Messages.class, "workflow.label.accessRevocation", String.valueOf(id), AccessRequests.label(request)));
				if (stamped)
				{
					// stamped first: a launch whose stamp then failed would be launched again at every run
					AccessRevocationTask.stamp(session, dataset, request, now);
				}
				try
				{
					launcher.launchProcess();
				}
				catch (final OperationException | RuntimeException ex)
				{
					// nothing was launched: the next run must try again, not wait for the retry delay
					if (stamped)
					{
						try
						{
							AccessRevocationTask.stamp(session, dataset, request, launchedAt);
						}
						catch (final OperationException | RuntimeException restore)
						{
							// the launch failure below is the one to report; this request waits for the retry delay
						}
					}
					throw ex;
				}
				launched++;
			}
			catch (final OperationException | RuntimeException ex)
			{
				// one request that cannot be launched must not keep the other expired accesses open
				failures++;
				notes.add("#" + id + " (" + AccessRequests.label(request) + ")" + (chosen == null ? "" : ", publication '" + chosen + "'") + ": "
					+ (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
			}
		}
		final StringBuilder info = new StringBuilder();
		info.append(expired.size()).append(" expired access(es), ").append(launched).append(" revocation workflow(s) launched, ").append(waiting)
			.append(" already launched and still granted (next attempt after ").append(Math.max(AccessRequests.MIN_REVOCATION_RETRY_MINUTES, retry))
			.append(" min), ").append(failures).append(" failure(s)");
		for (final String note : notes)
		{
			info.append("\n- ").append(note);
		}
		pContext.addExecutionInformation(info.toString());
		if (failures > 0)
		{
			LoggingCategory.getKernel().warn("[data-catalog] access expiry: " + failures + " expired access(es) could not be sent to revocation and stay open: " + notes);
		}
	}

	/** Records (or, with null, clears) when the revocation of the request was launched. */
	static void stamp(final Session pSession, final Adaptation pDataset, final Adaptation pRequest, final Date pWhen) throws OperationException
	{
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(true);
				final ValueContextForUpdate row = pProcedure.getContext(pRequest.getAdaptationName());
				row.setValue(pWhen, CatalogPaths.AccessRequest.REVOCATION_LAUNCHED_AT);
				pProcedure.doModifyContent(pRequest, row);
			}
		});
		if (result.hasFailed())
		{
			throw OperationException.createError("revocationLaunchedAt not recorded: " + result.getExceptionFullMessage(Locale.ENGLISH));
		}
	}

	static int intProperty(final String pValue, final int pDefault)
	{
		try
		{
			return pValue == null || pValue.trim().isEmpty() ? pDefault : Integer.parseInt(pValue.trim());
		}
		catch (final NumberFormatException ex)
		{
			return pDefault;
		}
	}

	public String getPublication()
	{
		return this.publication;
	}

	public void setPublication(final String pPublication)
	{
		this.publication = pPublication;
	}

	public String getRetryMinutes()
	{
		return this.retryMinutes;
	}

	public void setRetryMinutes(final String pRetryMinutes)
	{
		this.retryMinutes = pRetryMinutes;
	}
}
