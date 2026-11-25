package com.on.ebx.catalog.ebx.ui;

import java.text.MessageFormat;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

import com.onwbp.base.text.Severity;
import com.onwbp.base.text.UserMessage;

/** Labels of the module, read from the {@code Messages_xx.properties} bundle next to the calling class. */
public final class Messages
{
	private Messages()
	{
	}

	public static String get(final Class<?> pClass, final Locale pLocale, final String pKey, final Object... pArgs)
	{
		final String bundleName = pClass.getPackage().getName() + ".Messages";
		String pattern = null;
		try
		{
			pattern = ResourceBundle.getBundle(bundleName, pLocale == null ? Locale.ENGLISH : pLocale, pClass.getClassLoader()).getString(pKey);
		}
		catch (final MissingResourceException ex)
		{
			try
			{
				pattern = ResourceBundle.getBundle(bundleName, Locale.ENGLISH, pClass.getClassLoader()).getString(pKey);
			}
			catch (final MissingResourceException ex2)
			{
				return pKey;
			}
		}
		if (pArgs == null || pArgs.length == 0)
		{
			return pattern;
		}
		try
		{
			return new MessageFormat(pattern, pLocale == null ? Locale.ENGLISH : pLocale).format(pArgs);
		}
		catch (final IllegalArgumentException ex)
		{
			return pattern;
		}
	}

	/**
	 * Audit D-23: the texts a script of the page shows, read from the bundle rather than written into the script. Every key
	 * starting with {@code pPrefix}, the prefix removed, with its text in that locale (English for a key the locale lacks), as
	 * a JSON object that may be embedded as is in a script element (no {@code <}, {@code >}, {@code &}, line or paragraph
	 * separator left) or, escaped, in a quoted attribute. Texts stay patterns: the script's {@code tr} replaces {@code {0}}
	 * and, in a pattern with arguments, reads {@code ''} as one apostrophe, as {@link MessageFormat} does.
	 */
	public static String dictionary(final Class<?> pClass, final Locale pLocale, final String pPrefix)
	{
		final java.util.TreeMap<String, String> texts = new java.util.TreeMap<String, String>();
		final String bundleName = pClass.getPackage().getName() + ".Messages";
		for (final Locale locale : new Locale[] { Locale.ENGLISH, pLocale == null ? Locale.ENGLISH : pLocale })
		{
			try
			{
				final ResourceBundle bundle = ResourceBundle.getBundle(bundleName, locale, pClass.getClassLoader());
				for (final String key : java.util.Collections.list(bundle.getKeys()))
				{
					if (key.startsWith(pPrefix))
					{
						texts.put(key.substring(pPrefix.length()), bundle.getString(key));
					}
				}
			}
			catch (final MissingResourceException ex)
			{
				// no bundle for this locale: the English texts stay
			}
		}
		final String json;
		try
		{
			json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(texts);
		}
		catch (final com.fasterxml.jackson.core.JsonProcessingException ex)
		{
			throw new IllegalStateException(ex);
		}
		return json.replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
	}

	/** The locales the bundles of the module are written in. */
	public static final Locale[] LOCALES = { Locale.ENGLISH, Locale.FRENCH };

	public static UserMessage getInfo(final Class<?> pClass, final String pKey, final Object... pArgs)
	{
		return new Localized(pClass, pKey, pArgs, Severity.INFO);
	}

	/**
	 * A text kept by EBX (the label of a workflow instance): EBX's own {@code UserMessageLocalized}, filled with the text of
	 * every locale of the bundles, so that what EBX stores is plain EBX data and reads in the language of each user.
	 */
	public static UserMessage localized(final Class<?> pClass, final String pKey, final Object... pArgs)
	{
		final com.onwbp.base.text.UserMessageLocalized message = new com.onwbp.base.text.UserMessageLocalized();
		for (final Locale locale : Messages.LOCALES)
		{
			message.setMessage(locale, Messages.get(pClass, locale, pKey, pArgs));
		}
		return message;
	}

	/** The same as an error (a validation message, a refusal), resolved in the locale of the user who sees it. */
	public static UserMessage getError(final Class<?> pClass, final String pKey, final Object... pArgs)
	{
		return new Localized(pClass, pKey, pArgs, Severity.ERROR);
	}

	/** A message resolved in the locale of the user who sees it. */
	static final class Localized extends UserMessage
	{
		private static final long serialVersionUID = 1L;
		private final Class<?> owner;
		private final String key;
		private final Object[] args;

		Localized(final Class<?> pOwner, final String pKey, final Object[] pArgs, final Severity pSeverity)
		{
			super(pSeverity, pArgs == null ? new Object[0] : pArgs);
			this.owner = pOwner;
			this.key = pKey;
			this.args = pArgs == null ? new Object[0] : pArgs;
		}

		@Override
		protected String lookupRawString(final Locale pLocale)
		{
			return Messages.get(this.owner, pLocale, this.key, this.args);
		}

		@Override
		protected String getRawStringOrNull(final Locale pLocale)
		{
			return Messages.get(this.owner, pLocale, this.key, this.args);
		}

		@Override
		public String getInternalId()
		{
			return this.owner.getName() + "#" + this.key;
		}

		@Override
		protected UserMessage copy(final Object[] pArgs)
		{
			return new Localized(this.owner, this.key, pArgs, this.getSeverity());
		}
	}
}
