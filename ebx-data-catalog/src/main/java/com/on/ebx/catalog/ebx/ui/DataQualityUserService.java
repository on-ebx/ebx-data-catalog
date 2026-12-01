package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogRecords;
import com.on.ebx.catalog.ebx.DQAutomation;
import com.on.ebx.catalog.ebx.DQEngine;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.UserServiceDisplayConfigurator;
import com.orchestranetworks.userservice.UserServiceEvent;
import com.orchestranetworks.userservice.UserServiceEventContext;
import com.orchestranetworks.userservice.UserServiceEventOutcome;
import com.orchestranetworks.userservice.UserServiceObjectContextBuilder;
import com.orchestranetworks.userservice.UserServicePane;
import com.orchestranetworks.userservice.UserServicePaneContext;
import com.orchestranetworks.userservice.UserServicePaneWriter;
import com.orchestranetworks.userservice.UserServiceProcessEventOutcomeContext;
import com.orchestranetworks.userservice.UserServiceSetupDisplayContext;
import com.orchestranetworks.userservice.UserServiceSetupObjectContext;
import com.orchestranetworks.userservice.UserServiceValidateContext;

/**
 * Data quality (2026-11-25): one page with the actions that fit the selection. Assets and columns: run their rules,
 * import the rules their EBX data model enforces. Templates: apply to the columns of their glossary terms, run. Rules: run.
 * At most {@value #MAX} rules per click; each rule runs in its own procedure so one failure does not undo the others.
 */
public final class DataQualityUserService implements UserService<TableViewEntitySelection>
{
	static final int MAX = 500;
	/** Records one opening of the service acts on, as bulk governance (2026-12-01: a "select all" used to be read whole at every request). */
	static final int MAX_SELECTED = 250;

	private Adaptation dataset;
	private Path table;
	private final List<String> keys = new ArrayList<String>();
	/** The selection holds more than {@link #MAX_SELECTED} records: nothing is offered but the message. */
	private boolean tooMany;
	/** The table of the selection, for its label in the reader's language. */
	private com.orchestranetworks.schema.SchemaNode tableNode;
	private final List<String> lines = new ArrayList<String>();
	/** Lines carrying a link: {text, href}. */
	private final List<String[]> links = new ArrayList<String[]>();

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
		this.table = pContext.getEntitySelection().getTable().getTablePath();
		this.tableNode = pContext.getEntitySelection().getTable().getTableNode();
		// EBX calls this at every request of the service: start from an empty selection each time, and never read more than the cap
		this.keys.clear();
		this.tooMany = false;
		final RequestResult rows = pContext.getEntitySelection().getSelectedRecords().execute();
		try
		{
			for (Adaptation r; (r = rows.nextAdaptation()) != null;)
			{
				if (this.keys.size() >= MAX_SELECTED)
				{
					this.tooMany = true;
					this.keys.clear();
					break;
				}
				this.keys.add(r.getOccurrencePrimaryKey().format());
			}
		}
		finally
		{
			rows.close();
		}
	}

	/** The reader's language (review of #18): the texts of this screen come from the bundles. */
	private java.util.Locale locale = java.util.Locale.ENGLISH;
	/** Whether {@link #locale} is the session's: a label is asked of EBX only in a locale of the instance, never in plain English. */
	private boolean sessionLocale;

	private String t(final String pKey, final Object... pArgs)
	{
		return Messages.get(DQText.class, this.locale, pKey, pArgs);
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pDisplay)
	{
		if (pContext.getSession() != null && pContext.getSession().getLocale() != null)
		{
			this.locale = pContext.getSession().getLocale();
			this.sessionLocale = true;
		}
		pDisplay.setTitle(this.t("dq.svc.title"));
		final List<com.orchestranetworks.ui.UIButtonSpec> buttons = new ArrayList<com.orchestranetworks.ui.UIButtonSpec>();
		if (this.table.equals(CatalogPaths.ALERT))
		{
			// round 2: answering a volume or freshness anomaly is what observability learns from
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.expected"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.answer(pCtx, "EXPECTED");
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.real"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.answer(pCtx, "REAL_ISSUE");
					return null;
				}
			}));
		}
		else
		{
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.run"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.runRules(pCtx);
					return null;
				}
			}));
		}
		if (this.table.equals(CatalogPaths.ASSET) || this.table.equals(CatalogPaths.COLUMN))
		{
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.import"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.importModel(pCtx);
					return null;
				}
			}));
		}
		if (this.table.equals(CatalogPaths.ASSET))
		{
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.observe"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.observe(pCtx);
					return null;
				}
			}));
		}
		if (this.table.equals(CatalogPaths.DQ_RULE_OCCURRENCE))
		{
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.ticket"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.raiseTickets(pCtx);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.download"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.downloadLinks(pCtx);
					return null;
				}
			}));
		}
		if (this.table.equals(CatalogPaths.DQ_RULE_TEMPLATE))
		{
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.build"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.buildFromWords(pCtx);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("dq.svc.btn.apply"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					DataQualityUserService.this.applyTemplates(pCtx);
					return null;
				}
			}));
		}
		if (this.tooMany)
		{
			buttons.clear();
		}
		pDisplay.setLeftButtons(buttons.toArray(new com.orchestranetworks.ui.UIButtonSpec[buttons.size()]));
		pDisplay.setRightButtons(pDisplay.newCloseButton());
		pDisplay.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				DataQualityUserService.this.write(pWriter);
			}
		});
	}

	private void write(final UserServicePaneWriter pWriter)
	{
		pWriter.add("<div style='padding:16px 20px;font-family:-apple-system,BlinkMacSystemFont,\"Segoe UI\",Arial,sans-serif;font-size:13px;color:#1d2433'>");
		if (this.tooMany)
		{
			pWriter.add("<p role='status'>" + FormHtml.esc(this.t("dq.svc.tooMany", Integer.valueOf(MAX_SELECTED))) + "</p></div>");
			return;
		}
		pWriter.add("<p>" + FormHtml.esc(this.t("dq.svc.selectedIn", Integer.valueOf(this.keys.size()), this.tableLabel())) + "</p>");
		pWriter.add("<ul style='color:#4b5563;line-height:1.6'>"
			+ (this.table.equals(CatalogPaths.ALERT) ? "<li>" + FormHtml.esc(this.t("dq.svc.help.expected")) + "</li>"
				+ "<li>" + FormHtml.esc(this.t("dq.svc.help.real")) + "</li>" : "")
			+ (this.table.equals(CatalogPaths.ALERT) ? "" : "<li>" + FormHtml.esc(this.t("dq.svc.help.run")) + "</li>")
			+ (this.table.equals(CatalogPaths.ASSET) || this.table.equals(CatalogPaths.COLUMN)
				? "<li>" + FormHtml.esc(this.t("dq.svc.help.import")) + "</li>" : "")
			+ (this.table.equals(CatalogPaths.ASSET) ? "<li>" + FormHtml.esc(this.t("dq.svc.help.observe")) + "</li>" : "")
			+ (this.table.equals(CatalogPaths.DQ_RULE_OCCURRENCE) ? "<li>" + FormHtml.esc(this.t("dq.svc.help.ticket")) + "</li>"
				+ "<li>" + FormHtml.esc(this.t("dq.svc.help.download")) + "</li>" : "")
			+ (this.table.equals(CatalogPaths.DQ_RULE_TEMPLATE) ? "<li>" + FormHtml.esc(this.t("dq.svc.help.build")) + "</li>"
				+ "<li>" + FormHtml.esc(this.t("dq.svc.help.apply")) + "</li>" : "")
			+ "</ul>");
		if (!this.lines.isEmpty() || !this.links.isEmpty())
		{
			pWriter.add("<div role='status' style='margin-top:14px;padding:12px 14px;background:#f5f3ff;border:1px solid #ddd6fe;border-radius:8px'>");
			for (final String l : this.lines)
			{
				pWriter.add("<div>" + FormHtml.esc(l) + "</div>");
			}
			for (final String[] l : this.links)
			{
				pWriter.add("<div><a href=\"" + FormHtml.esc(l[1]) + "\" download target=\"_blank\" rel=\"noopener\">" + FormHtml.esc(l[0]) + "</a></div>");
			}
			pWriter.add("</div>");
		}
		pWriter.add("</div>");
	}

	/** The label of the selection's table in the reader's language (2026-12-01: the technical name of the table was shown). */
	private String tableLabel()
	{
		try
		{
			final String label = this.tableNode == null || !this.sessionLocale ? null : this.tableNode.getLabel(this.locale);
			return label == null || label.trim().isEmpty() ? this.table.getLastStep().format() : label;
		}
		catch (final RuntimeException ex)
		{
			return this.table.getLastStep().format();
		}
	}

	/** The label of a code of an enumerated field of {@code pRecord} in the reader's language, the code itself when EBX gives none. */
	private String codeLabel(final Adaptation pRecord, final Path pField, final String pCode)
	{
		try
		{
			final com.orchestranetworks.schema.SchemaNode node = pRecord.getSchemaNode().getNode(pField);
			final String label = node == null || pCode == null || !this.sessionLocale ? null : node.displayOccurrence(pCode, true, pRecord.createValueContext(), this.locale);
			return label == null || label.trim().isEmpty() ? pCode : label;
		}
		catch (final RuntimeException ex)
		{
			return pCode;
		}
	}

	private void answer(final UserServiceEventContext pCtx, final String pAnswer)
	{
		this.lines.clear();
		this.links.clear();
		final int[] done = new int[2];
		final ProcedureResult r = ProgrammaticService.createForSession(pCtx.getSession(), this.dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				// the right is checked here, on the server, then the answer is written as the module (the procedure gets its setting back)
				if (!com.on.ebx.catalog.ebx.CatalogRights.has(pContext.getSession(), com.on.ebx.catalog.ebx.CatalogRights.Right.STEWARD))
				{
					throw com.orchestranetworks.service.OperationException.createError(com.on.ebx.catalog.ebx.CatalogRights.refusal(DataQualityUserService.this.t("dq.svc.title"),
						com.on.ebx.catalog.ebx.CatalogRights.Right.STEWARD, DataQualityUserService.this.locale));
				}
				for (final String key : DataQualityUserService.this.keys)
				{
					final Adaptation alert = CatalogRecords.byKey(DataQualityUserService.this.dataset, CatalogPaths.ALERT, key);
					final String kind = alert == null ? null : alert.getString(CatalogPaths.Alert.KIND);
					if (!"VOLUME_ANOMALY".equals(kind) && !"FRESHNESS_ANOMALY".equals(kind))
					{
						done[1]++;
						continue;
					}
					com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext, () -> {
						final com.orchestranetworks.service.ValueContextForUpdate u = pContext.getContext(alert.getAdaptationName());
						u.setValue(pAnswer, CatalogPaths.Alert.FEEDBACK);
						u.setValue("ACKNOWLEDGED", CatalogPaths.Alert.STATUS);
						u.setValue(pCtx.getSession().getUserReference().getUserId(), CatalogPaths.Alert.ACKNOWLEDGED_BY);
						u.setValue(new java.util.Date(), CatalogPaths.Alert.ACKNOWLEDGED_AT);
						pContext.doModifyContent(alert, u);
					});
					done[0]++;
				}
			}
		});
		this.lines.add(r.hasFailed() ? this.t("dq.svc.failed", r.getExceptionFullMessage(this.locale))
			: this.t("EXPECTED".equals(pAnswer) ? "dq.svc.answered.expected" : "dq.svc.answered.real", Integer.valueOf(done[0]))
				+ (done[1] == 0 ? "" : " " + this.t("dq.svc.answered.skipped", Integer.valueOf(done[1]))));
	}

	private void observe(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		for (final String key : this.keys)
		{
			final Adaptation asset = CatalogRecords.byKey(this.dataset, CatalogPaths.ASSET, key);
			final String name = asset == null ? key : asset.getString(CatalogPaths.Asset.QUALIFIED_NAME);
			try
			{
				final com.on.ebx.catalog.ebx.DQObservability.Result r = com.on.ebx.catalog.ebx.DQObservability.observeNow(this.dataset.getHome().getRepository(), pCtx.getSession(), key);
				this.lines.add(name + ": " + (r == null ? this.t("dq.svc.notFound") : this.statusWord(r.status) + ". " + (r.message == null ? "" : r.message)));
			}
			catch (final Exception ex)
			{
				this.lines.add(name + ": " + this.t("dq.svc.notObserved", ex.getMessage()));
			}
		}
	}

	/** The deepest cause of a failure, as one line. */
	static String cause(final Throwable pFailure)
	{
		Throwable t = pFailure;
		while (t.getCause() != null && t.getCause() != t)
		{
			t = t.getCause();
		}
		final String m = t.getMessage();
		return t.getClass().getSimpleName() + (m == null ? "" : ": " + (m.length() > 300 ? m.substring(0, 300) + "..." : m));
	}

	private String statusWord(final String pStatus)
	{
		return "ANOMALY".equals(pStatus) ? this.t("dq.obs.anomaly") : "NORMAL".equals(pStatus) ? this.t("dq.obs.normal") : "OFF".equals(pStatus) ? this.t("dq.obs.off") : this.t("dq.obs.learning");
	}

	private void raiseTickets(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		final int[] opened = new int[2];
		final ProcedureResult r = ProgrammaticService.createForSession(pCtx.getSession(), this.dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				for (final String id : DataQualityUserService.this.keys)
				{
					final Adaptation occ = CatalogRecords.byKey(DataQualityUserService.this.dataset, CatalogPaths.DQ_RULE_OCCURRENCE, id);
					if (occ == null)
					{
						continue;
					}
					if (!com.on.ebx.catalog.ebx.DQOperations.openTickets(DataQualityUserService.this.dataset, occ).isEmpty())
					{
						opened[1]++;
						continue;
					}
					final Adaptation asset = CatalogRecords.byKey(DataQualityUserService.this.dataset, CatalogPaths.ASSET, occ.getString(CatalogPaths.DQRuleOccurrence.ASSET));
					final Adaptation column = CatalogRecords.byKey(DataQualityUserService.this.dataset, CatalogPaths.COLUMN, occ.getString(CatalogPaths.DQRuleOccurrence.COLUMN));
					final Object failed = occ.get(CatalogPaths.DQRuleOccurrence.FAILED_ROWS), total = occ.get(CatalogPaths.DQRuleOccurrence.TOTAL_ROWS);
					com.on.ebx.catalog.ebx.DQOperations.openIssue(pContext, DataQualityUserService.this.dataset, occ, column, asset,
						(java.math.BigDecimal) occ.get(CatalogPaths.DQRuleOccurrence.SCORE), failed instanceof Number ? ((Number) failed).longValue() : 0,
						total instanceof Number ? ((Number) total).longValue() : 0, "MANUAL", pCtx.getSession().getUserReference().getUserId(), null,
						com.on.ebx.catalog.ebx.DQOperations.settings(DataQualityUserService.this.dataset));
					opened[0]++;
				}
			}
		});
		this.lines.add(r.hasFailed() ? this.t("dq.svc.failed", r.getExceptionFullMessage(this.locale))
			: this.t("dq.svc.ticketsOpened", Integer.valueOf(opened[0])) + (opened[1] == 0 ? "" : " " + this.t("dq.svc.ticketsAlready", Integer.valueOf(opened[1]))));
	}

	private void downloadLinks(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		for (final String id : this.keys)
		{
			final Adaptation occ = CatalogRecords.byKey(this.dataset, CatalogPaths.DQ_RULE_OCCURRENCE, id);
			final String name = occ == null || occ.getString(CatalogPaths.DQRuleOccurrence.NAME) == null ? "#" + id : occ.getString(CatalogPaths.DQRuleOccurrence.NAME);
			// 2026-12-01: a link only where the route answers (a rule on an EBX table of this instance that the reader may read)
			if (RuleScorePane.downloadable(this.dataset, occ, pCtx.getSession()))
			{
				this.links.add(new String[] { this.t("dq.svc.csvOf", name), RuleScorePane.failingCsv(id) });
			}
			else
			{
				this.lines.add(this.t("dq.svc.csvNone", name));
			}
		}
		if (!this.links.isEmpty())
		{
			this.lines.add(this.t("dq.svc.csvNote"));
		}
	}

	private void buildFromWords(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		final ProcedureResult r = ProgrammaticService.createForSession(pCtx.getSession(), this.dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				for (final String code : DataQualityUserService.this.keys)
				{
					final Adaptation t = CatalogRecords.byKey(DataQualityUserService.this.dataset, CatalogPaths.DQ_RULE_TEMPLATE, code);
					if (t == null)
					{
						continue;
					}
					final String description = t.getString(CatalogPaths.DQRuleTemplate.DESCRIPTION);
					final String name = t.getString(CatalogPaths.DQRuleTemplate.NAME);
					com.on.ebx.catalog.ebx.DQRuleParser.Parsed p = com.on.ebx.catalog.ebx.DQRuleParser.parse(name);
					String words = name;
					if (p == null && description != null)
					{
						p = com.on.ebx.catalog.ebx.DQRuleParser.parse(description);
						words = description;
					}
					if (p == null)
					{
						DataQualityUserService.this.lines.add(name + ": " + DataQualityUserService.this.t("dq.svc.notUnderstood") + " "
							+ com.on.ebx.catalog.ebx.DQRuleParser.help(DataQualityUserService.this.locale));
						continue;
					}
					final com.orchestranetworks.service.ValueContextForUpdate u = pContext.getContext(t.getAdaptationName());
					u.setValue(p.type, CatalogPaths.DQRuleTemplate.RULE_TYPE);
					u.setValue(p.expression, CatalogPaths.DQRuleTemplate.EXPRESSION);
					u.setValue(p.min, CatalogPaths.DQRuleTemplate.MIN_VALUE);
					u.setValue(p.max, CatalogPaths.DQRuleTemplate.MAX_VALUE);
					u.setValue(p.dimension, CatalogPaths.DQRuleTemplate.DIMENSION);
					u.setValue(words, CatalogPaths.DQRuleTemplate.PARSED_FROM);
					pContext.doModifyContent(t, u);
					// the sentence the parser read, the rule type by its label and the two bounds, all in the reader's language
					DataQualityUserService.this.lines.add(name + ": " + DataQualityUserService.this.t("dq.svc.readAs", p.reading(DataQualityUserService.this.locale)) + " ("
						+ DataQualityUserService.this.codeLabel(t, CatalogPaths.DQRuleTemplate.RULE_TYPE, p.type) + (p.expression == null ? "" : " " + p.expression)
						+ (p.min == null ? "" : ", " + DataQualityUserService.this.t("dq.svc.read.min", p.min)) + (p.max == null ? "" : ", " + DataQualityUserService.this.t("dq.svc.read.max", p.max)) + ")."
						+ (p.needsSecondColumn ? " " + DataQualityUserService.this.t("dq.svc.secondTerm") : ""));
				}
			}
		});
		if (r.hasFailed())
		{
			this.lines.add(this.t("dq.svc.failed", r.getExceptionFullMessage(this.locale)));
		}
	}

	/** The rule occurrences of the selection. */
	private List<String> occurrenceIds()
	{
		final Set<String> ids = new LinkedHashSet<String>();
		// the rules of the catalog, read once for all the scorecards of the selection (it was once per scorecard)
		List<Adaptation> all = null;
		for (final String key : this.keys)
		{
			if (this.table.equals(CatalogPaths.DQ_RULE_OCCURRENCE))
			{
				ids.add(key);
				continue;
			}
			if (this.table.equals(CatalogPaths.DQ_SCORECARD))
			{
				final Adaptation card = CatalogRecords.byKey(this.dataset, CatalogPaths.DQ_SCORECARD, key);
				if (card != null)
				{
					if (all == null)
					{
						all = DQEngine.occurrences(this.dataset, null);
					}
					for (final Adaptation o : DQEngine.rulesOfScorecard(this.dataset, card, all))
					{
						ids.add(o.getOccurrencePrimaryKey().format());
					}
				}
				continue;
			}
			final String field = this.table.equals(CatalogPaths.ASSET) ? "./asset" : this.table.equals(CatalogPaths.COLUMN) ? "./column" : "./template";
			for (final Adaptation o : DQEngine.occurrences(this.dataset, field + "='" + key.replace("'", "''") + "'"))
			{
				ids.add(o.getOccurrencePrimaryKey().format());
			}
		}
		return new ArrayList<String>(ids);
	}

	private void runRules(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		final List<String> ids = this.occurrenceIds();
		if (ids.isEmpty())
		{
			this.lines.add(this.t("dq.svc.noRule"));
			return;
		}
		int good = 0, acceptable = 0, bad = 0, errors = 0, done = 0;
		String firstError = null;
		int notMeasurable = 0;
		if (ids.size() > MAX)
		{
			this.lines.add(this.t("dq.svc.stopped", Integer.valueOf(MAX)));
		}
		final List<String> batch = ids.subList(0, Math.min(ids.size(), MAX));
		// 2026-11-30: the rules of one table share one read of it
		final List<DQEngine.Measure> measures = DQEngine.runBatch(this.dataset.getHome().getRepository(), pCtx.getSession(), batch);
		for (int i = 0; i < batch.size(); i++)
		{
			final String id = batch.get(i);
			final DQEngine.Measure m = measures.get(i);
			done++;
			if (m == null)
			{
				continue;
			}
			if (m.notMeasurable)
			{
				notMeasurable++;
				continue;
			}
			if (m.error)
			{
				errors++;
				if (firstError == null && m.message != null)
				{
					firstError = this.t("dq.svc.ruleMsg", id, m.message);
				}
				continue;
			}
			final Adaptation o = CatalogRecords.byKey(this.dataset, CatalogPaths.DQ_RULE_OCCURRENCE, id);
			final String status = o == null ? null : o.getString(CatalogPaths.DQRuleOccurrence.STATUS);
			if ("GOOD".equals(status))
			{
				good++;
			}
			else if ("BAD".equals(status))
			{
				bad++;
			}
			else
			{
				acceptable++;
			}
		}
		if (firstError != null)
		{
			this.lines.add(this.t("dq.svc.firstFailure", firstError));
		}
		this.lines.add(this.t("dq.svc.runSummary", Integer.valueOf(done), Integer.valueOf(good), Integer.valueOf(acceptable), Integer.valueOf(bad))
			+ (errors == 0 ? "" : " " + this.t("dq.svc.runErrors", Integer.valueOf(errors))) + (notMeasurable == 0 ? "" : " " + this.t("dq.svc.runUnmeasurable", Integer.valueOf(notMeasurable))));
	}

	private void importModel(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		final Set<String> assets = new LinkedHashSet<String>();
		for (final String key : this.keys)
		{
			if (this.table.equals(CatalogPaths.ASSET))
			{
				assets.add(key);
			}
			else
			{
				final Adaptation c = CatalogRecords.byKey(this.dataset, CatalogPaths.COLUMN, key);
				if (c != null)
				{
					assets.add(c.getString(CatalogPaths.Column.ASSET));
				}
			}
		}
		final int[] created = new int[1];
		final ProcedureResult r = ProgrammaticService.createForSession(pCtx.getSession(), this.dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				for (final String a : assets)
				{
					final Adaptation asset = CatalogRecords.byKey(DataQualityUserService.this.dataset, CatalogPaths.ASSET, a);
					if (asset != null)
					{
						created[0] += DQAutomation.importModelConstraints(pContext, DataQualityUserService.this.dataset, asset);
					}
				}
			}
		});
		this.lines.add(r.hasFailed() ? this.t("dq.svc.importFailed", r.getExceptionFullMessage(this.locale))
			: this.t("dq.svc.imported", Integer.valueOf(created[0]), Integer.valueOf(assets.size())));
	}

	private void applyTemplates(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		final int[] created = new int[1];
		final ProcedureResult r = ProgrammaticService.createForSession(pCtx.getSession(), this.dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				for (final String code : DataQualityUserService.this.keys)
				{
					final Adaptation t = CatalogRecords.byKey(DataQualityUserService.this.dataset, CatalogPaths.DQ_RULE_TEMPLATE, code);
					if (t != null)
					{
						created[0] += DQAutomation.applyTemplate(pContext, DataQualityUserService.this.dataset, t, false);
					}
				}
			}
		});
		this.lines.add(r.hasFailed() ? this.t("dq.svc.failed", r.getExceptionFullMessage(this.locale))
			: this.t("dq.svc.applied", Integer.valueOf(created[0])));
	}

	@Override
	public void validate(final UserServiceValidateContext<TableViewEntitySelection> pContext)
	{
		// nothing to validate
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}
}
