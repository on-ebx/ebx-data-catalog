package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import java.util.LinkedHashSet;
import java.util.concurrent.TimeUnit;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.AdaptationTable;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ProcessInstanceKey;
import com.orchestranetworks.workflow.ProcessLauncher;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * The review of the tag suggestions of an asset (lot 14):
 * <ul>
 * <li>the first PENDING suggestion on an asset's columns opens a review — the workflow
 * {@code CatalogTagReview} ({@code -Debx.catalog.tagReviewWorkflow}), offered to the asset's steward,
 * else its owner, when that is an EBX user, else to the administrators — unless one is already
 * running for the asset ({@code Asset.tagReviewInstance});</li>
 * <li>the reviewer decides in bulk in the {@code TagReview} service ({@link #decide}); the trigger of
 * the suggestions applies or takes back the tags;</li>
 * <li>the workflow's script task ends the review when nothing is pending any more, or when the
 * reviewer postpones it ({@link #close}); the next pending suggestion opens a new one.</li>
 * </ul>
 * {@code -Debx.catalog.tagReview=false} opens no review (suggestions still wait in the table).
 */
public final class TagReviews
{
	private TagReviews()
	{
	}

	public static final String WORKFLOW_PROPERTY = "ebx.catalog.tagReviewWorkflow";
	public static final String DEFAULT_WORKFLOW = "CatalogTagReview";
	/** A review launched less than this ago counts as running: the engine may not see an instance launched by a transaction that is not committed yet. */
	static final long LAUNCH_GRACE_MS = 10L * 60L * 1000L;

	static boolean enabled()
	{
		return !"false".equalsIgnoreCase(System.getProperty("ebx.catalog.tagReview", "true").trim());
	}

	/** The asset of a suggestion's column, or null. */
	public static Adaptation assetOf(final Adaptation pDataset, final Adaptation pSuggestion)
	{
		return TagReviews.assetOfColumn(pDataset, pSuggestion.getString(CatalogPaths.TagSuggestion.COLUMN));
	}

	/** The asset of a column, or null. */
	public static Adaptation assetOfColumn(final Adaptation pDataset, final String pColumnId)
	{
		final String columnId = pColumnId;
		final Adaptation column = columnId == null ? null : pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(columnId));
		final String assetId = column == null ? null : column.getString(CatalogPaths.Column.ASSET);
		return assetId == null ? null : pDataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(assetId));
	}

	/** The suggestions of an asset's columns in the given statuses (all when none given), most recent first. */
	public static List<Adaptation> suggestions(final Adaptation pDataset, final Adaptation pAsset, final String... pStatuses)
	{
		if (pAsset == null)
		{
			return Collections.emptyList();
		}
		final Set<String> columns = new HashSet<String>();
		final Request byAsset = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		byAsset.setXPathFilter("./asset=" + com.on.ebx.catalog.core.CatalogKeys.literal(pAsset.getOccurrencePrimaryKey().format()));
		for (final Adaptation c : Tagging.rows(byAsset))
		{
			columns.add(c.getOccurrencePrimaryKey().format());
		}
		final List<Adaptation> out = new ArrayList<Adaptation>();
		if (columns.isEmpty())
		{
			return out;
		}
		final Request request = pDataset.getTable(CatalogPaths.TAG_SUGGESTION).createRequest();
		if (pStatuses != null && pStatuses.length > 0)
		{
			final StringBuilder filter = new StringBuilder();
			for (final String status : pStatuses)
			{
				filter.append(filter.length() == 0 ? "" : " or ").append("./status='").append(status).append('\'');
			}
			request.setXPathFilter(filter.toString());
		}
		final RequestSortCriteria recent = new RequestSortCriteria();
		recent.add(CatalogPaths.TagSuggestion.SUGGESTED_AT, false);
		request.setSortCriteria(recent);
		for (final Adaptation s : Tagging.rows(request))
		{
			if (columns.contains(s.getString(CatalogPaths.TagSuggestion.COLUMN))) out.add(s);
		}
		return out;
	}

	/** 2026-09-30: what keeps the review of an asset open: its pending tag suggestions plus its pending glossary term suggestions. */
	public static int pendingCount(final Adaptation pDataset, final Adaptation pAsset)
	{
		return TagReviews.suggestions(pDataset, pAsset, "PENDING").size() + GlossaryReviews.suggestions(pDataset, pAsset, "PENDING").size();
	}

	/** Name of who answers for the tags of the asset: its steward, else its owner, else the domain's (lot 17, {@link Stewardship#forTagReview}); empty when nobody. */
	public static String reviewer(final Adaptation pAsset)
	{
		return TagReviews.responsible(pAsset).name;
	}

	public static Stewardship.Responsible responsible(final Adaptation pAsset)
	{
		return Stewardship.forTagReview(pAsset.getHome().getRepository(), pAsset.getContainer(), pAsset);
	}

	public static String label(final Adaptation pAsset)
	{
		final String name = pAsset.getString(CatalogPaths.Asset.QUALIFIED_NAME);
		return name == null || name.trim().isEmpty() ? pAsset.getOccurrencePrimaryKey().format() : name;
	}

	/** True when a review of the asset is running (or was launched a moment ago). */
	public static boolean reviewOpen(final Adaptation pAsset, final WorkflowEngine pEngine)
	{
		final String instance = pAsset.getString(CatalogPaths.Asset.TAG_REVIEW_INSTANCE);
		if (instance == null || instance.trim().isEmpty())
		{
			return false;
		}
		final Object opened = pAsset.get(CatalogPaths.Asset.TAG_REVIEW_OPENED_AT);
		if (opened instanceof Date && System.currentTimeMillis() - ((Date) opened).getTime() < TagReviews.LAUNCH_GRACE_MS)
		{
			return true;
		}
		if (pEngine == null)
		{
			return true;
		}
		try
		{
			return pEngine.isProcessInstanceRunning(ProcessInstanceKey.parse(instance.trim()));
		}
		catch (final RuntimeException ex)
		{
			return false; // unknown or malformed key: the review is gone
		}
	}

	/** Opens the review of an asset that has pending suggestions and no running review. Never fails the transaction. */
	public static void ensureReview(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset)
	{
		if (!TagReviews.enabled() || pAsset == null)
		{
			return;
		}
		final Adaptation asset = pDataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(pAsset.getOccurrencePrimaryKey());
		if (asset == null)
		{
			return;
		}
		final ProcessWorkflows.Choice workflow = ProcessWorkflows.forAsset(ProcessWorkflows.TAG_REVIEW, asset);
		final String publication = workflow.publication;
		final String id = asset.getOccurrencePrimaryKey().format();
		try
		{
			final WorkflowEngine engine = WorkflowEngine.getFromProcedureContext(pContext);
			if (TagReviews.reviewOpen(asset, engine))
			{
				return;
			}
			// second pass of 2026-10-14: the review (tags and glossary terms of the asset) is launched on behalf of the writer of the
			// suggestion; one who may not launch it from EBX does not launch it here either. The pending suggestions stay in the
			// asset's Classify screen and in the glossary review; the next suggestion written by someone who may opens the work item.
			if (!ProcessWorkflows.mayLaunchFromTrigger(pContext, publication, "tag review of asset " + id))
			{
				return;
			}
			final ProcessLauncher launcher = engine.getProcessLauncher(PublishedProcessKey.forName(publication));
			ProcessWorkflows.input(launcher, "dataspace", asset.getHome().getKey().getName());
			ProcessWorkflows.input(launcher, "dataset", asset.getContainer().getAdaptationName().getStringName());
			ProcessWorkflows.input(launcher, "assetId", id);
			ProcessWorkflows.input(launcher, "xpath", com.on.ebx.catalog.core.CatalogKeys.recordXPath(CatalogPaths.ASSET.format(), CatalogPaths.Asset.ASSET_KEY.format(), id));
			ProcessWorkflows.input(launcher, "assetLabel", TagReviews.label(asset));
			ProcessWorkflows.input(launcher, "reviewer", TagReviews.reviewer(asset));
			launcher.setLabel(com.on.ebx.catalog.ebx.ui.Messages.localized(com.on.ebx.catalog.ebx.ui.Messages.class, "workflow.label.tagReview", TagReviews.label(asset)));
			final ProcessInstanceKey key = launcher.launchProcess();
			// audit D-09 (tables): the review instance is the module's bookkeeping on the asset (a field a steward does not write)
			ModuleWrites.privileged(pContext, () -> {
				final ValueContextForUpdate update = pContext.getContext(asset.getAdaptationName());
				update.setValue(key.format(), CatalogPaths.Asset.TAG_REVIEW_INSTANCE);
				update.setValue(new Date(), CatalogPaths.Asset.TAG_REVIEW_OPENED_AT);
				pContext.doModifyContent(asset, update);
			});
		}
		catch (final Exception ex)
		{
			LoggingCategory.getKernel().warn("[data-catalog] tag review of asset " + id + " not opened (publication '" + publication + "', " + workflow.origin + "): "
				+ (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
		}
	}

	/** Ends the review of an asset: the next pending suggestion opens a new one. */
	public static void close(final ProcedureContext pContext, final Adaptation pAsset) throws OperationException
	{
		if (pAsset.getString(CatalogPaths.Asset.TAG_REVIEW_INSTANCE) == null && pAsset.get(CatalogPaths.Asset.TAG_REVIEW_OPENED_AT) == null)
		{
			return;
		}
		final ValueContextForUpdate update = pContext.getContext(pAsset.getAdaptationName());
		update.setValue(null, CatalogPaths.Asset.TAG_REVIEW_INSTANCE);
		update.setValue(null, CatalogPaths.Asset.TAG_REVIEW_OPENED_AT);
		pContext.doModifyContent(pAsset, update);
	}

	/**
	 * Moves suggestions to ACCEPTED or REJECTED with an optional comment; the trigger of the suggestions
	 * applies or takes back the tags and records who decided. Returns {changed, unchanged}.
	 */
	public static int[] decide(final ProcedureContext pContext, final Adaptation pDataset, final List<String> pIds, final String pStatus, final String pComment)
		throws OperationException
	{
		if (!"ACCEPTED".equals(pStatus) && !"REJECTED".equals(pStatus))
		{
			throw OperationException.createError("A decision is ACCEPTED or REJECTED, not " + pStatus);
		}
		int changed = 0;
		int unchanged = 0;
		final AdaptationTable table = pDataset.getTable(CatalogPaths.TAG_SUGGESTION);
		for (final String id : pIds)
		{
			final Adaptation suggestion = id == null || id.trim().isEmpty() ? null : table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(id));
			if (suggestion == null)
			{
				continue;
			}
			final String status = suggestion.getString(CatalogPaths.TagSuggestion.STATUS);
			// accepting what is already in place changes nothing
			if (pStatus.equals(status) || "ACCEPTED".equals(pStatus) && "APPLIED".equals(status))
			{
				unchanged++;
				continue;
			}
			final ValueContextForUpdate update = pContext.getContext(suggestion.getAdaptationName());
			update.setValue(pStatus, CatalogPaths.TagSuggestion.STATUS);
			if (pComment != null && !pComment.trim().isEmpty())
			{
				update.setValue(pComment.trim().length() > 1000 ? pComment.trim().substring(0, 1000) : pComment.trim(), CatalogPaths.TagSuggestion.DECISION_COMMENT);
			}
			pContext.doModifyContent(suggestion, update);
			changed++;
		}
		return new int[] { changed, unchanged };
	}

	// ------------------------------------------------------------------ the language model on demand (lot 19)

	public static final String SAMPLE_WORKFLOW_PROPERTY = "ebx.catalog.sampleWorkflow";
	public static final String DEFAULT_SAMPLE_WORKFLOW = "CatalogSample";
	/** How long the automatic language-model pass leaves an asset alone once an on-demand sample is launched. */
	static final long SAMPLE_HOLD_MS = 10L * 60L * 1000L;

	/**
	 * Who may ask the language model about an asset (a call costs money and sends metadata out): the
	 * administrators, the governance profile, and whoever acts for the asset's reviewer (their user, or a
	 * member of their role).
	 */
	public static boolean canAskModel(final Adaptation pAsset, final Session pSession)
	{
		if (pAsset == null || pSession == null)
		{
			return false;
		}
		if (pSession.isUserInRole(Profile.ADMINISTRATOR) || pSession.isUserInRole(Stewardship.settings(pAsset.getContainer()).fallback()))
		{
			return true;
		}
		final Stewardship.Responsible responsible = TagReviews.responsible(pAsset);
		return responsible.person != null && People.actsFor(pAsset.getHome().getRepository(), responsible.person, pSession.getUserReference());
	}

	/**
	 * Audit D-09 (tables): true when the session decides this asset's review as its reviewer or as the governance profile
	 * ({@link #canAskModel}) without holding {@link CatalogRights.Right#STEWARD}. The tables of the catalog then leave it read
	 * only, so the review screen writes its decisions with all privileges, restricted to the suggestions of this asset
	 * ({@link #ofAsset}). A steward writes under his own session, as before.
	 */
	public static boolean writesAsReviewer(final Adaptation pAsset, final Session pSession)
	{
		return pAsset != null && pSession != null && !CatalogRights.has(pSession, CatalogRights.Right.STEWARD) && TagReviews.canAskModel(pAsset, pSession);
	}

	/**
	 * The suggestion ids (of {@code pTable}, whose column is {@code pColumnField}) that belong to a column of {@code pAsset};
	 * an id that is unknown or belongs to another asset is dropped.
	 */
	public static List<String> ofAsset(final Adaptation pDataset, final Path pTable, final Path pColumnField, final List<String> pIds, final Adaptation pAsset)
	{
		final String assetKey = pAsset == null ? null : pAsset.getOccurrencePrimaryKey().format();
		final AdaptationTable table = pDataset.getTable(pTable);
		final AdaptationTable columns = pDataset.getTable(CatalogPaths.COLUMN);
		return TagReviews.keepOfAsset(pIds, assetKey, new java.util.function.Function<String, String>()
		{
			@Override
			public String apply(final String pId)
			{
				final Adaptation row = table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId));
				final String columnId = row == null ? null : row.getString(pColumnField);
				final Adaptation column = columnId == null ? null : columns.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(columnId));
				return column == null ? null : column.getString(CatalogPaths.Column.ASSET);
			}
		});
	}

	/** The ids whose asset (as {@code pAssetOf} finds it) is {@code pAssetKey}. Pure. */
	static List<String> keepOfAsset(final List<String> pIds, final String pAssetKey, final java.util.function.Function<String, String> pAssetOf)
	{
		final List<String> kept = new ArrayList<String>();
		if (pIds == null || pAssetKey == null)
		{
			return kept;
		}
		for (final String id : pIds)
		{
			if (id != null && !id.trim().isEmpty() && pAssetKey.equals(pAssetOf.apply(id.trim())))
			{
				kept.add(id.trim());
			}
		}
		return kept;
	}

	/**
	 * The same rule for a data product (the draft of its usage notes): the administrators, the governance
	 * profile, and whoever acts for the product's owner.
	 */
	public static boolean canAskModelForProduct(final Adaptation pProduct, final Session pSession)
	{
		if (pProduct == null || pSession == null)
		{
			return false;
		}
		final Adaptation dataset = pProduct.getContainer();
		if (pSession.isUserInRole(Profile.ADMINISTRATOR) || pSession.isUserInRole(Stewardship.settings(dataset).fallback()))
		{
			return true;
		}
		final Adaptation owner = People.find(dataset, People.read(pProduct, CatalogPaths.DataProduct.OWNER));
		return owner != null && People.actsFor(pProduct.getHome().getRepository(), owner, pSession.getUserReference());
	}

	/** The sample flow of the asset's source; null when the source has none (BI source, no connector). */
	public static Adaptation sampleFlow(final Adaptation pAsset)
	{
		final String source = pAsset == null ? null : pAsset.getString(CatalogPaths.Asset.SOURCE);
		if (source == null || pAsset.getString(CatalogPaths.Asset.QUALIFIED_NAME) == null)
		{
			return null;
		}
		return CatalogFlows.sampleFlow(pAsset.getHome().getRepository(), source);
	}

	/**
	 * Launches the sample flow of the asset's source on this table only (workflow {@code CatalogSample},
	 * the ebx-connectors script task with the run-time input {@code tables=<qualified name>}); the
	 * automatic language-model pass leaves the asset alone meanwhile, the on-demand one follows.
	 */
	public static ProcessInstanceKey launchSample(final Session pSession, final Adaptation pAsset) throws OperationException
	{
		final Adaptation flow = TagReviews.sampleFlow(pAsset);
		if (flow == null)
		{
			throw OperationException.createError("The source of this asset has no sample flow.");
		}
		if (!TagReviews.maySample(pAsset, pSession))
		{
			// rule of 2026-10-14: the sample is a workflow; EBX's launch right on its publication is required
			throw OperationException.createError("Your EBX rights do not let you launch the sample workflow of this asset.");
		}
		final String assetId = pAsset.getOccurrencePrimaryKey().format();
		final WorkflowEngine engine = WorkflowEngine.getFromRepository(pAsset.getHome().getRepository(), pSession);
		final String publication = ProcessWorkflows.forAsset(ProcessWorkflows.SAMPLE, pAsset).publication;
		final ProcessLauncher launcher = engine.getProcessLauncher(PublishedProcessKey.forName(publication));
		ProcessWorkflows.input(launcher, "dataspace", flow.getString(ConnectorsContract.Mapping.DATASPACE));
		ProcessWorkflows.input(launcher, "dataset", flow.getString(ConnectorsContract.Mapping.DATASET));
		ProcessWorkflows.input(launcher, "tablePath", flow.getString(ConnectorsContract.Mapping.TABLE_PATH));
		ProcessWorkflows.input(launcher, "mappings", String.valueOf(flow.get(ConnectorsContract.Mapping.ID)));
		ProcessWorkflows.input(launcher, "inputs", "tables=" + pAsset.getString(CatalogPaths.Asset.QUALIFIED_NAME));
		launcher.setLabel(com.on.ebx.catalog.ebx.ui.Messages.localized(com.on.ebx.catalog.ebx.ui.Messages.class, "workflow.label.sample", TagReviews.label(pAsset)));
		LlmTagging.holdAutomatic(assetId, TagReviews.SAMPLE_HOLD_MS);
		try
		{
			return launcher.launchProcess();
		}
		catch (final OperationException ex)
		{
			LlmTagging.releaseAutomatic(assetId);
			throw ex;
		}
	}

	/** Whether the session may launch the sample workflow of this asset ({@code WorkflowEngine.isUserAuthorizedToLaunch}). */
	public static boolean maySample(final Adaptation pAsset, final Session pSession)
	{
		try
		{
			return FieldAccess.of(pSession).mayLaunch(pAsset.getHome().getRepository(), ProcessWorkflows.forAsset(ProcessWorkflows.SAMPLE, pAsset).publication);
		}
		catch (final RuntimeException unknown)
		{
			return false;
		}
	}

	/** True while a workflow instance runs; false when it ended or the key is unknown. */
	public static boolean running(final Repository pRepository, final Session pSession, final String pInstance)
	{
		try
		{
			return WorkflowEngine.getFromRepository(pRepository, pSession).isProcessInstanceRunning(ProcessInstanceKey.parse(pInstance));
		}
		catch (final RuntimeException ex)
		{
			return false;
		}
	}

	/**
	 * Where a tag proposed by the model stands on a column: {@code IN_PLACE} (on the column, or accepted),
	 * {@code PENDING}, {@code REJECTED} (second item: the strongest rejected confidence), {@code LOW} (new,
	 * under the minimum confidence), {@code NEW}, or {@code GONE} when the column left the catalog.
	 */
	public static String[] proposalState(final Adaptation pDataset, final String pColumnId, final String pTag, final int pConfidence, final int pMinConfidence)
	{
		final Adaptation column = pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pColumnId));
		if (column == null)
		{
			return new String[] { "GONE", "0" };
		}
		if (Tagging.hasTag(column, pTag))
		{
			return new String[] { "IN_PLACE", "0" };
		}
		boolean pending = false;
		boolean inPlace = false;
		int rejected = -1;
		for (final Adaptation s : TagReviews.suggestionsOf(pDataset, pColumnId, pTag))
		{
			final String status = s.getString(CatalogPaths.TagSuggestion.STATUS);
			if ("PENDING".equals(status)) pending = true;
			else if ("REJECTED".equals(status)) rejected = Math.max(rejected, TagReviews.confidenceOf(s));
			else inPlace = true;
		}
		if (inPlace) return new String[] { "IN_PLACE", "0" };
		if (pending) return new String[] { "PENDING", "0" };
		if (rejected >= 0) return new String[] { "REJECTED", String.valueOf(rejected) };
		return new String[] { pConfidence < pMinConfidence ? "LOW" : "NEW", "0" };
	}

	/** The suggestion of a tag on a column, as a list of zero or one: (column, tag) is the primary key (audit D-07). */
	static List<Adaptation> suggestionsOf(final Adaptation pDataset, final String pColumnId, final String pTag)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>(1);
		final Adaptation s = CatalogRecords.tagSuggestion(pDataset, pColumnId, pTag);
		if (s != null) out.add(s);
		return out;
	}

	static int confidenceOf(final Adaptation pSuggestion)
	{
		final Object value = pSuggestion.get(CatalogPaths.TagSuggestion.CONFIDENCE);
		return value instanceof Number ? ((Number) value).intValue() : 0;
	}

	/** One decision on a tag the model proposed: {@code ACCEPT}, {@code REVIEW} (pending, through the review) or {@code REJECT}. */
	public static final class Choice
	{
		public final String columnId;
		public final String tag;
		public final String action;
		public final int confidence;
		public final String evidence;

		public Choice(final String pColumnId, final String pTag, final String pAction, final int pConfidence, final String pEvidence)
		{
			this.columnId = pColumnId;
			this.tag = pTag;
			this.action = pAction;
			this.confidence = pConfidence;
			this.evidence = pEvidence;
		}
	}

	/**
	 * Writes the decisions taken on the model's proposals, in one transaction. A proposal that matches a
	 * pending suggestion decides that suggestion; otherwise a suggestion of origin {@code LLM} is created —
	 * {@code ACCEPTED} (and the tag applied), {@code PENDING} (the review opens as usual) or
	 * {@code REJECTED} (so the rejection memory keeps the model from proposing it again). A tag already on
	 * the column only takes {@code REMOVE}: its accepted suggestions are rejected (the trigger takes the tag
	 * back), or, for a tag set without a suggestion, a rejected one is recorded and the tag taken back here.
	 * Returns {accepted, sent to review, rejected, unchanged, removed}.
	 */
	public static int[] decideProposals(final ProcedureContext pContext, final Adaptation pDataset, final List<Choice> pChoices, final String pComment)
		throws OperationException
	{
		final int[] counts = new int[5];
		final String comment = pComment == null || pComment.trim().isEmpty() ? null : pComment.trim().length() > 1000 ? pComment.trim().substring(0, 1000) : pComment.trim();
		final String userId = pContext.getSession().getUserReference().getUserId();
		for (final Choice choice : pChoices)
		{
			final Adaptation column = pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(choice.columnId));
			final Adaptation tag = pDataset.getTable(CatalogPaths.TAG).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(choice.tag));
			if ("REMOVE".equals(choice.action))
			{
				if (column == null || tag == null)
				{
					counts[3]++;
					continue;
				}
				boolean carried = false;
				for (final Adaptation s : TagReviews.suggestionsOf(pDataset, choice.columnId, choice.tag))
				{
					final String status = s.getString(CatalogPaths.TagSuggestion.STATUS);
					if ("ACCEPTED".equals(status) || "APPLIED".equals(status))
					{
						TagReviews.setStatus(pContext, s, "REJECTED", comment);
						carried = true;
					}
				}
				final Adaptation after = pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(column.getOccurrencePrimaryKey());
				if (after != null && Tagging.hasTag(after, choice.tag))
				{
					if (!carried)
					{
						TagReviews.createFromModel(pContext, pDataset, after, choice, "REJECTED", comment, userId);
					}
					Tagging.unapply(pContext, pDataset, after, tag);
					carried = true;
				}
				counts[carried ? 4 : 3]++;
				continue;
			}
			if (column == null || tag == null || Tagging.hasTag(column, choice.tag))
			{
				counts[3]++;
				continue;
			}
			Adaptation pending = null;
			boolean inPlace = false;
			int rejected = -1;
			for (final Adaptation s : TagReviews.suggestionsOf(pDataset, choice.columnId, choice.tag))
			{
				final String status = s.getString(CatalogPaths.TagSuggestion.STATUS);
				if ("PENDING".equals(status)) pending = s;
				else if ("REJECTED".equals(status)) rejected = Math.max(rejected, TagReviews.confidenceOf(s));
				else inPlace = true;
			}
			if ("ACCEPT".equals(choice.action) && !inPlace)
			{
				if (pending != null)
				{
					TagReviews.setStatus(pContext, pending, "ACCEPTED", comment);
				}
				else
				{
					TagReviews.createFromModel(pContext, pDataset, column, choice, "ACCEPTED", comment, userId);
					Tagging.apply(pContext, pDataset, column, tag);
				}
				counts[0]++;
			}
			else if ("REVIEW".equals(choice.action) && !inPlace && pending == null)
			{
				TagReviews.createFromModel(pContext, pDataset, column, choice, "PENDING", null, null);
				counts[1]++;
			}
			else if ("REJECT".equals(choice.action) && !inPlace && (pending != null || rejected < choice.confidence))
			{
				if (pending != null)
				{
					TagReviews.setStatus(pContext, pending, "REJECTED", comment);
				}
				else
				{
					TagReviews.createFromModel(pContext, pDataset, column, choice, "REJECTED", comment, userId);
				}
				counts[2]++;
			}
			else
			{
				counts[3]++;
			}
		}
		return counts;
	}

	static void setStatus(final ProcedureContext pContext, final Adaptation pSuggestion, final String pStatus, final String pComment) throws OperationException
	{
		final ValueContextForUpdate update = pContext.getContext(pSuggestion.getAdaptationName());
		update.setValue(pStatus, CatalogPaths.TagSuggestion.STATUS);
		if (pComment != null) update.setValue(pComment, CatalogPaths.TagSuggestion.DECISION_COMMENT);
		pContext.doModifyContent(pSuggestion, update);
	}

	/**
	 * A suggestion of origin LLM; a decided one records who, when and for whom (no trigger stamps a creation). Audit D-07:
	 * (column, tag) is the primary key, so a suggestion already there for the tag (a rejection, a pending one) is rewritten
	 * as the model's instead of being doubled.
	 */
	static void createFromModel(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final Choice pChoice, final String pStatus,
		final String pComment, final String pUserId) throws OperationException
	{
		final AdaptationTable table = pDataset.getTable(CatalogPaths.TAG_SUGGESTION);
		final Adaptation existing = CatalogRecords.tagSuggestion(pDataset, pChoice.columnId, pChoice.tag);
		final ValueContextForUpdate row = existing == null ? pContext.getContextForNewOccurrence(table) : pContext.getContext(existing.getAdaptationName());
		if (existing != null)
		{
			Tagging.clearDecision(row);
		}
		String evidence = (pChoice.evidence == null ? "Language model" : pChoice.evidence) + " (asked on demand by " + pContext.getSession().getUserReference().getUserId() + ")";
		if (evidence.length() > 2000) evidence = evidence.substring(0, 1999);
		if (existing == null)
		{
			row.setValue(pChoice.columnId, CatalogPaths.TagSuggestion.COLUMN);
			row.setValue(pChoice.tag, CatalogPaths.TagSuggestion.TAG);
		}
		row.setValue("LLM", CatalogPaths.TagSuggestion.ORIGIN);
		row.setValue(Integer.valueOf(Math.max(0, Math.min(100, pChoice.confidence))), CatalogPaths.TagSuggestion.CONFIDENCE);
		row.setValue(evidence, CatalogPaths.TagSuggestion.EVIDENCE);
		row.setValue(pStatus, CatalogPaths.TagSuggestion.STATUS);
		row.setValue(new Date(), CatalogPaths.TagSuggestion.SUGGESTED_AT);
		if (pUserId != null)
		{
			row.setValue(pUserId, CatalogPaths.TagSuggestion.DECIDED_BY);
			row.setValue(new Date(), CatalogPaths.TagSuggestion.DECIDED_AT);
			if (pComment != null) row.setValue(pComment, CatalogPaths.TagSuggestion.DECISION_COMMENT);
			if (row.getNode(CatalogPaths.TagSuggestion.ON_BEHALF_OF) != null)
			{
				final Adaptation asset = pDataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pColumn.getString(CatalogPaths.Column.ASSET)));
				final Repository repository = pDataset.getHome().getRepository();
				row.setValue(asset == null ? null : Stewardship.onBehalfOf(repository, Stewardship.forTagReview(repository, pDataset, asset), pUserId),
					CatalogPaths.TagSuggestion.ON_BEHALF_OF);
			}
		}
		if (existing == null)
		{
			pContext.doCreateOccurrence(row, table);
		}
		else
		{
			pContext.doModifyContent(existing, row);
		}
	}

	// ------------------------------------------------------------------ catch-up of the suggestions already pending

	static final BackgroundWork WORK = new BackgroundWork("data-catalog-tag-reviews");

	/** Repository shutdown or module unregistration: the startup sweep, waiting or running, stops. True when its thread ended within the wait. */
	public static boolean shutdown(final long pWaitMs)
	{
		return TagReviews.WORK.stop(pWaitMs);
	}

	/**
	 * Repository startup: opens, once the workflow engine is up, the review of every asset whose
	 * suggestions were already pending ({@code -Debx.catalog.tagReview.openOnStartup}, default true,
	 * after {@code -Debx.catalog.tagReview.startupDelaySeconds}, default 120). Only the creation of a
	 * suggestion opens a review; this catches up what was pending before, or pending while no review
	 * workflow was published.
	 */
	public static void install(final Repository pRepository, final Session pSession)
	{
		if (!TagReviews.enabled() || "false".equalsIgnoreCase(System.getProperty("ebx.catalog.tagReview.openOnStartup", "true").trim()))
		{
			return;
		}
		long delay = 120L;
		try
		{
			delay = Long.parseLong(System.getProperty("ebx.catalog.tagReview.startupDelaySeconds", "120").trim());
		}
		catch (final NumberFormatException ex)
		{
			delay = 120L;
		}
		TagReviews.WORK.start();
		TagReviews.WORK.schedule(new StartupSweep(pRepository, pSession), Math.max(0L, delay), TimeUnit.SECONDS);
	}

	static final class StartupSweep implements Runnable
	{
		final Repository repository;
		final Session session;

		StartupSweep(final Repository pRepository, final Session pSession)
		{
			this.repository = pRepository;
			this.session = pSession;
		}

		@Override
		public void run()
		{
			try
			{
				final int[] counts = TagReviews.openAll(this.repository, this.session);
				LoggingCategory.getKernel().info("[data-catalog] tag reviews at startup: " + counts[0] + " asset(s) with pending suggestions, " + counts[1] + " review(s) opened");
			}
			catch (final Throwable ex)
			{
				LoggingCategory.getKernel().warn("[data-catalog] tag reviews at startup failed: " + (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
			}
		}
	}

	/** Column keys in one predicate: longer lists are read in several requests. */
	static final int COLUMN_CHUNK = 100;

	/** {@code (./columnKey='a' or ./columnKey='b')} predicates, {@code pChunk} keys each, keys quoted; empty for no key. Pure. */
	static List<String> columnKeyPredicates(final Set<String> pKeys, final int pChunk)
	{
		final List<String> out = new ArrayList<String>();
		StringBuilder sb = new StringBuilder();
		int n = 0;
		for (final String key : pKeys)
		{
			sb.append(n == 0 ? "(" : " or ").append("./columnKey='").append(key.replace("'", "''")).append('\'');
			if (++n == pChunk)
			{
				out.add(sb.append(')').toString());
				sb = new StringBuilder();
				n = 0;
			}
		}
		if (n > 0) out.add(sb.append(')').toString());
		return out;
	}

	/**
	 * Opens the review of every asset that has pending suggestions and no running review, one
	 * transaction per asset. Returns {assets with pending suggestions, reviews opened}.
	 */
	public static int[] openAll(final Repository pRepository, final Session pSession)
	{
		final Adaptation dataset = CatalogInstaller.dataset(pRepository);
		if (dataset == null || !TagReviews.enabled())
		{
			return new int[] { 0, 0 };
		}
		final Request pending = dataset.getTable(CatalogPaths.TAG_SUGGESTION).createRequest();
		pending.setXPathFilter("./status='PENDING'");
		final Set<String> assetIds = new LinkedHashSet<String>();
		final AdaptationTable columns = dataset.getTable(CatalogPaths.COLUMN);
		// audit D2-11: the pending suggestions are read once (one request, bounded by status), their columns once per chunk of keys
		final Set<String> columnIds = new LinkedHashSet<String>();
		for (final Adaptation s : Tagging.rows(pending))
		{
			final String columnId = s.getString(CatalogPaths.TagSuggestion.COLUMN);
			if (columnId != null && !columnId.isEmpty()) columnIds.add(columnId);
		}
		for (final String predicate : TagReviews.columnKeyPredicates(columnIds, TagReviews.COLUMN_CHUNK))
		{
			final Request byKeys = columns.createRequest();
			byKeys.setXPathFilter(predicate);
			for (final Adaptation column : Tagging.rows(byKeys))
			{
				if (column.getString(CatalogPaths.Column.ASSET) != null) assetIds.add(column.getString(CatalogPaths.Column.ASSET));
			}
		}
		final int[] opened = new int[1];
		for (final String assetId : assetIds)
		{
			if (Thread.currentThread().isInterrupted())
			{
				break; // the repository is stopping (startup sweep): the next start catches up what is left
			}
			final ProcedureResult result = ProgrammaticService.createForSession(pSession, dataset.getHome()).execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					pContext.setAllPrivileges(true);
					final Adaptation asset = dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(assetId));
					if (asset == null)
					{
						return;
					}
					final String before = asset.getString(CatalogPaths.Asset.TAG_REVIEW_INSTANCE);
					TagReviews.ensureReview(pContext, dataset, asset);
					final String after = dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(asset.getOccurrencePrimaryKey()).getString(CatalogPaths.Asset.TAG_REVIEW_INSTANCE);
					if (after != null && !after.equals(before))
					{
						opened[0]++;
					}
				}
			});
			if (result.hasFailed())
			{
				LoggingCategory.getKernel().warn("[data-catalog] tag review of asset " + assetId + " not opened: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			}
		}
		return new int[] { assetIds.size(), opened[0] };
	}
}
