package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * L7c: the alerts that exist before the plain-text fields ({@code titleText}, {@code messageText}) were added get them once, at
 * start: the stored title and message rendered in the default locale of the instance (an old plain text is copied). Bounded by
 * {@link #LIMIT} rows per start, so a huge table is finished over several starts; the alert trigger fills every new or changed alert.
 */
public final class AlertTextRepair
{
	/** Rows repaired per server start. */
	static final int LIMIT = 5000;

	static final AtomicBoolean DONE = new AtomicBoolean(false);

	private AlertTextRepair()
	{
	}

	/** Once per server start; never fails the startup. Returns the number of rows filled. */
	public static int fillOnce(final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		if (pDataset == null || !AlertTextRepair.DONE.compareAndSet(false, true))
		{
			return 0;
		}
		try
		{
			if (pDataset.getSchemaNode().getNode(CatalogPaths.ALERT) == null || pDataset.getSchemaNode().getNode(CatalogPaths.ALERT.add(CatalogPaths.Alert.TITLE_TEXT)) == null)
			{
				return 0; // a model published without the fields: nothing to fill
			}
			final List<Adaptation> todo = new ArrayList<Adaptation>();
			final RequestResult rows = pDataset.getTable(CatalogPaths.ALERT).createRequestResult("osd:is-null(./titleText) and osd:is-null(./messageText)");
			try
			{
				for (Adaptation row = rows.nextAdaptation(); row != null && todo.size() < AlertTextRepair.LIMIT; row = rows.nextAdaptation())
				{
					todo.add(row);
				}
			}
			finally
			{
				rows.close();
			}
			if (todo.isEmpty())
			{
				return 0;
			}
			final Locale locale = pDataset.getHome().getRepository().getDefaultLocale() == null ? Locale.getDefault() : pDataset.getHome().getRepository().getDefaultLocale();
			final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					pContext.setAllPrivileges(true);
					for (final Adaptation alert : todo)
					{
						final ValueContextForUpdate row = pContext.getContext(alert.getAdaptationName());
						row.setValue(CatalogAlerts.plainText(alert.getString(CatalogPaths.Alert.TITLE), locale, 255), CatalogPaths.Alert.TITLE_TEXT);
						row.setValue(CatalogAlerts.plainText(alert.getString(CatalogPaths.Alert.MESSAGE), locale, 4000), CatalogPaths.Alert.MESSAGE_TEXT);
						pContext.doModifyContent(alert, row);
					}
				}
			});
			if (result.hasFailed())
			{
				pLog.warn("[data-catalog] plain texts of " + todo.size() + " alert(s) not filled: " + result.getExceptionFullMessage(Locale.ENGLISH));
				return 0;
			}
			pLog.info("[data-catalog] plain texts filled on " + todo.size() + " alert(s)" + (todo.size() >= AlertTextRepair.LIMIT ? " (limit reached, the rest at the next start)" : ""));
			return todo.size();
		}
		catch (final RuntimeException ex)
		{
			pLog.warn("[data-catalog] alert plain texts not filled: " + ex);
			return 0;
		}
	}
}
