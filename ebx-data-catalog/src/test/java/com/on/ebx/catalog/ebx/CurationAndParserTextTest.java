package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.ui.Messages;

/**
 * 2026-12-01, review of the data quality screens. What the engine side of three corrections holds:
 * <ul>
 * <li>the curation actions (certify, remove a certification, decide an onboarding) check STEWARD themselves and write as the module,
 * and an asset that is not waiting takes no onboarding decision (read from the source: the actions need EBX to run);</li>
 * <li>the rule parser says how it read a sentence, and which phrasings it understands, in the reader's language: every reading has its
 * text in English and in French, and every example of the help, in both languages, is a sentence the parser does read;</li>
 * <li>the keys of failing records, the samples of old runs and the most frequent values of a column are values of the source, shown to
 * STEWARD and above only.</li>
 * </ul>
 * Argument: {@code src/main/java} (default: relative to the repository root).
 */
public final class CurationAndParserTextTest
{
	private CurationAndParserTextTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		final File root = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java");
		// ---- curation
		final String curation = new String(Files.readAllBytes(new File(root, "com/on/ebx/catalog/ebx/CatalogCuration.java").toPath()), StandardCharsets.UTF_8);
		for (final String action : new String[] { "public static void certify(", "public static void uncertify(", "public static Onboarding decideApproval(" })
		{
			final int at = curation.indexOf(action);
			check(at > 0, "CatalogCuration has " + action);
			final int end = curation.indexOf("\n\t}\n", at);
			final String body = curation.substring(at, end);
			check(body.contains("CatalogCuration.steward(pContext);"), action + " checks the right on the server");
			check(body.contains("ModuleWrites.privileged(pContext,"), action + " writes as the module, after the check");
			check(body.indexOf("CatalogCuration.steward(pContext);") < body.indexOf("ModuleWrites.privileged(pContext,"), action + " checks before it writes");
		}
		check(curation.contains("CatalogRights.has(pContext.getSession(), CatalogRights.Right.STEWARD)"), "the check asks STEWARD of the caller's session");
		check(!curation.contains("\"Approved: \"") && !curation.contains("Rejected (and deprecated)"), "no English sentence returned to the screen");
		check(CatalogCuration.waiting("PENDING") && !CatalogCuration.waiting("APPROVED") && !CatalogCuration.waiting("REJECTED") && !CatalogCuration.waiting(null),
			"only an asset waiting for approval takes an onboarding decision");
		for (final String key : new String[] { "tools.right.curation", "tools.onboarding.approved", "tools.onboarding.rejected", "tools.onboarding.notWaiting" })
		{
			both(key);
		}

		// ---- the parser: readings and help in both languages
		final String[] sentences = { "must match ^[A-Z]{3}$", "The contact is an e-mail address", "The code is unique", "The name must not be empty", "between 3 and 5 characters",
			"The amount is between 0 and 100", "exactly 4 characters", "at most 35 characters", "at least 2 characters", "Updated in the last 30 days", "one of FR, DE, IT",
			"A country is a two-letter code", "Un code postal a 5 chiffres", "at least 18", "at most 99", "The amount is positive", "The end date is after the start date",
			"The start date is before the end date", "The total is equal to the amount", "The code is not equal to the other code", "The country code exists in the country table" };
		final List<String> keys = new ArrayList<String>();
		for (final String sentence : sentences)
		{
			final DQRuleParser.Parsed p = DQRuleParser.parse(sentence);
			check(p != null, "understood: " + sentence);
			check(p.readingKey != null && p.readingKey.startsWith("dq.parser.read."), sentence + " has a reading key: " + p.readingKey);
			both(p.readingKey);
			final String en = p.reading(Locale.ENGLISH), fr = p.reading(Locale.FRENCH);
			check(!en.equals(fr), sentence + " reads differently in French: " + fr);
			check(!fr.contains("{0}") && !fr.contains("{1}"), sentence + ": every argument of the French reading is given: " + fr);
			if (!keys.contains(p.readingKey))
			{
				keys.add(p.readingKey);
			}
		}
		for (final String operator : new String[] { ">", "<", "!=", "=" })
		{
			final String key = "dq.parser.read.compare." + DQRuleParser.operatorName(operator);
			both(key);
			check(keys.contains(key), "a sentence of this test reads as " + key);
		}
		check(keys.size() >= 19, "the sentences cover the readings: " + keys.size() + " " + keys);
		check("la valeur est comprise entre 0 et 100".equals(DQRuleParser.parse("The amount is between 0 and 100").reading(Locale.FRENCH)), "a French reading");
		check("au plus 1000 caractères".equals(DQRuleParser.parse("at most 1000 characters").reading(Locale.FRENCH)), "a number of a reading is written as typed, not grouped");
		for (final Locale locale : new Locale[] { Locale.ENGLISH, Locale.FRENCH })
		{
			final String help = DQRuleParser.help(locale);
			check(!"dq.parser.help".equals(help) && !help.contains("{"), "the help has a text without brace in " + locale);
			final Matcher m = Pattern.compile(Locale.FRENCH.equals(locale) ? "«\\s*([^»]+?)\\s*»" : "\"([^\"]+)\"").matcher(help);
			int examples = 0;
			while (m.find())
			{
				examples++;
				check(DQRuleParser.parse(m.group(1)) != null, "the parser reads the example its own help gives in " + locale + ": " + m.group(1));
			}
			check(examples >= 11, "the help of " + locale + " gives examples: " + examples);
		}
		check(DQRuleParser.help(Locale.FRENCH).startsWith("Écrivez la règle"), "French help");
		final String parser = new String(Files.readAllBytes(new File(root, "com/on/ebx/catalog/ebx/DQRuleParser.java").toPath()), StandardCharsets.UTF_8);
		check(!parser.contains("String HELP ="), "no English help constant for a screen to show");

		// ---- values of the source: STEWARD and above
		for (final com.orchestranetworks.schema.Path path : new com.orchestranetworks.schema.Path[] { CatalogPaths.ProfileSnapshot.TOP_VALUES, CatalogPaths.DQRuleRun.FAILED_KEYS,
			CatalogPaths.DQRuleRun.FAILURE_SAMPLES, CatalogPaths.ProfileSnapshot.MIN_VALUE, CatalogPaths.ColumnSample.VALUES })
		{
			check(RawValues.isRawValue(path), path.format() + " is a value of the source");
		}
		check(!RawValues.isRawValue(CatalogPaths.ProfileSnapshot.PATTERNS) && !RawValues.isRawValue(CatalogPaths.DQRuleRun.EXECUTION_MESSAGE) && !RawValues.isRawValue(CatalogPaths.DQRuleRun.RECORDS_FAILED),
			"shapes, messages and counts are not");
		check(RawValues.STATISTICS.size() == 3, "the statistics the purge and the mask handle are still min, max and mean");
		System.out.println("PASS: CurationAndParserTextTest (curation checks STEWARD then writes as the module; " + keys.size()
			+ " parser readings and the help in English and French, every help example parsed; failed keys, old samples and top values are raw values)");
	}

	private static void both(final String pKey)
	{
		for (final Locale locale : new Locale[] { Locale.ENGLISH, Locale.FRENCH })
		{
			check(!pKey.equals(Messages.get(Messages.class, locale, pKey)), "text of " + pKey + " in " + locale);
		}
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
