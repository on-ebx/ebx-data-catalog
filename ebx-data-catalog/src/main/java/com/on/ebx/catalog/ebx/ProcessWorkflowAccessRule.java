package com.on.ebx.catalog.ebx;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.AccessRule;
import com.orchestranetworks.service.Session;

/**
 * Lot 24: the shipped rows of {@code ProcessWorkflow} are read-only for everybody, administrators included
 * (the startup seed writes them with all privileges). A shipped row is the default of its process: to run
 * another workflow, duplicate it. {@code ProcessWorkflowTrigger} refuses a modification or a deletion that
 * would get past this rule.
 */
public final class ProcessWorkflowAccessRule implements AccessRule
{
	static final UserMessage REASON = com.on.ebx.catalog.ebx.ui.Messages.getInfo(com.on.ebx.catalog.ebx.ui.Messages.class, "rule.processWorkflow");

	@Override
	public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final SchemaNode pNode)
	{
		if (pRecord == null || !pRecord.isTableOccurrence() || !ProcessWorkflows.shipped(pRecord))
		{
			return new TagReviewWorkflowAccessRule().getPermission(pRecord, pSession, pNode);
		}
		return AccessPermission.getReadOnly(ProcessWorkflowAccessRule.REASON);
	}
}
