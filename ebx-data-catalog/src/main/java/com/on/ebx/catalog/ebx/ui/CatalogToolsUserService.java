package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogRecords;
import com.on.ebx.catalog.ebx.LineageInference;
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
 * 2026-11-26: catalog tools that go beyond what scanners report. Assets: suggest the lineage no scanner reported. Lineage edges:
 * confirm or reject a suggested edge. Sources: the classification as a Snowflake or Databricks policy script to download.
 */
public final class CatalogToolsUserService implements UserService<TableViewEntitySelection>
{
	private Adaptation dataset;
	private Path table;
	private final List<String> keys = new ArrayList<String>();
	/** Records one opening of the service acts on, as bulk governance (2026-12-01: a "select all" used to be read whole at every request). */
	static final int MAX_SELECTED = 250;
	/** The selection holds more than {@link #MAX_SELECTED} records: nothing is offered but the message. */
	private boolean tooMany;
	/** The table of the selection, for its label in the reader's language. */
	private com.orchestranetworks.schema.SchemaNode tableNode;
	private final List<String> lines = new ArrayList<String>();
	private final List<String[]> links = new ArrayList<String[]>();

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
		this.table = pContext.getEntitySelection().getTable().getTablePath();
		this.tableNode = pContext.getEntitySelection().getTable().getTableNode();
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
		pDisplay.setTitle(this.t("tools.title"));
		final List<com.orchestranetworks.ui.UIButtonSpec> buttons = new ArrayList<com.orchestranetworks.ui.UIButtonSpec>();
		if (this.table.equals(CatalogPaths.ASSET))
		{
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.lineage"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.suggest(pCtx);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.gate"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.gate(pCtx);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.push"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.push(pCtx);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.profile"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.profileValues(pCtx);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.certify"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.certify(pCtx, true);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.uncertify"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.certify(pCtx, false);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.approveOnb"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.onboard(pCtx, true);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.rejectOnb"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.onboard(pCtx, false);
					return null;
				}
			}));
		}
		if (this.table.equals(CatalogPaths.LINEAGE_EDGE))
		{
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.confirm"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.review(pCtx, true);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.reject"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.review(pCtx, false);
					return null;
				}
			}));
		}
		if (this.table.equals(CatalogPaths.SOURCE))
		{
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.policies"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.policies();
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.push"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.push(pCtx);
					return null;
				}
			}));
		}
		if (this.table.equals(CatalogPaths.METADATA_PUSH))
		{
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.approve"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.decide(pCtx, true);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.reject"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.decide(pCtx, false);
					return null;
				}
			}));
			// 2026-11-30: applying on the platform comes with the Connectors module, not in this release
		}
		if (this.table.equals(CatalogPaths.STRUCTURE_CHANGE))
		{
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.approve"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.decideStructure(pCtx, true);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.reject"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.decideStructure(pCtx, false);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.deliver"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.deliverStructure(pCtx);
					return null;
				}
			}));
			buttons.add(pDisplay.newActionButton(this.t("tools.btn.artifacts"), new UserServiceEvent()
			{
				@Override
				public UserServiceEventOutcome processEvent(final UserServiceEventContext pCtx)
				{
					CatalogToolsUserService.this.structureArtifacts();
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
				CatalogToolsUserService.this.write(pWriter);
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
		pWriter.add("<p>" + FormHtml.esc(this.t("dq.svc.selectedIn", Integer.valueOf(this.keys.size()), this.tableLabel())) + "</p><ul style='color:#4b5563;line-height:1.6'>");
		if (this.table.equals(CatalogPaths.ASSET))
		{
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.lineage")) + "</li>");
		}
		if (this.table.equals(CatalogPaths.LINEAGE_EDGE))
		{
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.review")) + "</li>");
		}
		if (this.table.equals(CatalogPaths.SOURCE))
		{
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.policies")) + "</li>");
		}
		if (this.table.equals(CatalogPaths.ASSET))
		{
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.gate")) + "</li>");
		}
		if (this.table.equals(CatalogPaths.ASSET) || this.table.equals(CatalogPaths.SOURCE))
		{
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.push")) + "</li>");
		}
		if (this.table.equals(CatalogPaths.ASSET))
		{
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.profile")) + "</li>");
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.certify")) + "</li>");
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.onboarding")) + "</li>");
		}
		if (this.table.equals(CatalogPaths.METADATA_PUSH))
		{
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.decide")) + "</li>");
		}
		if (this.table.equals(CatalogPaths.STRUCTURE_CHANGE))
		{
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.structureDecide")) + "</li>");
			pWriter.add("<li>" + FormHtml.esc(this.t("tools.help.structureDeliver")) + "</li>");
		}
		pWriter.add("</ul>");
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

	private void suggest(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		for (final String key : this.keys)
		{
			final int[] made = new int[1];
			final ProcedureResult r = ProgrammaticService.createForSession(pCtx.getSession(), this.dataset.getHome()).execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					final Adaptation asset = CatalogRecords.byKey(CatalogToolsUserService.this.dataset, CatalogPaths.ASSET, key);
					if (asset != null)
					{
						made[0] = LineageInference.suggest(pContext, CatalogToolsUserService.this.dataset, asset);
					}
				}
			});
			final Adaptation asset = CatalogRecords.byKey(this.dataset, CatalogPaths.ASSET, key);
			final String name = asset == null ? key : asset.getString(CatalogPaths.Asset.QUALIFIED_NAME);
			this.lines.add(name + ": " + (r.hasFailed() ? this.t("tools.failedParen", r.getExceptionFullMessage(this.locale))
				: this.t(made[0] >= LineageInference.MAX_PER_ASSET ? "tools.suggestedLimit" : "tools.suggested", Integer.valueOf(made[0]))));
		}
	}

	private void review(final UserServiceEventContext pCtx, final boolean pConfirm)
	{
		this.lines.clear();
		this.links.clear();
		final int[] done = new int[2];
		final ProcedureResult r = ProgrammaticService.createForSession(pCtx.getSession(), this.dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				for (final String key : CatalogToolsUserService.this.keys)
				{
					final Adaptation edge = CatalogRecords.byKey(CatalogToolsUserService.this.dataset, CatalogPaths.LINEAGE_EDGE, key);
					if (edge == null || !"INFERRED".equals(edge.getString(CatalogPaths.LineageEdge.ORIGIN)))
					{
						done[1]++;
						continue;
					}
					LineageInference.review(pContext, edge, pConfirm);
					done[0]++;
				}
			}
		});
		this.lines.add(r.hasFailed() ? this.t("dq.svc.failed", r.getExceptionFullMessage(this.locale))
			: this.t(pConfirm ? "tools.confirmed" : "tools.rejected", Integer.valueOf(done[0])) + (done[1] == 0 ? "" : " " + this.t("tools.skipped", Integer.valueOf(done[1]))));
	}

	private void policies()
	{
		this.lines.clear();
		this.links.clear();
		for (final String key : this.keys)
		{
			this.links.add(new String[] { this.t("tools.policiesOf", key), CatalogToolsUserService.policiesSql(key) });
		}
		this.lines.add(this.t("tools.policiesRole"));
	}

	/** The address of the policies of a source as SQL, under the module's context, the id of the source encoded as a path segment. */
	static String policiesSql(final String pSourceId)
	{
		return com.on.ebx.catalog.core.ContextPaths.catalog() + "rest/v1/policies/sources/" + DataQualityPane.urlValue(pSourceId) + ".sql";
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

	/** Runs one procedure per selected record and collects one line each. */
	private interface PerRecord
	{
		String run(ProcedureContext pContext, Adaptation pRecord) throws Exception;
	}

	private void each(final UserServiceEventContext pCtx, final PerRecord pBody)
	{
		this.lines.clear();
		this.links.clear();
		for (final String key : this.keys)
		{
			final String[] line = new String[1];
			final ProcedureResult r = ProgrammaticService.createForSession(pCtx.getSession(), this.dataset.getHome()).execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					final Adaptation rec = CatalogRecords.byKey(CatalogToolsUserService.this.dataset, CatalogToolsUserService.this.table, key);
					line[0] = rec == null ? key + ": " + CatalogToolsUserService.this.t("dq.svc.notFound") : pBody.run(pContext, rec);
				}
			});
			this.lines.add(r.hasFailed() ? key + ": " + this.t("tools.failedParen", r.getExceptionFullMessage(this.locale)) : line[0]);
		}
	}

	/**
	 * What a pipeline would hear now, read and nothing else. 2026-12-01: the button used to make a real check ({@code PipelineGate.check}):
	 * a row in the log of checks, the asset stamped and, on a block, an alert to the owners and the automation rules fired, for a
	 * question a steward asks from a screen. It now evaluates ({@code PipelineGate.evaluate}); only a pipeline's own call is recorded.
	 */
	private void gate(final UserServiceEventContext pCtx)
	{
		this.lines.clear();
		this.links.clear();
		for (final String key : this.keys)
		{
			final Adaptation asset = CatalogRecords.byKey(this.dataset, CatalogPaths.ASSET, key);
			if (asset == null)
			{
				this.lines.add(key + ": " + this.t("dq.svc.notFound"));
				continue;
			}
			final com.on.ebx.catalog.ebx.PipelineGate.Verdict v = com.on.ebx.catalog.ebx.PipelineGate.evaluate(this.dataset, asset, this.locale, pCtx.getSession());
			final String verdict = "BLOCK".equals(v.verdict) ? this.t("dq.gate.blocksNow") : "WARN".equals(v.verdict) ? this.t("dq.gate.passesWarn") : this.t("dq.gate.passes");
			final String mode = "BLOCK".equals(v.mode) ? this.t("dq.gate.block") : "WARN".equals(v.mode) ? this.t("dq.gate.warn") : this.t("dq.gate.off");
			this.lines.add(asset.getString(CatalogPaths.Asset.QUALIFIED_NAME) + ": " + this.t("tools.gate.read", verdict, mode)
				+ (v.reasons.isEmpty() && v.reasonsNotVisible == 0 ? " " + this.t("tools.healthy") : " " + String.join(" ", v.reasons))
				+ (v.reasonsNotVisible > 0 ? " " + this.t("dq.gate.reasonsHidden", Integer.valueOf(v.reasonsNotVisible)) : ""));
		}
	}

	private void push(final UserServiceEventContext pCtx)
	{
		final String user = pCtx.getSession().getUserReference() == null ? null : pCtx.getSession().getUserReference().getUserId();
		this.each(pCtx, (ctx, rec) -> {
			final boolean isAsset = this.table.equals(CatalogPaths.ASSET);
			final Adaptation source = isAsset ? CatalogRecords.byKey(this.dataset, CatalogPaths.SOURCE, rec.getString(CatalogPaths.Asset.SOURCE)) : rec;
			if (source == null)
			{
				return rec.getOccurrencePrimaryKey().format() + ": " + this.t("tools.noSource");
			}
			final Adaptation push = com.on.ebx.catalog.ebx.MetadataPushes.prepare(ctx, this.dataset, source, isAsset ? rec : null,
				java.util.Arrays.asList("DESCRIPTIONS", "ACCESS"), null, "MANUAL", null, user);
			return this.t("tools.prepared", push.getOccurrencePrimaryKey().format(), push.get(CatalogPaths.MetadataPush.STATEMENTS));
		});
	}

	private void decide(final UserServiceEventContext pCtx, final boolean pApprove)
	{
		final String user = pCtx.getSession().getUserReference() == null ? null : pCtx.getSession().getUserReference().getUserId();
		this.each(pCtx, (ctx, push) -> com.on.ebx.catalog.ebx.MetadataPushes.decide(ctx, push, pApprove, user));
	}

	private void decideStructure(final UserServiceEventContext pCtx, final boolean pApprove)
	{
		final String user = this.user(pCtx);
		this.each(pCtx, (ctx, change) -> com.on.ebx.catalog.ebx.StructureChanges.decide(ctx, change, pApprove, user));
	}

	private void deliverStructure(final UserServiceEventContext pCtx)
	{
		final String user = this.user(pCtx);
		this.each(pCtx, (ctx, change) -> com.on.ebx.catalog.ebx.StructureChanges.deliver(ctx, change, user));
	}

	/** Links to the DDL, the dbt schema and the ODCS contract of each selected change (2026-12-03). */
	private void structureArtifacts()
	{
		this.lines.clear();
		this.links.clear();
		for (final String key : this.keys)
		{
			for (final String[] a : CatalogToolsUserService.structureLinks(key))
			{
				this.links.add(new String[] { this.t(a[0], key), a[1] });
			}
		}
		this.lines.add(this.t("tools.structureArtifacts"));
	}

	/** {bundle key, address} of the three files of a change, under the module's context. */
	static String[][] structureLinks(final String pChangeId)
	{
		final String base = com.on.ebx.catalog.core.ContextPaths.catalog() + "rest/v1/structures/" + DataQualityPane.urlValue(pChangeId);
		return new String[][] { { "tools.structure.ddl", base + ".sql" }, { "tools.structure.dbt", base + ".dbt.yml" }, { "tools.structure.odcs", base + ".odcs.yaml" } };
	}

	private String user(final UserServiceEventContext pCtx)
	{
		return pCtx.getSession().getUserReference() == null ? null : pCtx.getSession().getUserReference().getUserId();
	}

	private void profileValues(final UserServiceEventContext pCtx)
	{
		this.each(pCtx, (ctx, asset) -> {
			final int n = com.on.ebx.catalog.ebx.CatalogCuration.profileValues(ctx, this.dataset, asset);
			return asset.getString(CatalogPaths.Asset.QUALIFIED_NAME) + ": " + (n == -2 ? this.t("tools.notReadable") : n < 0 ? this.t("tools.notLocal") : this.t("tools.profiled", Integer.valueOf(n)));
		});
	}

	private void certify(final UserServiceEventContext pCtx, final boolean pOn)
	{
		final String user = this.user(pCtx);
		this.each(pCtx, (ctx, asset) -> {
			if (pOn)
			{
				final java.util.Calendar until = java.util.Calendar.getInstance();
				until.add(java.util.Calendar.MONTH, 12);
				com.on.ebx.catalog.ebx.CatalogCuration.certify(ctx, asset, user, until.getTime(), null);
				return asset.getString(CatalogPaths.Asset.QUALIFIED_NAME) + ": " + this.t("tools.certified", user,
					java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, this.locale).format(until.getTime()));
			}
			com.on.ebx.catalog.ebx.CatalogCuration.uncertify(ctx, asset);
			return asset.getString(CatalogPaths.Asset.QUALIFIED_NAME) + ": " + this.t("tools.uncertified");
		});
	}

	private void onboard(final UserServiceEventContext pCtx, final boolean pApprove)
	{
		final String user = this.user(pCtx);
		this.each(pCtx, (ctx, asset) -> {
			final com.on.ebx.catalog.ebx.CatalogCuration.Onboarding done = com.on.ebx.catalog.ebx.CatalogCuration.decideApproval(ctx, asset, pApprove, user);
			final String name = asset.getString(CatalogPaths.Asset.QUALIFIED_NAME);
			return name + ": " + (done == com.on.ebx.catalog.ebx.CatalogCuration.Onboarding.APPROVED ? this.t("tools.onboarding.approved")
				: done == com.on.ebx.catalog.ebx.CatalogCuration.Onboarding.REJECTED ? this.t("tools.onboarding.rejected") : this.t("tools.onboarding.notWaiting"));
		});
	}

}
