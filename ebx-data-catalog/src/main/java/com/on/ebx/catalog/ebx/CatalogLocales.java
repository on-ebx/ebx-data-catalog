package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.SchemaNode;

/**
 * Which language a label is read in. 2026-11-30: no label is read in English by default any more. A screen uses the
 * reader's locale; a text stored for later (an alert, a comment pushed to a platform, an audit entry) uses the deployment's language,
 * {@code -Debx.catalog.locale}; search matches the labels of every language in {@code -Debx.catalog.searchLocales}.
 * <p>
 * 2026-12-01: the sentences themselves follow the same rule. A sentence stored for later is read from the bundles in the deployment's
 * language ({@link #text}); the title and message of an alert are the exception {@code CatalogAlerts} already made: a key and its
 * arguments, rendered for each reader (a label or a name among those arguments is still the deployment's).
 * <p>
 * both follow the locales THIS INSTANCE declares. Asking EBX for a label in a locale the instance does not
 * have (plain {@code en} on an instance whose locales are {@code en-US} and {@code fr-FR}) was measured to log an error with a stack
 * and to return no label. So the default of the deployment's language is the instance's default locale, the default of the search
 * languages is every locale of the instance, and a property value is mapped to the instance's locale of the same language
 * ({@code en} gives {@code en-US}); a language the instance does not have is not asked for.
 */
public final class CatalogLocales
{
	public static final String PROP_LOCALE = "ebx.catalog.locale";
	public static final String PROP_SEARCH_LOCALES = "ebx.catalog.searchLocales";

	private CatalogLocales()
	{
	}

	/** The language of texts stored for later. */
	public static Locale deployment()
	{
		return CatalogLocales.deployment(System.getProperty(CatalogLocales.PROP_LOCALE, ""), CatalogLocales.instanceLocales(), CatalogLocales.instanceDefault());
	}

	/** The languages search matches labels in. */
	public static List<Locale> search()
	{
		return CatalogLocales.search(System.getProperty(CatalogLocales.PROP_SEARCH_LOCALES, ""), CatalogLocales.instanceLocales(), CatalogLocales.instanceDefault());
	}

	/**
	 * A text of the module's bundles in the deployment's language: what a text stored for later reading (the message of a rule run, a
	 * ticket, the reasons of a gate check, the log of an automation rule) is written in, since it has no reader when it is written.
	 */
	public static String text(final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, CatalogLocales.deployment(), pKey, pArgs);
	}

	/** {@link #deployment()} on given values (pure, tested). */
	static Locale deployment(final String pProperty, final List<Locale> pInstance, final Locale pInstanceDefault)
	{
		final String tag = pProperty == null ? "" : pProperty.trim();
		final Locale fallback = pInstanceDefault != null ? pInstanceDefault : pInstance.isEmpty() ? Locale.ENGLISH : pInstance.get(0);
		if (tag.isEmpty())
		{
			return fallback;
		}
		final Locale wanted = Locale.forLanguageTag(tag.replace('_', '-'));
		if (pInstance.isEmpty())
		{
			return wanted; // the instance's locales could not be read: as asked
		}
		final Locale match = CatalogLocales.match(wanted, pInstance);
		return match != null ? match : fallback;
	}

	/** {@link #search()} on given values (pure, tested). */
	static List<Locale> search(final String pProperty, final List<Locale> pInstance, final Locale pInstanceDefault)
	{
		final Set<Locale> out = new LinkedHashSet<Locale>();
		for (final String tag : (pProperty == null ? "" : pProperty).split("[,; ]+"))
		{
			if (tag.trim().isEmpty())
			{
				continue;
			}
			final Locale wanted = Locale.forLanguageTag(tag.trim().replace('_', '-'));
			final Locale match = pInstance.isEmpty() ? wanted : CatalogLocales.match(wanted, pInstance);
			if (match != null)
			{
				out.add(match);
			}
		}
		if (out.isEmpty())
		{
			out.addAll(pInstance);
		}
		if (out.isEmpty())
		{
			out.add(pInstanceDefault != null ? pInstanceDefault : Locale.ENGLISH);
		}
		return new ArrayList<Locale>(out);
	}

	/** The locale of {@code pInstance} that is {@code pWanted}, else the first one of the same language, else null. */
	static Locale match(final Locale pWanted, final List<Locale> pInstance)
	{
		if (pWanted == null)
		{
			return null;
		}
		for (final Locale l : pInstance)
		{
			if (l.equals(pWanted))
			{
				return l;
			}
		}
		for (final Locale l : pInstance)
		{
			if (l.getLanguage().equals(pWanted.getLanguage()))
			{
				return l;
			}
		}
		return null;
	}

	/** The locales this instance declares; empty when the repository cannot be asked (offline tests, a start in progress). */
	private static List<Locale> instanceLocales()
	{
		try
		{
			final com.orchestranetworks.instance.Repository repository = com.orchestranetworks.instance.Repository.getDefault();
			final List<Locale> locales = repository == null ? null : repository.getLocales();
			return locales == null ? Collections.<Locale> emptyList() : locales;
		}
		catch (final RuntimeException | LinkageError ex)
		{
			return Collections.<Locale> emptyList();
		}
	}

	private static Locale instanceDefault()
	{
		try
		{
			final com.orchestranetworks.instance.Repository repository = com.orchestranetworks.instance.Repository.getDefault();
			return repository == null ? null : repository.getDefaultLocale();
		}
		catch (final RuntimeException | LinkageError ex)
		{
			return null;
		}
	}

	/** A record's label in {@code pLocale}, or in the deployment's language when none is given. */
	public static String label(final Adaptation pRecord, final Locale pLocale)
	{
		return pRecord == null ? null : pRecord.getLabel(pLocale == null ? CatalogLocales.deployment() : pLocale);
	}

	/** A field's label in {@code pLocale}, or in the deployment's language when none is given. */
	public static String label(final SchemaNode pNode, final Locale pLocale)
	{
		return pNode == null ? null : pNode.getLabel(pLocale == null ? CatalogLocales.deployment() : pLocale);
	}

	/** A record's distinct labels in every search language, space separated, for an index. */
	public static String searchLabels(final Adaptation pRecord)
	{
		final Set<String> labels = new LinkedHashSet<String>();
		for (final Locale l : CatalogLocales.search())
		{
			final String s = pRecord.getLabel(l);
			if (s != null && !s.trim().isEmpty())
			{
				labels.add(s.trim());
			}
		}
		final StringBuilder b = new StringBuilder();
		for (final String s : labels)
		{
			b.append(b.length() == 0 ? "" : " ").append(s);
		}
		return b.toString();
	}
}
