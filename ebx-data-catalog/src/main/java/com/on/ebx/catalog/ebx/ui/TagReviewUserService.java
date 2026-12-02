package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogJobs;
import com.on.ebx.catalog.ebx.GlossaryMatching;
import com.on.ebx.catalog.ebx.GlossaryReviews;
import com.on.ebx.catalog.ebx.LlmTagging;
import com.on.ebx.catalog.ebx.TagReviews;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.interactions.InteractionHelper;
import com.orchestranetworks.interactions.SessionInteraction;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.UIButtonSpecNavigation;
import com.orchestranetworks.ui.UIButtonSpecSubmit;
import com.orchestranetworks.ui.selection.RecordEntitySelection;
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
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * The tag review of one asset (lot 14): the suggestions of its columns waiting for a decision, the
 * tags in place (accepted or applied automatically) and the rejected ones, in one page. The reviewer
 * ticks rows — all pending, the strong ones (80 % and more) or one by one — adds a comment and
 * accepts or rejects them in one transaction ({@link TagReviews#decide}): accepting applies the tag,
 * rejecting a tag in place takes it back, accepting a rejected one applies it after all. The form is
 * plain HTML posted back through the service's hidden submit button, like the marketplace.
 */
public final class TagReviewUserService implements UserService<RecordEntitySelection>
{
	static final int STRONG_CONFIDENCE = 80;

	Adaptation dataset;
	PrimaryKey assetKey;
	Locale locale = Locale.ENGLISH;
	String notice;
	String noticeKind = "ok";

	// lot 19: the language model on demand — its answer stays here between the preview and the decisions
	static final long SAMPLE_WAIT_MS = 180000L;
	static final int SAMPLE_POLL_MS = 3000;
	LlmTagging.Report llmReport;
	List<LlmRow> llmRows;
	String llmToken;
	String sampleInstance;
	/** The session of the last rendering: the sample buttons are drawn only when it may launch the sample workflow (rule of 2026-10-14). */
	Session reader;
	long sampleSince;
	boolean sampleAllColumns;
	boolean sampleRulesOnly;
	List<String> ruleOutcomes;
	com.on.ebx.catalog.ebx.SemanticClassification.Report semanticReport;
	String semanticToken;
	// audit D-24: the model passes run as background jobs; the page polls (LLM_WAIT) until they end, or cancels them
	String llmJob;
	boolean llmJobSampleLate;
	String semanticJob;
	static final int JOB_POLL_MS = 2000;

	/** One proposal of the model and where it stands on the column. */
	static final class LlmRow
	{
		final LlmTagging.Proposal proposal;
		final String state;
		final int rejectedConfidence;

		LlmRow(final LlmTagging.Proposal pProposal, final String pState, final int pRejectedConfidence)
		{
			this.proposal = pProposal;
			this.state = pState;
			this.rejectedConfidence = pRejectedConfidence;
		}
	}

	/**
	 * The EBX UI URL opening this service on an asset (linked from the Columns tab of the asset): the
	 * form EBX itself redirects the legacy {@code /ebx/?branch=…&xpath=…&service=…} URL to.
	 */
	static String uri(final Adaptation pAsset)
	{
		return MarketplaceUserService.EBX_UI_BASE_URI + "ui-node/data/" + MarketplaceUserService.pathSegment(pAsset.getHome().getKey().format()) + "/"
			+ MarketplaceUserService.pathSegment(pAsset.getContainer().getAdaptationName().getStringName()) + CatalogPaths.ASSET.format()
			// the predicate keeps its slash: EBX rejects "predicate=.%2Fid%3D1" ("an error prevented some elements from loading") and accepts "./id%3D1"
			+ "?predicate=" + MarketplaceUserService.queryValue(FormHtml.predicate(pAsset)).replace("%2F", "/") + "&service=" + TagReviewServiceDeclaration.SERVICE_NAME
			+ "&serviceMode=RECORD";
	}

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<RecordEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		final Adaptation record = pContext.getEntitySelection().getRecord();
		this.dataset = pContext.getEntitySelection().getDataset();
		this.assetKey = record == null ? null : record.getOccurrencePrimaryKey();
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<RecordEntitySelection> pContext, final UserServiceDisplayConfigurator pConfigurator)
	{
		this.locale = pContext.getSession().getLocale();
		final Adaptation asset = this.asset();
		// Done appears once nothing is left to decide; setupDisplay runs again after every decision
		if (asset == null || TagReviews.pendingCount(this.dataset, asset) == 0)
		{
			TagReviewUserService.completeInteraction(pContext.getSession());
		}
		pConfigurator.setTitle(this.message("review.title", asset == null ? "" : TagReviews.label(asset)));
		final UIButtonSpecSubmit submit = pConfigurator.newSubmitButton(this.message("review.accept"), new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				TagReviewUserService.this.decide(pEventContext);
				return null;
			}
		});
		submit.setId("ftrvSubmit");
		final UIButtonSpecNavigation close = pConfigurator.newCloseButton();
		close.setAskBeforeLeavingModifiedForm(false);
		pConfigurator.setLeftButtons(submit);
		pConfigurator.setRightButtons(close);
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext)); // audit D-26: the colours of the perspective that displays the screen
				// second pass of 2026-10-14: the review shows what its reviewer may see (suggestions, columns, fields), work item included
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPaneContext.getSession()))
				{
					TagReviewUserService.this.write(pWriter, pPaneContext.getSession());
				}
			}
		});
	}

	/**
	 * Opened by the CatalogTagReview user task, the review is a custom service: unlike EBX's default service, the
	 * work item shows its Accept button (Done) only once the interaction is complete. The review completes it when no
	 * suggestion of the asset is pending any more; EBX cannot take a completion back, Later stays available meanwhile.
	 */
	static void completeInteraction(final Session pSession)
	{
		try
		{
			final SessionInteraction interaction = pSession == null ? null : pSession.getInteraction(true);
			if (interaction != null && !interaction.isComplete())
			{
				interaction.complete(new InteractionHelper.ParametersMap());
			}
		}
		catch (final Exception ex)
		{
			// read-only context or interaction gone: Done stays hidden until the next request
		}
	}

	Adaptation asset()
	{
		// second pass of 2026-10-14: inside the pane (FieldAccess installed) an asset the reviewer may not read is not reviewed here
		return this.dataset == null || this.assetKey == null ? null : FormHtml.lookup(this.dataset, CatalogPaths.ASSET, this.assetKey.format());
	}

	String message(final String pKey, final Object... pArgs)
	{
		return Messages.get(TagReviewUserService.class, this.locale, pKey, pArgs);
	}

	// ------------------------------------------------------------------ the decision (form posted back)

	void decide(final UserServiceEventContext pContext)
	{
		final String action = MarketplaceUserService.param(pContext, "ftrvAction");
		if (action.startsWith("LLM_"))
		{
			this.decideModel(pContext, action);
			return;
		}
		final String comment = MarketplaceUserService.param(pContext, "ftrvComment");
		final List<String> ids = new ArrayList<String>();
		final List<String> termIds = new ArrayList<String>();
		for (final String id : MarketplaceUserService.param(pContext, "ftrvIds").split(","))
		{
			if (id.trim().startsWith("T:")) termIds.add(id.trim().substring(2));
			else if (!id.trim().isEmpty()) ids.add(TagReviewUserService.fromFormId(id.trim()));
		}
		final String status = "ACCEPT".equals(action) ? "ACCEPTED" : "REJECT".equals(action) ? "REJECTED" : null;
		if (ids.isEmpty() && termIds.isEmpty() || status == null || this.dataset == null)
		{
			this.noticeKind = "warn";
			this.notice = this.message("review.nothingSelected");
			return;
		}
		final Adaptation catalog = this.dataset;
		final int[] counts = new int[3];
		// audit D-09 (tables): only the suggestions of this asset; its reviewer without STEWARD decides them through the module
		final Adaptation reviewed = this.asset();
		final boolean asReviewer = TagReviews.writesAsReviewer(reviewed, pContext.getSession());
		final List<String> tagIds = TagReviews.ofAsset(catalog, CatalogPaths.TAG_SUGGESTION, CatalogPaths.TagSuggestion.COLUMN, ids, reviewed);
		final List<String> ofTerms = termIds.isEmpty() ? termIds : TagReviews.ofAsset(catalog, CatalogPaths.TERM_SUGGESTION, CatalogPaths.TermSuggestion.COLUMN, termIds, reviewed);
		// second pass of 2026-10-14: the decision runs with all privileges for a reviewer: only what they may read is decided
		try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pContext.getSession()))
		{
			tagIds.retainAll(GlossaryReviewUserService.visibleIds(catalog, CatalogPaths.TAG_SUGGESTION, CatalogPaths.TagSuggestion.COLUMN, tagIds));
			ofTerms.retainAll(GlossaryReviewUserService.visibleIds(catalog, CatalogPaths.TERM_SUGGESTION, CatalogPaths.TermSuggestion.COLUMN, ofTerms));
		}
		final ProcedureResult result = ProgrammaticService.createForSession(pContext.getSession(), catalog.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(asReviewer);
				final int[] c = TagReviews.decide(pProcedure, catalog, tagIds, status, comment);
				// 2026-09-30: the glossary terms of the asset's columns are decided in the same transaction
				final int[] t = ofTerms.isEmpty() ? new int[3] : GlossaryReviews.decide(pProcedure, catalog, ofTerms, status, comment);
				counts[0] = c[0] + t[0];
				counts[1] = c[1] + t[1];
				counts[2] = t[2];
			}
		});
		if (result.hasFailed())
		{
			this.noticeKind = "warn";
			this.notice = this.message("review.failed", result.getExceptionFullMessage(this.locale));
			return;
		}
		this.noticeKind = "ok";
		this.notice = this.message("review.done." + status, Integer.valueOf(counts[0])) + (counts[1] > 0 ? " " + this.message("review.unchanged", Integer.valueOf(counts[1])) : "")
			+ (counts[2] > 0 ? " " + this.message("review.terms.oneTerm", Integer.valueOf(counts[2])) : "");
	}

	// ------------------------------------------------------------------ the language model on demand (lot 19)

	void decideModel(final UserServiceEventContext pContext, final String pAction)
	{
		final Session session = pContext.getSession();
		final Adaptation asset = this.asset();
		if (asset == null)
		{
			return;
		}
		if ("LLM_DISCARD".equals(pAction))
		{
			this.clearModel();
			this.notice = null;
			return;
		}
		if ("LLM_DECIDE".equals(pAction))
		{
			this.saveModel(pContext);
			return;
		}
		if (!TagReviews.canAskModel(asset, session))
		{
			this.warn(this.message("review.llm.notAllowed"));
			return;
		}
		if ("LLM_CANCEL".equals(pAction))
		{
			this.cancelJobs(session);
			return;
		}
		if ("LLM_WAIT".equals(pAction) && (this.llmJob != null || this.semanticJob != null))
		{
			this.collectJobs(session);
			return;
		}
		if ("LLM_SEMANTIC".equals(pAction))
		{
			if (this.semanticJob != null || this.llmJob != null) return;
			this.semanticReport = null;
			this.semanticToken = null;
			final CatalogJobs.Job job = this.start(session, CatalogJobs.Kind.SEMANTIC, asset, () -> com.on.ebx.catalog.ebx.SemanticClassification.preview(session, asset));
			if (job != null)
			{
				this.semanticJob = job.id;
			}
			return;
		}
		if (pAction.startsWith("LLM_SEMANTIC_APPLY_"))
		{
			if(this.semanticReport==null||this.semanticToken==null||!this.semanticToken.equals(MarketplaceUserService.param(pContext,"semanticToken"))) {
				this.warn(this.message("review.semantic.expired"));return;
			}
			try {
				final boolean all="LLM_SEMANTIC_APPLY_ALL".equals(pAction);
				final int index=all?-1:Integer.parseInt(pAction.substring("LLM_SEMANTIC_APPLY_".length()));
				final com.on.ebx.catalog.ebx.SemanticClassification.Report report=this.semanticReport;
				if(!all&&(index<0||index>=report.items.size()))return;
				final List<Integer> selected=new ArrayList<Integer>();
				for(int n=0;n<report.items.size();n++)if((all||n==index)&&semanticApplicable(report.items.get(n)))selected.add(Integer.valueOf(n));
				if(selected.isEmpty()){this.warn(this.message("review.semantic.noneLeft"));return;}
				final boolean asReviewer=TagReviews.writesAsReviewer(asset,session); // audit D-09 (tables)
				ProcedureResult result=ProgrammaticService.createForSession(session,asset.getHome()).execute(new Procedure(){
					@Override public void execute(ProcedureContext context)throws Exception {
						context.setAllPrivileges(asReviewer);
						for(Integer n:selected)com.on.ebx.catalog.ebx.SemanticClassification.apply(context,asset,report,n.intValue());
					}
				});
				if(result.hasFailed()){this.warn(this.message("review.semantic.notSaved"));return;}
				for(Integer n:selected)report.items.get(n.intValue()).outcome="Saved";
				this.noticeKind="ok";this.notice=this.message("review.semantic.saved",Integer.valueOf(selected.size()));
			} catch(Exception error){this.warn(this.message("review.semantic.applyFailed"));}
			return;
		}
		if ("LLM_METADATA_RULES".equals(pAction))
		{
			if(this.sampleInstance!=null)return;
			final List<String> outcomes=new ArrayList<String>();
			final boolean asReviewer=TagReviews.writesAsReviewer(asset,session); // audit D-09 (tables)
			ProcedureResult result=ProgrammaticService.createForSession(session,asset.getHome()).execute(new Procedure(){
				@Override public void execute(ProcedureContext context)throws Exception {
					context.setAllPrivileges(asReviewer);
					outcomes.addAll(com.on.ebx.catalog.ebx.RuleClassification.run(context,asset));
				}
			});
			if(result.hasFailed()){this.ruleOutcomes=null;this.warn(this.message("review.metadataRules.failed"));return;}
			this.ruleOutcomes=outcomes;this.noticeKind="ok";this.notice=this.message("review.metadataRules.done");
			return;
		}
		if ("LLM_ASK".equals(pAction) || "LLM_RULES".equals(pAction))
		{
			if (this.sampleInstance != null) return;
			this.sampleRulesOnly = "LLM_RULES".equals(pAction);
			final boolean all = "ALL".equals(MarketplaceUserService.param(pContext, "ftrvLlmScope"));
			if (this.sampleRulesOnly || "true".equals(MarketplaceUserService.param(pContext, "ftrvLlmResample")))
			{
				try
				{
					this.sampleInstance = TagReviews.launchSample(session, asset).format();
					this.sampleSince = System.currentTimeMillis();
					this.sampleAllColumns = all;
					this.clearModel();
					this.noticeKind = "ok";
					this.notice = this.message(this.sampleRulesOnly ? "review.rules.sampling" : "review.llm.sampling");
				}
				catch (final Exception ex)
				{
					this.warn(this.message("review.llm.sampleFailed", ex.getMessage() == null ? ex.toString() : ex.getMessage()));
				}
				return;
			}
			this.ask(session, asset, all, false);
			return;
		}
		if ("LLM_WAIT".equals(pAction) && this.sampleInstance != null)
		{
			final boolean running = TagReviews.running(asset.getHome().getRepository(), session, this.sampleInstance);
			final boolean late = System.currentTimeMillis() - this.sampleSince > TagReviewUserService.SAMPLE_WAIT_MS;
			if (running && !late)
			{
				return; // the page polls again
			}
			this.sampleInstance = null;
			LlmTagging.releaseAutomatic(asset.getOccurrencePrimaryKey().format());
			if (this.sampleRulesOnly)
			{
				this.noticeKind = "warn";
				this.notice = this.message(running ? "review.rules.running" : "review.rules.finished");
				return;
			}
			this.ask(session, asset, this.sampleAllColumns, running);
		}
	}

	void ask(final Session pSession, final Adaptation pAsset, final boolean pAllColumns, final boolean pSampleLate)
	{
		final String unavailable = LlmTagging.unavailable(pAsset.getHome().getRepository(), pSession);
		if (unavailable != null)
		{
			this.warn(this.message("review.llm.unavailable", unavailable));
			return;
		}
		if (this.llmJob != null || this.semanticJob != null)
		{
			return;
		}
		// audit D-24: the model calls run in the background; the page polls the job and shows its progress
		final com.orchestranetworks.instance.Repository repository = pAsset.getHome().getRepository();
		final String assetId = pAsset.getOccurrencePrimaryKey().format();
		this.clearModel();
		final CatalogJobs.Job job = this.start(pSession, CatalogJobs.Kind.TAGGING, pAsset, () -> LlmTagging.preview(repository, pSession, assetId, pAllColumns));
		if (job != null)
		{
			this.llmJob = job.id;
			this.llmJobSampleLate = pSampleLate;
		}
	}

	/** Starts a model job for this asset (the rights were checked at the click); null with a notice when it cannot start. */
	CatalogJobs.Job start(final Session pSession, final CatalogJobs.Kind pKind, final Adaptation pAsset, final java.util.concurrent.Callable<?> pWork)
	{
		try
		{
			final CatalogJobs.Job job = CatalogJobs.submit(pSession, pKind, pAsset.getOccurrencePrimaryKey().format(), pWork);
			if (job == null)
			{
				this.warn(this.message("review.llm.notAllowed"));
				return null;
			}
			this.noticeKind = "ok";
			this.notice = this.message("review.job.started");
			return job;
		}
		catch (final IllegalStateException ex)
		{
			this.warn(this.message("review.job.tooMany"));
			return null;
		}
	}

	/** One poll: a job still waiting or running keeps the page polling; a finished one brings its result, its error or its cancel. */
	void collectJobs(final Session pSession)
	{
		if (this.llmJob != null)
		{
			final CatalogJobs.Job job = CatalogJobs.find(pSession, this.llmJob);
			if (job == null || job.state().isFinished())
			{
				this.llmJob = null;
				if (this.finished(job) && job.result() instanceof LlmTagging.Report)
				{
					this.showModel((LlmTagging.Report) job.result(), this.llmJobSampleLate);
				}
			}
		}
		if (this.semanticJob != null)
		{
			final CatalogJobs.Job job = CatalogJobs.find(pSession, this.semanticJob);
			if (job == null || job.state().isFinished())
			{
				this.semanticJob = null;
				if (this.finished(job) && job.result() instanceof com.on.ebx.catalog.ebx.SemanticClassification.Report)
				{
					this.semanticReport = (com.on.ebx.catalog.ebx.SemanticClassification.Report) job.result();
					this.semanticToken = UUID.randomUUID().toString();
					this.noticeKind = "ok";
					this.notice = this.message("review.semantic.ready");
				}
			}
		}
	}

	/** True for a job done; otherwise the notice says why there is no result. */
	boolean finished(final CatalogJobs.Job pJob)
	{
		if (pJob == null)
		{
			this.warn(this.message("review.job.gone"));
			return false;
		}
		// wave 10: a job read back after a restart has no result: interrupted, or done but its proposals were in memory only
		if (pJob.state() == CatalogJobs.State.INTERRUPTED)
		{
			this.warn(this.message("review.job.interrupted"));
			return false;
		}
		if (pJob.restored && pJob.state() == CatalogJobs.State.DONE)
		{
			this.warn(this.message("review.job.restored"));
			return false;
		}
		if (pJob.state() == CatalogJobs.State.CANCELLED)
		{
			this.noticeKind = "warn";
			this.notice = this.message("review.job.cancelled");
			return false;
		}
		if (pJob.state() == CatalogJobs.State.FAILED)
		{
			this.warn(this.message(pJob.kind == CatalogJobs.Kind.SEMANTIC ? "review.semantic.failed" : "review.job.failed", String.valueOf(pJob.error())));
			return false;
		}
		return true;
	}

	void cancelJobs(final Session pSession)
	{
		for (final String id : new String[] { this.llmJob, this.semanticJob })
		{
			CatalogJobs.cancel(id == null ? null : CatalogJobs.find(pSession, id));
		}
		this.noticeKind = "warn";
		this.notice = this.message("review.job.cancelling");
	}

	/** The proposals of a finished tagging job, ready for the decisions. */
	void showModel(final LlmTagging.Report report, final boolean pSampleLate)
	{
		final List<LlmRow> rows = new ArrayList<LlmRow>();
		for (final LlmTagging.Proposal p : report.items)
		{
			final String[] state = TagReviews.proposalState(this.dataset, p.columnId, p.tag, p.confidence, report.minConfidence);
			rows.add(new LlmRow(p, state[0], Integer.parseInt(state[1])));
		}
		Collections.sort(rows, new Comparator<LlmRow>()
		{
			@Override
			public int compare(final LlmRow pA, final LlmRow pB)
			{
				final int byColumn = String.valueOf(pA.proposal.columnName).compareToIgnoreCase(String.valueOf(pB.proposal.columnName));
				return byColumn != 0 ? byColumn : pB.proposal.confidence - pA.proposal.confidence;
			}
		});
		this.llmReport = report;
		this.llmRows = rows;
		this.llmToken = UUID.randomUUID().toString();
		final String late = pSampleLate ? " " + this.message("review.llm.sampleLate") : "";
		if (!report.errors.isEmpty())
		{
			this.warn(this.message("review.llm.errors", String.join(" | ", report.errors)) + late);
			return;
		}
		this.noticeKind = pSampleLate ? "warn" : "ok";
		this.notice = this.message("review.llm.asked", Integer.valueOf(rows.size()), Integer.valueOf(report.columnsSent)) + late;
	}

	void saveModel(final UserServiceEventContext pContext)
	{
		final List<LlmRow> rows = this.llmRows;
		if (rows == null || this.llmToken == null || !this.llmToken.equals(MarketplaceUserService.param(pContext, "ftrvLlmToken")))
		{
			this.warn(this.message("review.llm.expired"));
			return;
		}
		final List<TagReviews.Choice> choices = new ArrayList<TagReviews.Choice>();
		for (final String part : MarketplaceUserService.param(pContext, "ftrvLlmChoices").split(";"))
		{
			final int colon = part.indexOf(':');
			if (colon <= 0) continue;
			final String choice = part.substring(colon + 1).trim();
			final int index;
			try
			{
				index = Integer.parseInt(part.substring(0, colon).trim());
			}
			catch (final NumberFormatException ex)
			{
				continue;
			}
			if (index < 0 || index >= rows.size() || !("ACCEPT".equals(choice) || "REVIEW".equals(choice) || "REJECT".equals(choice) || "REMOVE".equals(choice))) continue;
			final LlmTagging.Proposal p = rows.get(index).proposal;
			choices.add(new TagReviews.Choice(p.columnId, p.tag, choice, p.confidence, p.evidence));
		}
		if (choices.isEmpty())
		{
			this.warn(this.message("review.llm.nothingChosen"));
			return;
		}
		final Adaptation catalog = this.dataset;
		final String comment = MarketplaceUserService.param(pContext, "ftrvLlmComment");
		final int[] counts = new int[5];
		// audit D-09 (tables): the proposals were made for this asset after canAskModel; its reviewer without STEWARD saves them through the module
		final boolean asReviewer = TagReviews.writesAsReviewer(this.asset(), pContext.getSession());
		final ProcedureResult result = ProgrammaticService.createForSession(pContext.getSession(), catalog.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(asReviewer);
				final int[] c = TagReviews.decideProposals(pProcedure, catalog, choices, comment);
				System.arraycopy(c, 0, counts, 0, 5);
			}
		});
		if (result.hasFailed())
		{
			this.warn(this.message("review.failed", result.getExceptionFullMessage(this.locale)));
			return;
		}
		this.clearModel();
		this.noticeKind = "ok";
		this.notice = this.message("review.llm.saved", Integer.valueOf(counts[0]), Integer.valueOf(counts[1]), Integer.valueOf(counts[2]), Integer.valueOf(counts[3]), Integer.valueOf(counts[4]));
	}

	void clearModel()
	{
		this.llmReport = null;
		this.llmRows = null;
		this.llmToken = null;
	}

	void warn(final String pMessage)
	{
		this.noticeKind = "warn";
		this.notice = pMessage;
	}

	void writeModel(final UserServicePaneWriter pWriter, final Session pSession, final Adaptation pAsset, final Map<String, Adaptation> pTags)
	{
		// wave 12: no connector chosen still asks the default connection of ebx-connectors when its contract is offered
		final boolean model = LlmTagging.modelConfigured();
		pWriter.add("<section class=\"ftrv-llm\"");
		if (this.sampleInstance != null)
		{
			pWriter.add(" data-wait=\"").add(String.valueOf(TagReviewUserService.SAMPLE_POLL_MS)).add("\"");
		}
		else if (this.llmJob != null || this.semanticJob != null)
		{
			pWriter.add(" data-wait=\"").add(String.valueOf(TagReviewUserService.JOB_POLL_MS)).add("\"");
		}
		pWriter.add("><h3>").add(FormHtml.esc(this.message("assetForm.classify.open"))).add("</h3>");
		if (!TagReviews.canAskModel(pAsset, pSession))
		{
			pWriter.add("<p class=\"ftrv-llm-help\">").add(FormHtml.esc(this.message("review.llm.notAllowed"))).add("</p></section>");
			return;
		}
		pWriter.add("<input type=\"hidden\" name=\"ftrvLlmToken\" value=\"").add(FormHtml.esc(this.llmToken == null ? "" : this.llmToken))
			.add("\"/><input type=\"hidden\" name=\"ftrvLlmChoices\" id=\"ftrvLlmChoices\"/>");
		if (this.writeJob(pWriter, pSession))
		{
			pWriter.add("</section>");
			return;
		}
		this.writeSemantic(pWriter, model);
		pWriter.add("<h3>").add(this.text("review.metadataRules.title")).add("</h3><p>").add(this.text("review.metadataRules.help")).add("</p>");
		pWriter.add("<button type=\"button\" data-llm=\"LLM_METADATA_RULES\">").add(this.text("review.metadataRules.run")).add("</button>");
		if(this.ruleOutcomes!=null){
			pWriter.add("<details open><summary>").add(this.text("review.metadataRules.results")).add("</summary><ul>");
			for(String outcome:this.ruleOutcomes)pWriter.add("<li>").add(FormHtml.esc(outcome)).add("</li>");
			pWriter.add("</ul></details>");
		}
		if (this.sampleInstance != null)
		{
			final long seconds = (System.currentTimeMillis() - this.sampleSince) / 1000L;
			pWriter.add("<div class=\"ftrv-llm-wait\"><span class=\"ftrv-spin\"></span>").add(FormHtml.esc(this.sampleRulesOnly ? this.message("review.rules.sampling") : this.message("review.llm.waiting", Long.valueOf(seconds)))).add("</div></section>");
			return;
		}
		if (this.llmRows == null)
		{
			pWriter.add("<p>").add(FormHtml.esc(this.message("review.rules.help"))).add("</p>");
			if (TagReviews.sampleFlow(pAsset) != null && TagReviews.maySample(pAsset, this.reader))
				pWriter.add("<button type=\"button\" data-llm=\"LLM_RULES\">").add(FormHtml.esc(this.message("review.rules.run"))).add("</button>");
			else pWriter.add("<p>").add(FormHtml.esc(this.message("review.rules.noFlow"))).add("</p>");
			if (!model)
				pWriter.add("<p>").add(FormHtml.esc(this.message("review.llm.configure"))).add("</p>");
			else this.writeModelForm(pWriter, pAsset);
		}
		else
		{
			this.writeModelPreview(pWriter, pTags);
		}
		pWriter.add("</section>");
	}

	/** Audit D-24: a model job waiting or running: its progress and a Cancel button, instead of the forms. */
	boolean writeJob(final UserServicePaneWriter pWriter, final Session pSession)
	{
		final String id = this.llmJob != null ? this.llmJob : this.semanticJob;
		final CatalogJobs.Job job = id == null ? null : CatalogJobs.find(pSession, id);
		if (job == null || job.state().isFinished())
		{
			return false;
		}
		final String text = job.cancelRequested() ? this.message("review.job.cancelling")
			: job.state() == CatalogJobs.State.QUEUED ? this.message("review.job.queued")
			: job.total() > 0 ? this.message("review.job.progress", Integer.valueOf(Math.min(job.done() + 1, job.total())), Integer.valueOf(job.total()), Long.valueOf(job.seconds()))
			: this.message("review.job.running", Long.valueOf(job.seconds()));
		pWriter.add("<div class=\"ftrv-llm-wait\" role=\"status\" aria-live=\"polite\"><span class=\"ftrv-spin\" aria-hidden=\"true\"></span>").add(FormHtml.esc(text)).add("</div>");
		if (!job.cancelRequested())
		{
			pWriter.add("<button type=\"button\" data-llm=\"LLM_CANCEL\">").add(this.text("review.job.cancel")).add("</button>");
		}
		pWriter.add("<p class=\"ftrv-llm-help\">").add(this.text("review.job.help")).add("</p>");
		return true;
	}

	static boolean semanticApplicable(com.on.ebx.catalog.ebx.SemanticClassification.Item i) {
		return i.meaning!=null&&!i.meaning.isEmpty()&&i.outcome!=null&&!i.outcome.startsWith("Rejected")&&!"Saved".equals(i.outcome);
	}
	void writeSemantic(final UserServicePaneWriter w, final boolean model)
	{
		// Same look as the tag proposals table below: ftas-table (record-form.css) in an ftrv-scroll box, ftrv-sem-* for the cells.
		w.add("<div class=\"ftrv-sem\"><h3>"+this.text("review.semantic.title")+"</h3><p class=\"ftrv-llm-help\">"+this.text("review.semantic.intro")+"</p>");
		if(!model){w.add("</div>");return;}
		w.add("<button type=\"button\" data-llm=\"LLM_SEMANTIC\">"+this.text("review.semantic.suggest")+"</button>");
		if(this.semanticReport==null){w.add("</div>");return;}
		w.add("<input type=\"hidden\" name=\"semanticToken\" value=\"").add(FormHtml.esc(this.semanticToken)).add("\"/>");
		w.add("<p class=\"ftrv-llm-meta ftrv-sem-meta\">").add(this.text("review.semantic.model", this.semanticReport.model, String.valueOf(this.semanticReport.rejected))).add("</p>");
		int applicable=0;for(com.on.ebx.catalog.ebx.SemanticClassification.Item i:this.semanticReport.items)if(semanticApplicable(i))applicable++;
		if(applicable>0)w.add("<div class=\"ftrv-sem-all\"><button type=\"button\" class=\"ftrv-llm-primary\" data-llm=\"LLM_SEMANTIC_APPLY_ALL\">"+this.text("review.semantic.acceptAll", String.valueOf(applicable))+"</button><span class=\"ftrv-llm-note\">"+this.text("review.semantic.acceptAllHint")+"</span></div>");
		w.add("<div class=\"ftrv-scroll\"><table class=\"ftas-table ftrv-sem-table\"><thead><tr><th>"+this.text("review.semantic.col.field")+"</th><th>"+this.text("review.semantic.col.meaning")+"</th><th>"+this.text("review.semantic.col.glossary")+"</th><th>"+this.text("review.semantic.col.score")+"</th><th>"+this.text("review.semantic.col.outcome")+"</th></tr></thead><tbody>");
		for(int index=0;index<this.semanticReport.items.size();index++) {
			com.on.ebx.catalog.ebx.SemanticClassification.Item i=this.semanticReport.items.get(index);
			final boolean draft=i.term==null||i.term.isEmpty();
			final int confidence=Math.max(0,Math.min(100,i.confidence));
			w.add("<tr><td class=\"ftrv-sem-field\"><code>").add(FormHtml.esc(i.name)).add("</code></td>")
			 .add("<td class=\"ftrv-sem-meaning\"><b>").add(FormHtml.esc(i.meaning)).add("</b><div class=\"ftrv-sem-sub\">").add(FormHtml.esc(i.definition)).add("</div></td>")
			 .add("<td class=\"ftrv-sem-term\">").add(draft?"<span class=\"ftas-chip ftas-chip-pending\">"+this.text("review.semantic.draft")+"</span>":"<span class=\"ftas-chip ftas-chip-ok\">"+FormHtml.esc(this.semanticReport.terms.get(i.term))+"</span>").add("</td>")
			 .add("<td class=\"ftrv-sem-score\"><div class=\"ftrv-confidence\"><span class=\"ftrv-bar\"><i style=\"width:").add(String.valueOf(confidence)).add("%\"></i></span>").add(this.text("review.semantic.score", String.valueOf(i.confidence))).add("</div><div class=\"ftrv-sem-sub\">").add(FormHtml.esc(i.reason)).add("</div></td>")
			 .add("<td class=\"ftrv-sem-outcome\"><div>").add(FormHtml.esc(i.outcome)).add("</div>");
			if(semanticApplicable(i))
				w.add("<button type=\"button\" class=\"ftrv-llm-primary\" data-llm=\"LLM_SEMANTIC_APPLY_").add(String.valueOf(index)).add("\">").add(this.text(draft?"review.semantic.linkDraft":"review.semantic.linkTerm")).add("</button>");
			w.add("</td></tr>");
		}
		w.add("</tbody></table></div></div>");
	}

	/** A label of the semantic block, escaped for HTML. */
	private String text(final String pKey, final Object... pArgs)
	{
		return FormHtml.esc(this.message(pKey, pArgs));
	}

	void writeModelForm(final UserServicePaneWriter pWriter, final Adaptation pAsset)
	{
		final int[] counts = LlmTagging.columnCounts(pAsset);
		final boolean hasFlow = TagReviews.sampleFlow(pAsset) != null && TagReviews.maySample(pAsset, this.reader);
		final String values = LlmTagging.settings(pAsset.getHome().getRepository()).values;
		final boolean sendsValues = !"none".equals(values);
		final boolean resample = hasFlow && sendsValues && counts[2] < counts[0];
		pWriter.add("<p class=\"ftrv-llm-help\">").add(FormHtml.esc(this.message("review.llm.help"))).add("</p><div class=\"ftrv-llm-form\">")
			.add("<label><input type=\"radio\" name=\"ftrvLlmScope\" value=\"UNTAGGED\" checked=\"checked\"/>")
			.add(FormHtml.esc(this.message("review.llm.scope.untagged", Integer.valueOf(counts[1])))).add("</label>")
			.add("<label><input type=\"radio\" name=\"ftrvLlmScope\" value=\"ALL\"/>")
			.add(FormHtml.esc(this.message("review.llm.scope.all", Integer.valueOf(counts[0])))).add("</label>")
			.add("<label><input type=\"checkbox\" name=\"ftrvLlmResample\" value=\"true\"").add(resample ? " checked=\"checked\"" : "").add(hasFlow && sendsValues ? "" : " disabled=\"disabled\"").add("/>")
			.add(FormHtml.esc(this.message("review.llm.resample"))).add("</label>")
			.add("<button type=\"button\" class=\"ftrv-llm-primary\" data-llm=\"LLM_ASK\">").add(FormHtml.esc(this.message("review.llm.ask"))).add("</button></div>")
			.add("<p class=\"ftrv-llm-note\">");
		if (!sendsValues)
		{
			pWriter.add(FormHtml.esc(this.message("review.llm.values.none")));
		}
		else
		{
			pWriter.add(FormHtml.esc(this.message("review.llm.values", Integer.valueOf(counts[2]), Integer.valueOf(counts[0]), this.message("review.llm.values." + values))));
			if (!hasFlow) pWriter.add(" ").add(FormHtml.esc(this.message("review.llm.noSampleFlow")));
		}
		pWriter.add("</p>");
	}

	void writeModelPreview(final UserServicePaneWriter pWriter, final Map<String, Adaptation> pTags)
	{
		pWriter.add("<details open><summary>").add(this.text("review.llm.outcomes")).add("</summary><p>").add(this.text("review.llm.discarded", String.valueOf(this.llmReport.rejectedEntries))).add("</p><ul>");
		for(String outcome:this.llmReport.outcomes)pWriter.add("<li>").add(FormHtml.esc(outcome)).add("</li>");
		pWriter.add("</ul></details>");
		final LlmTagging.Report r = this.llmReport;
		pWriter.add("<p class=\"ftrv-llm-meta\">").add(FormHtml.esc(this.message("review.llm.meta", MarketplaceUserService.fallback(r.provider, r.connector), MarketplaceUserService.fallback(r.model, "?"),
			Integer.valueOf(r.columnsSent), Integer.valueOf(r.calls), Integer.valueOf(r.columnsWithValues), Integer.valueOf(r.minConfidence)))).add("</p>");
		if (this.llmRows.isEmpty())
		{
			pWriter.add("<div class=\"ftrv-done\">").add(FormHtml.esc(this.message("review.llm.nothing"))).add("</div><div class=\"ftrv-llm-foot ftrv-llm-foot-end\">")
				.add("<button type=\"button\" data-llm=\"LLM_DISCARD\">").add(FormHtml.esc(this.message("review.llm.again"))).add("</button></div>");
			return;
		}
		pWriter.add("<div class=\"ftrv-llm-bulk\"><span>").add(FormHtml.esc(this.message("review.llm.bulk"))).add("</span>")
			.add("<button type=\"button\" data-llm-set=\"strong\">").add(FormHtml.esc(this.message("review.llm.bulk.strong", Integer.valueOf(TagReviewUserService.STRONG_CONFIDENCE)))).add("</button>")
			.add("<button type=\"button\" data-llm-set=\"review\">").add(FormHtml.esc(this.message("review.llm.bulk.review"))).add("</button>")
			.add("<button type=\"button\" data-llm-set=\"none\">").add(FormHtml.esc(this.message("review.llm.bulk.none"))).add("</button></div>");
		pWriter.add("<div class=\"ftrv-scroll\"><table class=\"ftas-table\"><thead><tr><th>").add(FormHtml.esc(this.message("review.col.column"))).add("</th><th>")
			.add(FormHtml.esc(this.message("review.col.tag"))).add("</th><th>").add(FormHtml.esc(this.message("review.col.confidence"))).add("</th><th>")
			.add(FormHtml.esc(this.message("review.llm.col.reason"))).add("</th><th>").add(FormHtml.esc(this.message("review.llm.col.state"))).add("</th><th>")
			.add(FormHtml.esc(this.message("review.col.decision"))).add("</th></tr></thead><tbody>");
		for (int i = 0; i < this.llmRows.size(); i++)
		{
			final LlmRow row = this.llmRows.get(i);
			final LlmTagging.Proposal p = row.proposal;
			final Adaptation tag = pTags.get(p.tag);
			final String family = tag == null ? "OTHER" : MarketplaceUserService.fallback(FormHtml.str(tag, CatalogPaths.Tag.FAMILY), "OTHER");
			final int confidence = Math.max(0, Math.min(100, p.confidence));
			pWriter.add("<tr><td><b>").add(FormHtml.esc(p.columnName)).add("</b></td><td><span class=\"ftas-chip ftas-tag-").add(FormHtml.esc(family.toLowerCase(Locale.ENGLISH))).add("\">")
				.add(FormHtml.esc(tag == null ? p.tag : MarketplaceUserService.fallback(FormHtml.str(tag, CatalogPaths.Tag.LABEL), p.tag))).add("</span></td>")
				.add("<td class=\"ftrv-confidence\"><span class=\"ftrv-bar\"><i style=\"width:").add(String.valueOf(confidence)).add("%\"></i></span>").add(String.valueOf(confidence)).add(" %</td>")
				.add("<td><div class=\"ftrv-evidence\">").add(FormHtml.esc(p.reason)).add("</div></td>")
				.add("<td class=\"ftrv-llm-state ftrv-llm-state-").add(row.state).add("\">")
				.add(FormHtml.esc(this.message("review.llm.state." + row.state, Integer.valueOf(row.rejectedConfidence)))).add("</td><td>");
			final String[] options = "GONE".equals(row.state) ? new String[0]
				: "IN_PLACE".equals(row.state) ? new String[] { "IGNORE", "REMOVE" }
				: "PENDING".equals(row.state) ? new String[] { "IGNORE", "ACCEPT", "REJECT" }
				: "REJECTED".equals(row.state) ? new String[] { "IGNORE", "ACCEPT", "REVIEW" }
				: new String[] { "IGNORE", "ACCEPT", "REVIEW", "REJECT" };
			pWriter.add("<select class=\"ftrv-llm-choice\" data-i=\"").add(String.valueOf(i)).add("\" data-state=\"").add(row.state).add("\" data-confidence=\"").add(String.valueOf(confidence)).add("\"")
				.add(options.length == 0 ? " disabled=\"disabled\">" : ">");
			if (options.length == 0)
			{
				pWriter.add("<option value=\"IGNORE\">").add(FormHtml.esc(this.message("review.llm.choice.none"))).add("</option>");
			}
			for (final String option : options)
			{
				final String label = "IN_PLACE".equals(row.state) && "IGNORE".equals(option) ? "KEEP" : option;
				pWriter.add("<option value=\"").add(option).add("\">").add(FormHtml.esc(this.message("review.llm.choice." + label))).add("</option>");
			}
			pWriter.add("</select></td></tr>");
		}
		pWriter.add("</tbody></table></div><div class=\"ftrv-llm-foot\"><textarea name=\"ftrvLlmComment\" rows=\"2\" placeholder=\"")
			.add(FormHtml.esc(this.message("review.llm.comment"))).add("\"></textarea>")
			.add("<button type=\"button\" class=\"ftrv-llm-primary\" data-llm=\"LLM_DECIDE\">").add(FormHtml.esc(this.message("review.llm.save"))).add(" (<b data-llm-count>0</b>)</button>")
			.add("<button type=\"button\" data-llm=\"LLM_DISCARD\">").add(FormHtml.esc(this.message("review.llm.discard"))).add("</button></div>");
	}

	static final String MODEL_JS = "(function(){var box=document.querySelector('.ftrv-llm');if(!box)return;"
		+ "function submit(a){var f=document.getElementById('ftrvAction');if(f)f.value=a;var s=document.getElementById('ftrvSubmit');if(s)s.click();}"
		+ "function choices(){return Array.prototype.slice.call(box.querySelectorAll('.ftrv-llm-choice')).filter(function(s){return !s.disabled;});}"
		+ "function count(){var n=0;choices().forEach(function(s){if(s.value!=='IGNORE')n++;var tr=s.closest('tr');if(tr)tr.className=s.value==='IGNORE'?'':'ftrv-llm-'+s.value.toLowerCase();});"
		+ "box.querySelectorAll('[data-llm-count]').forEach(function(x){x.textContent=n;});var save=box.querySelector('[data-llm=\"LLM_DECIDE\"]');if(save)save.disabled=n===0;}"
		+ "box.querySelectorAll('[data-llm]').forEach(function(b){b.addEventListener('click',function(e){e.preventDefault();var a=b.getAttribute('data-llm');"
		+ "if(a==='LLM_DECIDE'){var parts=choices().filter(function(s){return s.value!=='IGNORE';}).map(function(s){return s.getAttribute('data-i')+':'+s.value;});"
		+ "if(!parts.length)return;document.getElementById('ftrvLlmChoices').value=parts.join(';');}"
		+ "b.disabled=true;submit(a);});});"
		+ "box.querySelectorAll('[data-llm-set]').forEach(function(b){b.addEventListener('click',function(e){e.preventDefault();var m=b.getAttribute('data-llm-set');"
		+ "choices().forEach(function(s){var st=s.getAttribute('data-state'),c=Number(s.getAttribute('data-confidence'));"
		+ "var has=function(v){return !!s.querySelector('option[value=\"'+v+'\"]');};"
		+ "if(m==='none')s.value='IGNORE';else if(m==='strong'){if((st==='NEW'||st==='PENDING')&&c>=" + TagReviewUserService.STRONG_CONFIDENCE + "&&has('ACCEPT'))s.value='ACCEPT';}"
		+ "else if(m==='review'){if((st==='NEW'||st==='LOW')&&has('REVIEW'))s.value='REVIEW';}});count();});});"
		+ "choices().forEach(function(s){s.addEventListener('change',count);});count();"
		+ "var w=box.getAttribute('data-wait');if(w){setTimeout(function(){submit('LLM_WAIT');},Number(w));}})();";

	// ------------------------------------------------------------------ the page

	/** Ticking rows (all pending, the strong ones, none), counting them, and posting the ticked ids with the action; shared with the glossary review. */
	static final String SELECTION_JS = "(function(){var root=document.querySelector('.ftrv');if(!root)return;"
			+ "function checks(){return Array.prototype.slice.call(root.querySelectorAll('.ftrv-check'));}"
			+ "function count(){var n=checks().filter(function(c){return c.checked;}).length;"
			+ "root.querySelectorAll('[data-count]').forEach(function(s){s.textContent=n;});"
			+ "root.querySelectorAll('[data-action]').forEach(function(b){b.disabled=n===0;});}"
			+ "root.querySelectorAll('[data-select]').forEach(function(b){b.addEventListener('click',function(e){e.preventDefault();var mode=b.getAttribute('data-select');"
			+ "checks().forEach(function(c){var p=c.getAttribute('data-status')==='PENDING';"
			+ "c.checked=mode==='all'?p:(mode==='strong'?(p&&Number(c.getAttribute('data-confidence'))>=" + TagReviewUserService.STRONG_CONFIDENCE + "):false);});count();});});"
			+ "checks().forEach(function(c){c.addEventListener('change',count);});"
			+ "root.querySelectorAll('[data-action]').forEach(function(b){b.addEventListener('click',function(e){e.preventDefault();"
			+ "var ids=checks().filter(function(c){return c.checked;}).map(function(c){return c.value;});if(!ids.length)return;"
			+ "document.getElementById('ftrvAction').value=b.getAttribute('data-action');document.getElementById('ftrvIds').value=ids.join(',');"
			+ "var s=document.getElementById('ftrvSubmit');if(s)s.click();});});"
			+ "var s=document.getElementById('ftrvSubmit');if(s)s.style.display='none';count();})();";


	void write(final UserServicePaneWriter pWriter, final Session pSession)
	{
		this.reader = pSession;
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/record-form.css")).add("?v=16\"/>");
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/tag-review.css")).add("?v=5\"/>");
		final Adaptation asset = this.asset();
		if (asset == null)
		{
			pWriter.add("<div class=\"ftas-empty\">").add(FormHtml.esc(this.message("review.noAsset"))).add("</div>");
			return;
		}
		final com.orchestranetworks.schema.Path tagColumn = CatalogPaths.TagSuggestion.COLUMN, termColumn = CatalogPaths.TermSuggestion.COLUMN;
		final List<Adaptation> pending = FormHtml.readableSuggestions(TagReviews.suggestions(this.dataset, asset, "PENDING"), tagColumn);
		final List<Adaptation> inPlace = FormHtml.readableSuggestions(TagReviews.suggestions(this.dataset, asset, "ACCEPTED", "APPLIED"), tagColumn);
		final List<Adaptation> rejected = FormHtml.readableSuggestions(TagReviews.suggestions(this.dataset, asset, "REJECTED"), tagColumn);
		final List<Adaptation> termPending = FormHtml.readableSuggestions(GlossaryReviews.suggestions(this.dataset, asset, "PENDING"), termColumn);
		final List<Adaptation> termLinked = FormHtml.readableSuggestions(GlossaryReviews.suggestions(this.dataset, asset, "ACCEPTED"), termColumn);
		final Map<String, Adaptation> tags = new HashMap<String, Adaptation>();
		for (final Adaptation t : FormHtml.rows(ExplorerReads.of(this.dataset.getTable(CatalogPaths.TAG), pSession)))
		{
			tags.put(FormHtml.str(t, CatalogPaths.Tag.CODE), t);
		}
		WorkflowEngine engine = null;
		try
		{
			engine = WorkflowEngine.getFromRepository(this.dataset.getHome().getRepository(), pSession);
		}
		catch (final RuntimeException ex)
		{
			engine = null;
		}
		final boolean open = TagReviews.reviewOpen(asset, engine);
		// lot 17: who answers for the tags, and whether the governance profile stands in for them
		final com.on.ebx.catalog.ebx.Stewardship.Responsible responsible = TagReviews.responsible(asset);
		final String route = responsible.route();
		final String governance = com.on.ebx.catalog.ebx.Stewardship.settings(this.dataset).fallbackProfile;
		final String reviewer = com.on.ebx.catalog.ebx.Stewardship.NO_APPROVER.equals(route) ? this.message("review.reviewer.none", governance)
			: com.on.ebx.catalog.ebx.Stewardship.ON_BEHALF.equals(route) ? this.message("review.reviewer.external", responsible.name, governance)
			: this.message("review.reviewer", responsible.name);

		pWriter.add("<div class=\"ftrv\"><header class=\"ftrv-head\"><div><h2>").add(FormHtml.esc(TagReviews.label(asset))).add("</h2><p>")
			.add(FormHtml.esc(this.message("review.help"))).add("</p><p class=\"ftrv-meta\">")
			.add(FormHtml.esc(reviewer));
		if (open)
		{
			pWriter.add(" &middot; ").add(FormHtml.esc(this.message("review.open", TagReviewUserService.date(FormHtml.value(asset, CatalogPaths.Asset.TAG_REVIEW_OPENED_AT)))));
		}
		// in a work item there is nothing to go back to: the asset opens in a new tab and the task stays where it is
		final boolean inWorkflow = FormHtml.inWorkflow(pSession);
		pWriter.add("</p></div><a class=\"ftrv-back\" data-ftdc-back=\"1\" href=\"").add(FormHtml.esc(FormHtml.recordURI(asset))).add(inWorkflow ? "\" target=\"_blank\" rel=\"noopener\">" : "\" target=\"_top\">")
			.add(FormHtml.esc(this.message(inWorkflow ? "review.openAsset" : "review.backToAsset"))).add("</a></header>");
		if (this.notice != null)
		{
			pWriter.add("<div class=\"ftrv-notice ftrv-notice-").add(this.noticeKind).add("\">").add(FormHtml.esc(this.notice)).add("</div>");
		}
		pWriter.add("<div class=\"ftas-stats\"><div class=\"").add(pending.isEmpty() ? "" : "ftas-warn").add("\"><b>").add(String.valueOf(pending.size())).add("</b><span>")
			.add(FormHtml.esc(this.message("review.stat.pending"))).add("</span></div><div><b>").add(String.valueOf(inPlace.size())).add("</b><span>")
			.add(FormHtml.esc(this.message("review.stat.applied"))).add("</span></div><div><b>").add(String.valueOf(rejected.size())).add("</b><span>")
			.add(FormHtml.esc(this.message("review.stat.rejected"))).add("</span></div>");
		if (GlossaryMatching.available(this.dataset))
		{
			pWriter.add("<div class=\"").add(termPending.isEmpty() ? "" : "ftas-warn").add("\"><b>").add(String.valueOf(termPending.size())).add("</b><span>")
				.add(FormHtml.esc(this.message("review.stat.terms"))).add("</span></div>");
		}
		pWriter.add("</div>");
		this.writeModel(pWriter, pSession, asset, tags);

		pWriter.add("<div class=\"ftrv-toolbar\"><div class=\"ftrv-select\"><span>").add(FormHtml.esc(this.message("review.select"))).add("</span>")
			.add("<button type=\"button\" data-select=\"all\">").add(FormHtml.esc(this.message("review.select.all"))).add("</button>")
			.add("<button type=\"button\" data-select=\"strong\">").add(FormHtml.esc(this.message("review.select.strong", Integer.valueOf(TagReviewUserService.STRONG_CONFIDENCE)))).add("</button>")
			.add("<button type=\"button\" data-select=\"none\">").add(FormHtml.esc(this.message("review.select.none"))).add("</button>")
			.add("<span class=\"ftrv-count\"><b data-count>0</b> ").add(FormHtml.esc(this.message("review.selected"))).add("</span></div>")
			.add("<textarea name=\"ftrvComment\" rows=\"2\" placeholder=\"").add(FormHtml.esc(this.message("review.comment"))).add("\"></textarea>")
			.add("<div class=\"ftrv-actions\"><button type=\"button\" class=\"ftrv-accept\" data-action=\"ACCEPT\">").add(FormHtml.esc(this.message("review.accept")))
			.add("</button><button type=\"button\" class=\"ftrv-reject\" data-action=\"REJECT\">").add(FormHtml.esc(this.message("review.reject"))).add("</button></div></div>")
			.add("<input type=\"hidden\" name=\"ftrvAction\" id=\"ftrvAction\"/><input type=\"hidden\" name=\"ftrvIds\" id=\"ftrvIds\"/>");
		if (pending.isEmpty() && termPending.isEmpty())
		{
			pWriter.add("<div class=\"ftrv-done\">").add(FormHtml.esc(this.message(open ? "review.allDone" : "review.nothingPending"))).add("</div>");
		}
		final Map<String, Adaptation> columns = new HashMap<String, Adaptation>();
		this.section(pWriter, "pending", pending, tags, columns);
		if (GlossaryMatching.available(this.dataset))
		{
			GlossaryReviewUserService.termTable(pWriter, this.dataset, this.locale, "review.terms.pending", termPending, columns, false);
			GlossaryReviewUserService.termTable(pWriter, this.dataset, this.locale, "review.terms.linked", termLinked, columns, false);
		}
		this.section(pWriter, "applied", inPlace, tags, columns);
		this.section(pWriter, "rejected", rejected, tags, columns);
		pWriter.add("</div>");
		pWriter.addJS_cr(TagReviewUserService.SELECTION_JS);
		pWriter.addJS_cr(GlossaryReviewUserService.ONE_TERM_JS);
		pWriter.addJS_cr(TagReviewUserService.MODEL_JS);
		// "Back to the asset" and the column links stay in the perspective the review was opened from
		pWriter.addJS_cr(FormHtml.perspectiveLinks(pSession));
		if (!inWorkflow)
		{
			pWriter.addJS_cr(FormHtml.serviceBackJs(BrowserStorage.userId(pSession), TagReviewUserService.uri(asset)));
		}
		if (inWorkflow)
		{
			pWriter.addJS_cr(FormHtml.WORKFLOW_LINKS_JS);
		}
	}

	void section(final UserServicePaneWriter pWriter, final String pKey, final List<Adaptation> pRows, final Map<String, Adaptation> pTags, final Map<String, Adaptation> pColumns)
	{
		pWriter.add("<section class=\"ftrv-section ftrv-").add(pKey).add("\"><h3>").add(FormHtml.esc(this.message("review.section." + pKey, Integer.valueOf(pRows.size())))).add("</h3>");
		if (pRows.isEmpty())
		{
			pWriter.add("<div class=\"ftas-empty\">").add(FormHtml.esc(this.message("review.section.empty"))).add("</div></section>");
			return;
		}
		pWriter.add("<div class=\"ftrv-scroll\"><table class=\"ftas-table\"><thead><tr><th></th><th>").add(FormHtml.esc(this.message("review.col.column"))).add("</th><th>")
			.add(FormHtml.esc(this.message("review.col.tag"))).add("</th><th>").add(FormHtml.esc(this.message("review.col.origin"))).add("</th><th>")
			.add(FormHtml.esc(this.message("review.col.confidence"))).add("</th><th>").add(FormHtml.esc(this.message("review.col.evidence"))).add("</th><th>")
			.add(FormHtml.esc(this.message("review.col.decision"))).add("</th></tr></thead><tbody>");
		for (final Adaptation s : pRows)
		{
			final String id = s.getOccurrencePrimaryKey().format();
			final String status = FormHtml.text(s, CatalogPaths.TagSuggestion.STATUS);
			final String columnId = FormHtml.str(s, CatalogPaths.TagSuggestion.COLUMN);
			Adaptation column = pColumns.get(columnId);
			if (column == null && columnId != null)
			{
				column = FormHtml.lookup(this.dataset, CatalogPaths.COLUMN, columnId);
				if (column != null) pColumns.put(columnId, column);
			}
			final String code = FormHtml.str(s, CatalogPaths.TagSuggestion.TAG);
			final Adaptation tag = pTags.get(code);
			final Object confidenceValue = FormHtml.value(s, CatalogPaths.TagSuggestion.CONFIDENCE);
			final int confidence = confidenceValue instanceof Number ? Math.max(0, Math.min(100, ((Number) confidenceValue).intValue())) : 0;
			final String origin = FormHtml.text(s, CatalogPaths.TagSuggestion.ORIGIN);
			pWriter.add("<tr><td><input type=\"checkbox\" class=\"ftrv-check\" value=\"").add(FormHtml.esc(TagReviewUserService.formId(id))).add("\" data-status=\"").add(FormHtml.esc(status))
				.add("\" data-confidence=\"").add(String.valueOf(confidence)).add("\"/></td><td>");
			if (column != null)
			{
				pWriter.add(FormHtml.link(column, FormHtml.text(column, CatalogPaths.Column.NAME)));
				final String type = FormHtml.text(column, CatalogPaths.Column.DATA_TYPE);
				if (!type.isEmpty()) pWriter.add("<div class=\"muted small\"><code>").add(FormHtml.esc(type)).add("</code></div>");
			}
			pWriter.add("</td><td>");
			final String family = tag == null ? "OTHER" : MarketplaceUserService.fallback(FormHtml.str(tag, CatalogPaths.Tag.FAMILY), "OTHER");
			pWriter.add("<span class=\"ftas-chip ftas-tag-").add(FormHtml.esc(family.toLowerCase(Locale.ENGLISH))).add("\">")
				.add(FormHtml.esc(tag == null ? code : MarketplaceUserService.fallback(FormHtml.str(tag, CatalogPaths.Tag.LABEL), code))).add("</span>");
			if (tag != null && FormHtml.str(tag, CatalogPaths.Tag.SENSITIVITY) != null)
			{
				pWriter.add("<div class=\"muted small\">").add(FormHtml.esc(FormHtml.str(tag, CatalogPaths.Tag.SENSITIVITY))).add("</div>");
			}
			pWriter.add("</td><td>").add(FormHtml.esc(this.message("review.origin." + (origin.isEmpty() ? "MANUAL" : origin)))).add("</td><td class=\"ftrv-confidence\"><span class=\"ftrv-bar\"><i style=\"width:")
				.add(String.valueOf(confidence)).add("%\"></i></span>").add(String.valueOf(confidence)).add(" %</td><td><div class=\"ftrv-evidence\">")
				.add(FormHtml.esc(FormHtml.text(s, CatalogPaths.TagSuggestion.EVIDENCE))).add("</div></td><td class=\"ftrv-decision\">");
			if (!"PENDING".equals(status))
			{
				pWriter.add("<b>").add(FormHtml.esc(this.message("review.status." + status))).add("</b>");
				final String who = FormHtml.text(s, CatalogPaths.TagSuggestion.DECIDED_BY);
				final Object when = FormHtml.value(s, CatalogPaths.TagSuggestion.DECIDED_AT);
				if (!who.isEmpty() || when != null) pWriter.add("<div>").add(FormHtml.esc(who)).add(when == null ? "" : " &middot; " + FormHtml.esc(TagReviewUserService.date(when))).add("</div>");
				final String comment = FormHtml.text(s, CatalogPaths.TagSuggestion.DECISION_COMMENT);
				if (!comment.isEmpty()) pWriter.add("<div class=\"ftrv-comment\">").add(FormHtml.esc(comment)).add("</div>");
			}
			else
			{
				pWriter.add("<span class=\"muted small\">").add(FormHtml.esc(TagReviewUserService.date(FormHtml.value(s, CatalogPaths.TagSuggestion.SUGGESTED_AT)))).add("</span>");
			}
			pWriter.add("</td></tr>");
		}
		pWriter.add("</tbody></table></div></section>");
	}

	static String date(final Object pValue)
	{
		return pValue instanceof Date ? new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format((Date) pValue) : "";
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<RecordEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}

	@Override
	public void validate(final UserServiceValidateContext<RecordEntitySelection> pContext)
	{
		// nothing: the form is plain HTML read back from the request
	}

	/**
	 * A tag suggestion's key as a checkbox value (audit D-07): (column, tag) formatted by EBX holds the column key, which can
	 * hold the commas the posted list is cut on and the spaces it is trimmed of. URL-encoded, it holds neither. Pure.
	 */
	static String formId(final String pKey)
	{
		try
		{
			return java.net.URLEncoder.encode(pKey, "UTF-8");
		}
		catch (final java.io.UnsupportedEncodingException ex)
		{
			throw new IllegalStateException(ex);
		}
	}

	/** The key back from {@link #formId}. Pure. */
	static String fromFormId(final String pValue)
	{
		try
		{
			return java.net.URLDecoder.decode(pValue, "UTF-8");
		}
		catch (final java.io.UnsupportedEncodingException | IllegalArgumentException ex)
		{
			return pValue;
		}
	}
}
