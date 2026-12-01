package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Review of #18: every {@code dq.*} text the data quality screens ask for exists in the English and French bundles, formats without
 * error, and no data quality screen formats a date or a number in English whatever the reader's language. Read from the sources
 * (argument: {@code src/main/java}).
 * <p>
 * 2026-12-01: the same for the texts written outside the screens and read from the bundles by key: the messages stored with a rule run,
 * a ticket, a gate check or an automation firing (deployment's language), the alerts (a key and its arguments, rendered at display), the
 * REST answers and the dashboard labels (caller's language), the refusal of the push trigger.
 */
public final class DQTextBundleTest
{
	private static final String[] SCREENS = { "DataQualityPane", "RuleScorePane", "DQRunPane", "DQCharts", "DataQualityUserService", "CatalogToolsUserService", "UsageAnalyticsUserService" };

	/** The classes outside the screens whose texts come from the bundles, relative to {@code com/on/ebx/catalog}. */
	private static final String[] ENGINES = { "ebx/DQEngine", "ebx/DQEvaluation", "ebx/DQOperations", "ebx/DQObservability", "ebx/PipelineGate", "ebx/Automation", "ebx/MetadataPushes", "ebx/SearchViews",
		"ebx/trigger/MetadataPushTrigger", "rest/CatalogResource" };

	public static void main(final String[] pArgs) throws Exception
	{
		final File root = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java");
		final Pattern use = Pattern.compile("\\bt\\(\\s*\"((?:dq|usage|tools)\\.[A-Za-z0-9_.]+)\"");
		final TreeSet<String> keys = new TreeSet<String>();
		for (final String screen : DQTextBundleTest.SCREENS)
		{
			final String src = new String(Files.readAllBytes(new File(root, "com/on/ebx/catalog/ebx/ui/" + screen + ".java").toPath()), StandardCharsets.UTF_8);
			final Matcher m = use.matcher(src);
			while (m.find())
			{
				keys.add(m.group(1));
			}
			for (final String english : new String[] { "SimpleDateFormat(\"MMM", "String.format(Locale.ENGLISH, \"%,d", "String.format(java.util.Locale.ENGLISH, \"%,d" })
			{
				if (src.contains(english))
				{
					throw new AssertionError(screen + " still formats in English: " + english);
				}
			}
		}
		if (keys.size() < 100)
		{
			throw new AssertionError("expected the screens to ask for their texts by key, found " + keys.size());
		}
		final int screenKeys = keys.size();
		// every bundle key these classes name, whatever the call that reads it (CatalogLocales.text, CatalogAlerts.code, t, Messages.getError)
		final Pattern named = Pattern.compile("\"((?:alert|automation|dashboard|dq|push|refusal|rest)\\.[A-Za-z0-9_.]*[A-Za-z0-9_])\"");
		for (final String engine : DQTextBundleTest.ENGINES)
		{
			final String src = new String(Files.readAllBytes(new File(root, "com/on/ebx/catalog/" + engine + ".java").toPath()), StandardCharsets.UTF_8);
			final int before = keys.size();
			final Matcher m = named.matcher(src);
			while (m.find())
			{
				keys.add(m.group(1));
			}
			if (keys.size() == before)
			{
				throw new AssertionError(engine + " names no bundle key: its texts are written in the code again?");
			}
		}
		// the names of the seven shipped dimensions, asked by a computed key (DataQualityPane.dimensionName)
		for (final String code : new String[] { "COMPLETENESS", "VALIDITY", "UNIQUENESS", "CONFORMITY", "CONSISTENCY", "ACCURACY", "TIMELINESS" })
		{
			keys.add("dq.dimension." + code);
		}
		if (keys.size() - screenKeys < 100)
		{
			throw new AssertionError("expected the engines to ask for their texts by key, found " + (keys.size() - screenKeys));
		}
		for (final Locale l : new Locale[] { Locale.ENGLISH, Locale.FRENCH })
		{
			final ResourceBundle b = ResourceBundle.getBundle("com.on.ebx.catalog.ebx.ui.Messages", l, DQTextBundleTest.class.getClassLoader());
			for (final String k : keys)
			{
				final String text;
				try
				{
					text = b.getString(k);
				}
				catch (final MissingResourceException ex)
				{
					throw new AssertionError("missing in " + l + ": " + k);
				}
				if (Locale.FRENCH.equals(l) && text.equals(ResourceBundle.getBundle("com.on.ebx.catalog.ebx.ui.Messages", Locale.ENGLISH,
					DQTextBundleTest.class.getClassLoader()).getString(k)) && text.matches(".*[a-z]{4,} [a-z]{4,}.*"))
				{
					throw new AssertionError("not translated in French: " + k);
				}
				new java.text.MessageFormat(text, l).format(new Object[] { Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3), Integer.valueOf(4) });
			}
		}
		final String fr = Messages.get(DQText.class, Locale.FRENCH, "dq.rule.pass", Long.valueOf(1200), Long.valueOf(1500));
		if (!fr.contains("1") || fr.contains("records"))
		{
			throw new AssertionError("French pattern: " + fr);
		}
		// a stored text, offline: the deployment's language falls back on English; a duration in the reader's language
		final String stored = com.on.ebx.catalog.ebx.CatalogLocales.text("dq.engine.checkedAll", "/root/Customer");
		if (!"Checked every record of /root/Customer in EBX.".equals(stored))
		{
			throw new AssertionError("stored text: " + stored);
		}
		final String six = com.on.ebx.catalog.ebx.DQObservability.hours(new java.math.BigDecimal("6"), Locale.FRENCH);
		if (!"6 heures".equals(six) || !"1 hour".equals(com.on.ebx.catalog.ebx.DQObservability.hours(java.math.BigDecimal.ONE, Locale.ENGLISH)))
		{
			throw new AssertionError("duration: " + six);
		}
		// an alert: a key and its arguments, rendered in each reader's language, numbers grouped as that language does
		final String volume = com.on.ebx.catalog.ebx.CatalogAlerts.code("alert.obs.volume", Long.valueOf(12500), Long.valueOf(900), Long.valueOf(1100), "14");
		final String volumeEn = com.on.ebx.catalog.ebx.CatalogAlerts.render(volume, Locale.ENGLISH), volumeFr = com.on.ebx.catalog.ebx.CatalogAlerts.render(volume, Locale.FRENCH);
		if (!volumeEn.startsWith("12,500 rows today, expected 900 to 1,100 (learned from 14 readings).") || !volumeFr.contains("lignes aujourd\u2019hui") || volumeFr.contains("12,500"))
		{
			throw new AssertionError("volume alert: " + volumeEn + " / " + volumeFr);
		}
		final String late = com.on.ebx.catalog.ebx.CatalogAlerts.code("alert.obs.freshness", "Dec 1, 2026 14:05", com.on.ebx.catalog.ebx.CatalogAlerts.code("alert.obs.duration.hours", "6"));
		if (!"Last update Dec 1, 2026 14:05, usually every 6 hours. Answer Expected if the feed was paused on purpose.".equals(com.on.ebx.catalog.ebx.CatalogAlerts.render(late, Locale.ENGLISH))
			|| !com.on.ebx.catalog.ebx.CatalogAlerts.render(late, Locale.FRENCH).contains("toutes les 6 heures"))
		{
			throw new AssertionError("freshness alert: " + com.on.ebx.catalog.ebx.CatalogAlerts.render(late, Locale.FRENCH));
		}
		// a title around a long name full of quotes still fits the title field as a whole coded text, and a name is never read as a code
		final StringBuilder name = new StringBuilder();
		while (name.length() < 400)
		{
			name.append("\"Orders\" has an owner ");
		}
		final String title = com.on.ebx.catalog.ebx.CatalogAlerts.title("alert.dq.title.below", name.toString());
		final String titleFr = com.on.ebx.catalog.ebx.CatalogAlerts.render(title, Locale.FRENCH);
		if (title.length() > 255 || !com.on.ebx.catalog.ebx.CatalogAlerts.isCoded(title) || !titleFr.startsWith("Qualit\u00e9 des donn\u00e9es sous le seuil : \"Orders\"") || !titleFr.endsWith("\u2026"))
		{
			throw new AssertionError("long title: " + title.length() + " " + titleFr);
		}
		final String odd = com.on.ebx.catalog.ebx.CatalogAlerts.title("alert.gate.title.blocked", "{\"k\":\"alert.x");
		if (!"Pipeline blocked:  {\"k\":\"alert.x".equals(com.on.ebx.catalog.ebx.CatalogAlerts.render(odd, Locale.ENGLISH)))
		{
			throw new AssertionError("a name that looks like a code: " + com.on.ebx.catalog.ebx.CatalogAlerts.render(odd, Locale.ENGLISH));
		}
		System.out.println("PASS: DQTextBundleTest (" + screenKeys + " data quality screen texts and " + (keys.size() - screenKeys)
			+ " engine, alert and REST texts in English and French, no English-only dates or numbers)");
	}
}
