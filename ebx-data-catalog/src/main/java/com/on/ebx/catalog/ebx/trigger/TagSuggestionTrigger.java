package com.on.ebx.catalog.ebx.trigger;

import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.Stewardship;
import com.on.ebx.catalog.ebx.TagReviews;
import com.on.ebx.catalog.ebx.Tagging;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.schema.trigger.AfterCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.AfterModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.schema.trigger.ValueChange;
import com.orchestranetworks.service.OperationException;

/**
 * Declared on {@code /root/TagSuggestion}:
 * <ul>
 * <li>a PENDING suggestion, new or reopened, opens the tag review of its asset when none is running ({@link TagReviews});</li>
 * <li>ACCEPTED applies the tag to the column (tags, sensitivity, asset sensitivity);</li>
 * <li>REJECTED on a suggestion that was ACCEPTED or APPLIED takes the tag back ({@link Tagging#unapply});</li>
 * <li>ACCEPTED and REJECTED get the decision time and user.</li>
 * </ul>
 */
public final class TagSuggestionTrigger extends TableTrigger
{
	private String enabled = "true";

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to validate
	}

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}

	/** The body of {@link #handleAfterCreate}, run with all privileges (ModuleWrites). */
	void afterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		final Adaptation suggestion = pContext.getAdaptationOccurrence();
		if (!"true".equalsIgnoreCase(this.enabled) || !"PENDING".equals(suggestion.getString(CatalogPaths.TagSuggestion.STATUS)))
		{
			return;
		}
		final Adaptation dataset = suggestion.getContainer();
		TagReviews.ensureReview(pContext.getProcedureContext(), dataset, TagReviews.assetOf(dataset, suggestion));
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		final ValueChange change = pContext.getChanges().getChange(CatalogPaths.TagSuggestion.STATUS);
		if (change == null)
		{
			return;
		}
		final String status = String.valueOf(change.getValueAfter());
		if ("ACCEPTED".equals(status) || "REJECTED".equals(status))
		{
			if (pContext.getOccurrenceContextForUpdate().getValue(CatalogPaths.TagSuggestion.DECIDED_AT) == null
				|| !status.equals(change.getValueBefore()))
			{
				pContext.getOccurrenceContextForUpdate().setValue(new Date(), CatalogPaths.TagSuggestion.DECIDED_AT);
				final String userId = pContext.getSession().getUserReference().getUserId();
				pContext.getOccurrenceContextForUpdate().setValue(userId, CatalogPaths.TagSuggestion.DECIDED_BY);
				// lot 17: the steward (or owner) the decision stands for, when someone else took it
				if (pContext.getOccurrenceContextForUpdate().getNode(CatalogPaths.TagSuggestion.ON_BEHALF_OF) != null)
				{
					final Adaptation suggestion = pContext.getAdaptationOccurrence();
					final Adaptation dataset = suggestion.getContainer();
					final Adaptation asset = TagReviews.assetOf(dataset, suggestion);
					pContext.getOccurrenceContextForUpdate().setValue(asset == null ? null
						: Stewardship.onBehalfOf(dataset.getHome().getRepository(), Stewardship.forTagReview(dataset.getHome().getRepository(), dataset, asset), userId),
						CatalogPaths.TagSuggestion.ON_BEHALF_OF);
				}
			}
		}
	}

	/** The body of {@link #handleAfterModify}, run with all privileges (ModuleWrites). */
	void afterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		final ValueChange change = pContext.getChanges().getChange(CatalogPaths.TagSuggestion.STATUS);
		if (change == null)
		{
			return;
		}
		final String before = String.valueOf(change.getValueBefore());
		final String after = String.valueOf(change.getValueAfter());
		if ("PENDING".equals(after) && "true".equalsIgnoreCase(this.enabled))
		{
			// audit D-07: one row per column and tag, so a tag suggested again after a rejection reopens its row; it opens
			// the review of its asset as a new suggestion does
			final Adaptation suggestion = pContext.getAdaptationOccurrence();
			final Adaptation dataset = suggestion.getContainer();
			TagReviews.ensureReview(pContext.getProcedureContext(), dataset, TagReviews.assetOf(dataset, suggestion));
			return;
		}
		final boolean accept = "ACCEPTED".equals(after);
		final boolean takeBack = "REJECTED".equals(after) && ("ACCEPTED".equals(before) || "APPLIED".equals(before));
		if (!accept && !takeBack)
		{
			return;
		}
		final Adaptation suggestion = pContext.getAdaptationOccurrence();
		final Adaptation dataset = suggestion.getContainer();
		final Adaptation column = dataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(suggestion.getString(CatalogPaths.TagSuggestion.COLUMN)));
		final Adaptation tag = dataset.getTable(CatalogPaths.TAG).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(suggestion.getString(CatalogPaths.TagSuggestion.TAG)));
		if (column == null || tag == null)
		{
			return;
		}
		if (accept)
		{
			Tagging.apply(pContext.getProcedureContext(), dataset, column, tag);
		}
		else
		{
			Tagging.unapply(pContext.getProcedureContext(), dataset, column, tag);
		}
	}

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterCreate(final AfterCreateOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterCreate(pContext));
	}

	/** Audit D-09 (tables): what this trigger writes follows from a write EBX already allowed: the module's bookkeeping, with all privileges. */
	@Override
	public void handleAfterModify(final AfterModifyOccurrenceContext pContext) throws OperationException
	{
		com.on.ebx.catalog.ebx.ModuleWrites.privileged(pContext.getProcedureContext(), () -> this.afterModify(pContext));
	}
}
