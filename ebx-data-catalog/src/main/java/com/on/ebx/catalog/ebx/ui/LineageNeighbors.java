package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.SessionPermissions;

/**
 * The lineage of one asset served a page at a time, for the graphs that must stay usable on a large
 * catalog (the journey view of the asset form, the radial view, the REST endpoints they call).
 * <ul>
 * <li>{@link #neighbors}: the assets directly upstream or downstream of an asset, most linked first,
 * one table-level edge per neighbor (the column-level links counted, not listed), read from a cursor
 * so a graph can start with one page and ask for the next.</li>
 * <li>{@link #links}: the column-level links of an asset, alone or with one neighbor, when a graph
 * opens a table to show its fields.</li>
 * <li>{@link #attributes}: the asset seen attribute by attribute — every column with how many columns feed it
 * and consume it, the systems on each side, and which system touches which attribute (no column detail:
 * that is {@link #links}, asked for one attribute or one system at a time).</li>
 * </ul>
 * Every asset is checked for row readability; a neighbor the user cannot read is skipped, never named.
 * Nothing here scans the whole lineage: only the active edges touching the asset (or the page's assets),
 * and no more than {@link #EDGE_SCAN_CAP} of them per request, flagged {@code truncated} when cut.
 */
public final class LineageNeighbors
{
	public static final int PAGE = 25;
	public static final int MAX_PAGE = 100;
	/** Active edges read per request; past it a count is a lower bound and the answer says {@code truncated}. */
	static final int EDGE_SCAN_CAP = 20000;
	/** Column-level links returned per request. */
	static final int LINK_CAP = 300;
	/** Assets per request when counting the neighbors of a page. */
	static final int BATCH = 40;

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private LineageNeighbors()
	{
	}

	/** Tells whether one item may be shown to the reader. */
	interface Readable<T>
	{
		boolean ok(T pItem);
	}

	/**
	 * Audit D2-01: the items the reader may see, at most {@code pCap} of them kept; {@code pCount[0]} counts every readable item
	 * (hidden ones are neither kept nor counted) and {@code pCut[0]} says the cap was passed.
	 */
	static <T> List<T> readable(final java.util.Iterator<T> pItems, final Readable<T> pTest, final int pCap, final int[] pCount, final boolean[] pCut)
	{
		final List<T> kept = new ArrayList<T>();
		while (pItems.hasNext())
		{
			final T item = pItems.next();
			if (!pTest.ok(item))
			{
				continue;
			}
			if (++pCount[0] > pCap)
			{
				pCut[0] = true;
				continue;
			}
			kept.add(item);
		}
		return kept;
	}

	/** Computes a value that {@link Memo} did not hold. */
	interface Loader<V>
	{
		V load();
	}

	/**
	 * Audit D2-18: the folded neighbors of one (reader, asset, direction), kept a short while so that the next page of the same
	 * graph does not read the edges again. An entry is used only while the edge table's modification stamp is unchanged.
	 */
	static final class Memo<V>
	{
		private static final class Entry<V>
		{
			final long stamp;
			final long at;
			final V value;

			Entry(final long pStamp, final long pAt, final V pValue)
			{
				this.stamp = pStamp;
				this.at = pAt;
				this.value = pValue;
			}
		}

		private final int capacity;
		private final long ttlMillis;
		private final Map<String, Entry<V>> entries;

		Memo(final int pCapacity, final long pTtlMillis)
		{
			this.capacity = pCapacity;
			this.ttlMillis = pTtlMillis;
			this.entries = new LinkedHashMap<String, Entry<V>>(16, 0.75f, true);
		}

		V get(final String pKey, final long pStamp, final long pNow, final Loader<V> pLoader)
		{
			synchronized (this.entries)
			{
				final Entry<V> held = this.entries.get(pKey);
				if (held != null && held.stamp == pStamp && pNow - held.at < this.ttlMillis && pNow >= held.at)
				{
					return held.value;
				}
			}
			final V value = pLoader.load();
			synchronized (this.entries)
			{
				this.entries.put(pKey, new Entry<V>(pStamp, pNow, value));
				while (this.entries.size() > this.capacity)
				{
					final java.util.Iterator<String> eldest = this.entries.keySet().iterator();
					eldest.next();
					eldest.remove();
				}
			}
			return value;
		}
	}

	/** The ordered neighbors of one asset and direction, and whether the edge scan was cut. */
	private static final class Folded
	{
		final List<Aggregate> ordered;
		final boolean truncated;

		Folded(final List<Aggregate> pOrdered, final boolean pTruncated)
		{
			this.ordered = pOrdered;
			this.truncated = pTruncated;
		}
	}

	private static final Memo<Folded> FOLDED = new Memo<Folded>(64, 60000L);

	/** Edges of an asset toward one neighbor, gathered while scanning. */
	private static final class Aggregate
	{
		final String id;
		int links;
		final Set<String> origins = new LinkedHashSet<String>();
		String jobId;

		Aggregate(final String pId)
		{
			this.id = pId;
		}
	}

	/** Reads the assets the graph shows; keeps what it looked up for the length of one request. */
	private static final class Context
	{
		final Adaptation dataset;
		final SessionPermissions permissions;
		final AssetPanes.Lookups lookups;
		final Map<String, Boolean> readable = new HashMap<String, Boolean>();

		Context(final Adaptation pDataset, final SessionPermissions pPermissions)
		{
			this.dataset = pDataset;
			this.permissions = pPermissions;
			// audit D-D2-01: columns and jobs resolve under the reader's session too (a hidden record resolves to null)
			this.lookups = new AssetPanes.Lookups(pDataset, pPermissions == null ? null : pPermissions.getSession());
		}

		/** True when the user may read this column row (record rules applied); never names a hidden column. */
		boolean columnReadable(final Adaptation pColumn)
		{
			return CatalogHomeData.rowReadable(this.permissions, pColumn);
		}

		/** The column when it exists and the user may read it, else null. */
		Adaptation column(final String pId)
		{
			final Adaptation column = this.lookups.get(CatalogPaths.COLUMN, pId);
			return column != null && this.columnReadable(column) ? column : null;
		}

		/** The asset when it exists and the user may read it, else null. */
		Adaptation asset(final String pId)
		{
			final Adaptation asset = this.lookups.asset(pId);
			if (asset == null)
			{
				return null;
			}
			Boolean ok = this.readable.get(pId);
			if (ok == null)
			{
				ok = Boolean.valueOf(CatalogHomeData.rowReadable(this.permissions, asset));
				this.readable.put(pId, ok);
			}
			return ok.booleanValue() ? asset : null;
		}

		String text(final Adaptation pRow, final String pField)
		{
			if (pRow == null)
			{
				return "";
			}
			final Object value = CatalogHomeData.value(this.permissions, pRow, pField);
			return value instanceof String ? (String) value : "";
		}
	}

	/**
	 * The edges of a filter, under the session of the field layer installed by the public entry points (rule of 2026-10-14):
	 * the edge table's own record rules apply, and its fields are read through {@code FormHtml.str} (hidden: empty, the edge is
	 * then skipped as incomplete). Null when the filter reads a field hidden from the reader.
	 */
	private static RequestResult edges(final Adaptation pDataset, final String pFilter)
	{
		final Request request = pDataset.getTable(CatalogPaths.LINEAGE_EDGE).createRequest();
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		if (access != null && access.session() != null) request.setSession(access.session());
		request.setXPathFilter(pFilter);
		try
		{
			return request.execute();
		}
		catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
		{
			return null;
		}
	}

	/** An asset or column key a request may name (audit D-07: keys are strings, no longer digits). */
	static boolean validId(final String pId)
	{
		return com.on.ebx.catalog.core.CatalogKeys.plausible(pId, com.on.ebx.catalog.core.CatalogKeys.COLUMN_KEY_MAX);
	}

	private static boolean up(final String pDirection)
	{
		return "up".equals(pDirection);
	}

	/**
	 * One page of the neighbors of {@code pAssetId}: {@code pDirection} {@code up} (assets feeding it) or
	 * {@code down} (assets it feeds), from the cursor {@code pOffset} (0 for the first page, then the
	 * {@code next} of the previous answer). Null when the asset does not exist or is not readable.
	 */
	public static ObjectNode neighbors(final Adaptation pDataset, final SessionPermissions pPermissions, final String pAssetId, final String pDirection,
		final int pOffset, final int pLimit)
	{
		// rule of 2026-10-14: the edges are read under the reader's session, their fields through the field layer
		try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPermissions == null ? null : pPermissions.getSession()))
		{
			return LineageNeighbors.neighborsIn(pDataset, pPermissions, pAssetId, pDirection, pOffset, pLimit);
		}
	}

	private static ObjectNode neighborsIn(final Adaptation pDataset, final SessionPermissions pPermissions, final String pAssetId, final String pDirection,
		final int pOffset, final int pLimit)
	{
		final Context ctx = new Context(pDataset, pPermissions);
		final Adaptation focus = ctx.asset(pAssetId);
		if (focus == null)
		{
			return null;
		}
		final boolean upstream = LineageNeighbors.up(pDirection);
		final int limit = Math.max(1, Math.min(LineageNeighbors.MAX_PAGE, pLimit));
		final Folded folded = LineageNeighbors.folded(pDataset, pPermissions, pAssetId, upstream);
		final List<Aggregate> ordered = folded.ordered;
		final boolean[] truncated = new boolean[] { folded.truncated };
		final ObjectNode out = LineageNeighbors.MAPPER.createObjectNode();
		out.put("focus", pAssetId);
		out.put("direction", upstream ? "up" : "down");
		out.put("total", ordered.size());
		out.put("truncated", truncated[0]);
		final ArrayNode nodes = out.putArray("nodes");
		final ArrayNode edges = out.putArray("edges");
		final List<Aggregate> page = new ArrayList<Aggregate>();
		int cursor = Math.max(0, pOffset);
		while (cursor < ordered.size() && page.size() < limit)
		{
			final Aggregate candidate = ordered.get(cursor++);
			if (ctx.asset(candidate.id) != null)
			{
				page.add(candidate);
			}
		}
		out.put("next", cursor < ordered.size() ? cursor : -1);
		final Map<String, int[]> degrees = LineageNeighbors.degrees(pDataset, page);
		for (final Aggregate a : page)
		{
			final ObjectNode node = LineageNeighbors.node(ctx, ctx.asset(a.id));
			node.put("links", a.links);
			final int[] d = degrees.get(a.id);
			node.put("upCount", d == null ? 0 : d[0]);
			node.put("downCount", d == null ? 0 : d[1]);
			nodes.add(node);
			final ObjectNode edge = edges.addObject();
			edge.put("id", "t:" + (upstream ? a.id + "|" + pAssetId : pAssetId + "|" + a.id));
			edge.put("from", upstream ? a.id : pAssetId);
			edge.put("to", upstream ? pAssetId : a.id);
			edge.put("links", a.links);
			edge.put("origin", a.origins.size() == 1 ? a.origins.iterator().next() : a.origins.isEmpty() ? "" : "MIXED");
			edge.put("job", a.jobId == null ? "" : ctx.lookups.jobName(a.jobId));
		}
		out.set("node", LineageNeighbors.node(ctx, focus));
		return out;
	}

	/** The neighbors of an asset, most linked first; shared by the pages of one graph (audit D2-18), per reader. */
	private static Folded folded(final Adaptation pDataset, final SessionPermissions pPermissions, final String pAssetId, final boolean pUpstream)
	{
		final Loader<Folded> loader = new Loader<Folded>()
		{
			@Override
			public Folded load()
			{
				final boolean[] truncated = new boolean[1];
				final Map<String, Aggregate> byNeighbor = LineageNeighbors.scan(pDataset, pAssetId, pUpstream, truncated);
				final List<Aggregate> ordered = new ArrayList<Aggregate>(byNeighbor.values());
				Collections.sort(ordered, new Comparator<Aggregate>()
				{
					@Override
					public int compare(final Aggregate pA, final Aggregate pB)
					{
						if (pA.links != pB.links)
						{
							return pB.links - pA.links;
						}
						// audit D-07: asset keys are strings; ties keep a stable order by key
						return pA.id.compareTo(pB.id);
					}
				});
				return new Folded(ordered, truncated[0]);
			}
		};
		final com.orchestranetworks.service.Session session = pPermissions == null ? null : pPermissions.getSession();
		if (session == null)
		{
			return loader.load();
		}
		final java.util.Date modified = pDataset.getTable(CatalogPaths.LINEAGE_EDGE).getLastModificationDate();
		final String key = session.getUserReference().format() + "|" + pDataset.getHome().getKey().format() + "|" + pDataset.getAdaptationName().getStringName() + "|"
			+ pAssetId + "|" + (pUpstream ? "up" : "down");
		return LineageNeighbors.FOLDED.get(key, modified == null ? -1L : modified.getTime(), System.currentTimeMillis(), loader);
	}

	/** The active edges leaving or reaching one asset, folded per neighbor. */
	private static Map<String, Aggregate> scan(final Adaptation pDataset, final String pAssetId, final boolean pUpstream, final boolean[] pTruncated)
	{
		final Map<String, Aggregate> out = new LinkedHashMap<String, Aggregate>();
		final String near = pUpstream ? "./toAsset" : "./fromAsset";
		final Path far = pUpstream ? CatalogPaths.LineageEdge.FROM_ASSET : CatalogPaths.LineageEdge.TO_ASSET;
		final RequestResult result = LineageNeighbors.edges(pDataset, near + "=" + FormHtml.quote(pAssetId) + " and ./active=true");
		if (result == null)
		{
			return out;
		}
		try
		{
			int read = 0;
			for (Adaptation edge = result.nextAdaptation(); edge != null; edge = result.nextAdaptation())
			{
				if (++read > LineageNeighbors.EDGE_SCAN_CAP)
				{
					pTruncated[0] = true;
					break;
				}
				final String other = FormHtml.str(edge, far);
				if (other == null || other.equals(pAssetId))
				{
					continue;
				}
				Aggregate a = out.get(other);
				if (a == null)
				{
					a = new Aggregate(other);
					out.put(other, a);
				}
				a.links++;
				final String origin = FormHtml.str(edge, CatalogPaths.LineageEdge.ORIGIN);
				a.origins.add(origin == null ? "" : origin);
				if (a.jobId == null)
				{
					a.jobId = FormHtml.str(edge, CatalogPaths.LineageEdge.JOB);
				}
			}
		}
		finally
		{
			result.close();
		}
		return out;
	}

	/**
	 * How many distinct assets feed ({@code [0]}) and are fed by ({@code [1]}) each asset of the page, so a
	 * graph can say "+12 more" on a node before anything of it is loaded. A lower bound past the scan cap.
	 */
	private static Map<String, int[]> degrees(final Adaptation pDataset, final List<Aggregate> pPage)
	{
		final Map<String, Set<String>> up = new HashMap<String, Set<String>>();
		final Map<String, Set<String>> down = new HashMap<String, Set<String>>();
		final List<String> ids = new ArrayList<String>();
		for (final Aggregate a : pPage)
		{
			ids.add(a.id);
			up.put(a.id, new HashSet<String>());
			down.put(a.id, new HashSet<String>());
		}
		for (int i = 0; i < ids.size(); i += LineageNeighbors.BATCH)
		{
			final List<String> batch = ids.subList(i, Math.min(ids.size(), i + LineageNeighbors.BATCH));
			LineageNeighbors.collect(pDataset, "./toAsset", batch, up, CatalogPaths.LineageEdge.TO_ASSET, CatalogPaths.LineageEdge.FROM_ASSET);
			LineageNeighbors.collect(pDataset, "./fromAsset", batch, down, CatalogPaths.LineageEdge.FROM_ASSET, CatalogPaths.LineageEdge.TO_ASSET);
		}
		final Map<String, int[]> out = new HashMap<String, int[]>();
		for (final String id : ids)
		{
			out.put(id, new int[] { up.get(id).size(), down.get(id).size() });
		}
		return out;
	}

	private static void collect(final Adaptation pDataset, final String pNear, final List<String> pBatch, final Map<String, Set<String>> pInto, final Path pNearPath,
		final Path pFarPath)
	{
		final StringBuilder filter = new StringBuilder("./active=true and (");
		for (int i = 0; i < pBatch.size(); i++)
		{
			filter.append(i == 0 ? "" : " or ").append(pNear).append('=').append(FormHtml.quote(pBatch.get(i)));
		}
		filter.append(')');
		final RequestResult result = LineageNeighbors.edges(pDataset, filter.toString());
		if (result == null)
		{
			return;
		}
		try
		{
			int read = 0;
			for (Adaptation edge = result.nextAdaptation(); edge != null && ++read <= LineageNeighbors.EDGE_SCAN_CAP; edge = result.nextAdaptation())
			{
				final Set<String> set = pInto.get(FormHtml.str(edge, pNearPath));
				final String far = FormHtml.str(edge, pFarPath);
				if (set != null && far != null)
				{
					set.add(far);
				}
			}
		}
		finally
		{
			result.close();
		}
	}

	/** An asset as a graph node. */
	private static ObjectNode node(final Context pCtx, final Adaptation pAsset)
	{
		final ObjectNode n = LineageNeighbors.MAPPER.createObjectNode();
		final String id = pAsset.getOccurrencePrimaryKey().format();
		n.put("id", id);
		String name = pCtx.text(pAsset, "businessName");
		if (name.isEmpty())
		{
			name = pCtx.text(pAsset, "qualifiedName");
		}
		n.put("name", name.isEmpty() ? id : name);
		n.put("qualifiedName", pCtx.text(pAsset, "qualifiedName"));
		final String kind = pCtx.text(pAsset, "kind");
		n.put("kind", kind);
		final Adaptation source = pCtx.lookups.get(CatalogPaths.SOURCE, pCtx.text(pAsset, "source"));
		final String platform = pCtx.text(source, "platform");
		// wave 10 (D-23 leftover): no English here; the pages say "unknown source" in the reader's language
		n.put("source", source == null ? "" : pCtx.text(source, "label"));
		n.put("platform", platform);
		n.put("logo", MarketplaceTileIcons.logo(platform, kind));
		n.put("url", FormHtml.recordURI(pAsset));
		return n;
	}

	/**
	 * The column-level links of {@code pAssetId} (both directions), or only those with {@code pOtherId}
	 * when given. Null when the asset does not exist or is not readable.
	 */
	public static ObjectNode links(final Adaptation pDataset, final SessionPermissions pPermissions, final String pAssetId, final String pOtherId, final int pLimit)
	{
		return LineageNeighbors.links(pDataset, pPermissions, pAssetId, pOtherId, null, pLimit);
	}

	/** Same, narrowed to one column of the asset when {@code pColumnId} is given: what feeds it and what consumes it. */
	public static ObjectNode links(final Adaptation pDataset, final SessionPermissions pPermissions, final String pAssetId, final String pOtherId,
		final String pColumnId, final int pLimit)
	{
		try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPermissions == null ? null : pPermissions.getSession()))
		{
			return LineageNeighbors.linksIn(pDataset, pPermissions, pAssetId, pOtherId, pColumnId, pLimit);
		}
	}

	private static ObjectNode linksIn(final Adaptation pDataset, final SessionPermissions pPermissions, final String pAssetId, final String pOtherId,
		final String pColumnId, final int pLimit)
	{
		final Context ctx = new Context(pDataset, pPermissions);
		if (ctx.asset(pAssetId) == null)
		{
			return null;
		}
		final int limit = Math.max(1, Math.min(LineageNeighbors.LINK_CAP, pLimit));
		final ObjectNode out = LineageNeighbors.MAPPER.createObjectNode();
		out.put("asset", pAssetId);
		final ArrayNode edges = out.putArray("edges");
		final Map<String, ArrayNode> columns = new LinkedHashMap<String, ArrayNode>();
		final Set<String> columnsSeen = new HashSet<String>();
		boolean more = false;
		int total = 0;
		for (final boolean upstream : new boolean[] { false, true })
		{
			final String near = upstream ? "./toAsset" : "./fromAsset";
			final String far = upstream ? "./fromAsset" : "./toAsset";
			final RequestResult result = LineageNeighbors.edges(pDataset, near + "=" + FormHtml.quote(pAssetId) + " and ./active=true" + (pOtherId == null ? "" : " and " + far + "=" + FormHtml.quote(pOtherId))
				+ (pColumnId == null ? "" : " and " + (upstream ? "./toColumn" : "./fromColumn") + "=" + FormHtml.quote(pColumnId)));
			if (result == null)
			{
				continue;
			}
			try
			{
				int read = 0;
				for (Adaptation edge = result.nextAdaptation(); edge != null; edge = result.nextAdaptation())
				{
					if (++read > LineageNeighbors.EDGE_SCAN_CAP)
					{
						more = true;
						break;
					}
					final String fromColumn = FormHtml.str(edge, CatalogPaths.LineageEdge.FROM_COLUMN);
					final String toColumn = FormHtml.str(edge, CatalogPaths.LineageEdge.TO_COLUMN);
					final String from = FormHtml.str(edge, CatalogPaths.LineageEdge.FROM_ASSET);
					final String to = FormHtml.str(edge, CatalogPaths.LineageEdge.TO_ASSET);
					if (from == null || to == null || from.equals(to) || fromColumn == null && toColumn == null)
					{
						continue;
					}
					if (ctx.asset(from) == null || ctx.asset(to) == null)
					{
						continue;
					}
					total++;
					if (edges.size() >= limit)
					{
						more = true;
						continue;
					}
					final ObjectNode e = edges.addObject();
					e.put("id", "e:" + edge.getOccurrencePrimaryKey().format());
					e.put("from", from);
					e.put("to", to);
					LineageNeighbors.column(ctx, e, "fromColumn", from, fromColumn, columns, columnsSeen);
					LineageNeighbors.column(ctx, e, "toColumn", to, toColumn, columns, columnsSeen);
					e.put("origin", ctx.text(edge, "origin"));
					e.put("job", ctx.lookups.jobName(FormHtml.str(edge, CatalogPaths.LineageEdge.JOB)));
					e.put("transformation", ctx.text(edge, "transformation"));
					e.put("transformationType", ctx.text(edge, "transformationType"));
					e.put("annotation", ctx.text(edge, "annotation"));
				}
			}
			finally
			{
				result.close();
			}
		}
		out.put("total", total);
		out.put("truncated", more);
		final ObjectNode byAsset = out.putObject("columns");
		for (final Map.Entry<String, ArrayNode> entry : columns.entrySet())
		{
			byAsset.set(entry.getKey(), entry.getValue());
		}
		return out;
	}

	/** Systems described per side by {@link #attributes}; the others are only counted. */
	static final int SYSTEMS_CAP = 200;
	/** Columns of the asset listed by {@link #attributes}. */
	static final int COLUMNS_CAP = 2000;
	/** (system, attribute) pairs returned per side by {@link #attributes}. */
	static final int PAIRS_CAP = 5000;
	/** Pseudo column id of the links that name no column of the asset (table level). */
	static final String TABLE_LEVEL = "";

	/** One side of {@link #attributes}, folded while scanning: per system, per (system, column) pair, per column. */
	private static final class Side
	{
		final Map<String, Aggregate> systems = new LinkedHashMap<String, Aggregate>();
		/** Key {@code system|column}: [links], and the origins seen. */
		final Map<String, Aggregate> pairs = new LinkedHashMap<String, Aggregate>();
		final Map<String, int[]> perColumn = new HashMap<String, int[]>();
		boolean truncated;
	}

	/**
	 * The asset attribute by attribute: {@code attributes} (every column, with {@code in} = columns feeding it
	 * and {@code out} = columns consuming it), {@code up} / {@code down} (the systems on each side, most linked
	 * first, {@link #SYSTEMS_CAP} at most, {@code total} saying how many there are) and {@code pairs} (which
	 * system touches which attribute: {@code [system, column, origin, links]}). Null when the asset does not
	 * exist or is not readable.
	 */
	public static ObjectNode attributes(final Adaptation pDataset, final SessionPermissions pPermissions, final String pAssetId)
	{
		try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPermissions == null ? null : pPermissions.getSession()))
		{
			return LineageNeighbors.attributesIn(pDataset, pPermissions, pAssetId);
		}
	}

	private static ObjectNode attributesIn(final Adaptation pDataset, final SessionPermissions pPermissions, final String pAssetId)
	{
		final Context ctx = new Context(pDataset, pPermissions);
		final Adaptation focus = ctx.asset(pAssetId);
		if (focus == null)
		{
			return null;
		}
		final Side up = LineageNeighbors.side(pDataset, pAssetId, true);
		final Side down = LineageNeighbors.side(pDataset, pAssetId, false);
		final ObjectNode out = LineageNeighbors.MAPPER.createObjectNode();
		out.set("node", LineageNeighbors.node(ctx, focus));
		boolean truncated = up.truncated || down.truncated;

		final ArrayNode attributes = out.putArray("attributes");
		// audit D2-01: the columns are read under the reader's session and a column the reader may not read is neither listed nor counted
		final RequestResult columns = AssetPanes.columnsOf(pDataset, pAssetId, pPermissions == null ? null : pPermissions.getSession()).execute();
		final int[] counted = new int[1];
		final boolean[] cut = new boolean[1];
		try
		{
			final List<Adaptation> shown = LineageNeighbors.readable(new java.util.Iterator<Adaptation>()
			{
				private Adaptation next = columns.nextAdaptation();

				@Override
				public boolean hasNext()
				{
					return this.next != null;
				}

				@Override
				public Adaptation next()
				{
					final Adaptation current = this.next;
					this.next = columns.nextAdaptation();
					return current;
				}

				@Override
				public void remove()
				{
					throw new UnsupportedOperationException();
				}
			}, new Readable<Adaptation>()
			{
				@Override
				public boolean ok(final Adaptation pColumn)
				{
					return ctx.columnReadable(pColumn);
				}
			}, LineageNeighbors.COLUMNS_CAP, counted, cut);
			truncated |= cut[0];
			for (final Adaptation column : shown)
			{
				final String id = column.getOccurrencePrimaryKey().format();
				final ObjectNode a = attributes.addObject();
				a.put("id", id);
				a.put("name", ctx.text(column, "name"));
				a.put("type", ctx.text(column, "dataType"));
				final Object position = FormHtml.value(column, CatalogPaths.Column.POSITION);
				a.put("position", position instanceof Number ? ((Number) position).intValue() : Integer.MAX_VALUE);
				a.put("in", LineageNeighbors.count(up.perColumn, id));
				a.put("out", LineageNeighbors.count(down.perColumn, id));
			}
		}
		finally
		{
			columns.close();
		}
		final int columnCount = counted[0];
		out.put("columnsTotal", columnCount);
		final int tableIn = LineageNeighbors.count(up.perColumn, LineageNeighbors.TABLE_LEVEL);
		final int tableOut = LineageNeighbors.count(down.perColumn, LineageNeighbors.TABLE_LEVEL);
		if (tableIn + tableOut > 0)
		{
			final ObjectNode a = attributes.addObject();
			a.put("id", LineageNeighbors.TABLE_LEVEL);
			a.put("name", "");
			a.put("type", "");
			a.put("position", -1);
			a.put("in", tableIn);
			a.put("out", tableOut);
		}

		final ObjectNode pairs = out.putObject("pairs");
		truncated |= LineageNeighbors.writeSide(ctx, out.putObject("up"), pairs.putArray("up"), up);
		truncated |= LineageNeighbors.writeSide(ctx, out.putObject("down"), pairs.putArray("down"), down);
		out.put("truncated", truncated);
		return out;
	}

	private static int count(final Map<String, int[]> pCounts, final String pKey)
	{
		final int[] n = pCounts.get(pKey);
		return n == null ? 0 : n[0];
	}

	private static Side side(final Adaptation pDataset, final String pAssetId, final boolean pUpstream)
	{
		final Side side = new Side();
		final Path far = pUpstream ? CatalogPaths.LineageEdge.FROM_ASSET : CatalogPaths.LineageEdge.TO_ASSET;
		final Path ownColumn = pUpstream ? CatalogPaths.LineageEdge.TO_COLUMN : CatalogPaths.LineageEdge.FROM_COLUMN;
		final RequestResult result = LineageNeighbors.edges(pDataset, (pUpstream ? "./toAsset" : "./fromAsset") + "=" + FormHtml.quote(pAssetId) + " and ./active=true");
		if (result == null)
		{
			return side;
		}
		try
		{
			int read = 0;
			for (Adaptation edge = result.nextAdaptation(); edge != null; edge = result.nextAdaptation())
			{
				if (++read > LineageNeighbors.EDGE_SCAN_CAP)
				{
					side.truncated = true;
					break;
				}
				final String other = FormHtml.str(edge, far);
				if (other == null || other.equals(pAssetId))
				{
					continue;
				}
				final String column = FormHtml.str(edge, ownColumn) == null ? LineageNeighbors.TABLE_LEVEL : FormHtml.str(edge, ownColumn);
				final String origin = FormHtml.str(edge, CatalogPaths.LineageEdge.ORIGIN) == null ? "" : FormHtml.str(edge, CatalogPaths.LineageEdge.ORIGIN);
				Aggregate system = side.systems.get(other);
				if (system == null)
				{
					system = new Aggregate(other);
					side.systems.put(other, system);
				}
				system.links++;
				system.origins.add(origin);
				final String key = other + "|" + column;
				Aggregate pair = side.pairs.get(key);
				if (pair == null)
				{
					pair = new Aggregate(column);
					side.pairs.put(key, pair);
				}
				pair.links++;
				pair.origins.add(origin);
				int[] n = side.perColumn.get(column);
				if (n == null)
				{
					n = new int[1];
					side.perColumn.put(column, n);
				}
				n[0]++;
			}
		}
		finally
		{
			result.close();
		}
		return side;
	}

	/** The readable systems of one side, most linked first, and their pairs; true when something was left out. */
	private static boolean writeSide(final Context pCtx, final ObjectNode pOut, final ArrayNode pPairs, final Side pSide)
	{
		final List<Aggregate> ordered = new ArrayList<Aggregate>(pSide.systems.values());
		Collections.sort(ordered, new Comparator<Aggregate>()
		{
			@Override
			public int compare(final Aggregate pA, final Aggregate pB)
			{
				return pA.links != pB.links ? pB.links - pA.links : pA.id.compareTo(pB.id);
			}
		});
		final ArrayNode systems = pOut.putArray("systems");
		final Set<String> kept = new HashSet<String>();
		int readable = 0;
		for (final Aggregate a : ordered)
		{
			final Adaptation asset = pCtx.asset(a.id);
			if (asset == null)
			{
				continue;
			}
			readable++;
			if (systems.size() >= LineageNeighbors.SYSTEMS_CAP)
			{
				continue;
			}
			final ObjectNode node = LineageNeighbors.node(pCtx, asset);
			node.put("links", a.links);
			node.put("origin", LineageNeighbors.dominant(a));
			systems.add(node);
			kept.add(a.id);
		}
		pOut.put("total", readable);
		boolean cut = readable > systems.size();
		for (final Map.Entry<String, Aggregate> entry : pSide.pairs.entrySet())
		{
			final String system = entry.getKey().substring(0, entry.getKey().indexOf('|'));
			if (!kept.contains(system))
			{
				continue;
			}
			// audit D2-01: a pair naming a column the reader may not read is dropped with it
			final String pairColumn = entry.getValue().id;
			if (!TABLE_LEVEL.equals(pairColumn) && pCtx.column(pairColumn) == null)
			{
				continue;
			}
			if (pPairs.size() >= LineageNeighbors.PAIRS_CAP)
			{
				cut = true;
				break;
			}
			final ArrayNode pair = pPairs.addArray();
			pair.add(system);
			pair.add(entry.getValue().id);
			pair.add(LineageNeighbors.dominant(entry.getValue()));
			pair.add(entry.getValue().links);
		}
		return cut;
	}

	private static String dominant(final Aggregate pAggregate)
	{
		return pAggregate.origins.isEmpty() ? "" : pAggregate.origins.iterator().next();
	}

	private static void column(final Context pCtx, final ObjectNode pEdge, final String pKey, final String pAsset, final String pColumn,
		final Map<String, ArrayNode> pColumns, final Set<String> pSeen)
	{
		// audit D2-01: a column the reader may not read (or that does not exist) is not named: no id, no entry
		final Adaptation column = pColumn == null ? null : pCtx.column(pColumn);
		if (column == null)
		{
			pEdge.putNull(pKey);
			return;
		}
		pEdge.put(pKey, pColumn);
		if (!pSeen.add(pAsset + ":" + pColumn))
		{
			return;
		}
		ArrayNode list = pColumns.get(pAsset);
		if (list == null)
		{
			list = LineageNeighbors.MAPPER.createArrayNode();
			pColumns.put(pAsset, list);
		}
		final ObjectNode c = list.addObject();
		c.put("id", pColumn);
		c.put("name", pCtx.text(column, "name"));
	}
}
