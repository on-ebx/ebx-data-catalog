package com.on.ebx.catalog.ebx.ui;

import java.util.Locale;

/**
 * The texts of the data quality screens, read from the bundles ({@code dq.*} keys) in the reader's language. 2026-11-30 (review of
 * #18): a pane sets the reader's locale for the time it writes ({@link #set}, then {@link #clear} in a finally), so that the
 * static helpers it calls need no locale parameter; outside a pane the texts are English.
 */
public final class DQText
{
	private static final ThreadLocal<Locale> LOCALE = new ThreadLocal<Locale>();

	private DQText()
	{
	}

	/** The reader's locale for the texts written on this thread until {@link #clear}. */
	public static void set(final Locale pLocale)
	{
		DQText.LOCALE.set(pLocale);
	}

	public static void clear()
	{
		DQText.LOCALE.remove();
	}

	/** The reader's locale, English when none was set. */
	public static Locale locale()
	{
		final Locale l = DQText.LOCALE.get();
		return l == null ? Locale.ENGLISH : l;
	}

	/** The text of {@code pKey} in the reader's language, its {0}, {1}... replaced by {@code pArgs}. */
	public static String t(final String pKey, final Object... pArgs)
	{
		return Messages.get(DQText.class, DQText.locale(), pKey, pArgs);
	}
}
