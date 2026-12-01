package com.on.ebx.catalog.ebx;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.Session;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Catalog search with a query language: words and quoted phrases, field filters,
 * comparisons, NOT, lineage and glossary filters, custom attributes. Every clause must hold (AND). Only the assets the
 * session may read are returned. Examples:
 *
 * <pre>
 * customer kind:table sensitivity:confidential
 * "legal entity" domain:Finance -tag:PII
 * term:Company certified:yes trust&gt;=70
 * downstream:Companies kind:topic
 * updated&gt;2026-11-01 dq:bad
 * attr.region=EU column:email
 * </pre>
 *
 * <b>Operators</b> (2026-12-01). {@code :} and {@code =} compare; {@code !=} is the negation of the clause on every field (it used to
 * be read as {@code :} on the fields that are not numbers, so {@code kind!=table} returned the tables); {@code >}, {@code >=},
 * {@code <}, {@code <=} compare numbers and dates only ({@code trust}, {@code rows}, {@code dq} with a number, {@code updated},
 * {@code seen}, custom attributes): on another field they are read as {@code :} and the answer says so in its warnings. {@code OR}
 * is not part of the language: the word is ignored, with a warning. {@code cde:no} is "no critical data element among the columns";
 * {@code dq:not_run} also finds the assets that have no quality status yet.
 * <p>
 * <b>What the reader may see</b> (2026-12-01). A table of the catalog the reader may not read (Column, GlossaryTerm, LineageEdge,
 * the reference tables) counts as empty, a field they may not read as empty on every record, and the answer carries one warning
 * saying part of the catalog is not visible to them. No request names a node the session may not read: on EBX 6.3 such a request
 * throws ({@code QueryPermissionException} at {@code Request.execute()}), it does not answer "no row". A request that is refused
 * all the same is tried again without its filter, then counted as "nothing visible there".
 * <p>
 * <b>Cost.</b> The request on the assets carries every clause the engine can evaluate ({@link Index#assetFilters}): stored codes and
 * their negations, the gate, "certified", quality score and row count comparisons, dates, a domain, source, owner or steward
 * (resolved to keys first), a tag, the assets of the columns a {@code column:}, {@code term:} or {@code cde:} clause found, the
 * assets a lineage clause reaches. The columns are read by a filter on what the clauses name, the lineage edges level by level
 * from the named assets.
 * <p>
 * <b>Text in the engine</b> (2026-12-01). A free word, a phrase,
 * {@code name:} and {@code description:} are given to the full-text index: {@code osd:search(field,'*run*')} for each run of letters
 * and digits of the value ({@link #runs}), on each field the Java check reads. On EBX 6.3 that function, with a star on both sides,
 * finds the run inside a word and ignores case and accents on both sides, which is what {@link #fold} and {@code contains} do; a
 * word without stars is a whole word of the index, and the index does not cut a name at an underscore or a dot, so it would miss
 * MONTHLY_REVENUE for "revenue". A free word is also looked for in the kind, the tags and the referenced domain, owner and source.
 * An asset that only a column or a glossary term makes match is not in that request: those assets ({@link Index#columnsByAsset}) are
 * read by key after it ({@link Index#laterByColumn}), so they come last in the answer. {@code trust} is compared on its stored field,
 * {@code certified:no} is "the flag is off, or an end date exists".
 * <p>
 * What still makes the request return every asset the reader may see, each checked in Java: a word of one character or written in a
 * script the index cuts differently, a free word when more than {@link #MAX_COLUMN_ASSETS} assets have a matching column or a
 * reference table is too large, {@code attr.*}, and any negated clause other than a stored code. And a query whose answer is most of
 * the catalog costs the reading of that answer: about 17 microseconds an asset.
 */
public final class CatalogSearch
{
	private CatalogSearch()
	{
	}

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final Path CUSTOM_ATTRIBUTES = Path.parse("./customAttributes");
	private static final Pattern TOKEN = Pattern.compile("(-?)(?:([A-Za-z][\\w.]*)(>=|<=|!=|:|>|<|=))?(\"([^\"]*)\"|'([^']*)'|(\\S+))");
	private static final Pattern NUMBER = Pattern.compile("-?[0-9]+(?:\\.[0-9]+)?%?");
	private static final Pattern DAY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
	private static final int MAX_DEPTH = 6;
	/** Keys in one "or" of a request filter (glossary terms, assets, referenced records); beyond, the clause is left to the Java check. */
	static final int MAX_KEYS = 200;
	/** Glossary terms a column filter names at most; beyond, every column is read. */
	static final int MAX_TERM_KEYS = 500;
	/** Rows of a reference table (domains, sources, people, tags) read to resolve a clause to keys; a larger table is left to the Java check. */
	static final int MAX_REFERENCE_ROWS = 5000;
	private static final int KEYS_PER_REQUEST = 40;

	/**
	 * System property: {@code false} switches off the narrowing of requests by a "contains" filter on names (columns, the asset a
	 * lineage clause names): every column is then read for a {@code column:} clause or a free-text search, as before 2026-11-30. For an
	 * instance where the engine's case-insensitive "contains" proves stricter than the search's own folding of accents.
	 */
	public static final String PROP_NARROW = "ebx.catalog.search.narrowNames";

	static boolean narrowNames()
	{
		return !"false".equalsIgnoreCase(System.getProperty(CatalogSearch.PROP_NARROW, "true").trim());
	}

	/**
	 * System property: {@code false} keeps free words, {@code name:} and {@code description:} out of the request on the assets, as before
	 * 2026-12-01: every asset the reader may see is then read and checked in Java. For an instance whose full-text index would prove
	 * stricter than the search's own "contains" (the Java check stays the final word either way: the index can only narrow).
	 */
	public static final String PROP_ENGINE_TEXT = "ebx.catalog.search.engineText";

	static boolean engineText()
	{
		return !"false".equalsIgnoreCase(System.getProperty(CatalogSearch.PROP_ENGINE_TEXT, "true").trim());
	}

	/** Assets with a column a free word can match, read by key after the request; beyond, the word is left to the Java check of every asset. */
	static final int MAX_COLUMN_ASSETS = 2000;
	/** Runs of one value given to the index; the others are left to the Java check. */
	static final int MAX_RUNS = 6;

	/**
	 * Pure: the runs of letters and digits of a value, folded like the text they are looked for in, without the runs of one character
	 * (a star around one letter narrows nothing). "FINANCE.Monthly_revenue" gives finance, monthly, revenue; "c++" gives none.
	 */
	static List<String> runs(final String pValue)
	{
		final List<String> out = new ArrayList<String>();
		for (final String run : CatalogSearch.fold(pValue).split("[^\\p{L}\\p{N}]+"))
		{
			if (run.length() >= 2 && !out.contains(run) && out.size() < CatalogSearch.MAX_RUNS)
			{
				out.add(run);
			}
		}
		return out;
	}

	/**
	 * Pure: whether the full-text index holds a run as part of one word: digits and Latin, Greek or Cyrillic letters. Other scripts
	 * (ideographs are indexed one by one) are left to the Java check.
	 */
	static boolean indexed(final String pRun)
	{
		for (int i = 0; i < pRun.length(); i++)
		{
			final char ch = pRun.charAt(i);
			if (Character.isDigit(ch))
			{
				continue;
			}
			final Character.UnicodeScript script = Character.UnicodeScript.of(ch);
			if (script != Character.UnicodeScript.LATIN && script != Character.UnicodeScript.GREEK && script != Character.UnicodeScript.CYRILLIC)
			{
				return false;
			}
		}
		return !pRun.isEmpty();
	}

	/** Pure: {@code osd:search(field,'*run*')} on each field, joined by "or"; the run holds letters and digits only. */
	static String searchAny(final Collection<String> pFields, final String pRun)
	{
		final StringBuilder b = new StringBuilder();
		for (final String field : pFields)
		{
			b.append(b.length() == 0 ? "" : " or ").append("osd:search(").append(field).append(",'*").append(pRun).append("*')");
		}
		return b.toString();
	}

	/** The fields a query may use, with their aliases; documented on the search page. */
	public static final Map<String, String> FIELDS = new LinkedHashMap<String, String>();
	static
	{
		for (final String[] f : new String[][] { { "kind", "kind" }, { "type", "kind" }, { "domain", "domain" }, { "source", "source" },
			{ "platform", "platform" }, { "owner", "owner" }, { "steward", "steward" }, { "sensitivity", "sensitivity" },
			{ "classification", "sensitivity" }, { "tag", "tag" }, { "term", "term" }, { "cde", "cde" }, { "certified", "certified" },
			{ "status", "status" }, { "approval", "approval" }, { "dq", "dq" }, { "quality", "dq" }, { "trust", "trust" }, { "rows", "rows" },
			{ "updated", "updated" }, { "seen", "seen" }, { "name", "name" }, { "description", "description" }, { "column", "column" },
			{ "upstream", "upstream" }, { "downstream", "downstream" }, { "lineage", "lineage" }, { "gate", "gate" } })
		{
			CatalogSearch.FIELDS.put(f[0], f[1]);
		}
	}

	/** The fields whose values have an order: the only ones {@code >}, {@code >=}, {@code <} and {@code <=} apply to ({@code dq} when its value is a number). */
	private static final Set<String> ORDERED = new HashSet<String>(Arrays.asList("dq", "trust", "rows", "updated", "seen"));

	/** One condition of a query. {@code field} is null for free text. */
	public static final class Clause
	{
		public String field;
		public String op;
		public String value;
		public boolean not;
		public boolean phrase;

		@Override
		public String toString()
		{
			return (this.not ? "-" : "") + (this.field == null ? "" : this.field + this.op) + (this.phrase ? "\"" + this.value + "\"" : this.value);
		}
	}

	/** What a search found. */
	public static final class Result
	{
		public final List<Adaptation> hits = new ArrayList<Adaptation>();
		public final List<String> warnings = new ArrayList<String>();
		public int examined;
		public int total;
	}

	/** Pure: the clauses of a query, the warnings in English (tests, callers without a reader). */
	public static List<Clause> parse(final String pQuery, final List<String> pWarnings)
	{
		return CatalogSearch.parse(pQuery, pWarnings, Locale.ENGLISH);
	}

	/**
	 * Pure: the clauses of a query; unknown fields are kept as free text, an operator a field does not have is read as {@code :}, the
	 * word OR is ignored, and each of these is reported in {@code pWarnings}, in {@code pLocale} (texts of the bundles).
	 */
	public static List<Clause> parse(final String pQuery, final List<String> pWarnings, final Locale pLocale)
	{
		final List<Clause> out = new ArrayList<Clause>();
		if (pQuery == null)
		{
			return out;
		}
		boolean orSaid = false;
		final Matcher m = CatalogSearch.TOKEN.matcher(pQuery.trim());
		while (m.find())
		{
			final Clause c = new Clause();
			c.not = "-".equals(m.group(1));
			String field = m.group(2);
			c.op = m.group(3);
			c.phrase = m.group(5) != null || m.group(6) != null;
			c.value = m.group(5) != null ? m.group(5) : m.group(6) != null ? m.group(6) : m.group(7);
			if ("AND".equals(c.value) && field == null && !c.phrase)
			{
				continue;
			}
			if ("OR".equals(c.value) && field == null && !c.phrase)
			{
				// not a word to look for: every condition must hold, and the answer says so
				if (!orSaid && pWarnings != null)
				{
					pWarnings.add(CatalogSearch.t(pLocale, "search.warn.or"));
				}
				orSaid = true;
				continue;
			}
			if (field != null)
			{
				final String lower = field.toLowerCase(Locale.ENGLISH);
				if (lower.startsWith("attr.") || lower.startsWith("custom."))
				{
					field = "attr." + field.substring(field.indexOf('.') + 1);
					if ("!=".equals(c.op))
					{
						// "is not": the negation of "is" (an asset without the attribute is one that "is not")
						c.not = !c.not;
						c.op = "=";
					}
				}
				else if (CatalogSearch.FIELDS.containsKey(lower))
				{
					final String typed = field;
					field = CatalogSearch.FIELDS.get(lower);
					final boolean ordered = CatalogSearch.ORDERED.contains(field) && !("dq".equals(field) && !CatalogSearch.NUMBER.matcher(c.value.trim()).matches());
					if ("!=".equals(c.op))
					{
						// "is not": the negation of the clause, on every field (on the fields that are not numbers it was read as ":",
						// the opposite of what was asked; on a number it missed the assets that have no value)
						c.not = !c.not;
						c.op = ordered ? "=" : ":";
					}
					else if (!ordered && !":".equals(c.op) && !"=".equals(c.op))
					{
						if (pWarnings != null)
						{
							pWarnings.add(CatalogSearch.t(pLocale, "search.warn.operator", typed, c.op, c.value));
						}
						c.op = ":";
					}
				}
				else
				{
					if (pWarnings != null)
					{
						pWarnings.add(CatalogSearch.t(pLocale, "search.warn.unknownField", field));
					}
					c.value = field + c.op + c.value;
					field = null;
					c.op = null;
				}
			}
			c.field = field;
			if (c.value != null && !c.value.isEmpty())
			{
				out.add(c);
			}
		}
		return out;
	}

	private static String t(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, pKey, pArgs);
	}

	/** The language of what is said to this reader: the session's, the deployment's when there is none. */
	static Locale locale(final Session pSession)
	{
		try
		{
			return pSession == null || pSession.getLocale() == null ? CatalogLocales.deployment() : pSession.getLocale();
		}
		catch (final RuntimeException noLocale)
		{
			return Locale.ENGLISH;
		}
	}

	/** Pure: lower case, no accents, single spaces. */
	public static String fold(final String pText)
	{
		if (pText == null)
		{
			return "";
		}
		return Normalizer.normalize(pText, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ENGLISH).replaceAll("\\s+", " ").trim();
	}

	/** Runs a query on the assets of the catalog the session may read; at most {@code pLimit} hits are kept, all are counted. */
	public static Result run(final Adaptation pDataset, final Session pSession, final String pQuery, final int pLimit)
	{
		return CatalogSearch.run(pDataset, pSession, pQuery, 0, pLimit);
	}

	/**
	 * One page of a query: the hits from {@code pOffset} (0-based), at most {@code pLimit}; all are counted. The engine narrows the
	 * candidates first (see the class comment); the Java check stays the final word on each candidate.
	 */
	public static Result run(final Adaptation pDataset, final Session pSession, final String pQuery, final int pOffset, final int pLimit)
	{
		return CatalogSearch.search(pDataset, pSession, pQuery, pOffset, pLimit, null);
	}

	/** Counts the assets a query finds and hands each to {@code pEach}; none is kept (what a breakdown needs of thousands of hits). */
	public static Result scan(final Adaptation pDataset, final Session pSession, final String pQuery, final Consumer<Adaptation> pEach)
	{
		return CatalogSearch.search(pDataset, pSession, pQuery, 0, 0, pEach);
	}

	private static Result search(final Adaptation pDataset, final Session pSession, final String pQuery, final int pOffset, final int pLimit, final Consumer<Adaptation> pEach)
	{
		final Result result = new Result();
		final Locale locale = CatalogSearch.locale(pSession);
		final List<Clause> clauses = CatalogSearch.parse(pQuery, result.warnings, locale);
		final Index index = new Index(pDataset, clauses, pSession);
		try
		{
			if (index.catalogHidden)
			{
				return result;
			}
			final List<String> filters = index.assetFilters(clauses);
			if (filters == null)
			{
				return result; // a clause no asset can satisfy (it names columns or assets, and there is none)
			}
			final RequestResult rows = index.open(CatalogPaths.ASSET, filters);
			if (rows == null)
			{
				return result;
			}
			final int skip = Math.max(0, pOffset);
			// the assets a free word can only reach through a column or a glossary term: those the request does not return
			final Set<String> later = index.laterByColumn ? new HashSet<String>(index.columnsByAsset.keySet()) : null;
			try
			{
				for (Adaptation a; (a = rows.nextAdaptation()) != null;)
				{
					if (later != null && !later.isEmpty())
					{
						later.remove(a.getOccurrencePrimaryKey().format());
					}
					CatalogSearch.consider(a, pSession, clauses, index, result, skip, pLimit, pEach);
				}
			}
			finally
			{
				rows.close();
			}
			if (later != null)
			{
				// in key order, after the others: the same answer for the same catalog, page after page
				for (final String key : new TreeSet<String>(later))
				{
					final Adaptation a = CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, key);
					if (a != null)
					{
						CatalogSearch.consider(a, pSession, clauses, index, result, skip, pLimit, pEach);
					}
				}
			}
			return result;
		}
		finally
		{
			if (index.partlyHidden)
			{
				result.warnings.add(CatalogSearch.t(locale, "search.warn.partlyHidden"));
			}
		}
	}

	/** One asset the reader may see: counted, checked against every clause, and kept when it is on the page asked for. */
	private static void consider(final Adaptation pAsset, final Session pSession, final List<Clause> pClauses, final Index pIndex, final Result pResult, final int pSkip, final int pLimit,
		final Consumer<Adaptation> pEach)
	{
		if (pSession != null && pSession.getPermissions().getAdaptationAccessPermission(pAsset).isHidden())
		{
			return;
		}
		pResult.examined++;
		if (CatalogSearch.matches(pAsset, pClauses, pIndex))
		{
			pResult.total++;
			if (pEach != null)
			{
				pEach.accept(pAsset);
			}
			else if (pResult.total > pSkip && pResult.hits.size() < Math.max(1, pLimit))
			{
				pResult.hits.add(pAsset);
			}
		}
	}

	/** The codes a clause compares exactly with a stored field of the asset, and that field. */
	private static final Map<String, Path> CODE_FIELDS = new HashMap<String, Path>();
	static
	{
		CatalogSearch.CODE_FIELDS.put("kind", CatalogPaths.Asset.KIND);
		CatalogSearch.CODE_FIELDS.put("sensitivity", CatalogPaths.Asset.SENSITIVITY);
		CatalogSearch.CODE_FIELDS.put("status", CatalogPaths.Asset.STATUS);
		CatalogSearch.CODE_FIELDS.put("approval", CatalogPaths.Asset.APPROVAL_STATUS);
	}

	/**
	 * Pure: an XPath that every asset the clauses can match satisfies, or null. Only the clauses on a stored code, on the gate and on
	 * "certified" are used, and a code is compared as stored (upper case, underscores): a superset of what the Java check accepts,
	 * never a narrower one. A negated code (or {@code !=}) is "empty, or another code".
	 */
	static String assetFilter(final List<Clause> pClauses)
	{
		final List<String> parts = CatalogSearch.codeParts(pClauses, null);
		return parts.isEmpty() ? null : String.join(" and ", parts);
	}

	/** {@link #assetFilter} as its parts; {@code pHidden} names the fields the reader may not see (their clauses are left to the Java check). */
	private static List<String> codeParts(final List<Clause> pClauses, final Set<Path> pHidden)
	{
		final List<String> parts = new ArrayList<String>();
		for (final Clause c : pClauses)
		{
			if (c.field == null || c.value == null || !c.value.matches("[A-Za-z_ ]{1,40}") || !":".equals(c.op) && !"=".equals(c.op))
			{
				continue;
			}
			final String code = c.value.trim().toUpperCase(Locale.ENGLISH).replace(' ', '_');
			final Path field = "dq".equals(c.field) ? CatalogPaths.Asset.DQ_STATUS : CatalogSearch.CODE_FIELDS.get(c.field);
			if (field != null)
			{
				if (pHidden != null && pHidden.contains(field))
				{
					continue;
				}
				final String f = field.format();
				// an asset never scored has no status: it is "not run" (2026-12-01)
				final boolean orEmpty = "dq".equals(c.field) && "NOT_RUN".equals(code);
				if (c.not)
				{
					parts.add(orEmpty ? "(osd:is-not-null(" + f + ") and " + f + "!='" + code + "')" : "(osd:is-null(" + f + ") or " + f + "!='" + code + "')");
				}
				else
				{
					parts.add(orEmpty ? "(" + f + "='" + code + "' or osd:is-null(" + f + "))" : f + "='" + code + "'");
				}
			}
			else if ("gate".equals(c.field) && !c.not && (pHidden == null || !pHidden.contains(CatalogPaths.Asset.GATE_MODE) && !pHidden.contains(CatalogPaths.Asset.GATE_VERDICT)))
			{
				parts.add("(" + CatalogPaths.Asset.GATE_MODE.format() + "='" + code + "' or " + CatalogPaths.Asset.GATE_VERDICT.format() + "='" + code + "')");
			}
			else if ("certified".equals(c.field) && (pHidden == null || !pHidden.contains(CatalogPaths.Asset.CERTIFIED)))
			{
				final String flag = CatalogPaths.Asset.CERTIFIED.format();
				if (CatalogSearch.yes(CatalogSearch.fold(c.value)) != c.not)
				{
					// "certified now" needs the flag; whether the end date is past is the Java check's
					parts.add(flag + "=true");
				}
				else
				{
					// "not certified now": the flag is off, or an end date exists (past or not is the Java check's); a reader who may not
					// see the end date sees every flagged asset as certified
					final boolean until = pHidden == null || !pHidden.contains(CatalogPaths.Asset.CERTIFIED_UNTIL);
					parts.add("(osd:is-null(" + flag + ") or " + flag + "=false" + (until ? " or osd:is-not-null(" + CatalogPaths.Asset.CERTIFIED_UNTIL.format() + ")" : "") + ")");
				}
			}
		}
		return parts;
	}

	/** Pure: a number of a clause as an XPath literal ("80", "97.5"), or null when the value is not a plain number. */
	static String numberLiteral(final String pValue)
	{
		final String v = pValue == null ? "" : pValue.replace("%", "").trim();
		return v.matches("-?[0-9]{1,15}(\\.[0-9]{1,6})?") ? v : null;
	}

	/**
	 * Pure: the XPath of a comparison of a dateTime field with a day, as wide as the Java check ({@link #compareDate}, by day) or wider;
	 * null when the value is not a day or the operator has no filter.
	 */
	static String dayFilter(final String pField, final String pOp, final String pValue)
	{
		final String day = pValue != null && pValue.length() >= 10 ? pValue.substring(0, 10) : pValue;
		if (day == null || !CatalogSearch.DAY.matcher(day).matches())
		{
			return null;
		}
		final SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH);
		format.setLenient(false);
		final String next;
		try
		{
			final Calendar c = Calendar.getInstance();
			c.setTime(format.parse(day));
			c.add(Calendar.DAY_OF_MONTH, 1);
			next = format.format(c.getTime());
		}
		catch (final java.text.ParseException notADay)
		{
			return null;
		}
		final String from = "not(date-less-than(" + pField + ",'" + day + "T00:00:00.000'))", before = "date-less-than(" + pField + ",'" + day + "T00:00:00.000')",
			until = "date-less-than(" + pField + ",'" + next + "T00:00:00.000')", after = "not(date-less-than(" + pField + ",'" + next + "T00:00:00.000'))";
		switch (pOp == null ? ":" : pOp)
		{
			case ">":
				return after;
			case ">=":
				return from;
			case "<":
				return before;
			case "<=":
				return until;
			case "!=":
				return null;
			default:
				return "(" + from + " and " + until + ")";
		}
	}

	/** What the search needs about columns, glossary terms and lineage, built once per query and only when used; and what the reader may see. */
	static final class Index
	{
		final Adaptation dataset;
		final Map<String, List<Adaptation>> columnsByAsset = new HashMap<String, List<Adaptation>>();
		final Map<String, Adaptation> terms = new HashMap<String, Adaptation>();
		final Map<String, Set<String>> reach = new HashMap<String, Set<String>>();
		final Map<String, String> labels = new HashMap<String, String>();
		private final Map<String, Boolean> usable = new HashMap<String, Boolean>();
		private boolean termsLoaded;

		/** 2026-11-30: columns, terms and edges are read with the reader's session, so an asset never matches on what they cannot see. */
		final Session session;
		/** The field layer of the reader's permissions; without a session nothing is hidden (the module's own reads). */
		final FieldAccess access;
		/** Set when a table, a field or a request the query needed is not available to the reader: said once in the answer's warnings. */
		boolean partlyHidden;
		/** The reader may not read the catalog's dataset, or its assets: nothing is read at all. */
		final boolean catalogHidden;
		/**
		 * Set by {@link #assetFilters} when a free word was given to the index: the assets of {@link #columnsByAsset} that the request did
		 * not return may still match through a column or a glossary term, and are read by key after it.
		 */
		boolean laterByColumn;

		Index(final Adaptation pDataset, final List<Clause> pClauses, final Session pSession)
		{
			this.dataset = pDataset;
			this.session = pSession;
			this.access = FieldAccess.forSession(pSession);
			boolean hidden;
			try
			{
				hidden = !this.access.readable(pDataset) || this.tableHidden(CatalogPaths.ASSET) || !this.usable(CatalogPaths.ASSET, CatalogPaths.Asset.ASSET_KEY);
			}
			catch (final RuntimeException cannotTell)
			{
				hidden = true;
			}
			this.catalogHidden = hidden;
			if (hidden)
			{
				this.partlyHidden = true;
				return;
			}
			boolean columns = false;
			for (final Clause c : pClauses)
			{
				columns |= c.field == null || "term".equals(c.field) || "cde".equals(c.field) || "column".equals(c.field);
			}
			if (columns)
			{
				this.loadColumns(pClauses);
			}
		}

		// ---------------------------------------------------------------- what the reader may see

		boolean tableHidden(final Path pTable)
		{
			return this.dataset.getSchemaNode().getNode(pTable) == null || this.access.tableHidden(this.dataset, pTable);
		}

		/**
		 * Whether a field of a table exists in this model and may be read by the reader (dataset level; on the catalog's own tables the
		 * record level adds only "is the record readable", which each read checks for itself). Looked up once per field and query.
		 */
		boolean usable(final Path pTable, final Path pField)
		{
			final String key = pTable.format() + "|" + pField.format();
			Boolean known = this.usable.get(key);
			if (known == null)
			{
				boolean ok;
				try
				{
					final SchemaNode table = this.dataset.getSchemaNode().getNode(pTable);
					ok = table != null && table.getTableOccurrenceRootNode().getNode(pField) != null && !this.access.hidden(this.dataset, pTable, pField);
				}
				catch (final RuntimeException cannotTell)
				{
					ok = false;
				}
				known = Boolean.valueOf(ok);
				this.usable.put(key, known);
			}
			return known.booleanValue();
		}

		/** The value of a field of an asset, null when the reader may not see the field (the clause then finds nothing in it). */
		Object value(final Adaptation pAsset, final Path pField)
		{
			if (!this.usable(CatalogPaths.ASSET, pField))
			{
				return null;
			}
			return pAsset.get(pField);
		}

		String string(final Adaptation pAsset, final Path pField)
		{
			final Object value = this.value(pAsset, pField);
			return value == null ? null : String.valueOf(value);
		}

		private String column(final Adaptation pColumn, final Path pField)
		{
			return this.usable(CatalogPaths.COLUMN, pField) ? pColumn.getString(pField) : null;
		}

		/** Whether the reader may not see {@code pRecord} (no session: nothing is hidden, as for the module's own reads). */
		private boolean hidden(final Adaptation pRecord)
		{
			return this.session != null && this.session.getPermissions().getAdaptationAccessPermission(pRecord).isHidden();
		}

		// ---------------------------------------------------------------- requests bound to the reader

		/**
		 * Opens a request of the reader on a table, with the first of the filters EBX accepts (a null filter is "every row"). Null when
		 * the table is not visible to the reader or every attempt was refused: the caller reads nothing there and the answer says that
		 * part of the catalog is not visible. The filters only name fields {@link #usable} accepted: on EBX 6.3 a request that names a
		 * node the session may not read throws at {@code execute()}.
		 */
		RequestResult open(final Path pTable, final List<String> pFilters)
		{
			if (this.tableHidden(pTable))
			{
				this.partlyHidden = true;
				return null;
			}
			RuntimeException last = null;
			for (final String filter : pFilters)
			{
				try
				{
					final Request request = this.dataset.getTable(pTable).createRequest();
					if (this.session != null)
					{
						request.setSession(this.session);
					}
					if (filter != null)
					{
						request.setXPathFilter(filter);
					}
					return request.execute();
				}
				catch (final RuntimeException refused)
				{
					last = refused;
					CatalogSearch.note("a request on " + pTable.format() + " was refused" + (filter == null ? "" : " with the filter " + filter) + ": " + refused);
				}
			}
			if (last != null)
			{
				this.partlyHidden = true;
			}
			return null;
		}

		/** The rows of a request of the reader, as a list; empty when the table or the request is not available to them. */
		private List<Adaptation> rows(final Path pTable, final String pFilter, final int pMax)
		{
			final List<Adaptation> out = new ArrayList<Adaptation>();
			final RequestResult rows = this.open(pTable, pFilter == null ? Collections.<String> singletonList(null) : Arrays.asList(pFilter, null));
			if (rows == null)
			{
				return out;
			}
			try
			{
				for (Adaptation r; out.size() < pMax && (r = rows.nextAdaptation()) != null;)
				{
					out.add(r);
				}
			}
			finally
			{
				rows.close();
			}
			return out;
		}

		// ---------------------------------------------------------------- columns and terms

		/**
		 * The columns the clauses can match: those whose name or business name contains a word of the query or the value of a
		 * {@code column:} clause, those that carry a glossary term matching a word or a {@code term:} clause, those that carry a critical
		 * data element for a {@code cde:} clause. 2026-12-01: {@code term:}, {@code cde:} and {@code column:} read every column of the
		 * catalog; they now read the columns their own filter finds.
		 */
		private void loadColumns(final List<Clause> pClauses)
		{
			if (this.tableHidden(CatalogPaths.COLUMN) || !this.usable(CatalogPaths.COLUMN, CatalogPaths.Column.ASSET))
			{
				this.partlyHidden = true;
				return;
			}
			final boolean name = this.usable(CatalogPaths.COLUMN, CatalogPaths.Column.NAME), business = this.usable(CatalogPaths.COLUMN, CatalogPaths.Column.BUSINESS_NAME),
				term = this.usable(CatalogPaths.COLUMN, CatalogPaths.Column.GLOSSARY_TERM);
			if (!name || !business || !term)
			{
				this.partlyHidden = true;
			}
			final Set<String> or = new LinkedHashSet<String>();
			final Set<String> termKeys = new TreeSet<String>();
			boolean every = !CatalogSearch.narrowNames();
			for (final Clause c : pClauses)
			{
				final boolean text = c.field == null;
				if (c.value == null || !text && !"column".equals(c.field) && !"term".equals(c.field) && !"cde".equals(c.field))
				{
					continue;
				}
				if (text || "column".equals(c.field))
				{
					for (final String form : new LinkedHashSet<String>(Arrays.asList(c.value.trim(), CatalogSearch.fold(c.value))))
					{
						if (form.isEmpty())
						{
							continue;
						}
						final String q = form.replace("'", "''");
						if (name)
						{
							or.add("osd:contains-case-insensitive(" + CatalogPaths.Column.NAME.format() + ",'" + q + "')");
						}
						if (business)
						{
							or.add("osd:contains-case-insensitive(" + CatalogPaths.Column.BUSINESS_NAME.format() + ",'" + q + "')");
						}
					}
				}
				if (term && (text || "term".equals(c.field) || "cde".equals(c.field)))
				{
					this.loadTerms();
					final String v = CatalogSearch.fold(c.value);
					for (final Map.Entry<String, Adaptation> t : this.terms.entrySet())
					{
						if ("cde".equals(c.field) ? this.critical(t.getValue()) : this.term(t.getKey()).contains(v))
						{
							termKeys.add(t.getKey());
						}
					}
				}
			}
			if (termKeys.size() > CatalogSearch.MAX_TERM_KEYS)
			{
				every = true; // too many terms for one filter: every column, rather than a silent cut
			}
			else
			{
				for (final String k : termKeys)
				{
					or.add(CatalogPaths.Column.GLOSSARY_TERM.format() + "='" + k.replace("'", "''") + "'");
				}
			}
			if (!every && or.isEmpty())
			{
				return;
			}
			final RequestResult cols = this.open(CatalogPaths.COLUMN, every ? Collections.<String> singletonList(null) : Arrays.asList(String.join(" or ", or), null));
			if (cols == null)
			{
				return;
			}
			try
			{
				for (Adaptation c; (c = cols.nextAdaptation()) != null;)
				{
					final String asset = c.getString(CatalogPaths.Column.ASSET);
					if (asset != null)
					{
						List<Adaptation> list = this.columnsByAsset.get(asset);
						if (list == null)
						{
							list = new ArrayList<Adaptation>();
							this.columnsByAsset.put(asset, list);
						}
						list.add(c);
					}
				}
			}
			finally
			{
				cols.close();
			}
		}

		private void loadTerms()
		{
			if (this.termsLoaded)
			{
				return;
			}
			this.termsLoaded = true;
			for (final Adaptation t : this.rows(CatalogPaths.GLOSSARY_TERM, null, Integer.MAX_VALUE))
			{
				this.terms.put(t.getOccurrencePrimaryKey().format(), t);
			}
		}

		private boolean critical(final Adaptation pTerm)
		{
			return this.usable(CatalogPaths.GLOSSARY_TERM, CatalogPaths.GlossaryTerm.CRITICAL_DATA_ELEMENT) && Boolean.TRUE.equals(pTerm.get(CatalogPaths.GlossaryTerm.CRITICAL_DATA_ELEMENT));
		}

		/** Text of the glossary term behind a key: code, label, synonyms (what the reader may see of it). */
		String term(final String pKey)
		{
			final Adaptation t = pKey == null ? null : this.terms.get(pKey);
			if (t == null)
			{
				return "";
			}
			final Path label = Path.parse("./label"), synonyms = Path.parse("./synonyms");
			final Object syn = this.usable(CatalogPaths.GLOSSARY_TERM, synonyms) ? t.get(synonyms) : null;
			final boolean named = this.usable(CatalogPaths.GLOSSARY_TERM, label);
			return CatalogSearch.fold(pKey + " " + (named ? CatalogLocales.searchLabels(t) + " " + t.getString(label) : "") + " " + (syn == null ? "" : syn.toString()));
		}

		// ---------------------------------------------------------------- lineage

		/**
		 * The assets reachable from the assets named {@code pName}, up to {@link #MAX_DEPTH} edges away; cached. 2026-12-01: the edges
		 * are read level by level from the named assets (a filter on the keys of each level) instead of every edge of the catalog.
		 */
		Set<String> reachable(final String pDirection, final String pName)
		{
			final String cacheKey = pDirection + "|" + pName;
			final Set<String> cached = this.reach.get(cacheKey);
			if (cached != null)
			{
				return cached;
			}
			final Set<String> out = new HashSet<String>();
			this.reach.put(cacheKey, out);
			if (this.tableHidden(CatalogPaths.LINEAGE_EDGE) || !this.usable(CatalogPaths.LINEAGE_EDGE, CatalogPaths.LineageEdge.FROM_ASSET)
				|| !this.usable(CatalogPaths.LINEAGE_EDGE, CatalogPaths.LineageEdge.TO_ASSET))
			{
				this.partlyHidden = true;
				return out;
			}
			final Set<String> starts = this.named(pName);
			for (final String dir : "both".equals(pDirection) ? new String[] { "up", "down" } : new String[] { pDirection })
			{
				final Set<String> seen = new HashSet<String>(starts);
				List<String> frontier = new ArrayList<String>(starts);
				for (int depth = 0; depth < CatalogSearch.MAX_DEPTH && !frontier.isEmpty(); depth++)
				{
					final List<String> next = new ArrayList<String>();
					for (final String neighbour : this.neighbours(frontier, "up".equals(dir)))
					{
						if (seen.add(neighbour))
						{
							out.add(neighbour);
							next.add(neighbour);
						}
					}
					frontier = next;
				}
			}
			return out;
		}

		/** The assets one active edge away from the given ones: those that feed them ({@code pUp}) or those they feed. */
		private Set<String> neighbours(final List<String> pAssets, final boolean pUp)
		{
			final Set<String> out = new LinkedHashSet<String>();
			final Path near = pUp ? CatalogPaths.LineageEdge.TO_ASSET : CatalogPaths.LineageEdge.FROM_ASSET, far = pUp ? CatalogPaths.LineageEdge.FROM_ASSET : CatalogPaths.LineageEdge.TO_ASSET;
			final boolean active = this.usable(CatalogPaths.LINEAGE_EDGE, CatalogPaths.LineageEdge.ACTIVE);
			for (int from = 0; from < pAssets.size(); from += CatalogSearch.KEYS_PER_REQUEST)
			{
				final String filter = CatalogSearch.anyOf(near.format(), pAssets.subList(from, Math.min(pAssets.size(), from + CatalogSearch.KEYS_PER_REQUEST)));
				final RequestResult edges = this.open(CatalogPaths.LINEAGE_EDGE, Collections.singletonList(filter));
				if (edges == null)
				{
					continue;
				}
				try
				{
					for (Adaptation e; (e = edges.nextAdaptation()) != null;)
					{
						if (active && Boolean.FALSE.equals(e.get(CatalogPaths.LineageEdge.ACTIVE)))
						{
							continue;
						}
						final String here = e.getString(near), there = e.getString(far);
						if (here != null && there != null && !here.equals(there))
						{
							out.add(there);
						}
					}
				}
				finally
				{
					edges.close();
				}
			}
			return out;
		}

		/** Keys of the assets whose key, physical, business or qualified name is {@code pName} (case and accents ignored). */
		Set<String> named(final String pName)
		{
			final String wanted = CatalogSearch.fold(pName);
			final Set<String> out = new HashSet<String>();
			final Path[] names = { CatalogPaths.Asset.PHYSICAL_NAME, CatalogPaths.Asset.BUSINESS_NAME, CatalogPaths.Asset.QUALIFIED_NAME };
			final List<String> or = new ArrayList<String>();
			for (final String form : new LinkedHashSet<String>(Arrays.asList(pName.trim(), wanted)))
			{
				if (form.isEmpty())
				{
					continue;
				}
				final String q = form.replace("'", "''");
				or.add(CatalogPaths.Asset.ASSET_KEY.format() + "='" + q + "'");
				for (final Path p : names)
				{
					if (this.usable(CatalogPaths.ASSET, p))
					{
						or.add("osd:contains-case-insensitive(" + p.format() + ",'" + q + "')");
					}
				}
			}
			// an asset the reader may not see is never the anchor of a lineage clause
			final RequestResult rows = this.open(CatalogPaths.ASSET, CatalogSearch.narrowNames() && !or.isEmpty() ? Arrays.asList(String.join(" or ", or), null) : Collections.<String> singletonList(null));
			if (rows == null)
			{
				return out;
			}
			try
			{
				for (Adaptation a; (a = rows.nextAdaptation()) != null;)
				{
					if (this.hidden(a))
					{
						continue;
					}
					final String key = a.getOccurrencePrimaryKey().format();
					boolean is = wanted.equals(CatalogSearch.fold(key));
					for (final Path p : names)
					{
						is |= wanted.equals(CatalogSearch.fold(this.string(a, p)));
					}
					if (is)
					{
						out.add(key);
					}
				}
			}
			finally
			{
				rows.close();
			}
			return out;
		}

		// ---------------------------------------------------------------- referenced records

		/** Key and label of a referenced record, folded, cached. */
		String ref(final Path pTable, final String pKey)
		{
			if (pKey == null)
			{
				return "";
			}
			final String cacheKey = pTable.format() + "|" + pKey;
			String label = this.labels.get(cacheKey);
			if (label == null)
			{
				// a referenced record the reader may not see matches on its key only, never on its name
				final boolean tableHidden = this.tableHidden(pTable);
				this.partlyHidden |= tableHidden;
				final Adaptation found = tableHidden ? null : CatalogRecords.byKey(this.dataset, pTable, pKey);
				label = this.refText(pTable, pKey, found == null || this.hidden(found) ? null : found);
				this.labels.put(cacheKey, label);
			}
			return label;
		}

		private String refText(final Path pTable, final String pKey, final Adaptation pRecord)
		{
			String text = CatalogSearch.fold(pKey + " " + (pRecord == null ? "" : SearchViews.name(pRecord, this.access, null) + " " + CatalogLocales.searchLabels(pRecord)));
			if (pRecord != null && CatalogPaths.SOURCE.equals(pTable) && this.usable(CatalogPaths.SOURCE, CatalogPaths.Source.PLATFORM))
			{
				text += " " + CatalogSearch.fold(pRecord.getString(CatalogPaths.Source.PLATFORM));
			}
			return text;
		}

		/**
		 * The keys of the records of a reference table (domains, sources, people) whose text contains {@code pFolded}; null when the table
		 * is too large or matches too many records to be worth a filter.
		 */
		private Set<String> refKeys(final Path pTable, final String pFolded)
		{
			final List<Adaptation> rows = this.rows(pTable, null, CatalogSearch.MAX_REFERENCE_ROWS + 1);
			if (rows.size() > CatalogSearch.MAX_REFERENCE_ROWS)
			{
				return null;
			}
			final Set<String> keys = new LinkedHashSet<String>();
			for (final Adaptation r : rows)
			{
				final String key = r.getOccurrencePrimaryKey().format();
				String text = this.labels.get(pTable.format() + "|" + key);
				if (text == null)
				{
					text = this.refText(pTable, key, this.hidden(r) ? null : r);
					this.labels.put(pTable.format() + "|" + key, text);
				}
				if (text.contains(pFolded))
				{
					keys.add(key);
					if (keys.size() > CatalogSearch.MAX_KEYS)
					{
						return null;
					}
				}
			}
			return keys;
		}

		// ---------------------------------------------------------------- the request on the assets

		/**
		 * The filters to try on the asset request, the narrowest first: every clause the engine can evaluate, then the stored codes
		 * alone ({@link CatalogSearch#assetFilter}), then none: a filter EBX refuses costs a wider read, never a wrong answer. Each is
		 * a superset of what the Java check accepts. Null when a clause can be satisfied by no asset (it names columns or assets and
		 * none was found).
		 */
		List<String> assetFilters(final List<Clause> pClauses)
		{
			final Set<Path> hidden = new HashSet<Path>();
			for (final Path p : new Path[] { CatalogPaths.Asset.KIND, CatalogPaths.Asset.SENSITIVITY, CatalogPaths.Asset.STATUS, CatalogPaths.Asset.APPROVAL_STATUS,
				CatalogPaths.Asset.DQ_STATUS, CatalogPaths.Asset.GATE_MODE, CatalogPaths.Asset.GATE_VERDICT, CatalogPaths.Asset.CERTIFIED, CatalogPaths.Asset.CERTIFIED_UNTIL })
			{
				if (!this.usable(CatalogPaths.ASSET, p))
				{
					hidden.add(p);
				}
			}
			final List<String> codes = CatalogSearch.codeParts(pClauses, hidden);
			final List<String> all = new ArrayList<String>(codes);
			boolean columnKeys = false, freeText = false;
			// a free word may also match through a column: those assets are read by key afterwards, which is only worth it for a few
			final boolean text = CatalogSearch.engineText(), free = text && this.columnsByAsset.size() <= CatalogSearch.MAX_COLUMN_ASSETS;
			for (final Clause c : pClauses)
			{
				if (c.value == null || c.not)
				{
					continue;
				}
				if (c.field == null || "name".equals(c.field) || "description".equals(c.field))
				{
					final String words = (c.field == null ? free : text) ? this.textFilter(c) : null;
					if (words != null)
					{
						all.add(words);
						freeText |= c.field == null;
					}
					continue;
				}
				final String v = CatalogSearch.fold(c.value);
				String part = null;
				switch (c.field)
				{
					case "dq":
					case "rows":
					{
						// an order only: how the engine compares 80 with a stored 80.00 for equality is not something to depend on
						final Path field = "dq".equals(c.field) ? CatalogPaths.Asset.DQ_SCORE : CatalogPaths.Asset.ROW_COUNT;
						final String number = CatalogSearch.numberLiteral(c.value);
						if (number != null && Arrays.asList(">", ">=", "<", "<=").contains(c.op) && this.usable(CatalogPaths.ASSET, field))
						{
							part = field.format() + c.op + number;
						}
						break;
					}
					case "trust":
					{
						// the score the reader sees is the stored one (TrustScoreFunction answers it as it is): an indexed integer
						final String number = CatalogSearch.numberLiteral(c.value);
						final boolean whole = number != null && number.matches("-?[0-9]+"), order = Arrays.asList(">", ">=", "<", "<=").contains(c.op);
						if (number != null && (order || whole && (":".equals(c.op) || "=".equals(c.op))) && this.usable(CatalogPaths.ASSET, CatalogPaths.Asset.TRUST_SCORE)
							&& this.usable(CatalogPaths.ASSET, TrustScoreStore.ASSET_STORED))
						{
							part = TrustScoreStore.ASSET_STORED.format() + (order ? c.op : "=") + number;
						}
						break;
					}
					case "updated":
					case "seen":
					{
						final Path field = "updated".equals(c.field) ? CatalogPaths.Asset.LAST_REFRESHED_AT : CatalogPaths.Asset.LAST_SEEN;
						part = this.usable(CatalogPaths.ASSET, field) ? CatalogSearch.dayFilter(field.format(), c.op, c.value) : null;
						break;
					}
					case "domain":
						part = this.refFilter(CatalogPaths.DOMAIN, CatalogPaths.Asset.DOMAIN, c.value, v);
						break;
					case "source":
					case "platform":
						part = this.refFilter(CatalogPaths.SOURCE, CatalogPaths.Asset.SOURCE, c.value, v);
						break;
					case "owner":
						part = this.refFilter(CatalogPaths.PERSON, CatalogPaths.Asset.OWNER, c.value, v);
						break;
					case "steward":
						part = this.refFilter(CatalogPaths.PERSON, CatalogPaths.Asset.STEWARD, c.value, v);
						break;
					case "tag":
						part = this.tagFilter(v);
						break;
					case "term":
					case "column":
						columnKeys = true;
						break;
					case "cde":
						columnKeys |= CatalogSearch.yes(v);
						break;
					case "upstream":
					case "downstream":
					case "lineage":
					{
						final Set<String> reached = this.reachable("upstream".equals(c.field) ? "up" : "downstream".equals(c.field) ? "down" : "both", c.value);
						if (reached.isEmpty())
						{
							return null;
						}
						part = reached.size() <= CatalogSearch.MAX_KEYS ? "(" + CatalogSearch.anyOf(CatalogPaths.Asset.ASSET_KEY.format(), reached) + ")" : null;
						break;
					}
					default:
						break;
				}
				if (part != null)
				{
					all.add(part);
				}
			}
			if (columnKeys)
			{
				// an asset that a column:, term: or cde:yes clause can find has one of the columns read for the query
				if (this.columnsByAsset.isEmpty())
				{
					return null;
				}
				if (this.columnsByAsset.size() <= CatalogSearch.MAX_KEYS)
				{
					all.add("(" + CatalogSearch.anyOf(CatalogPaths.Asset.ASSET_KEY.format(), this.columnsByAsset.keySet()) + ")");
				}
			}
			this.laterByColumn = freeText && !this.columnsByAsset.isEmpty();
			final List<String> out = new ArrayList<String>();
			if (all.size() > codes.size())
			{
				out.add(String.join(" and ", all));
			}
			if (!codes.isEmpty())
			{
				out.add(String.join(" and ", codes));
			}
			out.add(null);
			return out;
		}

		/**
		 * The filter of a free word, a phrase, {@code name:} or {@code description:}: every run of the value is in one of the fields the
		 * Java check reads for that clause (see the class comment). Null when the index cannot answer for the clause (no run of two
		 * characters, a script it cuts differently, a reference table too large to name its records): the clause is then left to the Java
		 * check. Only fields the reader may see are named; a field they may not see matches nothing in the Java check either.
		 */
		String textFilter(final Clause pClause)
		{
			final List<String> runs = CatalogSearch.runs(pClause.value);
			if (runs.isEmpty())
			{
				return null;
			}
			final Path[] read = pClause.field == null
				? new Path[] { CatalogPaths.Asset.PHYSICAL_NAME, CatalogPaths.Asset.QUALIFIED_NAME, CatalogPaths.Asset.BUSINESS_NAME, CatalogPaths.Asset.DESCRIPTION, CatalogPaths.Asset.TAGS }
				: "name".equals(pClause.field) ? new Path[] { CatalogPaths.Asset.PHYSICAL_NAME, CatalogPaths.Asset.BUSINESS_NAME, CatalogPaths.Asset.QUALIFIED_NAME }
					: new Path[] { CatalogPaths.Asset.DESCRIPTION };
			final List<String> fields = new ArrayList<String>();
			for (final Path p : read)
			{
				if (this.usable(CatalogPaths.ASSET, p))
				{
					fields.add(p.format());
				}
			}
			final List<String> and = new ArrayList<String>();
			for (final String run : runs)
			{
				if (!CatalogSearch.indexed(run))
				{
					return null;
				}
				final List<String> or = new ArrayList<String>();
				if (!fields.isEmpty())
				{
					or.add(CatalogSearch.searchAny(fields, run));
				}
				if (pClause.field == null)
				{
					if (this.usable(CatalogPaths.ASSET, CatalogPaths.Asset.KIND))
					{
						or.add("osd:contains-case-insensitive(" + CatalogPaths.Asset.KIND.format() + ",'" + run + "')");
					}
					for (final Path[] ref : new Path[][] { { CatalogPaths.DOMAIN, CatalogPaths.Asset.DOMAIN }, { CatalogPaths.PERSON, CatalogPaths.Asset.OWNER }, { CatalogPaths.SOURCE, CatalogPaths.Asset.SOURCE } })
					{
						if (!this.usable(CatalogPaths.ASSET, ref[1]))
						{
							continue;
						}
						// a reference matches on its key, and on the name of its record when the reader may see it
						final String key = "osd:contains-case-insensitive(" + ref[1].format() + ",'" + run + "')";
						if (this.tableHidden(ref[0]))
						{
							or.add(key);
							continue;
						}
						final Set<String> keys = this.refKeys(ref[0], run);
						if (keys == null)
						{
							return null;
						}
						or.add(keys.isEmpty() ? key : CatalogSearch.anyOf(ref[1].format(), keys) + " or " + key);
					}
				}
				if (or.isEmpty())
				{
					return null;
				}
				and.add("(" + String.join(" or ", or) + ")");
			}
			return and.size() == 1 ? and.get(0) : "(" + String.join(" and ", and) + ")";
		}

		/**
		 * The filter of a clause on a reference (domain, source, owner, steward): the keys of the records whose text contains the value,
		 * or a key that itself contains it (a reference to a record that is gone or that the reader may not see matches on its key).
		 */
		private String refFilter(final Path pTable, final Path pField, final String pTyped, final String pFolded)
		{
			if (!this.usable(CatalogPaths.ASSET, pField) || this.tableHidden(pTable) || pFolded.isEmpty())
			{
				return null;
			}
			final Set<String> keys = this.refKeys(pTable, pFolded);
			if (keys == null)
			{
				return null;
			}
			final List<String> or = new ArrayList<String>();
			for (final String form : new LinkedHashSet<String>(Arrays.asList(pTyped.trim(), pFolded)))
			{
				or.add("osd:contains-case-insensitive(" + pField.format() + ",'" + form.replace("'", "''") + "')");
			}
			return "(" + (keys.isEmpty() ? "" : CatalogSearch.anyOf(pField.format(), keys) + " or ") + String.join(" or ", or) + ")";
		}

		/** The filter of {@code tag:x}: the tags whose code is x once folded; null when there is none to name (the Java check decides). */
		private String tagFilter(final String pFolded)
		{
			if (!this.usable(CatalogPaths.ASSET, CatalogPaths.Asset.TAGS) || this.tableHidden(CatalogPaths.TAG) || pFolded.contains(" "))
			{
				return null;
			}
			final List<Adaptation> tags = this.rows(CatalogPaths.TAG, null, CatalogSearch.MAX_REFERENCE_ROWS + 1);
			if (tags.size() > CatalogSearch.MAX_REFERENCE_ROWS)
			{
				return null;
			}
			final Set<String> codes = new LinkedHashSet<String>();
			for (final Adaptation tag : tags)
			{
				if (pFolded.equals(CatalogSearch.fold(tag.getOccurrencePrimaryKey().format())))
				{
					codes.add(tag.getOccurrencePrimaryKey().format());
				}
			}
			// on a multi-valued field, ./tags='X' reads "one of the tags is X"
			return codes.isEmpty() ? null : "(" + CatalogSearch.anyOf(CatalogPaths.Asset.TAGS.format(), codes) + ")";
		}
	}

	/** Pure: {@code ./f='a' or ./f='b'}. */
	static String anyOf(final String pField, final Collection<String> pValues)
	{
		final StringBuilder b = new StringBuilder();
		for (final String value : pValues)
		{
			b.append(b.length() == 0 ? "" : " or ").append(pField).append("='").append(value.replace("'", "''")).append('\'');
		}
		return b.toString();
	}

	private static volatile long lastNote;

	/** One line in the kernel log, at most one a minute, for a request EBX refused: the reader gets a warning, the operator the reason. */
	static void note(final String pMessage)
	{
		final long now = System.currentTimeMillis();
		if (now - CatalogSearch.lastNote < 60000L)
		{
			return;
		}
		CatalogSearch.lastNote = now;
		try
		{
			com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] search: " + pMessage);
		}
		catch (final RuntimeException | LinkageError noLog)
		{
			// offline tests, shutdown: the warning of the answer is what the reader gets
		}
	}

	/** The folded text of an asset that free text is looked for in, built once per asset whatever the number of words. */
	private static final class AssetText
	{
		private final Adaptation asset;
		private final Index index;
		private String free;

		AssetText(final Adaptation pAsset, final Index pIndex)
		{
			this.asset = pAsset;
			this.index = pIndex;
		}

		String free()
		{
			if (this.free == null)
			{
				final StringBuilder text = new StringBuilder();
				for (final Path p : new Path[] { CatalogPaths.Asset.PHYSICAL_NAME, CatalogPaths.Asset.QUALIFIED_NAME, CatalogPaths.Asset.BUSINESS_NAME,
					CatalogPaths.Asset.DESCRIPTION, CatalogPaths.Asset.KIND })
				{
					text.append(' ').append(CatalogSearch.fold(this.index.string(this.asset, p)));
				}
				text.append(' ').append(CatalogSearch.list(this.index.value(this.asset, CatalogPaths.Asset.TAGS)));
				text.append(' ').append(this.index.ref(CatalogPaths.DOMAIN, this.index.string(this.asset, CatalogPaths.Asset.DOMAIN)));
				text.append(' ').append(this.index.ref(CatalogPaths.PERSON, this.index.string(this.asset, CatalogPaths.Asset.OWNER)));
				text.append(' ').append(this.index.ref(CatalogPaths.SOURCE, this.index.string(this.asset, CatalogPaths.Asset.SOURCE)));
				this.free = text.toString();
			}
			return this.free;
		}
	}

	static boolean matches(final Adaptation pAsset, final List<Clause> pClauses, final Index pIndex)
	{
		final AssetText text = new AssetText(pAsset, pIndex);
		for (final Clause c : pClauses)
		{
			final boolean hit = CatalogSearch.holds(pAsset, c, pIndex, text);
			if (hit == c.not)
			{
				return false;
			}
		}
		return true;
	}

	private static boolean holds(final Adaptation a, final Clause c, final Index ix, final AssetText pText)
	{
		final String key = a.getOccurrencePrimaryKey().format();
		final String v = CatalogSearch.fold(c.value);
		if (c.field == null)
		{
			if (pText.free().indexOf(v) >= 0)
			{
				return true;
			}
			// glossary synonyms and column names: a word that names a term carried by a column, or a column, finds the asset
			for (final Adaptation col : CatalogSearch.columns(ix, key))
			{
				if (CatalogSearch.fold(ix.column(col, CatalogPaths.Column.NAME)).contains(v) || CatalogSearch.fold(ix.column(col, CatalogPaths.Column.BUSINESS_NAME)).contains(v)
					|| ix.term(ix.column(col, CatalogPaths.Column.GLOSSARY_TERM)).contains(v))
				{
					return true;
				}
			}
			return false;
		}
		switch (c.field)
		{
			case "kind":
				return CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.KIND)).replace('_', ' ').equals(v.replace('_', ' '));
			case "domain":
				return ix.ref(CatalogPaths.DOMAIN, ix.string(a, CatalogPaths.Asset.DOMAIN)).contains(v);
			case "source":
			case "platform":
				return ix.ref(CatalogPaths.SOURCE, ix.string(a, CatalogPaths.Asset.SOURCE)).contains(v);
			case "owner":
				return ix.ref(CatalogPaths.PERSON, ix.string(a, CatalogPaths.Asset.OWNER)).contains(v);
			case "steward":
				return ix.ref(CatalogPaths.PERSON, ix.string(a, CatalogPaths.Asset.STEWARD)).contains(v);
			case "sensitivity":
				return v.replace(' ', '_').equals(CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.SENSITIVITY)));
			case "tag":
				return (" " + CatalogSearch.list(ix.value(a, CatalogPaths.Asset.TAGS)) + " ").contains(" " + v + " ");
			case "status":
				return v.replace(' ', '_').equals(CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.STATUS)));
			case "approval":
				return v.replace(' ', '_').equals(CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.APPROVAL_STATUS)));
			case "gate":
				return v.equals(CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.GATE_MODE))) || v.equals(CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.GATE_VERDICT)));
			case "certified":
				return CatalogSearch.yes(v) == CatalogSearch.certified(ix, a, new Date());
			case "name":
				return (CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.PHYSICAL_NAME)) + " " + CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.BUSINESS_NAME)) + " "
					+ CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.QUALIFIED_NAME))).contains(v);
			case "description":
				return CatalogSearch.fold(ix.string(a, CatalogPaths.Asset.DESCRIPTION)).contains(v);
			case "dq":
				if (v.matches("[a-z_ ]+"))
				{
					return CatalogSearch.statusIs(ix.string(a, CatalogPaths.Asset.DQ_STATUS), v);
				}
				return CatalogSearch.compare(ix.value(a, CatalogPaths.Asset.DQ_SCORE), c.op, c.value);
			case "trust":
				return CatalogSearch.compare(ix.value(a, CatalogPaths.Asset.TRUST_SCORE), c.op, c.value);
			case "rows":
				return CatalogSearch.compare(ix.value(a, CatalogPaths.Asset.ROW_COUNT), c.op, c.value);
			case "updated":
				return CatalogSearch.compareDate(ix.value(a, CatalogPaths.Asset.LAST_REFRESHED_AT), c.op, c.value);
			case "seen":
				return CatalogSearch.compareDate(ix.value(a, CatalogPaths.Asset.LAST_SEEN), c.op, c.value);
			case "term":
			case "column":
				for (final Adaptation col : CatalogSearch.columns(ix, key))
				{
					if ("column".equals(c.field))
					{
						if (CatalogSearch.fold(ix.column(col, CatalogPaths.Column.NAME)).equals(v) || CatalogSearch.fold(ix.column(col, CatalogPaths.Column.BUSINESS_NAME)).equals(v))
						{
							return true;
						}
						continue;
					}
					final String termKey = ix.column(col, CatalogPaths.Column.GLOSSARY_TERM);
					if (termKey != null && ix.term(termKey).contains(v))
					{
						return true;
					}
				}
				return false;
			case "cde":
			{
				// 2026-12-01: "cde:yes" is "a column carries a critical data element", "cde:no" its contrary (it was "a column carries a
				// term that is not critical", which an asset with both kinds of terms satisfied either way)
				boolean critical = false;
				for (final Adaptation col : CatalogSearch.columns(ix, key))
				{
					final Adaptation t = ix.terms.get(String.valueOf(ix.column(col, CatalogPaths.Column.GLOSSARY_TERM)));
					critical |= t != null && ix.critical(t);
				}
				return CatalogSearch.yes(v) == critical;
			}
			case "upstream":
				// upstream:X = the assets that feed X
				return ix.reachable("up", c.value).contains(key);
			case "downstream":
				return ix.reachable("down", c.value).contains(key);
			case "lineage":
				return ix.reachable("both", c.value).contains(key);
			default:
				if (c.field.startsWith("attr."))
				{
					final Object raw = ix.value(a, CatalogSearch.CUSTOM_ATTRIBUTES);
					return CatalogSearch.attribute(raw == null ? null : String.valueOf(raw), c.field.substring(5), c.op, c.value);
				}
				return false;
		}
	}

	private static List<Adaptation> columns(final Index pIndex, final String pAssetKey)
	{
		final List<Adaptation> columns = pIndex.columnsByAsset.get(pAssetKey);
		return columns == null ? Collections.<Adaptation> emptyList() : columns;
	}

	/** Pure: whether a stored quality status is the one asked ("not run" also for an asset that has no status yet). */
	static boolean statusIs(final String pStored, final String pFoldedWanted)
	{
		final String wanted = pFoldedWanted.replace(' ', '_'), stored = CatalogSearch.fold(pStored);
		return wanted.equals(stored) || "not_run".equals(wanted) && stored.isEmpty();
	}

	/** True when the asset is certified now: the flag is on and the end date, if any, is not past. */
	public static boolean certified(final Adaptation pAsset, final Date pNow)
	{
		return CatalogSearch.certified(pAsset.get(CatalogPaths.Asset.CERTIFIED), pAsset.get(CatalogPaths.Asset.CERTIFIED_UNTIL), pNow);
	}

	/** {@link #certified(Adaptation, Date)} as the reader sees it: an asset whose certification they may not read is not certified for them. */
	static boolean certified(final Index pIndex, final Adaptation pAsset, final Date pNow)
	{
		return CatalogSearch.certified(pIndex.value(pAsset, CatalogPaths.Asset.CERTIFIED), pIndex.value(pAsset, CatalogPaths.Asset.CERTIFIED_UNTIL), pNow);
	}

	/** Pure. */
	static boolean certified(final Object pFlag, final Object pUntil, final Date pNow)
	{
		if (!Boolean.TRUE.equals(pFlag))
		{
			return false;
		}
		return !(pUntil instanceof Date) || !((Date) pUntil).before(CatalogSearch.startOfDay(pNow));
	}

	private static Date startOfDay(final Date pDate)
	{
		final java.util.Calendar c = java.util.Calendar.getInstance();
		c.setTime(pDate);
		c.set(java.util.Calendar.HOUR_OF_DAY, 0);
		c.set(java.util.Calendar.MINUTE, 0);
		c.set(java.util.Calendar.SECOND, 0);
		c.set(java.util.Calendar.MILLISECOND, 0);
		return c.getTime();
	}

	static boolean yes(final String pFolded)
	{
		return "yes".equals(pFolded) || "true".equals(pFolded) || "oui".equals(pFolded) || "1".equals(pFolded) || "y".equals(pFolded);
	}

	static String list(final Object pValue)
	{
		if (pValue instanceof List)
		{
			final StringBuilder b = new StringBuilder();
			for (final Object o : (List<?>) pValue)
			{
				b.append(' ').append(CatalogSearch.fold(String.valueOf(o)));
			}
			return b.toString().trim();
		}
		return pValue == null ? "" : CatalogSearch.fold(pValue.toString());
	}

	/** Pure: a number compared with {@code op} ({@code :} and {@code =} mean equal). */
	static boolean compare(final Object pValue, final String pOp, final String pWanted)
	{
		if (!(pValue instanceof Number))
		{
			return false;
		}
		final BigDecimal have = new BigDecimal(pValue.toString()), want;
		try
		{
			want = new BigDecimal(pWanted.replace("%", "").trim());
		}
		catch (final NumberFormatException notNumber)
		{
			return false;
		}
		return CatalogSearch.cmp(have.compareTo(want), pOp);
	}

	/** Pure: a date compared at day level with a {@code yyyy-MM-dd} value. */
	static boolean compareDate(final Object pValue, final String pOp, final String pWanted)
	{
		if (!(pValue instanceof Date))
		{
			return false;
		}
		final String have = new SimpleDateFormat("yyyy-MM-dd").format((Date) pValue);
		final String want = pWanted.length() >= 10 ? pWanted.substring(0, 10) : pWanted;
		if (!want.matches("\\d{4}-\\d{2}-\\d{2}"))
		{
			return false;
		}
		return CatalogSearch.cmp(have.compareTo(want), pOp);
	}

	private static boolean cmp(final int pSign, final String pOp)
	{
		switch (pOp == null ? ":" : pOp)
		{
			case ">":
				return pSign > 0;
			case ">=":
				return pSign >= 0;
			case "<":
				return pSign < 0;
			case "<=":
				return pSign <= 0;
			case "!=":
				return pSign != 0;
			default:
				return pSign == 0;
		}
	}

	/** Pure: a custom attribute (the JSON of the asset) whose text contains the value, or compares with it. */
	static boolean attribute(final String pRaw, final String pKey, final String pOp, final String pWanted)
	{
		if (pRaw == null || pRaw.trim().isEmpty())
		{
			return false;
		}
		try
		{
			final JsonNode node = CatalogSearch.JSON.readTree(pRaw);
			JsonNode value = node.get(pKey);
			if (value == null)
			{
				final java.util.Iterator<String> names = node.fieldNames();
				while (names.hasNext() && value == null)
				{
					final String n = names.next();
					if (n.equalsIgnoreCase(pKey))
					{
						value = node.get(n);
					}
				}
			}
			if (value == null || value.isNull())
			{
				return false;
			}
			if (value.has("value"))
			{
				value = value.get("value");
			}
			final String text = value.isValueNode() ? value.asText() : value.toString();
			if (value.isNumber() && !":".equals(pOp) && !"=".equals(pOp))
			{
				return CatalogSearch.compare(value.decimalValue(), pOp, pWanted);
			}
			if (text.matches("\\d{4}-\\d{2}-\\d{2}.*") && !":".equals(pOp) && !"=".equals(pOp))
			{
				return CatalogSearch.cmp(text.substring(0, 10).compareTo(pWanted), pOp);
			}
			return ":".equals(pOp) ? CatalogSearch.fold(text).contains(CatalogSearch.fold(pWanted)) : CatalogSearch.fold(text).equals(CatalogSearch.fold(pWanted));
		}
		catch (final java.io.IOException | RuntimeException notJson)
		{
			return false;
		}
	}
}
