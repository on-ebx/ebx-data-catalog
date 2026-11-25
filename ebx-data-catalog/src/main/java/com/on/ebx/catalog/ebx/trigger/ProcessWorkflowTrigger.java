package com.on.ebx.catalog.ebx.trigger;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.ProcessWorkflows;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeDeleteOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TableTriggerExecutionContext;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Declared on {@code /root/ProcessWorkflow} (lots 23 and 24). The shipped rows belong to the catalog: only
 * the startup seed writes them, nobody modifies or deletes them (the access rule makes them read-only in the
 * UI and Data Services; this trigger is the second lock). Every other row is the administrator's: its
 * {@code shipped} flag is forced to false — a duplicate of a shipped row included, whose notes are replaced
 * by a prompt to describe the change. On save, it writes the contract check of the chosen publication and
 * refuses an active row that cannot work: a publication that does not exist, one that declares none of the
 * inputs identifying its subject, or a second active row of the administrator for the same process and
 * scope (the shipped row does not count). An inactive row is always accepted.
 */
public final class ProcessWorkflowTrigger extends TableTrigger
{
	static final String READ_ONLY = "This row is shipped with the catalog and read-only. Duplicate it, then choose the scope and the publication of the copy: for the same scope, your row wins over the shipped one.";

	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled) || ProcessWorkflows.seeding())
		{
			return;
		}
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		row.setValue(Boolean.FALSE, CatalogPaths.ProcessWorkflow.SHIPPED);
		if (pContext.isDuplicatingOccurrence())
		{
			row.setValue("Copy made on " + new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(new Date())
				+ ". Choose the scope (domain, source) and the publication, then describe here what this workflow does differently from the shipped one.",
				CatalogPaths.ProcessWorkflow.NOTES);
		}
		ProcessWorkflowTrigger.verify(row, pContext.getTable(), null, pContext);
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled) || ProcessWorkflows.seeding())
		{
			return;
		}
		if (ProcessWorkflows.shipped(pContext.getAdaptationOccurrence()))
		{
			throw OperationException.createError(ProcessWorkflowTrigger.READ_ONLY);
		}
		final ValueContextForUpdate row = pContext.getOccurrenceContextForUpdate();
		row.setValue(Boolean.FALSE, CatalogPaths.ProcessWorkflow.SHIPPED);
		ProcessWorkflowTrigger.verify(row, pContext.getTable(), pContext.getAdaptationOccurrence().getOccurrencePrimaryKey(), pContext);
	}

	@Override
	public void handleBeforeDelete(final BeforeDeleteOccurrenceContext pContext) throws OperationException
	{
		if ("true".equalsIgnoreCase(this.enabled) && !ProcessWorkflows.seeding() && ProcessWorkflows.shipped(pContext.getAdaptationOccurrence()))
		{
			throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.processWorkflow.shipped"));
		}
	}

	static void verify(final ValueContextForUpdate pRow, final AdaptationTable pTable, final PrimaryKey pSelf, final TableTriggerExecutionContext pContext)
		throws OperationException
	{
		final String process = ProcessWorkflowTrigger.text(pRow.getValue(CatalogPaths.ProcessWorkflow.PROCESS));
		final String publication = ProcessWorkflowTrigger.text(pRow.getValue(CatalogPaths.ProcessWorkflow.PUBLICATION));
		if (process == null || publication == null)
		{
			return; // EBX reports the missing mandatory value itself
		}
		pRow.setValue(publication, CatalogPaths.ProcessWorkflow.PUBLICATION);
		final ProcessWorkflows.Check check = ProcessWorkflows.check(pContext.getAdaptationHome().getRepository(), pContext.getSession(), process, publication);
		pRow.setValue(check.report(), CatalogPaths.ProcessWorkflow.CONTRACT_CHECK);
		if (Boolean.FALSE.equals(pRow.getValue(CatalogPaths.ProcessWorkflow.ACTIVE)))
		{
			return;
		}
		final String problem = check.problem();
		if (problem != null)
		{
			throw OperationException.createError(problem);
		}
		final String domain = ProcessWorkflowTrigger.text(pRow.getValue(CatalogPaths.ProcessWorkflow.DOMAIN));
		final String source = ProcessWorkflowTrigger.text(pRow.getValue(CatalogPaths.ProcessWorkflow.SOURCE));
		final Request request = pTable.createRequest();
		request.setXPathFilter("./process='" + process + "'");
		final RequestResult rows = request.execute();
		try
		{
			for (Adaptation row; (row = rows.nextAdaptation()) != null;)
			{
				if (pSelf != null && pSelf.equals(row.getOccurrencePrimaryKey()) || Boolean.FALSE.equals(row.get(CatalogPaths.ProcessWorkflow.ACTIVE))
					|| ProcessWorkflows.shipped(row))
				{
					continue;
				}
				if (ProcessWorkflowTrigger.same(domain, ProcessWorkflowTrigger.text(row.get(CatalogPaths.ProcessWorkflow.DOMAIN)))
					&& ProcessWorkflowTrigger.same(source, ProcessWorkflowTrigger.text(row.get(CatalogPaths.ProcessWorkflow.SOURCE))))
				{
					throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.processWorkflow.duplicate",
						row.getOccurrencePrimaryKey().format(), process, ProcessWorkflows.scope(domain, source)));
				}
			}
		}
		finally
		{
			rows.close();
		}
	}

	static String text(final Object pValue)
	{
		return pValue == null || String.valueOf(pValue).trim().isEmpty() ? null : String.valueOf(pValue).trim();
	}

	static boolean same(final String pLeft, final String pRight)
	{
		return pLeft == null ? pRight == null : pLeft.equals(pRight);
	}

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}
}
