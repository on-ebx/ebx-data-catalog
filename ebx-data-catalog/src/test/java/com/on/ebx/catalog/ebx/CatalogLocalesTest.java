package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Second review of #18: no label is asked in a locale the instance does not declare. On an instance whose locales are en-US and
 * fr-FR, plain "en" was measured to log an error and to return no label.
 */
public final class CatalogLocalesTest
{
	public static void main(final String[] pArgs)
	{
		final Locale enUs = Locale.forLanguageTag("en-US"), frFr = Locale.forLanguageTag("fr-FR");
		final List<Locale> instance = Arrays.asList(enUs, frFr);
		final List<Locale> none = Collections.<Locale> emptyList();

		// texts stored for later
		check(enUs.equals(CatalogLocales.deployment("", instance, enUs)), "no property: the instance's default locale");
		check(frFr.equals(CatalogLocales.deployment("", instance, frFr)), "no property, a French instance: French");
		check(enUs.equals(CatalogLocales.deployment("en", instance, frFr)), "en is mapped to the instance's en-US");
		check(frFr.equals(CatalogLocales.deployment("fr_FR", instance, enUs)), "underscore form, exact locale");
		check(enUs.equals(CatalogLocales.deployment("de", instance, enUs)), "a language the instance does not have: the instance's default, never asked as such");
		check(Locale.forLanguageTag("de").equals(CatalogLocales.deployment("de", none, null)), "instance not readable: as asked");
		check(Locale.ENGLISH.equals(CatalogLocales.deployment("", none, null)), "nothing known at all: English");

		// search
		check(instance.equals(CatalogLocales.search("", instance, enUs)), "no property: every locale of the instance");
		check(instance.equals(CatalogLocales.search("en,fr", instance, enUs)), "en,fr are mapped to en-US and fr-FR");
		check(Collections.singletonList(frFr).equals(CatalogLocales.search("fr", instance, enUs)), "one language asked");
		check(instance.equals(CatalogLocales.search("de, it", instance, enUs)), "only languages the instance does not have: its own locales");
		check(Collections.singletonList(enUs).equals(CatalogLocales.search("en;en-US", instance, enUs)), "no duplicate");
		check(Arrays.asList(Locale.forLanguageTag("en"), Locale.forLanguageTag("fr")).equals(CatalogLocales.search("en,fr", none, null)), "instance not readable: as asked");
		check(Collections.singletonList(Locale.ENGLISH).equals(CatalogLocales.search("", none, null)), "nothing known at all: English");
		System.out.println("PASS: CatalogLocalesTest (stored texts and search labels are asked in locales of the instance only)");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
