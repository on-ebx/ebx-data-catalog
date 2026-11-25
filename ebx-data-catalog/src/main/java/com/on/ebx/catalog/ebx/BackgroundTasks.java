package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Wave 10: the table {@code BackgroundTask} of the catalog dataset, where {@link CatalogJobs} records its jobs. Every
 * write is one short transaction of the module's own session with all privileges (the table is read only for everybody,
 * {@link BackgroundTaskAccessRule}); reads run outside any procedure. Absent table (a model older than the module):
 * {@link #of} answers null and nothing is recorded.
 */
final class BackgroundTasks implements CatalogJobs.Store
{
	/** Rows read at most by one interruption or purge pass (the rest at the next one). */
	static final int MAX_ROWS = 5000;

	private final Repository repository;
	private final Session session;

	private BackgroundTasks(final Repository pRepository, final Session pSession)
	{
		this.repository = pRepository;
		this.session = pSession;
	}

	/** The store of the catalog dataset, null when the dataset or its table {@code BackgroundTask} does not exist. */
	static BackgroundTasks of(final Repository pRepository, final Session pSession)
	{
		final Adaptation dataset = pRepository == null ? null : CatalogInstaller.dataset(pRepository);
		return dataset == null || dataset.getSchemaNode().getNode(CatalogPaths.BACKGROUND_TASK) == null ? null : new BackgroundTasks(pRepository, pSession);
	}

	private AdaptationTable table()
	{
		final Adaptation dataset = CatalogInstaller.dataset(this.repository);
		if (dataset == null || dataset.getSchemaNode().getNode(CatalogPaths.BACKGROUND_TASK) == null)
		{
			throw new IllegalStateException("the catalog dataset or its table BackgroundTask is missing");
		}
		return dataset.getTable(CatalogPaths.BACKGROUND_TASK);
	}

	private void execute(final AdaptationTable pTable, final String pWhat, final Procedure pProcedure)
	{
		final ProgrammaticService service = ProgrammaticService.createForSession(this.session, pTable.getContainerAdaptation().getHome());
		service.setSessionTrackingInfo("data-catalog:background-task");
		final ProcedureResult result = service.execute(pProcedure);
		if (result.hasFailed())
		{
			throw new IllegalStateException(pWhat + ": " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
		}
	}

	@Override
	public void save(final CatalogJobs.Record pRecord)
	{
		final AdaptationTable table = this.table();
		final Adaptation existing = table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pRecord.id));
		this.execute(table, "save", new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				final ValueContextForUpdate row = existing == null ? pContext.getContextForNewOccurrence(table) : pContext.getContext(existing.getAdaptationName());
				if (existing == null)
				{
					row.setValue(pRecord.id, CatalogPaths.BackgroundTask.ID);
					row.setValue(pRecord.kind, CatalogPaths.BackgroundTask.KIND);
					row.setValue(BackgroundTasks.cut(pRecord.target, 1000), CatalogPaths.BackgroundTask.TARGET);
					row.setValue(BackgroundTasks.cut(pRecord.launchedBy, 120), CatalogPaths.BackgroundTask.LAUNCHED_BY);
					row.setValue(pRecord.createdAt, CatalogPaths.BackgroundTask.CREATED_AT);
				}
				row.setValue(pRecord.state, CatalogPaths.BackgroundTask.STATE);
				row.setValue(pRecord.startedAt, CatalogPaths.BackgroundTask.STARTED_AT);
				row.setValue(pRecord.finishedAt, CatalogPaths.BackgroundTask.FINISHED_AT);
				row.setValue(Integer.valueOf(pRecord.done), CatalogPaths.BackgroundTask.DONE);
				row.setValue(Integer.valueOf(pRecord.total), CatalogPaths.BackgroundTask.TOTAL);
				row.setValue(BackgroundTasks.cut(pRecord.message, 2000), CatalogPaths.BackgroundTask.MESSAGE);
				if (existing == null)
				{
					pContext.doCreateOccurrence(row, table);
				}
				else
				{
					pContext.doModifyContent(existing, row);
				}
			}
		});
	}

	@Override
	public CatalogJobs.Record load(final String pId)
	{
		final Adaptation row = this.table().lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId));
		return row == null ? null : BackgroundTasks.record(row);
	}

	@Override
	public int interrupt(final Date pNow, final String pMessage)
	{
		final AdaptationTable table = this.table();
		final List<Adaptation> open = BackgroundTasks.rows(table, "./state='QUEUED' or ./state='RUNNING'");
		if (open.isEmpty())
		{
			return 0;
		}
		this.execute(table, "interrupt", new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				for (final Adaptation task : open)
				{
					final ValueContextForUpdate row = pContext.getContext(task.getAdaptationName());
					row.setValue(CatalogJobs.State.INTERRUPTED.name(), CatalogPaths.BackgroundTask.STATE);
					row.setValue(pNow, CatalogPaths.BackgroundTask.FINISHED_AT);
					row.setValue(pMessage, CatalogPaths.BackgroundTask.MESSAGE);
					pContext.doModifyContent(task, row);
				}
			}
		});
		return open.size();
	}

	@Override
	public int purge(final Date pBefore)
	{
		final AdaptationTable table = this.table();
		final List<Adaptation> old = new ArrayList<Adaptation>();
		for (final Adaptation task : BackgroundTasks.rows(table, "not(./state='QUEUED') and not(./state='RUNNING')"))
		{
			if (BackgroundTasks.expired(task.getString(CatalogPaths.BackgroundTask.STATE), (Date) task.get(CatalogPaths.BackgroundTask.FINISHED_AT),
				(Date) task.get(CatalogPaths.BackgroundTask.CREATED_AT), pBefore))
			{
				old.add(task);
			}
		}
		if (old.isEmpty())
		{
			return 0;
		}
		this.execute(table, "purge", new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				for (final Adaptation task : old)
				{
					pContext.doDelete(task.getAdaptationName(), false);
				}
			}
		});
		return old.size();
	}

	/** A finished task that ended (or, without an end, was launched) before {@code pBefore}; never one waiting or running. Pure. */
	static boolean expired(final String pState, final Date pFinishedAt, final Date pCreatedAt, final Date pBefore)
	{
		final CatalogJobs.State state = CatalogJobs.State.named(pState);
		final Date at = pFinishedAt != null ? pFinishedAt : pCreatedAt;
		return state != null && state.isFinished() && at != null && at.before(pBefore);
	}

	private static List<Adaptation> rows(final AdaptationTable pTable, final String pFilter)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final Request request = pTable.createRequest();
		request.setXPathFilter(pFilter);
		final RequestResult result = request.execute();
		try
		{
			for (Adaptation row = result.nextAdaptation(); row != null && out.size() < BackgroundTasks.MAX_ROWS; row = result.nextAdaptation())
			{
				out.add(row);
			}
		}
		finally
		{
			result.close();
		}
		return out;
	}

	private static CatalogJobs.Record record(final Adaptation pRow)
	{
		final CatalogJobs.Record r = new CatalogJobs.Record();
		r.id = pRow.getString(CatalogPaths.BackgroundTask.ID);
		r.kind = pRow.getString(CatalogPaths.BackgroundTask.KIND);
		r.state = pRow.getString(CatalogPaths.BackgroundTask.STATE);
		r.target = pRow.getString(CatalogPaths.BackgroundTask.TARGET);
		r.launchedBy = pRow.getString(CatalogPaths.BackgroundTask.LAUNCHED_BY);
		r.createdAt = (Date) pRow.get(CatalogPaths.BackgroundTask.CREATED_AT);
		r.startedAt = (Date) pRow.get(CatalogPaths.BackgroundTask.STARTED_AT);
		r.finishedAt = (Date) pRow.get(CatalogPaths.BackgroundTask.FINISHED_AT);
		r.done = BackgroundTasks.number(pRow.get(CatalogPaths.BackgroundTask.DONE));
		r.total = BackgroundTasks.number(pRow.get(CatalogPaths.BackgroundTask.TOTAL));
		r.message = pRow.getString(CatalogPaths.BackgroundTask.MESSAGE);
		return r;
	}

	private static int number(final Object pValue)
	{
		return pValue instanceof Number ? ((Number) pValue).intValue() : 0;
	}

	private static String cut(final String pText, final int pMax)
	{
		return pText == null || pText.length() <= pMax ? pText : pText.substring(0, pMax);
	}
}
