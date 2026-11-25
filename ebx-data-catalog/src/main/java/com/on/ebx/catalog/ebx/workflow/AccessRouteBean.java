package com.on.ebx.catalog.ebx.workflow;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.AccessRequests;
import com.on.ebx.catalog.ebx.People;
import com.on.ebx.catalog.ebx.Stewardship;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ScriptTaskBean;
import com.orchestranetworks.workflow.ScriptTaskBeanContext;

/**
 * First step of {@code CatalogAccessRequest} (lot 17): finds the approver of the request (owner of the
 * asset, else of the data product, else of the domain) and the route of the decision, records both on
 * the request ({@code approver}, {@code approvalRoute}) and outputs the route for the workflow's
 * condition. {@code EXTERNAL_LINK} replaces {@code ON_BEHALF} when the governance settings enable
 * approval links, a signing secret exists and the owner has an e-mail; otherwise an owner without EBX
 * access is told by an alert that the governance team will record their decision. Declared in module.xml.
 */
public final class AccessRouteBean extends ScriptTaskBean
{
	private String requestId;
	private String route;
	private String approver;

	@Override
	public void executeScript(final ScriptTaskBeanContext pContext) throws OperationException
	{
		if (this.requestId == null || this.requestId.trim().isEmpty())
		{
			throw OperationException.createError("requestId is required");
		}
		final Repository repository = pContext.getRepository();
		final Adaptation dataset = People.dataset(repository);
		if (dataset == null)
		{
			throw OperationException.createError("Dataset DataCatalog not found");
		}
		final Adaptation request = dataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(this.requestId.trim()));
		if (request == null)
		{
			throw OperationException.createError("Access request " + this.requestId + " not found");
		}
		final Stewardship.Settings settings = Stewardship.settings(dataset);
		final Stewardship.Responsible responsible = Stewardship.forAccessRequest(repository, dataset, request);
		String target = responsible.route();
		if (Stewardship.ON_BEHALF.equals(target) && settings.externalLinks && !settings.linkSecret.isEmpty() && !responsible.email().isEmpty())
		{
			target = Stewardship.EXTERNAL_LINK;
		}
		this.route = target;
		this.approver = responsible.name;
		final String finalRoute = target;
		final boolean notify = Stewardship.ON_BEHALF.equals(target) && settings.notifyExternal;
		final String id = this.requestId.trim();
		final String governance = settings.fallbackProfile;
		final ProcedureResult result = ProgrammaticService.createForSession(pContext.getSession(), dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(true);
				if (dataset.getTable(CatalogPaths.ACCESS_REQUEST).getTableOccurrenceRootNode().getNode(CatalogPaths.AccessRequest.APPROVER) != null)
				{
					final ValueContextForUpdate row = pProcedure.getContext(request.getAdaptationName());
					row.setValue(responsible.person == null ? null : responsible.code, CatalogPaths.AccessRequest.APPROVER);
					row.setValue(finalRoute, CatalogPaths.AccessRequest.APPROVAL_ROUTE);
					pProcedure.doModifyContent(request, row);
				}
				if (notify)
				{
					Stewardship.notifyByAlert(pProcedure, dataset, responsible, AccessRequests.asset(request), "request " + id + "|" + responsible.code + "|" + finalRoute,
						"Access request #" + id + " needs your decision",
						Stewardship.describeRequest(dataset, request) + "\n\nYou are the data owner and have no ON EBX access: tell the data governance team ("
							+ governance + ") whether to approve or refuse; they record your decision in the catalog on your behalf.");
				}
			}
		});
		if (result.hasFailed())
		{
			throw OperationException.createError("Access request " + id + ": routing failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
		}
	}

	public String getRequestId()
	{
		return this.requestId;
	}

	public void setRequestId(final String pRequestId)
	{
		this.requestId = pRequestId;
	}

	public String getRoute()
	{
		return this.route;
	}

	public String getApprover()
	{
		return this.approver;
	}
}
