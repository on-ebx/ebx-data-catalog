package com.on.ebx.catalog.ebx;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.DashboardWidget;
import com.on.ebx.catalog.core.CatalogPaths.SavedSearch;
import com.on.ebx.catalog.core.ContextPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The JSON behind the catalog search page and the dashboard: search results, saved searches, and widgets computed from
 * saved searches. Saved searches and widgets belong to the login that made them; a shared saved search is readable by all.
 * <p>
 * 2026-12-01, what the reader may see: every value of an answer is read through the reader's permissions ({@link Reader}): a field
 * EBX hides from them is absent, a domain, source or owner they may not read is named by its key only, the counts of "What waits for
 * me" and of the quality widget are counted by requests of their session, and "What waits for me" lists only what they can act on
 * (a steward's work: a reader who is not a steward has nothing waiting there). A widget may only be built on a saved search that is
 * the reader's or shared; a widget whose saved search is gone, or no longer shared, shows nothing and says so.
 * <p>
 * Cost: one search per widget that is built on a saved search, at each display of the dashboard (see {@link CatalogSearch} for
 * what a search costs); a count or a breakdown keeps none of the assets it counts; the name of a domain, a source or an owner is
 * looked up once per answer; the quality widget and the pending counts are counts by the engine, not reads of their tables.
 */
public final class SearchViews
{
	private SearchViews()
	{
	}

	private static final ObjectMapper JSON = new ObjectMapper();

	public static String user(final Session pSession)
	{
		return pSession == null || pSession.getUserReference() == null ? null : pSession.getUserReference().getUserId();
	}

	/** What one answer needs of its reader: their permissions, their language, and the names already looked up for this answer. */
	static final class Reader
	{
		final Adaptation dataset;
		final Session session;
		final FieldAccess access;
		final Locale locale;
		private final Map<String, String> names = new HashMap<String, String>();
		private final Map<String, String> codes = new HashMap<String, String>();

		Reader(final Adaptation pDataset, final Session pSession)
		{
			this.dataset = pDataset;
			this.session = pSession;
			this.access = FieldAccess.forSession(pSession);
			this.locale = CatalogSearch.locale(pSession);
		}

		/** The value of a field of a record, null when the model lacks the field or the reader may not see it. */
		Object value(final Adaptation pRecord, final Path pField)
		{
			return this.access.value(pRecord, pField);
		}

		String string(final Adaptation pRecord, final Path pField)
		{
			final Object value = this.value(pRecord, pField);
			return value == null ? null : String.valueOf(value);
		}

		/**
		 * The name of a referenced record (a domain, a source, a person), looked up once per answer; the key itself when the record is
		 * gone, or when the reader may not read it or its table.
		 */
		String name(final Path pTable, final String pKey)
		{
			if (pKey == null)
			{
				return null;
			}
			final String cacheKey = pTable.format() + "|" + pKey;
			String name = this.names.get(cacheKey);
			if (name == null)
			{
				final Adaptation record = this.access.tableHidden(this.dataset, pTable) ? null : CatalogRecords.byKey(this.dataset, pTable, pKey);
				name = record == null || !this.access.readable(record) ? pKey : SearchViews.name(record, this.access, this.locale);
				this.names.put(cacheKey, name);
			}
			return name;
		}

		/**
		 * The label of a stored code (a kind, a classification, a quality status) in the reader's language: the bundles' text
		 * ({@code <prefix><CODE>}), else the label the data model gives the value, else the code. Looked up once per answer.
		 */
		String code(final Adaptation pRecord, final Path pField, final String pBundlePrefix, final String pCode)
		{
			if (pCode == null)
			{
				return null;
			}
			final String cacheKey = pField.format() + "|" + pCode;
			String label = this.codes.get(cacheKey);
			if (label == null)
			{
				label = SearchViews.codeLabel(this.locale, pBundlePrefix, pCode);
				if (label == null)
				{
					try
					{
						final SchemaNode node = pRecord.getSchemaNode().getNode(pField);
						label = node == null ? null : node.displayOccurrence(pCode, true, pRecord.createValueContext(), this.locale);
					}
					catch (final RuntimeException noLabel)
					{
						label = null;
					}
				}
				if (label == null || label.trim().isEmpty())
				{
					label = pCode;
				}
				this.codes.put(cacheKey, label);
			}
			return label;
		}
	}

	/** Bundle prefixes of the labels of the codes an answer shows. */
	static final String KIND = "kind.", SENSITIVITY = "sensitivity.", DQ_STATUS = "dq.status.";

	/**
	 * Pure: the bundles' label of a code, null when they have none. A quality status is keyed in camel case ({@code dq.status.notRun}),
	 * the others by the code itself ({@code kind.MATERIALIZED_VIEW}).
	 */
	static String codeLabel(final Locale pLocale, final String pPrefix, final String pCode)
	{
		String suffix = pCode;
		if (SearchViews.DQ_STATUS.equals(pPrefix))
		{
			final StringBuilder camel = new StringBuilder();
			for (final String part : pCode.toLowerCase(Locale.ENGLISH).split("_"))
			{
				camel.append(camel.length() == 0 || part.isEmpty() ? part : Character.toUpperCase(part.charAt(0)) + part.substring(1));
			}
			suffix = camel.toString();
		}
		final String key = pPrefix + suffix;
		final String text = com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, key);
		return text == null || text.equals(key) ? null : text;
	}

	/** One page of results: {@code {query, offset, total, examined, shown, warnings[], results[]}}; {@code offset} is where it starts among all hits, {@code shown} how many it holds. */
	public static ObjectNode search(final Adaptation pDataset, final Session pSession, final String pQuery, final int pOffset, final int pLimit)
	{
		final CatalogSearch.Result r = CatalogSearch.run(pDataset, pSession, pQuery, Math.max(0, pOffset), Math.max(1, Math.min(pLimit, 2000)));
		final ObjectNode out = SearchViews.JSON.createObjectNode();
		out.put("query", pQuery == null ? "" : pQuery);
		out.put("offset", Math.max(0, pOffset));
		out.put("total", r.total);
		out.put("examined", r.examined);
		out.put("shown", r.hits.size());
		final ArrayNode w = out.putArray("warnings");
		for (final String warning : r.warnings)
		{
			w.add(warning);
		}
		final ArrayNode rows = out.putArray("results");
		final Reader reader = new Reader(pDataset, pSession);
		for (final Adaptation a : r.hits)
		{
			rows.add(SearchViews.row(a, reader));
		}
		return out;
	}

	/**
	 * One asset of an answer. The codes are given as stored ({@code kind}, {@code sensitivity}, {@code dqStatus}) and with their label
	 * in the reader's language ({@code kindLabel}, {@code sensitivityLabel}, {@code dqStatusLabel}). {@code url} opens the record in
	 * the EBX interface (see {@link #url}).
	 */
	static ObjectNode row(final Adaptation a, final Reader pReader)
	{
		final ObjectNode o = SearchViews.JSON.createObjectNode();
		final String key = a.getOccurrencePrimaryKey().format();
		o.put("key", key);
		o.put("name", SearchViews.first(pReader.string(a, Asset.BUSINESS_NAME), pReader.string(a, Asset.PHYSICAL_NAME), key));
		o.put("qualifiedName", pReader.string(a, Asset.QUALIFIED_NAME));
		final String kind = pReader.string(a, Asset.KIND), sensitivity = pReader.string(a, Asset.SENSITIVITY), dqStatus = pReader.string(a, Asset.DQ_STATUS);
		o.put("kind", kind);
		o.put("kindLabel", pReader.code(a, Asset.KIND, SearchViews.KIND, kind));
		o.put("domain", pReader.name(CatalogPaths.DOMAIN, pReader.string(a, Asset.DOMAIN)));
		o.put("source", pReader.name(CatalogPaths.SOURCE, pReader.string(a, Asset.SOURCE)));
		o.put("owner", pReader.name(CatalogPaths.PERSON, pReader.string(a, Asset.OWNER)));
		o.put("sensitivity", sensitivity);
		o.put("sensitivityLabel", pReader.code(a, Asset.SENSITIVITY, SearchViews.SENSITIVITY, sensitivity));
		o.put("certified", CatalogSearch.certified(pReader.value(a, Asset.CERTIFIED), pReader.value(a, Asset.CERTIFIED_UNTIL), new Date()));
		final Object trust = pReader.value(a, Asset.TRUST_SCORE);
		if (trust instanceof Number)
		{
			SearchViews.putNumber(o, "trust", trust);
		}
		final Object dq = pReader.value(a, Asset.DQ_SCORE);
		if (dq instanceof Number)
		{
			SearchViews.putNumber(o, "dq", dq);
		}
		o.put("dqStatus", dqStatus);
		o.put("dqStatusLabel", pReader.code(a, Asset.DQ_STATUS, SearchViews.DQ_STATUS, dqStatus));
		o.put("approval", pReader.string(a, Asset.APPROVAL_STATUS));
		o.put("url", SearchViews.url(pReader.dataset, a));
		return o;
	}

	/** Pure: a number as JSON without exponent (40, not 4E+1), at most two decimals. */
	static BigDecimal plain(final Object pNumber)
	{
		final BigDecimal d = new BigDecimal(pNumber.toString()).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros();
		return d.scale() < 0 ? d.setScale(0) : d;
	}

	/** Writes a number so JSON shows 40, not 4E+1 (the node factory normalizes BigDecimal): whole numbers as long. */
	static void putNumber(final ObjectNode pNode, final String pKey, final Object pNumber)
	{
		final BigDecimal d = SearchViews.plain(pNumber);
		if (d.scale() <= 0)
		{
			pNode.put(pKey, d.longValue());
		}
		else
		{
			pNode.put(pKey, d.doubleValue());
		}
	}

	/**
	 * The EBX page of a record, as the catalog's screens write their record links: {@code <ui>ui/advanced/data/<dataspace>/<dataset>
	 * <table>?workspaceDisplay=record:<predicate>}. 2026-12-01: it was a legacy {@code /ebx/?...&xpath=} address whose predicate
	 * started with a slash ({@code [/assetKey='...']}, the form the primary key specification gives and EBX refuses in a predicate:
	 * "Unrecognized path"), and it opened outside the perspective. This form is the one the page scripts of the catalog rewrite to the
	 * perspective they run in ({@code /ui/advanced/data/} to {@code /ui/custom/<perspective>/data/}).
	 */
	public static String url(final Adaptation pDataset, final Adaptation pRecord)
	{
		final Path[] keys = pRecord.getContainerTable().getPrimaryKeySpec();
		final Object[] values = new Object[keys.length];
		final String[] paths = new String[keys.length];
		for (int i = 0; i < keys.length; i++)
		{
			paths[i] = keys[i].format();
			values[i] = pRecord.get(keys[i]);
		}
		return SearchViews.url(ContextPaths.ui(), pDataset.getHome().getKey().format(), pDataset.getAdaptationName().getStringName(), pRecord.getContainerTable().getTablePath().format(),
			SearchViews.predicate(paths, values));
	}

	/** Pure: the address of a record from its parts. */
	static String url(final String pUi, final String pDataspace, final String pDataset, final String pTablePath, final String pPredicate)
	{
		return pUi + "ui/advanced/data/" + SearchViews.encode(pDataspace) + "/" + SearchViews.encode(pDataset) + pTablePath + "?workspaceDisplay=" + SearchViews.encode("record:" + pPredicate);
	}

	/**
	 * Pure: the predicate of a record from the paths of its key and their values, as {@code FormHtml.predicate} writes it:
	 * {@code ./id=12}, {@code ./code='X'} or {@code date-equal(./day,'2026-10-06')}, several keys joined with {@code and}. The primary
	 * key specification answers {@code /id}: a predicate needs {@code ./id}.
	 */
	static String predicate(final String[] pKeyPaths, final Object[] pValues)
	{
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < pKeyPaths.length; i++)
		{
			final String path = pKeyPaths[i];
			final String field = path.startsWith("./") ? path : path.startsWith("/") ? "." + path : "./" + path;
			final Object value = pValues[i];
			if (sb.length() > 0)
			{
				sb.append(" and ");
			}
			if (value instanceof Number)
			{
				sb.append(field).append('=').append(value);
			}
			else if (value instanceof Date)
			{
				sb.append("date-equal(").append(field).append(",'").append(com.on.ebx.catalog.core.CatalogKeys.day((Date) value)).append("')");
			}
			else
			{
				sb.append(field).append("='").append(String.valueOf(value).replace("'", "''")).append('\'');
			}
		}
		return sb.toString();
	}

	private static String encode(final String pValue)
	{
		try
		{
			return java.net.URLEncoder.encode(pValue, "UTF-8").replace("+", "%20");
		}
		catch (final java.io.UnsupportedEncodingException impossible)
		{
			throw new IllegalStateException(impossible);
		}
	}

	/**
	 * A record's own name as the reader may see it: its label, display name or name field, else its EBX label, else its key. When one
	 * of those fields is hidden from the reader the EBX label is not used (it is built from them): the key then.
	 *
	 * @param pAccess the reader's field permissions; null reads everything (the module's own reads)
	 * @param pLocale the language of the EBX label; null: the deployment's
	 */
	static String name(final Adaptation pRecord, final FieldAccess pAccess, final Locale pLocale)
	{
		boolean hidden = false;
		for (final String f : new String[] { "./label", "./displayName", "./name", "./fullName" })
		{
			try
			{
				final Path path = Path.parse(f);
				final SchemaNode n = pRecord.getSchemaNode().getNode(path);
				if (n == null)
				{
					continue;
				}
				if (pAccess != null && pAccess.hidden(pRecord, path))
				{
					hidden = true;
					continue;
				}
				final Object v = pRecord.get(n);
				if (v instanceof String && !((String) v).trim().isEmpty())
				{
					return (String) v;
				}
			}
			catch (final RuntimeException noSuchField)
			{
				// next candidate
			}
		}
		final String label = hidden ? null : CatalogLocales.label(pRecord, pLocale);
		return label == null || label.trim().isEmpty() ? pRecord.getOccurrencePrimaryKey().format() : label;
	}

	private static String first(final String... pValues)
	{
		for (final String v : pValues)
		{
			if (v != null && !v.trim().isEmpty())
			{
				return v;
			}
		}
		return null;
	}

	// ---------------------------------------------------------------- saved searches

	/** Pure: whether a saved search of {@code pOwner} is usable by {@code pUser}: their own, or a shared one. */
	static boolean usable(final String pOwner, final boolean pShared, final String pUser)
	{
		return pShared || pUser != null && pUser.equals(pOwner);
	}

	/** The reader's saved searches and the shared ones: read by a filter on the owner, not a walk of everybody's searches. */
	public static ArrayNode savedSearches(final Adaptation pDataset, final Session pSession)
	{
		final String user = SearchViews.user(pSession);
		final ArrayNode out = SearchViews.JSON.createArrayNode();
		final String shared = SavedSearch.SHARED.format() + "=true";
		final RequestResult rs = pDataset.getTable(CatalogPaths.SAVED_SEARCH)
			.createRequestResult(user == null ? shared : SavedSearch.OWNER.format() + "='" + user.replace("'", "''") + "' or " + shared);
		try
		{
			for (Adaptation s; (s = rs.nextAdaptation()) != null;)
			{
				final boolean mine = user != null && user.equals(s.getString(SavedSearch.OWNER));
				if (SearchViews.usable(s.getString(SavedSearch.OWNER), Boolean.TRUE.equals(s.get(SavedSearch.SHARED)), user))
				{
					final ObjectNode o = out.addObject();
					o.put("id", s.getOccurrencePrimaryKey().format());
					o.put("name", s.getString(SavedSearch.NAME));
					o.put("query", s.getString(SavedSearch.QUERY));
					o.put("owner", s.getString(SavedSearch.OWNER));
					o.put("shared", Boolean.TRUE.equals(s.get(SavedSearch.SHARED)));
					o.put("mine", mine);
				}
			}
		}
		finally
		{
			rs.close();
		}
		return out;
	}

	/** Saves a search for the session's user; returns its id, or throws with the reason. */
	public static String saveSearch(final Adaptation pDataset, final Session pSession, final String pName, final String pQuery, final boolean pShared)
	{
		final String user = SearchViews.user(pSession);
		if (user == null || pName == null || pName.trim().isEmpty() || pQuery == null || pQuery.trim().isEmpty())
		{
			throw new IllegalArgumentException(SearchViews.t(pSession, "rest.searches.needs"));
		}
		final String[] id = new String[1];
		final ProcedureResult r = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(ctx -> ModuleWrites.privileged(ctx, () -> {
			final AdaptationTable t = pDataset.getTable(CatalogPaths.SAVED_SEARCH);
			final ValueContextForUpdate row = ctx.getContextForNewOccurrence(t);
			row.setValue(DQOperations.cut(pName.trim(), 200), SavedSearch.NAME);
			row.setValue(DQOperations.cut(pQuery.trim(), 4000), SavedSearch.QUERY);
			row.setValue(user, SavedSearch.OWNER);
			row.setValue(Boolean.valueOf(pShared), SavedSearch.SHARED);
			row.setValue(new Date(), SavedSearch.CREATED_AT);
			id[0] = ctx.doCreateOccurrence(row, t).getOccurrencePrimaryKey().format();
		}));
		if (r.hasFailed())
		{
			throw new IllegalStateException(r.getExceptionFullMessage(CatalogSearch.locale(pSession)));
		}
		return id[0];
	}

	/** Deletes a saved search or a widget of the session's user (never someone else's). */
	public static boolean deleteOwned(final Adaptation pDataset, final Session pSession, final Path pTable, final String pId)
	{
		final String user = SearchViews.user(pSession);
		final Adaptation rec = pId == null ? null : CatalogRecords.byKey(pDataset, pTable, pId);
		final Path owner = CatalogPaths.SAVED_SEARCH.equals(pTable) ? SavedSearch.OWNER : DashboardWidget.OWNER;
		if (rec == null || user == null || !user.equals(rec.getString(owner)))
		{
			return false;
		}
		final ProcedureResult r = ProgrammaticService.createForSession(pSession, pDataset.getHome())
			.execute(ctx -> ModuleWrites.privileged(ctx, () -> ctx.doDelete(rec.getAdaptationName(), false)));
		return !r.hasFailed();
	}

	// ---------------------------------------------------------------- dashboard

	/**
	 * Adds a widget for the session's user. 2026-12-01: a widget on a saved search asks that the search be the user's own or a shared
	 * one (any existing id was accepted, and the dashboard then showed the query and the count of someone else's private search).
	 */
	public static String addWidget(final Adaptation pDataset, final Session pSession, final String pTitle, final String pKind, final String pSearch,
		final String pBreakdown, final String pWidth)
	{
		final String user = SearchViews.user(pSession);
		if (user == null || pTitle == null || pTitle.trim().isEmpty())
		{
			throw new IllegalArgumentException(SearchViews.t(pSession, "rest.dashboard.titleNeeded"));
		}
		final String kind = pKind == null ? "COUNT" : pKind.toUpperCase(Locale.ENGLISH);
		if (!kind.matches("COUNT|LIST|BREAKDOWN|DQ|PENDING"))
		{
			throw new IllegalArgumentException(SearchViews.t(pSession, "rest.dashboard.unknownKind", String.valueOf(pKind)));
		}
		if (!"PENDING".equals(kind) && !"DQ".equals(kind) && SearchViews.searchOf(pDataset, pSearch, user) == null)
		{
			throw new IllegalArgumentException(SearchViews.t(pSession, "rest.dashboard.pickSearch"));
		}
		final String[] id = new String[1];
		final int position = SearchViews.widgets(pDataset, user).size();
		final ProcedureResult r = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(ctx -> ModuleWrites.privileged(ctx, () -> {
			final AdaptationTable t = pDataset.getTable(CatalogPaths.DASHBOARD_WIDGET);
			final ValueContextForUpdate row = ctx.getContextForNewOccurrence(t);
			row.setValue(user, DashboardWidget.OWNER);
			row.setValue(DQOperations.cut(pTitle.trim(), 200), DashboardWidget.TITLE);
			row.setValue(kind, DashboardWidget.KIND);
			row.setValue(pSearch == null || pSearch.isEmpty() ? null : pSearch, DashboardWidget.SEARCH);
			row.setValue(pBreakdown == null || pBreakdown.isEmpty() ? null : pBreakdown, DashboardWidget.BREAKDOWN_BY);
			row.setValue(Integer.valueOf(position), DashboardWidget.POSITION);
			row.setValue(pWidth == null || !pWidth.matches("[123]") ? "1" : pWidth, DashboardWidget.WIDTH);
			id[0] = ctx.doCreateOccurrence(row, t).getOccurrencePrimaryKey().format();
		}));
		if (r.hasFailed())
		{
			throw new IllegalStateException(r.getExceptionFullMessage(CatalogSearch.locale(pSession)));
		}
		return id[0];
	}

	/** The saved search of this id when {@code pUser} may use it (their own, or shared); null otherwise, as for an id that does not exist. */
	static Adaptation searchOf(final Adaptation pDataset, final String pId, final String pUser)
	{
		final Adaptation search = pId == null || pId.isEmpty() ? null : CatalogRecords.byKey(pDataset, CatalogPaths.SAVED_SEARCH, pId);
		return search != null && SearchViews.usable(search.getString(SavedSearch.OWNER), Boolean.TRUE.equals(search.get(SavedSearch.SHARED)), pUser) ? search : null;
	}

	static List<Adaptation> widgets(final Adaptation pDataset, final String pUser)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final RequestResult rs = pDataset.getTable(CatalogPaths.DASHBOARD_WIDGET).createRequestResult("./owner='" + pUser.replace("'", "''") + "'");
		try
		{
			for (Adaptation w; (w = rs.nextAdaptation()) != null;)
			{
				out.add(w);
			}
		}
		finally
		{
			rs.close();
		}
		out.sort((a, b) -> Integer.compare(SearchViews.num(a.get(DashboardWidget.POSITION)), SearchViews.num(b.get(DashboardWidget.POSITION))));
		return out;
	}

	private static int num(final Object pValue)
	{
		return pValue instanceof Number ? ((Number) pValue).intValue() : 0;
	}

	/** The user's widgets with their data. A user with no widget gets three starter widgets, shown but not saved. */
	public static ObjectNode dashboard(final Adaptation pDataset, final Session pSession)
	{
		final String user = SearchViews.user(pSession);
		final Reader reader = new Reader(pDataset, pSession);
		final ObjectNode out = SearchViews.JSON.createObjectNode();
		final ArrayNode ws = out.putArray("widgets");
		final List<Adaptation> mine = user == null ? new ArrayList<Adaptation>() : SearchViews.widgets(pDataset, user);
		out.put("starter", mine.isEmpty());
		if (mine.isEmpty())
		{
			SearchViews.widget(reader, ws.addObject(), null, SearchViews.t(pSession, "dashboard.widget.pending"), "PENDING", null, null, "1");
			SearchViews.widget(reader, ws.addObject(), null, SearchViews.t(pSession, "dashboard.widget.dq"), "DQ", null, null, "1");
			SearchViews.widget(reader, ws.addObject(), null, SearchViews.t(pSession, "dashboard.widget.certified"), "COUNT", "certified:yes", null, "1");
			return out;
		}
		for (final Adaptation w : mine)
		{
			final String kind = w.getString(DashboardWidget.KIND);
			final ObjectNode o = ws.addObject();
			if ("PENDING".equals(kind) || "DQ".equals(kind))
			{
				SearchViews.widget(reader, o, w.getOccurrencePrimaryKey().format(), w.getString(DashboardWidget.TITLE), kind, null, null, w.getString(DashboardWidget.WIDTH));
				continue;
			}
			final Adaptation search = SearchViews.searchOf(pDataset, w.getString(DashboardWidget.SEARCH), user);
			if (search == null)
			{
				// 2026-12-01: the saved search was deleted, or is no longer shared. The widget ran an empty query and showed the number of
				// assets of the whole catalog; it now shows nothing and says why.
				o.put("id", w.getOccurrencePrimaryKey().format());
				o.put("title", w.getString(DashboardWidget.TITLE));
				o.put("kind", kind);
				o.put("width", w.getString(DashboardWidget.WIDTH) == null ? "1" : w.getString(DashboardWidget.WIDTH));
				o.put("missing", true);
				o.put("note", SearchViews.t(pSession, "dashboard.widget.searchGone"));
				continue;
			}
			SearchViews.widget(reader, o, w.getOccurrencePrimaryKey().format(), w.getString(DashboardWidget.TITLE), kind, search.getString(SavedSearch.QUERY),
				w.getString(DashboardWidget.BREAKDOWN_BY), w.getString(DashboardWidget.WIDTH));
		}
		return out;
	}

	/** The quality statuses in the order of the scale, with the bundle key of their name. */
	private static final String[][] STATUSES = { { "GOOD", "dq.status.good" }, { "ACCEPTABLE", "dq.status.acceptable" }, { "BAD", "dq.status.bad" }, { "ERROR", "dq.status.error" },
		{ "NOT_RUN", "dq.status.notRun" } };

	private static void widget(final Reader pReader, final ObjectNode o, final String pId, final String pTitle, final String pKind, final String pQuery, final String pBreakdown,
		final String pWidth)
	{
		final Adaptation dataset = pReader.dataset;
		final Session session = pReader.session;
		o.put("id", pId);
		o.put("title", pTitle);
		o.put("kind", pKind);
		o.put("query", pQuery);
		o.put("width", pWidth == null ? "1" : pWidth);
		switch (pKind == null ? "COUNT" : pKind)
		{
			case "PENDING":
			{
				// "What waits for me": what the reader can act on. Reviewing suggestions, approving an onboarding or a push and working a
				// ticket are a steward's (CatalogTableRights, the services Data quality and Catalog tools): a reader who is not one has
				// nothing waiting here. Each count is a request of the reader's session; one they may not run is left out.
				final String user = SearchViews.user(session);
				final ArrayNode items = o.putArray("items");
				if (CatalogRights.has(session, CatalogRights.Right.STEWARD))
				{
					SearchViews.pending(pReader, items, "dashboard.pending.terms", CatalogPaths.TERM_SUGGESTION, "./status='PENDING'", CatalogPaths.TermSuggestion.STATUS);
					SearchViews.pending(pReader, items, "dashboard.pending.tags", CatalogPaths.TAG_SUGGESTION, "./status='PENDING'", CatalogPaths.TagSuggestion.STATUS);
					SearchViews.pending(pReader, items, "dashboard.pending.onboarding", CatalogPaths.ASSET, "./approvalStatus='PENDING'", Asset.APPROVAL_STATUS);
					// a push is approved by a steward other than the one who prepared it: the reader's own drafts do not wait for them
					final String prepared = CatalogPaths.MetadataPush.PREPARED_BY.format();
					SearchViews.pending(pReader, items, "dashboard.pending.pushes", CatalogPaths.METADATA_PUSH,
						"./status='DRAFT'" + (user == null ? "" : " and (osd:is-null(" + prepared + ") or " + prepared + "!='" + user.replace("'", "''") + "')"),
						CatalogPaths.MetadataPush.STATUS, CatalogPaths.MetadataPush.PREPARED_BY);
					SearchViews.pending(pReader, items, "dashboard.pending.tickets", CatalogPaths.DQ_ISSUE, "./status='OPEN' or ./status='IN_PROGRESS'", CatalogPaths.DQIssue.STATUS);
				}
				o.put("user", user);
				return;
			}
			case "DQ":
			{
				// 2026-12-01: one count per status by the engine, with the reader's session (it was a read of every rule, without it). The
				// names, in the reader's language, in the order of the scale; a rule never run has no status and counts as "Not run"
				final ObjectNode b = o.putObject("breakdown");
				final String status = CatalogPaths.DQRuleOccurrence.STATUS.format();
				for (final String[] name : SearchViews.STATUSES)
				{
					final int n = SearchViews.count(pReader, CatalogPaths.DQ_RULE_OCCURRENCE,
						"NOT_RUN".equals(name[0]) ? status + "='NOT_RUN' or osd:is-null(" + status + ")" : status + "='" + name[0] + "'", CatalogPaths.DQRuleOccurrence.STATUS);
					if (n > 0)
					{
						b.put(SearchViews.t(session, name[1]), n);
					}
				}
				return;
			}
			default:
				break;
		}
		if ("LIST".equals(pKind))
		{
			final CatalogSearch.Result r = CatalogSearch.run(dataset, session, pQuery, 10);
			o.put("count", r.total);
			SearchViews.warnings(o, r);
			final ArrayNode rows = o.putArray("results");
			for (final Adaptation a : r.hits)
			{
				rows.add(SearchViews.row(a, pReader));
			}
			return;
		}
		if (!"BREAKDOWN".equals(pKind))
		{
			// a count keeps none of the assets it counts
			final CatalogSearch.Result r = CatalogSearch.scan(dataset, session, pQuery, new Consumer<Adaptation>()
			{
				@Override
				public void accept(final Adaptation pAsset)
				{
					// counted by the search itself
				}
			});
			o.put("count", r.total);
			SearchViews.warnings(o, r);
			return;
		}
		final Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
		final String by = pBreakdown == null ? "kind" : pBreakdown;
		final String none = SearchViews.t(session, "dashboard.none"), certified = SearchViews.t(session, "dashboard.certified.yes"),
			notCertified = SearchViews.t(session, "dashboard.certified.no");
		final CatalogSearch.Result r = CatalogSearch.scan(dataset, session, pQuery, new Consumer<Adaptation>()
		{
			@Override
			public void accept(final Adaptation a)
			{
				// the name of a domain or a source is looked up once per answer (Reader), the label of a code too
				final String v;
				switch (by)
				{
					case "domain":
						v = pReader.name(CatalogPaths.DOMAIN, pReader.string(a, Asset.DOMAIN));
						break;
					case "source":
						v = pReader.name(CatalogPaths.SOURCE, pReader.string(a, Asset.SOURCE));
						break;
					case "sensitivity":
						v = pReader.code(a, Asset.SENSITIVITY, SearchViews.SENSITIVITY, pReader.string(a, Asset.SENSITIVITY));
						break;
					case "dqStatus":
						v = pReader.code(a, Asset.DQ_STATUS, SearchViews.DQ_STATUS, pReader.string(a, Asset.DQ_STATUS));
						break;
					case "certified":
						v = CatalogSearch.certified(pReader.value(a, Asset.CERTIFIED), pReader.value(a, Asset.CERTIFIED_UNTIL), new Date()) ? certified : notCertified;
						break;
					default:
						v = pReader.code(a, Asset.KIND, SearchViews.KIND, pReader.string(a, Asset.KIND));
				}
				counts.merge(v == null ? none : v, 1, Integer::sum);
			}
		});
		o.put("count", r.total);
		SearchViews.warnings(o, r);
		final ObjectNode b = o.putObject("breakdown");
		counts.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).forEach(e -> b.put(e.getKey(), e.getValue()));
	}

	private static void warnings(final ObjectNode pWidget, final CatalogSearch.Result pResult)
	{
		if (!pResult.warnings.isEmpty())
		{
			final ArrayNode w = pWidget.putArray("warnings");
			for (final String warning : pResult.warnings)
			{
				w.add(warning);
			}
		}
	}

	/** A text of the dashboard and of the answers to its reader, in the reader's language (the deployment's when the session has none). */
	private static String t(final Session pSession, final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, CatalogSearch.locale(pSession), pKey, pArgs);
	}

	private static void pending(final Reader pReader, final ArrayNode pItems, final String pLabelKey, final Path pTable, final String pXPath, final Path... pFields)
	{
		final int n = SearchViews.count(pReader, pTable, pXPath, pFields);
		if (n >= 0)
		{
			final ObjectNode o = pItems.addObject();
			o.put("label", SearchViews.t(pReader.session, pLabelKey));
			o.put("count", n);
		}
	}

	/**
	 * The number of rows of a table that match a filter, as the reader's session counts them; -1 when the model lacks the table, when
	 * the reader may not read the table or one of the fields the filter names ({@code pFields}), or when EBX refuses the request (on
	 * EBX 6.3 a request that names a node the session may not read throws, it does not answer "no row").
	 */
	static int count(final Reader pReader, final Path pTable, final String pXPath, final Path... pFields)
	{
		final Adaptation dataset = pReader.dataset;
		if (dataset.getSchemaNode().getNode(pTable) == null || pReader.access.tableHidden(dataset, pTable))
		{
			return -1;
		}
		for (final Path field : pFields)
		{
			if (pReader.access.hidden(dataset, pTable, field))
			{
				return -1;
			}
		}
		try
		{
			final Request request = dataset.getTable(pTable).createRequest();
			if (pReader.session != null)
			{
				request.setSession(pReader.session);
			}
			request.setXPathFilter(pXPath);
			final RequestResult rs = request.execute();
			try
			{
				return rs.getSize();
			}
			finally
			{
				rs.close();
			}
		}
		catch (final RuntimeException refused)
		{
			CatalogSearch.note("a count on " + pTable.format() + " was refused: " + refused);
			return -1;
		}
	}
}
