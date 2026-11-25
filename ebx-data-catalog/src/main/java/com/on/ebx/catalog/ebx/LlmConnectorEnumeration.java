package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.ValueContext;
import com.orchestranetworks.instance.ValueContextForValidation;
import com.orchestranetworks.schema.ConstraintContext;
import com.orchestranetworks.schema.ConstraintEnumeration;
import com.orchestranetworks.schema.Path;

/**
 * Values of {@code TaggingSettings.llmConnector}: the {@code llm} connectors of ebx-connectors, read
 * from the Connectors dataset as data (no call to ebx-connectors code). Never blocks a save: a
 * connector deleted later only shows as a validation error.
 */
public final class LlmConnectorEnumeration implements ConstraintEnumeration<String>
{
	// audit D-18: the fields of a connector row, named and checked in ConnectorsContract
	static final Path ID = ConnectorsContract.Connector.ID;
	static final Path LABEL = ConnectorsContract.Connector.LABEL;
	static final Path TYPE = ConnectorsContract.Connector.TYPE;
	static final Path ACTIVE = ConnectorsContract.Connector.ACTIVE;

	@Override
	public void setup(final ConstraintContext pContext)
	{
		pContext.setBlocksCommitToNever();
	}

	@Override
	public List<String> getValues(final ValueContext pContext)
	{
		final List<String> out = new ArrayList<String>();
		final Adaptation connectors = ConnectorsContract.dataset(pContext.getHome().getRepository(), ConnectorsContract.Feature.LANGUAGE_MODEL);
		if (connectors == null)
		{
			return out;
		}
		for (final Adaptation row : Tagging.rows(connectors.getTable(CatalogFlows.CONNECTOR).createRequest()))
		{
			final String type = row.getString(LlmConnectorEnumeration.TYPE);
			if (type != null && "llm".equalsIgnoreCase(type.trim()))
			{
				out.add(row.getString(LlmConnectorEnumeration.ID));
			}
		}
		return out;
	}

	@Override
	public String displayOccurrence(final String pValue, final ValueContext pContext, final Locale pLocale)
	{
		final Adaptation connectors = pValue == null ? null : ConnectorsContract.dataset(pContext.getHome().getRepository(), ConnectorsContract.Feature.LANGUAGE_MODEL);
		final Adaptation row = connectors == null ? null : connectors.getTable(CatalogFlows.CONNECTOR).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pValue));
		if (row == null)
		{
			return pValue;
		}
		final String label = row.getString(LlmConnectorEnumeration.LABEL);
		final boolean inactive = Boolean.FALSE.equals(row.get(LlmConnectorEnumeration.ACTIVE));
		return (label == null || label.trim().isEmpty() ? pValue : label.trim() + " (" + pValue + ")")
				+ (inactive ? com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, "llmConnector.inactive") : "");
	}

	@Override
	public void checkOccurrence(final String pValue, final ValueContextForValidation pContext)
	{
		if (pValue == null || pValue.trim().isEmpty())
		{
			return;
		}
		final com.orchestranetworks.instance.Repository repository = pContext.getHome().getRepository();
		if (ConnectorsContract.installed(repository) != null && !ConnectorsContract.missing(repository, ConnectorsContract.Feature.LANGUAGE_MODEL).isEmpty())
		{
			// audit D-18: the installed ebx-connectors lacks what the passes read: say so rather than "not an llm connector"
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "connectors.incompatible.short",
				String.join(", ", ConnectorsContract.missing(repository, ConnectorsContract.Feature.LANGUAGE_MODEL))));
			return;
		}
		if (!this.getValues(pContext).contains(pValue))
		{
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "llmConnector.notLlm", pValue));
		}
	}

	@Override
	public String toUserDocumentation(final Locale pLocale, final ValueContext pContext)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, "llmConnector.doc");
	}
}
