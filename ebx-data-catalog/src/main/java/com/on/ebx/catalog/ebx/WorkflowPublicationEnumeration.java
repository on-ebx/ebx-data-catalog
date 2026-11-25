package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.instance.ValueContext;
import com.orchestranetworks.instance.ValueContextForValidation;
import com.orchestranetworks.schema.ConstraintContext;
import com.orchestranetworks.schema.ConstraintEnumeration;
import com.orchestranetworks.workflow.PublishedProcess;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * Values of {@code ProcessWorkflow.publication} (lot 23): the workflow publications of the instance,
 * listed by the workflow engine without a session. Never blocks a save: a publication removed later only
 * shows as a validation error. Whether a publication fits its process is checked on save by
 * {@code ProcessWorkflowTrigger}, which has the session that check needs.
 */
public final class WorkflowPublicationEnumeration implements ConstraintEnumeration<String>
{
	@Override
	public void setup(final ConstraintContext pContext)
	{
		pContext.setBlocksCommitToNever();
	}

	@Override
	public List<String> getValues(final ValueContext pContext)
	{
		return WorkflowPublicationEnumeration.publications(pContext.getHome().getRepository());
	}

	/** Names of the published workflows, sorted; empty when the engine cannot list them. */
	static List<String> publications(final Repository pRepository)
	{
		final List<String> out = new ArrayList<String>();
		try
		{
			final WorkflowEngine engine = WorkflowEngine.getFromRepository(pRepository, null);
			for (final PublishedProcessKey key : engine.getPublishedKeys())
			{
				if (key != null && !key.isDisabled() && !out.contains(key.getName()) && engine.getPublishedProcess(key) != null)
				{
					out.add(key.getName());
				}
			}
		}
		catch (final RuntimeException ex)
		{
			// the workflow engine cannot list its publications yet: the value is still checked on save
		}
		Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
		return out;
	}

	@Override
	public String displayOccurrence(final String pValue, final ValueContext pContext, final Locale pLocale)
	{
		if (pValue == null)
		{
			return null;
		}
		try
		{
			final PublishedProcess published = WorkflowEngine.getFromRepository(pContext.getHome().getRepository(), null)
				.getPublishedProcess(PublishedProcessKey.forName(pValue.trim()));
			final UserMessage label = published == null ? null : published.getLabel();
			final String text = label == null ? null : label.formatMessage(pLocale == null ? Locale.ENGLISH : pLocale);
			return text == null || text.trim().isEmpty() || text.trim().equals(pValue.trim()) ? pValue : text.trim() + " (" + pValue.trim() + ")";
		}
		catch (final RuntimeException ex)
		{
			return pValue;
		}
	}

	@Override
	public void checkOccurrence(final String pValue, final ValueContextForValidation pContext)
	{
		if (pValue == null || pValue.trim().isEmpty())
		{
			return;
		}
		if (!WorkflowPublicationEnumeration.publications(pContext.getHome().getRepository()).contains(pValue.trim()))
		{
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "validation.publication.unknown", pValue));
		}
	}

	@Override
	public String toUserDocumentation(final Locale pLocale, final ValueContext pContext)
	{
		return pLocale != null && "fr".equals(pLocale.getLanguage())
			? "Une publication de workflow de l'instance."
			: "A workflow publication of the instance.";
	}
}
