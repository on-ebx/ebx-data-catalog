package com.on.ebx.catalog.ebx.ui;

import java.io.InputStream;
import java.util.Locale;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Audit D-23: the two bundles have the same keys, are ASCII (accents as unicode escapes), and no message without argument doubles an apostrophe. */
public final class MessagesBundleTest
{
	public static void main(final String[] args) throws Exception
	{
		final Properties en = load("Messages_en.properties"), fr = load("Messages_fr.properties");
		check(new TreeSet<Object>(en.keySet()).equals(new TreeSet<Object>(fr.keySet())), "same keys in both bundles: " + difference(en, fr));
		final Pattern placeholder = Pattern.compile("\\{(\\d+)");
		for (final Object key : en.keySet())
		{
			final String e = en.getProperty((String) key), f = fr.getProperty((String) key);
			check(!e.trim().isEmpty() && !f.trim().isEmpty(), key + " is not empty");
			check(placeholders(placeholder, e).equals(placeholders(placeholder, f)), key + " has the same placeholders in both languages");
			if (!e.contains("{"))
			{
				check(!e.contains("''"), key + " (en) takes no argument, so an apostrophe is not doubled");
			}
			if (!f.contains("{"))
			{
				check(!f.contains("''"), key + " (fr) takes no argument, so an apostrophe is not doubled");
			}
		}
		for (final String prefix : new String[] { "directLineage.", "preview.", "policyAssoc.", "glossary.", "home.", "journey.js.", "radial.js.", "attribute.js.", "lineage.js.", "bulk.", "glossaryEdit.", "rest." })
		{
			int n = 0;
			for (final Object key : en.keySet())
			{
				if (((String) key).startsWith(prefix)) n++;
			}
			check(n >= 9, "the " + prefix + " group exists, got " + n);
		}

		// a screen in French and in English
		final ObjectNode root = new ObjectMapper().createObjectNode();
		check(PolicyAssociationsPane.render(root).contains("No policy applies here yet"), "default is English");
		check(PolicyAssociationsPane.render(root, Locale.ENGLISH, -1).contains("has no tag"), "English");
		final String french = PolicyAssociationsPane.render(root, Locale.FRENCH, -1);
		check(french.contains("Aucune politique ne s’applique ici") && !french.contains("No policy"), "French: " + french);
		root.putObject("associationsByTag").putArray("PII").addObject().putObject("binding").put("id", "P1").put("version", "v1");
		final String table = PolicyAssociationsPane.render(root, Locale.FRENCH, -1);
		check(table.contains("<th>Étiquette</th>") && table.contains("<th>En répond</th>"), "French table headings: " + table);
		check(Messages.get(DirectLineageGraph.class, Locale.FRENCH, "directLineage.expandAll").equals("Tout déplier"), "French label read through Messages");
		check(Messages.get(DirectLineageGraph.class, Locale.ENGLISH, "directLineage.expandAll").equals("Expand all"), "English label read through Messages");
		// audit D-23: the dictionary a script receives, in both languages, safe inside a script element
		final String frDictionary = Messages.dictionary(Messages.class, Locale.FRENCH, "glossary.js.");
		final ObjectNode frTexts = (ObjectNode) new ObjectMapper().readTree(frDictionary);
		check("Tout".equals(frTexts.path("all").asText()) && !frTexts.has("glossary.js.all"), "French dictionary, prefix removed: " + frDictionary);
		check("All".equals(new ObjectMapper().readTree(Messages.dictionary(Messages.class, Locale.ENGLISH, "glossary.js.")).path("all").asText()), "English dictionary");
		final String radial = Messages.dictionary(Messages.class, Locale.FRENCH, "radial.js.");
		check(!radial.contains("<") && !radial.contains(">") && !radial.contains("&"), "the dictionary can sit in a script element: " + radial);
		check(Messages.dictionary(Messages.class, Locale.GERMAN, "glossary.js.").contains("\"Load more terms\"") || Messages.dictionary(Messages.class, Locale.GERMAN, "glossary.js.").contains("\"Charger plus de termes\""), "a locale without bundle still gets every text");
		// the home page in French: no English sentence left
		final CatalogHomeData.Snapshot home = new CatalogHomeData.Snapshot(Locale.FRENCH);
		home.metrics.add(new CatalogHomeData.Metric("Asset", "Actifs", null, "UNAVAILABLE", "/root/Asset", Locale.FRENCH));
		final String page = CatalogHomeUserService.render(home, new CatalogHomeUserService.Links()
		{
			public String table(final com.orchestranetworks.schema.Path p) { return "#t"; }
			public String record(final com.onwbp.adaptation.Adaptation a) { return "#r"; }
			public String marketplace() { return "#m"; }
			public String inbox() { return "#i"; }
		}, Locale.FRENCH);
		check(page.contains("Votre catalogue de donn\u00e9es") && page.contains("Non disponible") && page.contains("Mes favoris"), "French home: " + page);
		for (final String english : new String[] { "Your data catalog", "Unavailable", "My favorites", "Needs attention", "Read-only dashboard", "Trusted assets" })
		{
			check(!page.contains(english), "French home without English: " + english);
		}
		check(home.scope.startsWith("Seulement"), "French scope note: " + home.scope);
		// audit D-25: the help link opens the guide of the session's language, in a new tab
		check(page.contains("guide-utilisateur.html") && page.contains(">Aide<") && page.contains("rel=\"noopener\""), "French help link: " + page);
		check(CatalogHomeUserService.helpUrl(Locale.ENGLISH).contains("www/common/help/user-guide.html"), "English help page");
		check(BulkGovernanceRequestBuilderMessage.refusal(Locale.FRENCH).startsWith("Indiquez un motif"), "a bulk refusal reads in French");
		// wave 10: the texts the localization had left in the code (rules, validations, refusals, workflow labels) follow the reader
		final com.onwbp.base.text.UserMessage label = Messages.localized(Messages.class, "workflow.label.accessRequest", "42", "SALES.ORDERS");
		check("Access request #42: SALES.ORDERS".equals(label.formatMessage(Locale.ENGLISH)) && "Demande d\u2019acc\u00e8s n\u00b0 42 : SALES.ORDERS".equals(label.formatMessage(Locale.FRENCH))
			&& label instanceof com.onwbp.base.text.UserMessageLocalized, "a workflow label is EBX's own localized message, in both languages: " + label.formatMessage(Locale.FRENCH));
		final com.onwbp.base.text.UserMessage needs = Messages.getInfo(Messages.class, "rule.table.needs", "STEWARD", "CatalogSteward");
		check("Data catalog: changing this requires the right STEWARD (role 'CatalogSteward' by default).".equals(needs.formatMessage(Locale.ENGLISH))
			&& needs.formatMessage(Locale.FRENCH).startsWith("Catalogue de donn\u00e9es : modifier ceci demande le droit STEWARD"), "a read-only reason: " + needs.formatMessage(Locale.ENGLISH));
		check(Messages.getError(Messages.class, "validation.role.unknown", "Steward").isError()
			&& Messages.getError(Messages.class, "validation.role.unknown", "Steward").formatMessage(Locale.FRENCH).startsWith("Le r\u00f4le Steward"), "a validation error in French");
		check(Messages.get(Messages.class, Locale.FRENCH, "connectors.incompatible", Messages.get(Messages.class, Locale.FRENCH, "connectors.feature.FLOWS"), "/root/Mapping/childFilter")
			.startsWith("Fonction d\u00e9sactiv\u00e9e (les flux des sources)"), "the contract message in French");
		check(" - inactive".equals(Messages.get(Messages.class, Locale.ENGLISH, "llmConnector.inactive")), "a leading space kept");
		System.out.println("PASS: MessagesBundleTest (identical keys, ASCII, same placeholders, no doubled apostrophe without argument, French and English rendering, script dictionaries, home page in French,"
			+ " wave 10 rules, validations and workflow labels)");
	}

	private static Properties load(final String name) throws Exception
	{
		final Properties p = new Properties();
		try (InputStream in = Messages.class.getResourceAsStream(name))
		{
			check(in != null, name + " is on the classpath");
			final byte[] bytes = readAll(in);
			for (final byte b : bytes)
			{
				check(b >= 0, name + " is ASCII: write accents as unicode escapes");
			}
			p.load(new java.io.ByteArrayInputStream(bytes));
		}
		return p;
	}

	private static byte[] readAll(final InputStream in) throws Exception
	{
		final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		final byte[] buffer = new byte[8192];
		for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) out.write(buffer, 0, n);
		return out.toByteArray();
	}

	private static TreeSet<String> placeholders(final Pattern pPattern, final String pText)
	{
		final TreeSet<String> out = new TreeSet<String>();
		final Matcher m = pPattern.matcher(pText);
		while (m.find()) out.add(m.group(1));
		return out;
	}

	private static String difference(final Properties a, final Properties b)
	{
		final TreeSet<Object> onlyA = new TreeSet<Object>(a.keySet()), onlyB = new TreeSet<Object>(b.keySet());
		onlyA.removeAll(b.keySet());
		onlyB.removeAll(a.keySet());
		return "only en " + onlyA + ", only fr " + onlyB;
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}

	/** The refusal of a standard bulk request without reason, in a locale. */
	static final class BulkGovernanceRequestBuilderMessage
	{
		static String refusal(final Locale pLocale)
		{
			try
			{
				BulkGovernanceRequestBuilder.build(new ObjectMapper().createObjectNode().put("table", "Column").set("ids", new ObjectMapper().createArrayNode().add("1")), "tag", "PII", "BOTH", "3", "", "", pLocale);
				return "";
			}
			catch (final IllegalArgumentException ex)
			{
				return ex.getMessage();
			}
		}
	}
}
