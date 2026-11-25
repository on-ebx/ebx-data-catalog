package com.on.ebx.catalog.ebx.workflow;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.People;
import com.on.ebx.catalog.ebx.Stewardship;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.workflow.CreationWorkItemSpec;
import com.orchestranetworks.workflow.UserTask;
import com.orchestranetworks.workflow.UserTaskCreationContext;

/**
 * Who gets the tag review ({@code CatalogTagReview}), lot 17: the steward of the asset, else its owner,
 * else the domain's steward, else the domain's owner ({@link Stewardship#forTagReview}). Allocated to
 * that person's EBX user, offered to their EBX role, or — no usable EBX access, or nobody responsible —
 * offered to the governance profile of {@code GovernanceSettings}, the label saying on whose behalf.
 * {@code fallbackProfile} only applies while the settings record does not exist. Declared as the user
 * task's extension in the workflow model.
 */
public final class TagReviewUserTask extends UserTask
{
	private String fallbackProfile = "Badministrator";

	@Override
	public void handleCreate(final UserTaskCreationContext pContext) throws OperationException
	{
		final Repository repository = pContext.getRepository();
		final Adaptation dataset = People.dataset(repository);
		final String assetId = pContext.isVariableDefined("assetId") ? pContext.getVariableString("assetId") : null;
		final Adaptation asset = dataset == null || assetId == null || assetId.trim().isEmpty() ? null
			: dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(assetId.trim()));
		final Stewardship.Settings settings = Stewardship.settings(dataset);
		if (!settings.fromRecord && this.fallbackProfile != null && !this.fallbackProfile.trim().isEmpty())
		{
			settings.fallbackProfile = this.fallbackProfile.trim();
		}
		final Stewardship.Responsible responsible = Stewardship.forTagReview(repository, dataset, asset);
		final CreationWorkItemSpec spec = Stewardship.workItem(responsible, settings);
		final String label = pContext.isVariableDefined("assetLabel") ? pContext.getVariableString("assetLabel") : null;
		if (label != null && !label.trim().isEmpty())
		{
			// audit D-23: the label reads in the inbox reader's language
			spec.setSpecificLabel(TagReviewUserTask.label("workflow.tagReview", responsible, label.trim()));
		}
		pContext.createWorkItem(spec);
	}

	public String getFallbackProfile()
	{
		return this.fallbackProfile;
	}

	public void setFallbackProfile(final String pFallbackProfile)
	{
		this.fallbackProfile = pFallbackProfile;
	}

	/** A work item label in every locale of the bundles: the text of {@code pKey}, then the responsible's suffix. */
	static UserMessage label(final String pKey, final Stewardship.Responsible pResponsible, final Object... pArgs)
	{
		final String suffix = Stewardship.labelSuffixKey(pResponsible);
		final com.onwbp.base.text.UserMessageString message = new com.onwbp.base.text.UserMessageString();
		final Class<?> bundle = com.on.ebx.catalog.ebx.ui.Messages.class;
		message.setStringForDefault(TagReviewUserTask.text(bundle, java.util.Locale.ENGLISH, pKey, suffix, pResponsible, pArgs));
		for (final java.util.Locale locale : com.on.ebx.catalog.ebx.ui.Messages.LOCALES)
		{
			message.setString(locale, TagReviewUserTask.text(bundle, locale, pKey, suffix, pResponsible, pArgs));
		}
		return message;
	}

	private static String text(final Class<?> pBundle, final java.util.Locale pLocale, final String pKey, final String pSuffix, final Stewardship.Responsible pResponsible,
		final Object[] pArgs)
	{
		final String main = com.on.ebx.catalog.ebx.ui.Messages.get(pBundle, pLocale, pKey, pArgs);
		return pSuffix == null ? main : main + " " + com.on.ebx.catalog.ebx.ui.Messages.get(pBundle, pLocale, pSuffix, pResponsible.name);
	}
}
