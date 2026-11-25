package com.on.ebx.catalog.ebx.workflow;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.People;
import com.on.ebx.catalog.ebx.Stewardship;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.workflow.CreationWorkItemSpec;
import com.orchestranetworks.workflow.UserTask;
import com.orchestranetworks.workflow.UserTaskCreationContext;

/**
 * Who reviews an access request ({@code CatalogAccessRequest}), lot 17: the data owner of the asset,
 * else of the data product, else of the domain ({@link Stewardship#forAccessRequest}). Allocated to the
 * owner's EBX user, offered to the owner's EBX role, or offered to the governance profile of
 * {@code GovernanceSettings}, which decides on the owner's behalf. Declared as the user task's extension
 * in the workflow model; reads the data context variables {@code requestId} and {@code requestLabel}.
 */
public final class AccessApprovalUserTask extends UserTask
{
	@Override
	public void handleCreate(final UserTaskCreationContext pContext) throws OperationException
	{
		final Repository repository = pContext.getRepository();
		final Adaptation dataset = People.dataset(repository);
		final String requestId = pContext.isVariableDefined("requestId") ? pContext.getVariableString("requestId") : null;
		final Adaptation request = dataset == null || requestId == null || requestId.trim().isEmpty() ? null
			: dataset.getTable(CatalogPaths.ACCESS_REQUEST).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(requestId.trim()));
		final Stewardship.Responsible responsible = Stewardship.forAccessRequest(repository, dataset, request);
		final CreationWorkItemSpec spec = Stewardship.workItem(responsible, Stewardship.settings(dataset));
		final String label = pContext.isVariableDefined("requestLabel") ? pContext.getVariableString("requestLabel") : null;
		// audit D-23: the label reads in the inbox reader's language
		final String id = requestId == null ? "?" : requestId.trim();
		spec.setSpecificLabel(TagReviewUserTask.label(label == null || label.trim().isEmpty() ? "workflow.accessRequest" : "workflow.accessRequestLabel", responsible,
			id, label == null ? "" : label.trim()));
		pContext.createWorkItem(spec);
	}
}
