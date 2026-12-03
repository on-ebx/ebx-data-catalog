package com.on.ebx.catalog.ebx.ui;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.on.ebx.catalog.ebx.PolicyRegistry;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * The "Governance policies" tab of an asset, a column or a tag: the written rules (a retention rule, a privacy policy, a usage
 * restriction) the record falls under because of its tags. A policy is a row of the register {@code /root/Policy} (who answers for
 * it, since when, the document that states it); a tag is linked to exact versions of policies; this tab lists, for each tag of the
 * record, the versions it is linked to and whether each is in force today. It documents: nothing here is enforced at a source,
 * and nothing can be changed from here ({@link PolicyRegistry}). Read with the catalog right STEWARD.
 */
final class PolicyAssociationsPane implements UIFormPane
{
	static final String CSS = "catalog/policies.css";
	static final String CSS_VERSION = "?v=1";

	@Override
	public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
	{
		pWriter.add(ThemeTokens.style(pContext)); // audit D-26: the colours of the perspective that displays the screen
		pWriter.add("<link rel='stylesheet' href='" + FormHtml.esc(pWriter.getURLForResource(ResourceType.STYLESHEET, PolicyAssociationsPane.CSS)) + PolicyAssociationsPane.CSS_VERSION + "'/>");
		final Locale locale = pContext.getLocale();
		final Adaptation record = pContext.getCurrentRecord();
		final String kind = record == null ? "asset" : PolicyAssociationsPane.kind(record);
		pWriter.add("<section class='ftpo'><h3>" + PolicyAssociationsPane.text(locale, "title") + "</h3><p class='ftpo-lead'>" + PolicyAssociationsPane.text(locale, "lead." + kind)
			+ "</p><p class='ftpo-scope'>" + PolicyAssociationsPane.text(locale, "noEnforcement") + "</p>");
		// audit D-09: the right STEWARD (CatalogRights), no longer the EBX administrator alone
		if (!CatalogRights.has(pContext.getSession(), CatalogRights.pane(CatalogRights.PANE_POLICIES)))
		{
			pWriter.add("<p>" + PolicyAssociationsPane.text(locale, "adminOnly") + "</p></section>");
			return;
		}
		if (record == null)
		{
			pWriter.add("<p>" + PolicyAssociationsPane.text(locale, "saveFirst") + "</p></section>");
			return;
		}
		try
		{
			pWriter.add(PolicyAssociationsPane.render(PolicyRegistry.effectiveForRecord(pContext.getSession(), record.getContainer(), record), locale,
				PolicyAssociationsPane.registered(pContext, record.getContainer())));
		}
		catch (final RuntimeException unavailable)
		{
			pWriter.add("<p role='status'>" + PolicyAssociationsPane.text(locale, "unavailable") + "</p>");
		}
		pWriter.add("</section>");
	}

	/** "asset", "column" or "tag": the sentence of the tab names what it is about. */
	private static String kind(final Adaptation pRecord)
	{
		final String table = pRecord.getContainerTable().getTablePath().getLastStep().format();
		return "Column".equals(table) ? "column" : "Tag".equals(table) ? "tag" : "asset";
	}

	/** How many policies the register holds for this reader (0, 1, or 2 for "several"); -1 when it cannot be read. */
	private static int registered(final UIFormContext pContext, final Adaptation pDataset)
	{
		try
		{
			final Request request = pDataset.getTable(CatalogPaths.POLICY).createRequest();
			request.setSession(pContext.getSession());
			final RequestResult result = request.execute();
			try
			{
				int n = 0;
				while (n < 2 && result.nextAdaptation() != null)
				{
					n++;
				}
				return n;
			}
			finally
			{
				result.close();
			}
		}
		catch (final RuntimeException denied)
		{
			return -1;
		}
	}

	/** The text of a screen label, escaped for HTML. */
	private static String text(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return FormHtml.esc(Messages.get(PolicyAssociationsPane.class, pLocale, "policyAssoc." + pKey, pArgs));
	}

	static String render(final JsonNode pResult)
	{
		return PolicyAssociationsPane.render(pResult, Locale.ENGLISH, -1);
	}

	/**
	 * The body of the tab from what {@link PolicyRegistry#effectiveForRecord} found. {@code pRegistered}: how many policies the
	 * register holds (-1: unknown), to say why nothing is listed. Every value is escaped.
	 */
	static String render(final JsonNode pResult, final Locale pLocale, final int pRegistered)
	{
		final StringBuilder h = new StringBuilder();
		final JsonNode byTag = pResult.path("associationsByTag");
		int links = 0;
		for (final JsonNode items : byTag)
		{
			links += items.size();
		}
		if (links == 0)
		{
			// why nothing is listed, and what would list something
			final String why = pRegistered == 0 ? "none.register" : byTag.size() == 0 ? "none.tags" : "none.links";
			return h.append("<div class='ftpo-empty'><strong>").append(PolicyAssociationsPane.text(pLocale, "none")).append("</strong><p>")
				.append(PolicyAssociationsPane.text(pLocale, why)).append("</p><p>").append(PolicyAssociationsPane.text(pLocale, "none.how")).append("</p></div>").toString();
		}
		h.append("<div class='ftpo-scroll'><table class='ftpo-table'><thead><tr>");
		for (final String column : new String[] { "tag", "policy", "type", "resolution", "owner", "period", "reference" })
		{
			h.append("<th>").append(PolicyAssociationsPane.text(pLocale, "col." + column)).append("</th>");
		}
		h.append("</tr></thead><tbody>");
		final Iterator<Map.Entry<String, JsonNode>> tags = byTag.fields();
		while (tags.hasNext())
		{
			final Map.Entry<String, JsonNode> tag = tags.next();
			for (final JsonNode item : tag.getValue())
			{
				final JsonNode d = item.path("definition");
				final String state = item.path("resolution").asText();
				h.append("<tr><td>").append(FormHtml.esc(tag.getKey())).append("</td><td>").append(FormHtml.esc(item.path("binding").path("id").asText())).append("<small>")
					.append(PolicyAssociationsPane.text(pLocale, "version", item.path("binding").path("version").asText())).append("</small></td><td>")
					.append(FormHtml.esc(d.path("type").asText(""))).append("</td><td><span class='ftpo-state ").append("RESOLVED".equals(state) ? "ok" : "off").append("' title='")
					.append(FormHtml.esc(state)).append("'>").append(PolicyAssociationsPane.text(pLocale, "state." + PolicyAssociationsPane.known(state))).append("</span></td><td>")
					.append(FormHtml.esc(d.path("owner").asText(""))).append("</td><td>").append(FormHtml.esc(PolicyAssociationsPane.period(d, pLocale))).append("</td><td>")
					.append(PolicyAssociationsPane.reference(d.path("authoritativeReference").asText(""))).append("</td></tr>");
			}
		}
		h.append("</tbody></table></div>");
		final JsonNode conflicts = pResult.path("conflicts");
		if (conflicts.size() > 0)
		{
			h.append("<div class='ftpo-warn' role='status'>").append(PolicyAssociationsPane.text(pLocale, "conflicts")).append("<ul>");
			for (final JsonNode conflict : conflicts)
			{
				final StringBuilder versions = new StringBuilder();
				for (final JsonNode version : conflict.path("policyVersions"))
				{
					versions.append(versions.length() == 0 ? "" : ", ").append(version.asText());
				}
				h.append("<li>").append(PolicyAssociationsPane.text(pLocale, "conflict", conflict.path("type").asText(), versions.toString())).append("</li>");
			}
			h.append("</ul></div>");
		}
		return h.toString();
	}

	/** A state this screen has a sentence for; anything else reads as "to check". */
	private static String known(final String pState)
	{
		for (final String state : new String[] { "RESOLVED", "NOT_ACTIVE", "INCOMPLETE_DEFINITION", "INVALID_INTERVAL", "NOT_YET_EFFECTIVE", "EXPIRED", "MISSING_VERSION",
			"LEGACY_UNRESOLVED", "INACTIVE_TAG" })
		{
			if (state.equals(pState))
			{
				return state;
			}
		}
		return "OTHER";
	}

	/** "since 2026-01-01", "2026-01-01 to 2027-01-01", or nothing. */
	private static String period(final JsonNode pDefinition, final Locale pLocale)
	{
		final String from = PolicyAssociationsPane.day(pDefinition.path("effectiveFrom").asText(""));
		final String to = PolicyAssociationsPane.day(pDefinition.path("effectiveTo").asText(""));
		if (from.isEmpty())
		{
			return "";
		}
		return to.isEmpty() ? Messages.get(PolicyAssociationsPane.class, pLocale, "policyAssoc.since", from) : Messages.get(PolicyAssociationsPane.class, pLocale, "policyAssoc.fromTo", from, to);
	}

	private static String day(final String pInstant)
	{
		return pInstant == null || pInstant.length() < 10 || "null".equals(pInstant) ? "" : pInstant.substring(0, 10);
	}

	/** The reference of a policy: a link when it is a web address (http or https, nothing else), its text otherwise. */
	private static String reference(final String pReference)
	{
		final String text = FormHtml.esc(pReference);
		return pReference.matches("https?://[^\\s\"'<>]{1,1900}") ? "<a href=\"" + text + "\" target=\"_blank\" rel=\"noopener noreferrer\">" + text + "</a>" : text;
	}
}
