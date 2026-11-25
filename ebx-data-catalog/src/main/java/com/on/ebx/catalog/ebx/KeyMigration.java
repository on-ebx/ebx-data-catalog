package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;

/**
 * What the natural keys (audit D-07) leave behind at the first start of the new model. EBX empties a re-keyed table, and
 * a foreign key to it "restarts from empty" in the tables that keep their rows (instance doc, Data model evolutions): a
 * term suggestion then names no column at all, cannot be decided, and no writer ever comes back to it (the glossary
 * matching of the rescan writes new ones). Those are deleted, once per server start; every other row whose foreign key
 * was emptied is rewritten by the rescan (column samples, jobs, published product fields) or is history (access
 * requests). A term suggestion always names its column otherwise (the field is mandatory and every writer sets it): a
 * row with none can only come from the evolution.
 */
public final class KeyMigration
{
	static final AtomicBoolean SWEPT = new AtomicBoolean(false);

	private KeyMigration()
	{
	}

	/** Once per server start: deletes the term suggestions left without a column. Never fails the startup. */
	public static void sweepOnce(final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		if (pDataset == null || !KeyMigration.SWEPT.compareAndSet(false, true))
		{
			return;
		}
		try
		{
			final List<Adaptation> orphans = new ArrayList<Adaptation>();
			final RequestResult rows = pDataset.getTable(CatalogPaths.TERM_SUGGESTION).createRequestResult("osd:is-null(./column)");
			try
			{
				for (Adaptation row = rows.nextAdaptation(); row != null; row = rows.nextAdaptation())
				{
					orphans.add(row);
				}
			}
			finally
			{
				rows.close();
			}
			if (orphans.isEmpty())
			{
				return;
			}
			final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					pContext.setAllPrivileges(true);
					for (final Adaptation row : orphans)
					{
						pContext.doDelete(row.getAdaptationName(), false);
					}
				}
			});
			if (result.hasFailed())
			{
				pLog.warn("[data-catalog] term suggestions without a column not deleted: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			}
			else
			{
				pLog.info("[data-catalog] " + orphans.size() + " term suggestion(s) deleted: their column was emptied by the natural-key change of the model (audit D-07)");
			}
		}
		catch (final RuntimeException ex)
		{
			pLog.warn("[data-catalog] term suggestion sweep failed: " + ex);
		}
	}
}
