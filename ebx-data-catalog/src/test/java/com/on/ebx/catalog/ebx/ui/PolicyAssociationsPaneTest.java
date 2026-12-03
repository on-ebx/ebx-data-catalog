package com.on.ebx.catalog.ebx.ui;

import java.util.Locale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** The Governance policies tab: it says why nothing is listed, names each state in words, and escapes everything it shows. */
public final class PolicyAssociationsPaneTest
{
	public static void main(final String[] pArgs)
	{
		final ObjectNode root = new ObjectMapper().createObjectNode();
		// nothing listed: the reason depends on what is missing
		check(PolicyAssociationsPane.render(root).contains("No policy applies here yet") && PolicyAssociationsPane.render(root).contains("has no tag"), "no tag");
		check(PolicyAssociationsPane.render(root, Locale.ENGLISH, 0).contains("register is empty"), "an empty register is said first");
		root.putObject("associationsByTag").putArray("PII");
		check(PolicyAssociationsPane.render(root, Locale.ENGLISH, 2).contains("None of its tags is linked"), "tags without links");
		check(PolicyAssociationsPane.render(root, Locale.FRENCH, 2).contains("Aucune de ses étiquettes"), "in French");
		check(PolicyAssociationsPane.render(root).contains("Bulk governance"), "and how to list something");

		final ObjectNode item = ((ObjectNode) root.path("associationsByTag")).putArray("<tag>").addObject();
		item.putObject("binding").put("id", "<script>alert(1)</script>").put("version", "v1");
		item.put("resolution", "LEGACY_UNRESOLVED");
		final ObjectNode good = ((ObjectNode) root.path("associationsByTag")).putArray("GDPR").addObject();
		good.putObject("binding").put("id", "RETENTION").put("version", "2026.1");
		good.putObject("definition").put("type", "retention").put("owner", "DPO <y>").put("effectiveFrom", "2026-01-01T00:00:00Z").put("authoritativeReference", "https://intranet.example/policies/retention?v=1&x=2");
		good.put("resolution", "RESOLVED");
		final ObjectNode js = ((ObjectNode) root.path("associationsByTag")).putArray("X").addObject();
		js.putObject("binding").put("id", "P").put("version", "1");
		js.putObject("definition").put("authoritativeReference", "javascript:alert(1)");
		js.put("resolution", "SOMETHING_NEW");
		root.putArray("conflicts").addObject().put("type", "<unsafe>").putArray("policyVersions").add("A@1").add("B@2");
		final String html = PolicyAssociationsPane.render(root);
		check(!html.contains("<script>") && !html.contains("<tag>") && !html.contains("<unsafe>") && !html.contains("<y>"), "dynamic content escaped");
		check(html.contains("Old link, never checked") && html.contains("title='LEGACY_UNRESOLVED'"), "a state in words, its code kept as a tooltip");
		check(html.contains("In force") && html.contains("since 2026-01-01") && html.contains("version 2026.1"), "a policy in force, since when");
		check(html.contains("<a href=\"https://intranet.example/policies/retention?v=1&amp;x=2\" target=\"_blank\" rel=\"noopener noreferrer\">"), "a web reference is a link: " + html);
		check(!html.contains("href=\"javascript:") && html.contains("javascript:alert(1)"), "any other reference stays text");
		check(html.contains("To check"), "a state the screen does not know reads as to check");
		check(html.contains("does not choose between them") && html.contains("A@1, B@2"), "overlapping policies are named, not dumped");
		System.out.println("PASS: governance policies tab (why nothing is listed, states in words, links, escaping, overlaps)");
	}

	static void check(final boolean pOk, final String pWhy)
	{
		if (!pOk)
		{
			throw new AssertionError(pWhy);
		}
	}
}
