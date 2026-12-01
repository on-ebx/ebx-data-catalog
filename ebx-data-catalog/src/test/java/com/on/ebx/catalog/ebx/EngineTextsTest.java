package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.on.ebx.catalog.ebx.ui.Messages;

/**
 * 2026-12-01: the texts the search, the lineage suggestions, the rule automation and their triggers write for a reader come from the
 * bundles. Read from the sources (argument: {@code src/main/java}; by default the path from the repository root): every bundle key
 * these classes name exists in English and in French, and the English sentences they used to build are gone.
 */
public final class EngineTextsTest
{
	private EngineTextsTest()
	{
	}

	private static final String[] CLASSES = { "ebx/CatalogSearch", "ebx/SearchViews", "ebx/LineageInference", "ebx/DQAutomation", "ebx/OwnRowsAccessRule",
		"ebx/trigger/DQRuleOccurrenceTrigger", "ebx/trigger/DQIssueTrigger" };

	/** Sentences and words these classes wrote in English, as they stood in the code. */
	private static final String[] GONE = { "\"Unknown field", "searched as words\"", "\"Suggested because", "both columns carry", "have the same name\"", "compatible data types\"",
		"already exchange data", "catalogued first\"", "\"Score entered by", "\"Score reported by", "an external tool\"", "\"Primary key is unique\"", "\"Mandatory\"", "\"At most \"", "\"At least \"",
		"\"Matches the model", "\"Within the model", "\"One of the model", "\"Rule\"", "A promoted DQ rule suggestion", "Policy revision", "induction engine" };

	public static void main(final String[] pArgs) throws Exception
	{
		final File root = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java");
		final Pattern named = Pattern.compile("\"((?:search\\.warn|lineage\\.inferred|refusal|dashboard|rest|rule|dq)\\.[A-Za-z0-9_.]*[A-Za-z0-9_])\"");
		final TreeSet<String> keys = new TreeSet<String>();
		for (final String name : EngineTextsTest.CLASSES)
		{
			final String src = new String(Files.readAllBytes(new File(root, "com/on/ebx/catalog/" + name + ".java").toPath()), StandardCharsets.UTF_8);
			final Matcher m = named.matcher(src);
			while (m.find())
			{
				keys.add(m.group(1));
			}
			// the code, without its comments (they say what the texts were)
			final String code = src.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
			for (final String english : EngineTextsTest.GONE)
			{
				if (code.contains(english))
				{
					throw new AssertionError(name + " still writes a text in the code: " + english);
				}
			}
			if (code.contains("getLabel(Locale.ENGLISH") || code.contains("getExceptionFullMessage(Locale.ENGLISH") || code.contains("getExceptionFullMessage(java.util.Locale.ENGLISH"))
			{
				throw new AssertionError(name + " asks EBX for a text in a language the instance may not have (Locale.ENGLISH)");
			}
		}
		if (keys.size() < 40)
		{
			throw new AssertionError("expected these classes to name their texts by key, found " + keys.size() + ": " + keys);
		}
		for (final String key : keys)
		{
			final String en = Messages.get(Messages.class, Locale.ENGLISH, key), fr = Messages.get(Messages.class, Locale.FRENCH, key);
			if (en.equals(key) || fr.equals(key))
			{
				throw new AssertionError("no text in the bundles for " + key);
			}
		}
		System.out.println("PASS: EngineTextsTest (" + keys.size() + " bundle keys named by the search, lineage and rule automation classes exist in both bundles; no English sentence left in them)");
	}
}
