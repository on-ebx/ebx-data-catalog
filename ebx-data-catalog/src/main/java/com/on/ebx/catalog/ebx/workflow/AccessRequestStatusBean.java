package com.on.ebx.catalog.ebx.workflow;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.AccessRequests;
import com.on.ebx.catalog.ebx.People;
import com.on.ebx.catalog.ebx.Stewardship;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ScriptTaskBean;
import com.orchestranetworks.workflow.ScriptTaskBeanContext;

/**
 * Workflow script task of the data catalog: moves an {@code AccessRequest} to a status
 * ({@code APPROVED}, {@code REJECTED}, {@code GRANTED}, {@code FAILED}, {@code REVOKED},
 * {@code EXPIRED}; empty = no change) with the matching timestamps, and exposes what the
 * next steps need: the labels of the grant and revoke mappings of the request's source
 * (run by the ebx-connectors script task), the request label and the account. Declared in module.xml.
 */
public final class AccessRequestStatusBean extends ScriptTaskBean
{
	private String requestId;
	private String status;
	private String comment;
	private String grantMapping;
	private String revokeMapping;
	private String requestLabel;
	private String dbUser;
	private String owner;
	private String decidedBy;

	@Override
	public void executeScript(final ScriptTaskBeanContext pContext) throws OperationException
	{
		if (this.requestId == null || this.requestId.trim().isEmpty())
		{
			throw OperationException.createError("requestId is required");
		}
		final Adaptation dataset = com.on.ebx.catalog.ebx.CatalogInstaller.dataset(pContext.getRepository());
		if (dataset == null)
		{
			throw OperationException.createError("Dataset DataCatalog not found");
		}
		final Adaptation request = dataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(this.requestId.trim()));
		if (request == null)
		{
			throw OperationException.createError("Access request " + this.requestId + " not found");
		}
		final Adaptation source = AccessRequests.source(request);
		final Adaptation asset = AccessRequests.asset(request);
		this.grantMapping = source == null ? "" : AccessRequests.grantLabel(source.getString(CatalogPaths.Source.ID));
		this.revokeMapping = source == null ? "" : AccessRequests.revokeLabel(source.getString(CatalogPaths.Source.ID));
		this.requestLabel = AccessRequests.label(request);
		this.dbUser = request.getString(CatalogPaths.AccessRequest.DB_USER);
		final Stewardship.Responsible responsible = Stewardship.forAccessRequest(pContext.getRepository(), dataset, request);
		this.owner = responsible.code == null ? (asset == null ? null : People.name(dataset, asset.getString(CatalogPaths.Asset.OWNER))) : responsible.name;
		if (this.status == null || this.status.trim().isEmpty())
		{
			return;
		}
		final String target = this.status.trim().toUpperCase(java.util.Locale.ENGLISH);
		// The step after an approval runs the grant statement with this account written as is. The trigger refuses
		// a bad account on every write; a row older than that rule, or written while the trigger was off, stops here.
		if ("APPROVED".equals(target) && AccessRequests.dbUserProblem(this.dbUser) != null)
		{
			throw OperationException.createError("Access request " + this.requestId + ": " + AccessRequests.dbUserProblem(this.dbUser)
				+ " Correct the account on the request, then replay this step.");
		}
		// The decision is the reviewer's, not the workflow system user's: the decidedBy parameter (an answer
		// through the approval link, lot 17), else the last completed work item of the request's workflow
		// instance (its user and its comment) for APPROVED / REJECTED.
		String user = pContext.getSession().getUserReference().getUserId();
		String decision = this.comment;
		String onBehalfOf = null;
		if ("APPROVED".equals(target) || "REJECTED".equals(target))
		{
			if (this.decidedBy != null && !this.decidedBy.trim().isEmpty())
			{
				user = this.decidedBy.trim();
			}
			else
			{
				final String[] reviewer = AccessRequestStatusBean.lastReviewer(pContext.getProcessInstance());
				if (reviewer[0] != null) user = reviewer[0];
				if ((decision == null || decision.trim().isEmpty()) && reviewer[1] != null) decision = reviewer[1];
			}
			onBehalfOf = Stewardship.onBehalfOf(pContext.getRepository(), responsible, user);
		}
		final String finalUser = user;
		final String finalDecision = decision;
		final String finalOnBehalfOf = onBehalfOf;
		final ProcedureResult result = ProgrammaticService.createForSession(pContext.getSession(), dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(true);
				final ValueContextForUpdate row = pProcedure.getContext(request.getAdaptationName());
				AccessRequests.transition(row, target, finalUser, finalDecision);
				if (("APPROVED".equals(target) || "REJECTED".equals(target)) && row.getNode(CatalogPaths.AccessRequest.ON_BEHALF_OF) != null)
				{
					row.setValue(finalOnBehalfOf, CatalogPaths.AccessRequest.ON_BEHALF_OF);
					if (!"EXTERNAL_LINK".equals(request.getString(CatalogPaths.AccessRequest.APPROVAL_ROUTE))) row.setValue(null, CatalogPaths.AccessRequest.EXTERNAL_LINK_EXPIRES_AT);
				}
				pProcedure.doModifyContent(request, row);
			}
		});
		if (result.hasFailed())
		{
			throw OperationException.createError("Access request " + this.requestId + ": " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
		}
	}

	/** {user id, comment} of the most recently completed work item of the running workflow instance; nulls when unknown. */
	static String[] lastReviewer(final com.orchestranetworks.workflow.ProcessInstance pInstance)
	{
		final String[] out = new String[2];
		if (pInstance == null)
		{
			return out;
		}
		try
		{
			com.orchestranetworks.workflow.UserTask.WorkItem last = null;
			for (final com.orchestranetworks.workflow.UserTask.WorkItem item : pInstance.getWorkItems())
			{
				if (item.getCompletionDate() != null && (last == null || item.getCompletionDate().after(last.getCompletionDate())))
				{
					last = item;
				}
			}
			if (last != null)
			{
				out[0] = last.getUserReference() == null ? null : last.getUserReference().getUserId();
				out[1] = last.getComment();
			}
		}
		catch (final RuntimeException ex)
		{
			// the audit fields stay at their defaults; never fail a transition for that
		}
		return out;
	}

	public String getRequestId()
	{
		return this.requestId;
	}

	public void setRequestId(final String pRequestId)
	{
		this.requestId = pRequestId;
	}

	public String getStatus()
	{
		return this.status;
	}

	public void setStatus(final String pStatus)
	{
		this.status = pStatus;
	}

	public String getComment()
	{
		return this.comment;
	}

	public void setComment(final String pComment)
	{
		this.comment = pComment;
	}

	public String getGrantMapping()
	{
		return this.grantMapping;
	}

	public String getRevokeMapping()
	{
		return this.revokeMapping;
	}

	public String getRequestLabel()
	{
		return this.requestLabel;
	}

	public String getDbUser()
	{
		return this.dbUser;
	}

	public String getOwner()
	{
		return this.owner;
	}

	public String getDecidedBy()
	{
		return this.decidedBy;
	}

	public void setDecidedBy(final String pDecidedBy)
	{
		this.decidedBy = pDecidedBy;
	}
}
