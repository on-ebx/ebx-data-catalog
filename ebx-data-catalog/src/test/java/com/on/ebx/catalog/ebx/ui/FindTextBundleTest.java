package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Second review of #18: the search page, the personal dashboard, their script and the report of the scheduled data quality task write
 * no text of their own. Every {@code find.*} and {@code dq.task.*} key they name exists in the English and French bundles, formats
 * without error and is translated; no such key is left unused; the English sentences are gone from the three files. Read from the
 * sources (argument: {@code src/main/java}; the script is found next to it, under {@code src/main/webapp}).
 */
public final class FindTextBundleTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		final File root = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java");
		final String service = FindTextBundleTest.read(new File(root, "com/on/ebx/catalog/ebx/ui/CatalogFindUserService.java"));
		final String task = FindTextBundleTest.read(new File(root, "com/on/ebx/catalog/ebx/scheduler/DQRunTask.java"));
		final String script = FindTextBundleTest.read(new File(root.getAbsoluteFile().getParentFile(), "webapp/www/common/jscripts/catalog/find.js"));

		// the keys each file names
		final TreeSet<String> pageKeys = FindTextBundleTest.named(service, "\"(find\\.[A-Za-z0-9_.]*[A-Za-z0-9_])\"", "");
		final TreeSet<String> taskKeys = FindTextBundleTest.named(task, "\"(dq\\.task\\.[A-Za-z0-9_.]*[A-Za-z0-9_])\"", "");
		final TreeSet<String> scriptKeys = FindTextBundleTest.named(script, "\\btr\\('([A-Za-z0-9_.]+)'", "find.js.");
		FindTextBundleTest.check(pageKeys.size() >= 30, "the page asks for its texts by key, found " + pageKeys.size());
		FindTextBundleTest.check(taskKeys.size() >= 5, "the scheduled task asks for its texts by key, found " + taskKeys.size());
		FindTextBundleTest.check(scriptKeys.size() >= 20, "the script asks for its texts by key, found " + scriptKeys.size());
		for (final String key : pageKeys)
		{
			FindTextBundleTest.check(!key.startsWith("find.js."), "a text of the script is not read by the page: " + key);
		}
		final TreeSet<String> keys = new TreeSet<String>(pageKeys);
		keys.addAll(taskKeys);
		keys.addAll(scriptKeys);

		// in both bundles, translated, a valid pattern
		final Properties en = FindTextBundleTest.load("Messages_en.properties"), fr = FindTextBundleTest.load("Messages_fr.properties");
		for (final String key : keys)
		{
			final String e = en.getProperty(key), f = fr.getProperty(key);
			FindTextBundleTest.check(e != null && !e.trim().isEmpty(), "missing in English: " + key);
			FindTextBundleTest.check(f != null && !f.trim().isEmpty(), "missing in French: " + key);
			FindTextBundleTest.check(!(e.equals(f) && e.matches(".*[a-z]{4,} [a-z]{4,}.*")), "not translated in French: " + key);
			if (e.contains("{"))
			{
				FindTextBundleTest.check(!e.contains("'") && !f.contains("'"), key + " takes arguments: a typographic apostrophe, never a straight one");
			}
			final Object[] arguments = { Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3) };
			new java.text.MessageFormat(e, Locale.ENGLISH).format(arguments);
			new java.text.MessageFormat(f, Locale.FRENCH).format(arguments);
		}
		// no key of these groups left in the bundles that nothing reads
		for (final Object key : en.keySet())
		{
			final String k = (String) key;
			if (k.startsWith("find.") || k.startsWith("dq.task."))
			{
				FindTextBundleTest.check(keys.contains(k), "a text nothing reads: " + k);
			}
		}

		// the English sentences are no longer written in the three files
		for (final String english : new String[] { "My catalog dashboard", "Search the catalog", "Each widget runs a saved search", "Every condition must hold", "Share with everyone",
			"Name this search", "Data quality rules by status", "Trust and quality", "Custom attributes", "full width" })
		{
			FindTextBundleTest.check(!service.contains(english), "CatalogFindUserService still writes: " + english);
		}
		for (final String english : new String[] { "Nothing found", "asset(s)", "you can read", "No saved search yet", "Type a query and a name", "Waiting approval", "Starter widgets",
			"(saved search)", "Nothing to show", "Searching", "<th>Asset</th>", "'HTTP '" })
		{
			FindTextBundleTest.check(!script.contains(english), "find.js still writes: " + english);
		}
		for (final String english : new String[] { "nothing run", "could not run", "more are due", "not observed", "Assets observed", "\"Rule \"" })
		{
			FindTextBundleTest.check(!task.contains(english), "DQRunTask still writes: " + english);
		}
		// the page hands the script its texts, and a browser that kept the previous script does not run it against the new page
		FindTextBundleTest.check(service.contains("Messages.dictionary(CatalogFindUserService.class, this.locale, \"find.js.\")"), "the page hands the script the find.js.* texts");
		FindTextBundleTest.check(!service.contains("?v=1"), "the script and the stylesheet have a new cache key");
		FindTextBundleTest.check(script.contains("function (mode, initial, texts, language)"), "the script receives its texts at ftFindInit");

		// what a French reader gets: the page's texts, and the script's as a JSON object that can sit in a script element
		FindTextBundleTest.check("Mon tableau de bord du catalogue".equals(Messages.get(Messages.class, Locale.FRENCH, "find.dashboard.title")), "French title");
		FindTextBundleTest.check("Search the catalog".equals(Messages.get(Messages.class, Locale.ENGLISH, "find.title")), "English title");
		final String dictionary = Messages.dictionary(Messages.class, Locale.FRENCH, "find.js.");
		FindTextBundleTest.check(!dictionary.contains("<") && !dictionary.contains(">") && !dictionary.contains("&"), "the dictionary can sit in a script element: " + dictionary);
		final JsonNode texts = new ObjectMapper().readTree(dictionary);
		FindTextBundleTest.check(texts.size() == scriptKeys.size(), "the script gets exactly the texts it reads: " + texts.size() + " for " + scriptKeys.size());
		FindTextBundleTest.check("Aucun résultat.".equals(texts.path("nothingFound").asText()) && "Actif".equals(texts.path("col.asset").asText())
			&& "{0} actif(s) correspondent ({1} examinés ; les {2} premiers sont affichés).".equals(texts.path("resultCut").asText()), "French texts of the script: " + dictionary);
		FindTextBundleTest.check("{0} asset(s) match ({1} examined).".equals(new ObjectMapper().readTree(Messages.dictionary(Messages.class, Locale.ENGLISH, "find.js.")).path("result").asText()),
			"English texts of the script");
		// the report of the scheduled task: the deployment's language (English offline), and French when the deployment is French
		final String report = com.on.ebx.catalog.ebx.CatalogLocales.text("dq.task.runFailed", Integer.valueOf(12), Integer.valueOf(3));
		FindTextBundleTest.check("Data quality rules run: 12, could not run: 3.".equals(report), "report of the task: " + report);
		final String more = Messages.get(Messages.class, Locale.FRENCH, "dq.task.more", Integer.valueOf(500));
		FindTextBundleTest.check("D’autres règles sont à exécuter (limite de 500 par exécution) : la prochaine exécution continuera.".equals(more), "French report: " + more);
		System.out.println("PASS: FindTextBundleTest (" + pageKeys.size() + " search and dashboard texts, " + scriptKeys.size() + " script texts and " + taskKeys.size()
			+ " scheduled task texts in English and French, none written in the code, none unused)");
	}

	/** The keys {@code pSource} names: the first group of {@code pPattern}, with {@code pPrefix} in front. */
	private static TreeSet<String> named(final String pSource, final String pPattern, final String pPrefix)
	{
		final TreeSet<String> out = new TreeSet<String>();
		final Matcher m = Pattern.compile(pPattern).matcher(pSource);
		while (m.find())
		{
			out.add(pPrefix + m.group(1));
		}
		return out;
	}

	private static String read(final File pFile) throws Exception
	{
		return new String(Files.readAllBytes(pFile.toPath()), StandardCharsets.UTF_8);
	}

	private static Properties load(final String pName) throws Exception
	{
		final Properties p = new Properties();
		try (InputStream in = Messages.class.getResourceAsStream(pName))
		{
			FindTextBundleTest.check(in != null, pName + " is on the classpath");
			p.load(in);
		}
		return p;
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
