package com.on.ebx.catalog.ebx.ui;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.orchestranetworks.schema.Path;

/**
 * Audit D-05 / D-06: how many rows of a table one screen reads and shows, and what the server asks the engine for. Pure
 * (no EBX type but {@link Path}), so the rules are tested offline.
 * <p>
 * A screen shows a <em>window</em> of a table: the first {@link #window} rows of the table in the screen's order, narrowed by
 * a server-side search when the user typed one. The window starts at {@code ebx.catalog.ui.windowRows} (default 300) and the user
 * may widen it by that step up to {@code ebx.catalog.ui.maxRows} (default 1,500); beyond that the only way to reach a row is to
 * refine the search. Whenever the table holds more rows than the window shows the page says so ({@link View#cut}): never silently.
 */
final class ListWindow
{
	private ListWindow()
	{
	}

	/** JVM property: rows shown at first (and added by each "show more"). */
	static final String WINDOW_PROPERTY = "ebx.catalog.ui.windowRows";
	/** JVM property: rows a screen never goes past, whatever the user asks. */
	static final String MAX_PROPERTY = "ebx.catalog.ui.maxRows";
	static final int DEFAULT_WINDOW = 300;
	static final int MIN_WINDOW = 50;
	static final int MAX_WINDOW = 2000;
	static final int DEFAULT_MAX = 1500;
	static final int MAX_MAX = 10000;
	/** Words of one server-side search: more are ignored. */
	static final int MAX_WORDS = 8;
	/** Ids listed in one predicate: longer lists are read in several requests. */
	static final int CHUNK = 100;

	/** The first window from the property value; an unreadable value is the default. Pure. */
	static int window(final String pProperty)
	{
		return ListWindow.parse(pProperty, ListWindow.DEFAULT_WINDOW, ListWindow.MIN_WINDOW, ListWindow.MAX_WINDOW);
	}

	/** The hard limit from the property value, never under the window. Pure. */
	static int max(final String pProperty, final int pWindow)
	{
		return Math.max(pWindow, ListWindow.parse(pProperty, ListWindow.DEFAULT_MAX, ListWindow.MIN_WINDOW, ListWindow.MAX_MAX));
	}

	static int window()
	{
		return ListWindow.window(System.getProperty(ListWindow.WINDOW_PROPERTY));
	}

	static int max()
	{
		return ListWindow.max(System.getProperty(ListWindow.MAX_PROPERTY), ListWindow.window());
	}

	/** JVM property: cards the marketplace draws at once (first display and each "show more"). */
	static final String MARKET_PAGE_PROPERTY = "ebx.catalog.ui.marketplacePage";
	/** 2026-10-23: 300 cards weighed 900 KB and cost 2 s of field checks per display on 608 assets; 48 fill two screens. */
	static final int DEFAULT_MARKET_PAGE = 48;
	static final int MIN_MARKET_PAGE = 12;

	/** The marketplace page from the property value, never over the window; an unreadable value is the default. Pure. */
	static int marketPage(final String pProperty, final int pWindow)
	{
		return Math.min(pWindow, ListWindow.parse(pProperty, ListWindow.DEFAULT_MARKET_PAGE, ListWindow.MIN_MARKET_PAGE, ListWindow.MAX_WINDOW));
	}

	static int marketPage()
	{
		return ListWindow.marketPage(System.getProperty(ListWindow.MARKET_PAGE_PROPERTY), ListWindow.window());
	}

	private static int parse(final String pValue, final int pDefault, final int pMin, final int pMax)
	{
		try
		{
			final int value = pValue == null || pValue.trim().isEmpty() ? pDefault : Integer.parseInt(pValue.trim());
			return Math.max(pMin, Math.min(pMax, value));
		}
		catch (final NumberFormatException ex)
		{
			return pDefault;
		}
	}

	/** The limit the user asked for (a posted value), kept between the first window and the hard limit; unreadable is the first window. Pure. */
	static int limit(final String pRequested, final int pWindow, final int pMax)
	{
		try
		{
			final int value = pRequested == null || pRequested.trim().isEmpty() ? pWindow : Integer.parseInt(pRequested.trim());
			return Math.max(pWindow, Math.min(pMax, value));
		}
		catch (final NumberFormatException ex)
		{
			return pWindow;
		}
	}

	/**
	 * What a window shows of a table. {@code total} is what the engine counts for the filter (-1 when it could not say),
	 * {@code shown} the rows actually read for the page.
	 */
	static final class View
	{
		final int limit;
		final int max;
		final int step;
		final int shown;
		final long total;
		final String query;
		/** What another screen limited this one to (the key of a source), empty when nothing. */
		final String scope;

		View(final int pLimit, final int pMax, final int pStep, final int pShown, final long pTotal, final String pQuery, final String pScope)
		{
			this.scope = pScope == null ? "" : pScope;
			this.limit = pLimit;
			this.max = pMax;
			this.step = pStep;
			this.shown = pShown;
			this.total = pTotal;
			this.query = pQuery == null ? "" : pQuery;
		}

		/** True when rows of the table (for this search) are not on the page. */
		boolean cut()
		{
			return this.total > this.shown || (this.total < 0 && this.shown >= this.limit);
		}

		/** Rows the table holds beyond the page, or -1 when the engine could not count. */
		long left()
		{
			return this.total < 0 ? -1 : Math.max(0, this.total - this.shown);
		}

		/** True when the user may widen the window (not at the hard limit yet). */
		boolean canWiden()
		{
			return this.cut() && this.limit < this.max;
		}

		/** The limit the "show more" button asks for. */
		int nextLimit()
		{
			return Math.min(this.max, this.limit + this.step);
		}

		boolean searching()
		{
			return !this.query.isEmpty() || !this.scope.isEmpty();
		}
	}

	/** The words of a search: accents dropped, lower case, letters and digits only, at most {@link #MAX_WORDS}. Pure. */
	static List<String> words(final String pText)
	{
		final List<String> out = new ArrayList<String>();
		if (pText == null) return out;
		final String plain = Normalizer.normalize(pText, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ENGLISH);
		for (final String w : plain.split("[^a-z0-9]+"))
		{
			if (w.isEmpty() || out.contains(w)) continue;
			out.add(w);
			if (out.size() >= ListWindow.MAX_WORDS) break;
		}
		return out;
	}

	/** The search as the page keeps and shows it: its words, single-spaced; empty when nothing searchable was typed. Pure. */
	static String normalise(final String pText)
	{
		final StringBuilder sb = new StringBuilder();
		for (final String w : ListWindow.words(pText)) sb.append(sb.length() == 0 ? "" : " ").append(w);
		return sb.toString();
	}

	/** An XPath string literal: apostrophes doubled. */
	static String quote(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	/**
	 * The predicate of a search: every word must be in one of the fields ({@code (a or b) and (a or b)}), the words being
	 * matched as a fragment, whatever the case. Null when there is nothing to search. Pure; every value is quoted.
	 */
	static String contains(final List<Path> pFields, final List<String> pWords)
	{
		if (pWords.isEmpty() || pFields.isEmpty()) return null;
		final StringBuilder sb = new StringBuilder();
		for (final String word : pWords)
		{
			if (sb.length() > 0) sb.append(" and ");
			sb.append('(');
			for (int i = 0; i < pFields.size(); i++)
			{
				if (i > 0) sb.append(" or ");
				sb.append("osd:contains-case-insensitive(").append(pFields.get(i).format()).append(',').append(ListWindow.quote(word)).append(')');
			}
			sb.append(')');
		}
		return sb.toString();
	}

	/** {@code (./f='1' or ./f='2')} for a foreign key or a code; null for an empty list. Values are quoted. Pure. */
	static String anyOf(final Path pField, final Collection<String> pValues)
	{
		final StringBuilder sb = new StringBuilder();
		for (final String value : pValues)
		{
			if (value == null || value.isEmpty()) continue;
			sb.append(sb.length() == 0 ? "(" : " or ").append(pField.format()).append('=').append(ListWindow.quote(value));
		}
		return sb.length() == 0 ? null : sb.append(')').toString();
	}

	/** {@code (./id=1 or ./id=2)} for a numeric key: only digits are written, the rest is dropped. Pure. */
	static String anyOfNumbers(final Path pField, final Collection<String> pValues)
	{
		final StringBuilder sb = new StringBuilder();
		for (final String value : pValues)
		{
			if (value == null || !value.matches("[0-9]{1,18}")) continue;
			sb.append(sb.length() == 0 ? "(" : " or ").append(pField.format()).append('=').append(value);
		}
		return sb.length() == 0 ? null : sb.append(')').toString();
	}

	/** Two predicates joined with {@code and}; either may be null. Pure. */
	static String and(final String pA, final String pB)
	{
		if (pA == null || pA.isEmpty()) return pB == null || pB.isEmpty() ? null : pB;
		if (pB == null || pB.isEmpty()) return pA;
		return "(" + pA + ") and (" + pB + ")";
	}

	/** Two predicates joined with {@code or}; either may be null. Pure. */
	static String or(final String pA, final String pB)
	{
		if (pA == null || pA.isEmpty()) return pB == null || pB.isEmpty() ? null : pB;
		if (pB == null || pB.isEmpty()) return pA;
		return "(" + pA + ") or (" + pB + ")";
	}

	/** The values cut in lists of at most {@code pSize}, order kept, duplicates dropped. Pure. */
	static List<List<String>> chunks(final Collection<String> pValues, final int pSize)
	{
		final Set<String> distinct = new LinkedHashSet<String>(pValues);
		final List<List<String>> out = new ArrayList<List<String>>();
		List<String> current = null;
		for (final String value : distinct)
		{
			if (value == null || value.isEmpty()) continue;
			if (current == null || current.size() >= pSize)
			{
				current = new ArrayList<String>();
				out.add(current);
			}
			current.add(value);
		}
		return out;
	}

	/** "1,234": a count for a message, grouped by thousands with a thin separator that does not depend on the server locale. Pure. */
	static String count(final long pValue)
	{
		final String digits = String.valueOf(Math.abs(pValue));
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < digits.length(); i++)
		{
			if (i > 0 && (digits.length() - i) % 3 == 0) sb.append(',');
			sb.append(digits.charAt(i));
		}
		return (pValue < 0 ? "-" : "") + sb;
	}
}
