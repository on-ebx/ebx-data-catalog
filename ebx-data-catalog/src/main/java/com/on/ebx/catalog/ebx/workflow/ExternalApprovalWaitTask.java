package com.on.ebx.catalog.ebx.workflow;

import java.util.Map;

import com.on.ebx.catalog.ebx.ExternalApprovals;
import com.on.ebx.catalog.ebx.Stewardship;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.workflow.WaitTaskBean;
import com.orchestranetworks.workflow.WaitTaskOnResumeContext;
import com.orchestranetworks.workflow.WaitTaskOnStartContext;

/**
 * Waiting step of {@code CatalogAccessRequest} for an owner without EBX access, when approval links are
 * enabled (lot 17). On start: records the resume id on the request and sends the signed link
 * ({@link ExternalApprovals#open}); reads the data context variable {@code requestId}. On resume: writes
 * {@code externalDecision} (APPROVED, anything else is REJECTED), {@code externalDecidedBy} and
 * {@code externalComment} for the next steps. An administrator forcing the step to resume without an
 * answer refuses the request.
 */
public final class ExternalApprovalWaitTask extends WaitTaskBean
{
	@Override
	public void onStart(final WaitTaskOnStartContext pContext) throws OperationException
	{
		final Session session = Stewardship.systemSession();
		if (session == null)
		{
			throw OperationException.createError("The data catalog module has not started: no session to record the approval link");
		}
		final String requestId = pContext.isVariableDefined("requestId") ? pContext.getVariableString("requestId") : null;
		ExternalApprovals.open(pContext.getRepository(), session, requestId, pContext.getResumeId());
	}

	@Override
	public void onResume(final WaitTaskOnResumeContext pContext) throws OperationException
	{
		final Map<String, String> answer = pContext.getOutputParameters();
		final String decision = answer == null ? null : answer.get("decision");
		final String decidedBy = answer == null ? null : answer.get("decidedBy");
		String comment = answer == null ? null : answer.get("comment");
		if (decision == null && pContext.hasBeenForcedToResume())
		{
			comment = "Resumed by an administrator without an answer from the approver.";
		}
		pContext.setVariableString("externalDecision", "APPROVED".equals(decision) ? "APPROVED" : "REJECTED");
		pContext.setVariableString("externalDecidedBy", decidedBy == null ? "" : decidedBy);
		pContext.setVariableString("externalComment", comment == null ? "" : comment);
	}
}
