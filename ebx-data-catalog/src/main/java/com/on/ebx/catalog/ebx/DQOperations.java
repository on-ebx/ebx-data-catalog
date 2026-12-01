package com.on.ebx.catalog.ebx;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQIssue;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleOccurrence;
import com.on.ebx.catalog.core.CatalogPaths.TrustSettings;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Data quality round 2 (2026-11-26): what happens around a run, after the score is known.
 *
 * <ul>
 * <li>Remediation tickets: a rule falling below its acceptable threshold opens one for its owner (DQ failure
 * ticket, created automatically below threshold); a rule back on target marks its open tickets "recovered, to verify".</li>
 * <li>Notifications: followers of the rule and its template, and watchers of the asset, are told when it turns bad, recovers,
 * or moves by the notify threshold between two runs.</li>
 * <li>Failed rows file: every failing record of an exact run, written as CSV to the configured folder (DQ
 * remediation, exception file path).</li>
 * <li>Score history: one snapshot a day per scope, for the trend charts.</li>
 * </ul>
 */
public final class DQOperations
{
	private DQOperations()
	{
	}

	// ------------------------------------------------------------------ settings

	/** The data quality settings of the DEFAULT trust settings record, with their defaults when absent. */
	public static final class Settings
	{
		public boolean autoTickets = false;
		public int dueDays = 5;
		public BigDecimal notifyChange = BigDecimal.ONE;
		public String exceptionFolder;
		/** 2026-11-30: everything that acts on its own is off until switched on; an absent value is off. */
		public boolean obsEnabled = false;
		public boolean alerts = false;
		public int obsMinHistory = 5;
		public BigDecimal obsSensitivity = BigDecimal.valueOf(3);
	}

	public static Settings settings(final Adaptation pDataset)
	{
		final Settings s = new Settings();
		final AdaptationTable table = pDataset == null ? null : pDataset.getTable(CatalogPaths.TRUST_SETTINGS);
		final Adaptation row = table == null ? null : table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(TrustSettings.DEFAULT_CODE));
		if (row == null || table.getTableOccurrenceRootNode().getNode(TrustSettings.DQ_AUTO_TICKETS) == null)
		{
			return s;
		}
		s.autoTickets = Boolean.TRUE.equals(row.get(TrustSettings.DQ_AUTO_TICKETS));
		s.alerts = table.getTableOccurrenceRootNode().getNode(TrustSettings.DQ_ALERTS) != null && Boolean.TRUE.equals(row.get(TrustSettings.DQ_ALERTS));
		final Object due = row.get(TrustSettings.DQ_TICKET_DUE_DAYS);
		s.dueDays = due instanceof Integer ? ((Integer) due).intValue() : 5;
		final Object change = row.get(TrustSettings.DQ_NOTIFY_CHANGE);
		s.notifyChange = change instanceof BigDecimal ? (BigDecimal) change : BigDecimal.ONE;
		s.exceptionFolder = row.getString(TrustSettings.DQ_EXCEPTION_FOLDER);
		s.obsEnabled = Boolean.TRUE.equals(row.get(TrustSettings.OBS_ENABLED));
		final Object min = row.get(TrustSettings.OBS_MIN_HISTORY);
		s.obsMinHistory = min instanceof Integer ? Math.max(2, ((Integer) min).intValue()) : 5;
		final Object sens = row.get(TrustSettings.OBS_SENSITIVITY);
		s.obsSensitivity = sens instanceof BigDecimal && ((BigDecimal) sens).signum() > 0 ? (BigDecimal) sens : BigDecimal.valueOf(3);
		return s;
	}

	// ------------------------------------------------------------------ after a run

	/** What a run decided, for the follow-ups. */
	static final class Outcome
	{
		Adaptation occurrence;
		Adaptation column;
		Adaptation asset;
		BigDecimal previousScore;
		BigDecimal score;
		String previousStatus;
		String status;
		long failed;
		long evaluated;
		String alertKey;
		String runKey;
	}

	/**
	 * Tickets and notifications after the rule was updated. Called inside the privileged run procedure.
	 *
	 * @return the key of the ticket opened, if any
	 */
	static String afterRun(final ProcedureContext pContext, final Adaptation pDataset, final Outcome pOutcome) throws OperationException
	{
		final Settings settings = DQOperations.settings(pDataset);
		final Adaptation occ = pOutcome.occurrence;
		final String name = occ.getString(DQRuleOccurrence.NAME);
		final boolean turnedBad = "BAD".equals(pOutcome.status) && !"BAD".equals(pOutcome.previousStatus);
		final boolean recovered = "GOOD".equals(pOutcome.status) && ("BAD".equals(pOutcome.previousStatus) || "ACCEPTABLE".equals(pOutcome.previousStatus));
		String ticketKey = null;
		// tickets
		if (DQOperations.hasTable(pDataset, CatalogPaths.DQ_ISSUE))
		{
			final List<Adaptation> open = DQOperations.openIssues(pDataset, occ);
			for (final Adaptation issue : open)
			{
				final ValueContextForUpdate u = pContext.getContext(issue.getAdaptationName());
				u.setValue(pOutcome.score, DQIssue.LATEST_SCORE);
				// 2026-11-30: a rule that relapses before its recovered ticket was resolved reopens that ticket
				if (turnedBad && "RECOVERED".equals(issue.getString(DQIssue.STATUS)))
				{
					u.setValue("OPEN", DQIssue.STATUS);
					final String before = issue.getString(DQIssue.RESOLUTION);
					u.setValue((before == null ? "" : before + "\n") + CatalogLocales.text("dq.issue.reopened", DQOperations.stamp(), DQOperations.pct(pOutcome.score)),
						DQIssue.RESOLUTION);
					ticketKey = issue.getOccurrencePrimaryKey().format();
				}
				if ("GOOD".equals(pOutcome.status) && !"RECOVERED".equals(issue.getString(DQIssue.STATUS)))
				{
					u.setValue("RECOVERED", DQIssue.STATUS);
					final String before = issue.getString(DQIssue.RESOLUTION);
					u.setValue((before == null ? "" : before + "\n") + CatalogLocales.text("dq.issue.recovered", DQOperations.stamp(), DQOperations.pct(pOutcome.score)),
						DQIssue.RESOLUTION);
				}
				pContext.doModifyContent(issue, u);
			}
			if (turnedBad && settings.autoTickets && open.isEmpty())
			{
				final Adaptation issue = DQOperations.openIssue(pContext, pDataset, occ, pOutcome.column, pOutcome.asset, pOutcome.score, pOutcome.failed,
					pOutcome.evaluated, "AUTO", "data-catalog", null, settings);
				ticketKey = issue == null ? null : issue.getOccurrencePrimaryKey().format();
			}
		}
		// notifications
		final String recipients = DQOperations.recipients(pDataset, occ, pOutcome.asset);
		if (pOutcome.alertKey != null)
		{
			// the alert of a rule turning bad (raised by the engine) names the people and the ticket
			final Adaptation alert = CatalogRecords.byKey(pDataset, CatalogPaths.ALERT, pOutcome.alertKey);
			if (alert != null)
			{
				final ValueContextForUpdate u = pContext.getContext(alert.getAdaptationName());
				// 2026-12-01 (seen on a running instance): the ticket was assigned and nobody was told. The alert that carries a ticket
				// also goes to the person the ticket is assigned to.
				String to = recipients;
				if (ticketKey != null)
				{
					final String assignee = DQOperations.assignee(pDataset, occ, pOutcome.asset);
					final String contact = assignee == null ? null : People.contact(pDataset, assignee);
					if (contact != null && !contact.isEmpty() && !java.util.Arrays.asList(to.split("\\s*,\\s*")).contains(contact))
					{
						to = to.isEmpty() ? contact : to + ", " + contact;
					}
				}
				if (!to.isEmpty() && alert.getString(CatalogPaths.Alert.RECIPIENTS) == null)
				{
					u.setValue(DQOperations.cut(to, 1000), CatalogPaths.Alert.RECIPIENTS);
				}
				if (ticketKey != null && alert.getSchemaNode().getNode(CatalogPaths.Alert.DQ_ISSUE) != null)
				{
					u.setValue(ticketKey, CatalogPaths.Alert.DQ_ISSUE);
				}
				pContext.doModifyContent(alert, u);
			}
		}
		else if (settings.alerts && !recipients.isEmpty() && DQOperations.kindExists(pDataset, "DQ_CHANGE"))
		{
			final BigDecimal delta = pOutcome.previousScore == null || pOutcome.score == null ? null : pOutcome.score.subtract(pOutcome.previousScore);
			if (recovered)
			{
				// the texts of an alert: a code and its arguments, rendered in the reader's language (CatalogAlerts.render)
				CatalogAlerts.create(pContext, pDataset, "DQ_CHANGE", "INFO", pOutcome.asset, pOutcome.column,
					"recovered|" + pOutcome.occurrence.getOccurrencePrimaryKey().format() + "|" + com.on.ebx.catalog.core.CatalogKeys.day(new java.util.Date()),
					CatalogAlerts.title("alert.dq.title.recovered", name),
					CatalogAlerts.code("alert.dq.recovered", DQOperations.pct(pOutcome.previousScore), DQOperations.pct(pOutcome.score)), recipients);
			}
			else if (delta != null && delta.abs().compareTo(settings.notifyChange) >= 0 && pOutcome.score != null)
			{
				CatalogAlerts.create(pContext, pDataset, "DQ_CHANGE", "INFO", pOutcome.asset, pOutcome.column,
					"change|" + pOutcome.occurrence.getOccurrencePrimaryKey().format() + "|" + com.on.ebx.catalog.core.CatalogKeys.day(new java.util.Date()) + "|" + pOutcome.score.toPlainString(),
					CatalogAlerts.title(delta.signum() > 0 ? "alert.dq.title.improved" : "alert.dq.title.dropped", name),
					CatalogAlerts.code("alert.dq.changed", DQOperations.pct(pOutcome.previousScore), DQOperations.pct(pOutcome.score),
						(delta.signum() > 0 ? "+" : "") + delta.stripTrailingZeros().toPlainString(), String.valueOf(pOutcome.failed), String.valueOf(pOutcome.evaluated)),
					recipients);
			}
		}
		// active metadata (2026-11-27): the stewards' automation rules on quality events
		if (turnedBad || recovered)
		{
			Automation.fire(pContext, pDataset, Automation.Event.of(turnedBad ? "DQ_RULE_BAD" : "DQ_RULE_RECOVERED", pOutcome.asset).column(pOutcome.column).occurrence(occ)
				.subject(name + " (" + DQOperations.pct(pOutcome.score) + ")"));
		}
		return ticketKey;
	}

	/** Opens a remediation ticket on a rule; the assignee is the template owner, else the asset steward, owner, or domain steward. */
	public static Adaptation openIssue(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pColumn,
		final Adaptation pAsset, final BigDecimal pScore, final long pFailed, final long pEvaluated, final String pOrigin, final String pOpenedBy,
		final String pDescription, final Settings pSettings) throws OperationException
	{
		final AdaptationTable issues = pDataset.getTable(CatalogPaths.DQ_ISSUE);
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(issues);
		final String name = pOccurrence.getString(DQRuleOccurrence.NAME);
		// "Every legal entity has an LEI: 139 of 459 records fail" says what to fix and how much
		row.setValue(DQOperations.cut(pEvaluated > 0 ? CatalogLocales.text("dq.issue.title", name, String.valueOf(pFailed), String.valueOf(pEvaluated)) : name, 255), DQIssue.TITLE);
		row.setValue(pOccurrence.getOccurrencePrimaryKey().format(), DQIssue.OCCURRENCE);
		row.setValue(pAsset == null ? pOccurrence.getString(DQRuleOccurrence.ASSET) : pAsset.getOccurrencePrimaryKey().format(), DQIssue.ASSET);
		row.setValue(pColumn == null ? pOccurrence.getString(DQRuleOccurrence.COLUMN) : pColumn.getOccurrencePrimaryKey().format(), DQIssue.COLUMN);
		row.setValue("OPEN", DQIssue.STATUS);
		row.setValue(DQOperations.priority(pOccurrence.getString(DQRuleOccurrence.CRITICALITY)), DQIssue.PRIORITY);
		row.setValue(DQOperations.assignee(pDataset, pOccurrence, pAsset), DQIssue.ASSIGNEE);
		row.setValue(pOrigin, DQIssue.ORIGIN);
		row.setValue(pOpenedBy, DQIssue.OPENED_BY);
		row.setValue(new Date(), DQIssue.OPENED_AT);
		final Calendar due = Calendar.getInstance();
		due.add(Calendar.DAY_OF_MONTH, pSettings == null ? 5 : Math.max(1, pSettings.dueDays));
		row.setValue(due.getTime(), DQIssue.DUE_DATE);
		row.setValue(pScore, DQIssue.SCORE_AT_OPEN);
		row.setValue(pScore, DQIssue.LATEST_SCORE);
		row.setValue(BigDecimal.valueOf(pFailed), DQIssue.FAILED_AT_OPEN);
		row.setValue(DQOperations.cut(pDescription != null ? pDescription
			: CatalogLocales.text("dq.issue.description", String.valueOf(pFailed), String.valueOf(pEvaluated), name, String.valueOf(pOccurrence.get(DQRuleOccurrence.ACCEPTABLE)),
				String.valueOf(pOccurrence.get(DQRuleOccurrence.TARGET))), 4000), DQIssue.DESCRIPTION);
		return pContext.doCreateOccurrence(row, issues);
	}

	/** The tickets of a rule that are not closed. */
	public static List<Adaptation> openTickets(final Adaptation pDataset, final Adaptation pOccurrence)
	{
		return DQOperations.openIssues(pDataset, pOccurrence);
	}

	static List<Adaptation> openIssues(final Adaptation pDataset, final Adaptation pOccurrence)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final Request q = pDataset.getTable(CatalogPaths.DQ_ISSUE).createRequest();
		q.setXPathFilter("./occurrence='" + DQOperations.q(pOccurrence.getOccurrencePrimaryKey().format()) + "' and (./status='OPEN' or ./status='IN_PROGRESS' or ./status='RECOVERED')");
		final RequestResult rows = q.execute();
		try
		{
			for (Adaptation r; (r = rows.nextAdaptation()) != null;)
			{
				out.add(r);
			}
		}
		finally
		{
			rows.close();
		}
		return out;
	}

	/** The priority a ticket gets from the criticality of its rule. */
	public static String priorityOf(final String pCriticality)
	{
		return DQOperations.priority(pCriticality);
	}

	/** Who a ticket on this rule goes to. */
	public static String assigneeOf(final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pAsset)
	{
		return DQOperations.assignee(pDataset, pOccurrence, pAsset);
	}

	static String priority(final String pCriticality)
	{
		return "CRITICAL".equals(pCriticality) ? "P1" : "HIGH".equals(pCriticality) ? "P2" : "LOW".equals(pCriticality) ? "P4" : "P3";
	}

	static String assignee(final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pAsset)
	{
		final String template = pOccurrence.getString(DQRuleOccurrence.TEMPLATE);
		final Adaptation tpl = template == null ? null : CatalogRecords.byKey(pDataset, CatalogPaths.DQ_RULE_TEMPLATE, template);
		final String owner = tpl == null ? null : tpl.getString(CatalogPaths.DQRuleTemplate.OWNER);
		if (owner != null)
		{
			return owner;
		}
		if (pAsset != null)
		{
			for (final Path p : new Path[] { CatalogPaths.Asset.STEWARD, CatalogPaths.Asset.OWNER })
			{
				final String v = pAsset.getString(p);
				if (v != null)
				{
					return v;
				}
			}
			final String domain = pAsset.getString(CatalogPaths.Asset.DOMAIN);
			final Adaptation d = domain == null ? null : CatalogRecords.byKey(pDataset, CatalogPaths.DOMAIN, domain);
			if (d != null)
			{
				return d.getString(CatalogPaths.Domain.STEWARD) != null ? d.getString(CatalogPaths.Domain.STEWARD) : d.getString(CatalogPaths.Domain.OWNER);
			}
		}
		return null;
	}

	/** Followers of the rule and of its template, and watchers of the asset, as contacts (e-mail when known), comma-separated. */
	static String recipients(final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pAsset)
	{
		final Set<String> codes = new LinkedHashSet<String>();
		DQOperations.addAll(codes, pOccurrence, DQRuleOccurrence.FOLLOWERS);
		final String template = pOccurrence.getString(DQRuleOccurrence.TEMPLATE);
		final Adaptation tpl = template == null ? null : CatalogRecords.byKey(pDataset, CatalogPaths.DQ_RULE_TEMPLATE, template);
		if (tpl != null)
		{
			DQOperations.addAll(codes, tpl, CatalogPaths.DQRuleTemplate.FOLLOWERS);
		}
		if (pAsset != null)
		{
			DQOperations.addAll(codes, pAsset, CatalogPaths.Asset.WATCHERS);
		}
		final Set<String> contacts = new LinkedHashSet<String>();
		for (final String c : codes)
		{
			contacts.add(People.contact(pDataset, c));
		}
		final StringBuilder b = new StringBuilder();
		for (final String c : contacts)
		{
			b.append(b.length() == 0 ? "" : ", ").append(c);
		}
		return b.toString();
	}

	private static void addAll(final Set<String> pOut, final Adaptation pRecord, final Path pPath)
	{
		if (pRecord.getSchemaNode().getNode(pPath) == null)
		{
			return;
		}
		final Object v = pRecord.get(pPath);
		if (v instanceof List)
		{
			for (final Object o : (List<?>) v)
			{
				if (o != null && !String.valueOf(o).trim().isEmpty())
				{
					pOut.add(String.valueOf(o).trim());
				}
			}
		}
	}

	// ------------------------------------------------------------------ failed rows file

	/** System property naming the only folder (and its sub-folders) where failed-rows files may be written; unset = no file is written. */
	public static final String EXCEPTION_ROOT = "ebx.catalog.dq.exceptionRoot";
	/** System property: days a failed-rows file is kept (default 7). */
	public static final String EXCEPTION_DAYS = "ebx.catalog.dq.exceptionDays";

	/**
	 * Writes the failing records of an exact run as CSV (key, record, value) with the run's permissions and the masking of the CSV route;
	 * returns the file NAME (never the server path), or null when not written. 2026-11-30: the folder must lie under the
	 * root an administrator set with {@code -Debx.catalog.dq.exceptionRoot}, and files older than {@code ebx.catalog.dq.exceptionDays}
	 * (default 7) are removed at each write.
	 */
	static String writeExceptions(final Adaptation pDataset, final Adaptation pOccurrence, final DQEngine.LocalField pLocal, final List<String> pKeys,
		final String pFolder, final com.orchestranetworks.service.Session pSession)
	{
		if (pFolder == null || pFolder.trim().isEmpty() || pLocal == null || pKeys == null || pKeys.isEmpty())
		{
			return null;
		}
		final File dir = DQOperations.exceptionFolder(pFolder);
		if (dir == null || (!dir.isDirectory() && !dir.mkdirs()))
		{
			return null;
		}
		DQOperations.purgeExceptions(dir);
		final File file = new File(dir, "dq-rule-" + pOccurrence.getOccurrencePrimaryKey().format().replaceAll("[^A-Za-z0-9_-]", "_") + "-"
			+ new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ENGLISH).format(new Date()) + ".csv");
		Writer w = null;
		try
		{
			w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8);
			DQOperations.csv(w, pDataset, pOccurrence, pLocal, pKeys, pSession);
			return file.getName();
		}
		catch (final IOException ex)
		{
			return null;
		}
		finally
		{
			if (w != null)
			{
				try
				{
					w.close();
				}
				catch (final IOException ex)
				{
					// nothing more to do
				}
			}
		}
	}

	/** The folder under the configured root, or null when no root is set or {@code pFolder} leaves it. */
	static File exceptionFolder(final String pFolder)
	{
		final String root = System.getProperty(DQOperations.EXCEPTION_ROOT);
		if (root == null || root.trim().isEmpty())
		{
			return null;
		}
		try
		{
			final File base = new File(root.trim()).getCanonicalFile();
			final File asked = new File(pFolder.trim());
			final File dir = (asked.isAbsolute() ? asked : new File(base, pFolder.trim())).getCanonicalFile();
			return dir.toPath().startsWith(base.toPath()) ? dir : null;
		}
		catch (final IOException ex)
		{
			return null;
		}
	}

	static void purgeExceptions(final File pDir)
	{
		int days = 7;
		try
		{
			days = Math.max(1, Integer.parseInt(System.getProperty(DQOperations.EXCEPTION_DAYS, "7").trim()));
		}
		catch (final NumberFormatException ex)
		{
			days = 7;
		}
		final long before = System.currentTimeMillis() - days * 86400000L;
		final File[] files = pDir.listFiles();
		if (files == null)
		{
			return;
		}
		for (final File f : files)
		{
			if (f.isFile() && f.getName().startsWith("dq-rule-") && f.getName().endsWith(".csv") && f.lastModified() < before && !f.delete())
			{
				f.deleteOnExit();
			}
		}
	}

	/** Value written for a column that is not classified Public or Internal. */
	public static final String MASKED = "[MASKED]";

	/**
	 * The CSV of failing records: a header naming the rule, then one line per record the reader may open. 2026-11-30: the
	 * failing value is written only when the reader may read the field, and only when the column is classified Public or Internal, as in
	 * {@code POST /v1/preview}; otherwise the cell is empty or {@value #MASKED}, and the record is named by its key alone.
	 */
	public static void csv(final Writer pOut, final Adaptation pDataset, final Adaptation pOccurrence, final DQEngine.LocalField pLocal, final List<String> pKeys,
		final com.orchestranetworks.service.Session pSession) throws IOException
	{
		final Adaptation column = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, pOccurrence.getString(DQRuleOccurrence.COLUMN));
		final String sensitivity = column == null ? null : column.getString(CatalogPaths.Column.SENSITIVITY);
		final boolean clear = "PUBLIC".equals(sensitivity) || "INTERNAL".equals(sensitivity);
		final com.orchestranetworks.schema.SchemaNode node = pLocal.table().getTableOccurrenceRootNode().getNode(pLocal.field());
		pOut.write('﻿'); // Excel reads UTF-8 with a BOM
		pOut.write("rule,table,record_key,record,value\r\n");
		final String rule = pOccurrence.getString(DQRuleOccurrence.NAME);
		final String table = pLocal.table().getTablePath().format();
		for (final String key : pKeys)
		{
			Adaptation rec = null;
			try
			{
				rec = pLocal.table().lookupAdaptationByPrimaryKey(PrimaryKey.parseString(key));
			}
			catch (final RuntimeException ex)
			{
				rec = null;
			}
			if (rec == null || (pSession != null && pSession.getPermissions().getAdaptationAccessPermission(rec).isHidden()))
			{
				// gone since the measure, or not for this reader
				continue;
			}
			final boolean fieldHidden = rec == null || node == null || pSession == null || pSession.getPermissions().getNodeAccessPermission(node, rec).isHidden();
			final Object raw = fieldHidden ? null : rec.get(pLocal.field());
			final String value = raw == null ? null : clear ? String.valueOf(raw) : DQOperations.MASKED;
			pOut.write(DQOperations.cell(rule) + "," + DQOperations.cell(table) + "," + DQOperations.cell(key) + ","
				// the label of a record is built from its fields, the masked one perhaps: no label next to a masked value (2026-12-01)
				+ DQOperations.cell(clear ? DQOperations.recordLabel(rec, pSession == null ? null : pSession.getLocale()) : null) + "," + DQOperations.cell(value) + "\r\n");
		}
	}

	static String cell(final String pValue)
	{
		if (pValue == null)
		{
			return "";
		}
		String v = pValue;
		// a spreadsheet must not read a value as a formula
		if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0)
		{
			v = "'" + v;
		}
		return "\"" + v.replace("\"", "\"\"") + "\"";
	}

	// ------------------------------------------------------------------ score history

	/** Records today's score of a scope (one row per scope, key and day; the latest run of the day wins). */
	static void snapshot(final ProcedureContext pContext, final Adaptation pDataset, final String pScope, final String pKey, final DQEvaluation.Rollup pRollup)
		throws OperationException
	{
		if (!DQOperations.hasTable(pDataset, CatalogPaths.DQ_SCORE_SNAPSHOT) || pKey == null)
		{
			return;
		}
		final AdaptationTable table = pDataset.getTable(CatalogPaths.DQ_SCORE_SNAPSHOT);
		final Date today = DQOperations.today();
		final String day = new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(today);
		Adaptation row = null;
		try
		{
			row = table.lookupAdaptationByPrimaryKey(table.computePrimaryKey(new Object[] { pScope, pKey, today }));
		}
		catch (final RuntimeException ex)
		{
			row = null;
		}
		if (row == null)
		{
			final Request q = table.createRequest();
			q.setXPathFilter("./scope='" + pScope + "' and ./scopeKey='" + DQOperations.q(pKey) + "' and date-equal(./day, '" + day + "')");
			final RequestResult r = q.execute();
			try
			{
				row = r.nextAdaptation();
			}
			finally
			{
				r.close();
			}
		}
		final ValueContextForUpdate u = row == null ? pContext.getContextForNewOccurrence(table) : pContext.getContext(row.getAdaptationName());
		if (row == null)
		{
			u.setValue(pScope, CatalogPaths.DQScoreSnapshot.SCOPE);
			u.setValue(pKey, CatalogPaths.DQScoreSnapshot.SCOPE_KEY);
			u.setValue(today, CatalogPaths.DQScoreSnapshot.DAY);
		}
		u.setValue(pRollup.score, CatalogPaths.DQScoreSnapshot.SCORE);
		u.setValue(pRollup.rules == 0 ? null : pRollup.status, CatalogPaths.DQScoreSnapshot.STATUS);
		u.setValue(Integer.valueOf(pRollup.rules), CatalogPaths.DQScoreSnapshot.RULE_COUNT);
		u.setValue(pRollup.rules == 0 ? null : pRollup.dimensionsJson(), CatalogPaths.DQScoreSnapshot.DIMENSIONS);
		if (row == null)
		{
			pContext.doCreateOccurrence(u, table);
		}
		else
		{
			pContext.doModifyContent(row, u);
		}
	}

	// ------------------------------------------------------------------ helpers

	static boolean hasTable(final Adaptation pDataset, final Path pTable)
	{
		return pDataset != null && pDataset.getSchemaNode().getNode(pTable) != null;
	}

	private static boolean kindExists(final Adaptation pDataset, final String pKind)
	{
		// DQ_CHANGE exists from round 2 on: the feedback field came with it
		return pDataset.getSchemaNode().getNode(CatalogPaths.ALERT) != null
			&& pDataset.getTable(CatalogPaths.ALERT).getTableOccurrenceRootNode().getNode(CatalogPaths.Alert.FEEDBACK) != null;
	}

	static Date today()
	{
		final Calendar c = Calendar.getInstance();
		c.set(Calendar.HOUR_OF_DAY, 0);
		c.set(Calendar.MINUTE, 0);
		c.set(Calendar.SECOND, 0);
		c.set(Calendar.MILLISECOND, 0);
		return c.getTime();
	}

	static String pct(final BigDecimal pScore)
	{
		return pScore == null ? "—" : pScore.stripTrailingZeros().toPlainString() + "%";
	}

	private static String stamp()
	{
		return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH).format(new Date());
	}

	static String q(final String pValue)
	{
		return pValue == null ? "" : pValue.replace("'", "''");
	}

	static String cut(final String pText, final int pMax)
	{
		return pText == null || pText.length() <= pMax ? pText : pText.substring(0, pMax - 1) + "…";
	}

	/**
	 * 2026-11-26: what to call a record for a steward: its label, else its name field (Name, legalName, label... up to two
	 * groups deep), else nothing (the caller shows the key). Tables without a label in their model, such as Companies, list
	 * their failing records by name this way.
	 */
	public static String recordLabel(final Adaptation pRecord)
	{
		return DQOperations.recordLabel(pRecord, null);
	}

	/** {@link #recordLabel(Adaptation)} in {@code pLocale} (null: the deployment's language). */
	public static String recordLabel(final Adaptation pRecord, final Locale pLocale)
	{
		final String label = CatalogLocales.label(pRecord, pLocale);
		final String key = pRecord.getOccurrencePrimaryKey().format();
		if (label != null && !label.trim().isEmpty() && !label.trim().equals(key))
		{
			return label.trim();
		}
		final com.orchestranetworks.schema.SchemaNode name = DQOperations.nameNode(pRecord.getSchemaNode(), 0);
		if (name == null)
		{
			return null;
		}
		final Object v = pRecord.get(name);
		return v == null || String.valueOf(v).trim().isEmpty() ? null : String.valueOf(v).trim();
	}

	private static com.orchestranetworks.schema.SchemaNode nameNode(final com.orchestranetworks.schema.SchemaNode pNode, final int pDepth)
	{
		final com.orchestranetworks.schema.SchemaNode[] children = pNode.getNodeChildren();
		if (children == null)
		{
			return null;
		}
		for (final String wanted : new String[] { "name", "legalname", "label", "title" })
		{
			for (final com.orchestranetworks.schema.SchemaNode c : children)
			{
				if (c.isTerminalValue() && c.getMaxOccurs() <= 1 && wanted.equalsIgnoreCase(c.getPathInSchema().getLastStep().format()))
				{
					return c;
				}
			}
		}
		if (pDepth >= 2)
		{
			return null;
		}
		for (final com.orchestranetworks.schema.SchemaNode c : children)
		{
			if (!c.isTerminalValue() && c.getMaxOccurs() <= 1)
			{
				final com.orchestranetworks.schema.SchemaNode n = DQOperations.nameNode(c, pDepth + 1);
				if (n != null)
				{
					return n;
				}
			}
		}
		return null;
	}
}
