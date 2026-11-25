package com.on.ebx.catalog.ebx.mcp;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogInstaller;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.SessionPermissions;

/**
 * The data catalog as context for an AI agent (2026-09-30): six read-only tools served by
 * {@code POST /ebx-data-catalog/rest/mcp} ({@code CatalogMcpEndpoint}). Every read runs under the
 * caller's session: records and fields the caller cannot see in EBX are left out. Each tool also asks the caller's
 * catalog right ({@link CatalogRights#tool}: CONSUME for all of them). Metadata only: no
 * tool returns a data value of a scanned table (no sample, no preview).
 */
public final class CatalogMcpTools
{
	public static final String SERVER_NAME = "data-catalog";
	public static final String SERVER_DESCRIPTION = "ON EBX data catalog: find the data product, table or column that answers a business question, "
		+ "understand what each column means (business name, glossary term with definition and synonyms, sensitivity, classification), "
		+ "follow the lineage, and check freshness and open alerts. Read-only; metadata only, never data values; "
		+ "answers are limited to what the caller may see in ON EBX.";

	static final ObjectMapper MAPPER = new ObjectMapper();
	static final int MAX_SEARCH = 25;
	/** Concepts a search follows below the ones the query names (2026-11-03). */
	static final int MAX_CONCEPTS = 200;
	/** Audit D2-10: bounds of the lookups that used to read a whole table or every row of a foreign key. */
	static final int MAX_LOOKUP = 200;
	static final int MAX_COLUMNS_PER_ASSET = 2000;
	static final int TERM_COLUMN_SCAN = 2000;
	static final int MAX_ALERTS = 200;
	static final int MAX_TABLES = 200;
	/** Ids per predicate of {@link #anyOfChunks}. */
	static final int ID_CHUNK = 50;

	/** One input of a tool. */
	public static final class Param
	{
		public final String name;
		public final String type;
		public final String description;
		public final boolean required;

		Param(final String pName, final String pType, final String pDescription, final boolean pRequired)
		{
			this.name = pName;
			this.type = pType;
			this.description = pDescription;
			this.required = pRequired;
		}
	}

	/** One tool: every tool of this server is read-only. */
	public static final class Tool
	{
		public final String name;
		public final String title;
		public final String description;
		public final List<Param> params;

		Tool(final String pName, final String pTitle, final String pDescription, final Param... pParams)
		{
			this.name = pName;
			this.title = pTitle;
			this.description = pDescription;
			this.params = Arrays.asList(pParams);
		}
	}

	public static final String T_SEARCH = "catalog_search";
	public static final String T_PRODUCT = "describe_product";
	public static final String T_ASSET = "describe_asset";
	public static final String T_TERM = "explain_term";
	public static final String T_LINEAGE = "get_lineage";
	public static final String T_FRESHNESS = "check_freshness";
	public static final String T_CONTRACT = "get_contract";

	public static final List<Tool> CATALOG = Collections.unmodifiableList(Arrays.asList(
		new Tool(CatalogMcpTools.T_SEARCH, "Search the catalog",
			"Finds the data products, tables (assets), columns and glossary terms that match a business question or words. "
				+ "Understands the glossary: a word that is a term or one of its synonyms (\"client\", \"turnover\") also finds the columns linked to that term. "
				+ "When a reference ontology is installed, a concept the query names also finds the terms and tables tied to it or to a narrower concept "
				+ "(\"vehicle\" finds the tables of cars and trucks). "
				+ "Start here, then describe what you found with describe_product, describe_asset or explain_term.",
			new Param("query", "string", "Words to look for, e.g. \"customer email\", \"chiffre d'affaires\", \"LEI\".", true),
			new Param("kinds", "string", "Comma-separated subset of product, asset, column, term (default: all).", false),
			new Param("limit", "integer", "Maximum results per kind (default 10, at most 25).", false)),
		new Tool(CatalogMcpTools.T_PRODUCT, "Describe a data product",
			"A data product and its contract: description, domain, owner, technical expert, status, trust score, refresh frequency and SLA, member tables, "
				+ "output ports (where it is published: target, schema, access mode, last publication, freshness) and the contract fields of each port with "
				+ "their business name and glossary term.",
			new Param("product", "string", "Product code or name, e.g. COMPANY_360.", true)),
		new Tool(CatalogMcpTools.T_ASSET, "Describe a table",
			"A table, view, file or report of the catalog: where it lives, owner and steward, domain, sensitivity, tags, trust score, row count, last refresh, "
				+ "the data products it belongs to, the ontology class whose instances it holds (with its ancestors), and every column with its type, business name, glossary term, sensitivity, tags and profile "
				+ "(null rate, distinct count, drift).",
			new Param("asset", "string", "Asset key (source:qualifiedName, the id search returns), qualified name (e.g. SALES.CUSTOMER) or business name.", true),
			new Param("columns", "boolean", "Include the columns (default true).", false)),
		new Tool(CatalogMcpTools.T_TERM, "Explain a business term",
			"A glossary term: approved definition, synonyms, domain, owner, status, related terms, the classification tags it carries, the columns that hold "
				+ "it and the data products that publish it, and the ontology concept it means (ancestors, narrower concepts, synonyms in every language, "
				+ "relations) when a reference ontology is installed. Accepts a term code, its label or one of its synonyms.",
			new Param("term", "string", "Term code, label or synonym, e.g. \"Customer\", \"client\", \"VAT_NUMBER\".", true),
			new Param("limit", "integer", "Maximum columns listed (default 25).", false)),
		new Tool(CatalogMcpTools.T_LINEAGE, "Get the lineage",
			"Where a table or a column comes from (upstream) and what it feeds (downstream): the lineage links with their transformation and job, "
				+ "to a chosen depth. Use it for impact analysis or to find the source of a value.",
			new Param("asset", "string", "Asset key (source:qualifiedName), qualified name or business name.", true),
			new Param("column", "string", "Column name within the asset, for column-level lineage (optional).", false),
			new Param("direction", "string", "upstream, downstream or both (default both).", false),
			new Param("depth", "integer", "Number of hops (default 2, at most 5).", false)),
		new Tool(CatalogMcpTools.T_FRESHNESS, "Check freshness",
			"Whether a data product or a table is up to date and trustworthy now: a one-sentence verdict, each table's freshness against its "
				+ "announced refresh frequency (ON_TIME, LATE by how much, UNKNOWN), the freshness and last run of each output port (a port can be on time "
				+ "while republishing a stale table), the trust score, and the open data-health alerts (type change, drift, SLA).",
			new Param("product", "string", "Product code or name (give this or asset).", false),
			new Param("asset", "string", "Asset key (source:qualifiedName), qualified name or business name (give this or product).", false)),
		new Tool(CatalogMcpTools.T_CONTRACT, "Get the data contract",
			"The data contract of an output port in the Open Data Contract Standard (ODCS v3): servers, schema with every field's type, key, business "
				+ "name, definition, glossary term, synonyms and sensitivity, SLA, team, and how to use the product (questions it answers, limits). "
				+ "Give a port code, or a product to get the contracts of all its ports.",
			new Param("port", "string", "Output port code, e.g. COMPANY_360.SNOWFLAKE (give this or product).", false),
			new Param("product", "string", "Product code or name (give this or port).", false))));

	public static Tool tool(final String pName)
	{
		for (final Tool t : CatalogMcpTools.CATALOG)
		{
			if (t.name.equals(pName)) return t;
		}
		return null;
	}

	final Session session;
	final Adaptation data;
	final Locale locale;
	final SessionPermissions permissions;
	final Repository repository;
	/** The reference ontology, read at its first use in this call (2026-11-03); null when none is installed or visible. */
	private Ontology ontology;
	private boolean ontologyRead;

	public CatalogMcpTools(final Session pSession, final Repository pRepository, final Locale pLocale)
	{
		this.session = pSession;
		this.repository = pRepository;
		this.data = CatalogInstaller.dataset(pRepository);
		this.locale = pLocale == null ? Locale.ENGLISH : pLocale;
		this.permissions = pSession.getPermissions();
	}

	/** Runs one tool; a failure becomes {@code {"error": ...}}, never an exception. */
	public ObjectNode invoke(final String pName, final JsonNode pArguments)
	{
		final JsonNode args = pArguments == null || pArguments.isNull() ? CatalogMcpTools.MAPPER.createObjectNode() : pArguments;
		// audit D-09: every tool asks its catalog right first, whatever the caller (the MCP endpoint, the contract route)
		final CatalogRights.Right needed = CatalogRights.tool(pName);
		if (!CatalogRights.has(this.session, needed))
		{
			CatalogRights.logDenied(this.session, "MCP tool " + pName, needed);
			return CatalogMcpTools.error(CatalogRights.refusal("the tool '" + pName + "'", needed));
		}
		try
		{
			if (this.data == null)
			{
				return CatalogMcpTools.error("The data catalog dataset " + CatalogPaths.DATASPACE + "/" + CatalogPaths.DATASET + " is not installed.");
			}
			if (this.permissions.getAdaptationAccessPermission(this.data).isHidden())
			{
				return CatalogMcpTools.error("You have no access to the data catalog.");
			}
			if (CatalogMcpTools.T_SEARCH.equals(pName)) return this.search(args);
			if (CatalogMcpTools.T_PRODUCT.equals(pName)) return this.describeProduct(args);
			if (CatalogMcpTools.T_ASSET.equals(pName)) return this.describeAsset(args);
			if (CatalogMcpTools.T_TERM.equals(pName)) return this.explainTerm(args);
			if (CatalogMcpTools.T_LINEAGE.equals(pName)) return this.lineage(args);
			if (CatalogMcpTools.T_FRESHNESS.equals(pName)) return this.freshness(args);
			if (CatalogMcpTools.T_CONTRACT.equals(pName)) return this.contracts(args);
			return CatalogMcpTools.error("Unknown tool " + pName);
		}
		catch (final IllegalArgumentException ex)
		{
			return CatalogMcpTools.error(ex.getMessage());
		}
		catch (final RuntimeException ex)
		{
			return CatalogMcpTools.error("The catalog could not answer: " + (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
		}
	}

	static ObjectNode error(final String pMessage)
	{
		final ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
		out.put("error", pMessage);
		return out;
	}

	/** The reference ontology the terms and assets point to by IRI, or null: the catalog never needs it. */
	Ontology ontology()
	{
		if (!this.ontologyRead)
		{
			this.ontologyRead = true;
			this.ontology = OntologyLookup.read(this.repository, this.session);
		}
		return this.ontology;
	}

	boolean french()
	{
		return "fr".equals(this.locale.getLanguage());
	}

	/**
	 * What the ontology says about a concept IRI: label, kind, definition, synonyms, ancestors and (with {@code pFull})
	 * narrower concepts and relations. Without the ontology, or for an IRI it does not hold, only the IRI and why.
	 */
	ObjectNode conceptNode(final String pIri, final ObjectNode pOut, final boolean pFull)
	{
		pOut.put("iri", pIri);
		final Ontology o = this.ontology();
		if (o == null)
		{
			pOut.put("resolved", false);
			pOut.put("note", "No reference ontology is installed (or you cannot see it) at " + OntologyLookup.DATASPACE + "/" + OntologyLookup.DATASET + ".");
			return pOut;
		}
		final Ontology.Concept c = o.resolve(pIri);
		if (c == null)
		{
			pOut.put("resolved", false);
			pOut.put("note", "The ontology " + o.location + " holds no concept with this IRI.");
			return pOut;
		}
		final boolean fr = this.french();
		pOut.put("resolved", true);
		pOut.put("id", c.id);
		pOut.put("label", c.label(fr));
		if (!c.kind.isEmpty()) pOut.put("kind", c.kind);
		if (!c.definition.isEmpty()) pOut.put("definition", c.definition);
		final ArrayNode names = pOut.putArray("synonyms");
		for (final String n : c.names())
		{
			if (!n.equals(c.label(fr)) && !n.equals(c.id)) names.add(n);
		}
		final ArrayNode up = pOut.putArray("ancestors");
		for (final Ontology.Concept a : o.ancestors(c)) up.add(a.label(fr) + " (" + o.iri(a) + ")");
		if (pFull)
		{
			final List<Ontology.Concept> below = o.descendants(c, 26);
			final ArrayNode down = pOut.putArray("narrower");
			for (int i = 0; i < below.size() && i < 25; i++) down.add(below.get(i).label(fr) + " (" + o.iri(below.get(i)) + ")");
			if (below.size() > 25) CatalogMcpTools.truncated(pOut, "narrower lists the first 25 concepts below this one.");
			final ArrayNode rels = pOut.putArray("relations");
			for (final Ontology.Relation r : o.relationsOf(c))
			{
				if (rels.size() >= 50)
				{
					CatalogMcpTools.truncated(pOut, "relations lists the first 50.");
					break;
				}
				final ObjectNode x = rels.addObject();
				x.put("subject", this.conceptLabel(o, r.subject));
				final Ontology.RelationType t = o.types.get(r.type);
				x.put("relation", t == null ? r.type : t.label(fr));
				if (!r.object.isEmpty()) x.put("object", this.conceptLabel(o, r.object));
				if (!r.literal.isEmpty()) x.put("value", r.literal);
				if ("inferred".equals(r.source)) x.put("inferred", true);
			}
		}
		if (o.truncated) CatalogMcpTools.truncated(pOut, "The ontology has more than " + OntologyLookup.MAX_ROWS + " rows in a table; only the first were read.");
		return pOut;
	}

	private String conceptLabel(final Ontology pOntology, final String pId)
	{
		final Ontology.Concept c = pOntology.concepts.get(pId);
		return c == null ? pId : c.label(this.french());
	}

	// ------------------------------------------------------------------ reading under the caller's rights

	List<Adaptation> rows(final Path pTable, final String pFilter)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final AdaptationTable table = this.data.getTable(pTable);
		if (this.permissions.getNodeAccessPermission(table.getTableNode(), this.data).isHidden())
		{
			return out;
		}
		final Request request = table.createRequest();
		request.setSession(this.session);
		if (pFilter != null)
		{
			request.setXPathFilter(pFilter);
		}
		final RequestResult result;
		try
		{
			result = request.execute();
		}
		catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
		{
			return out; // the filter reads a field hidden from the caller: nothing is answered through it (rule of 2026-10-14)
		}
		try
		{
			for (Adaptation r; (r = result.nextAdaptation()) != null;)
			{
				out.add(r);
			}
		}
		finally
		{
			result.close();
		}
		return out;
	}

	/**
	 * Like {@link #rows}, but stops after {@code pMax} rows; {@code pCut[0]} is set when more were there. A filter the engine
	 * refuses is not an error of the search: the table is read without it, within the same cap.
	 */
	List<Adaptation> rowsUpTo(final Path pTable, final String pFilter, final int pMax, final boolean[] pCut)
	{
		try
		{
			return this.rowsUpToOnce(pTable, pFilter, pMax, pCut);
		}
		catch (final RuntimeException refused)
		{
			if (pFilter == null) throw refused;
			return this.rowsUpToOnce(pTable, null, pMax, pCut);
		}
	}

	private List<Adaptation> rowsUpToOnce(final Path pTable, final String pFilter, final int pMax, final boolean[] pCut)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final AdaptationTable table = this.data.getTable(pTable);
		if (this.permissions.getNodeAccessPermission(table.getTableNode(), this.data).isHidden())
		{
			return out;
		}
		final Request request = table.createRequest();
		request.setSession(this.session);
		if (pFilter != null)
		{
			request.setXPathFilter(pFilter);
		}
		final RequestResult result = request.execute();
		try
		{
			for (Adaptation r; (r = result.nextAdaptation()) != null;)
			{
				if (out.size() >= pMax)
				{
					pCut[0] = true;
					break;
				}
				out.add(r);
			}
		}
		finally
		{
			result.close();
		}
		return out;
	}

	/** Rows of a table that pass a filter as the engine counts them (no row read), -1 when it cannot say. */
	long countWhere(final Path pTable, final String pFilter)
	{
		try
		{
			final AdaptationTable table = this.data.getTable(pTable);
			if (this.permissions.getNodeAccessPermission(table.getTableNode(), this.data).isHidden()) return 0;
			final Request request = table.createRequest();
			request.setSession(this.session);
			if (pFilter != null) request.setXPathFilter(pFilter);
			final RequestResult result = request.execute();
			try
			{
				return result.getSize();
			}
			finally
			{
				result.close();
			}
		}
		catch (final RuntimeException unknown)
		{
			return -1;
		}
	}

	/**
	 * Audit D2-10: the predicates that select the rows of {@code pField} equal to one of {@code pIds}, {@link #ID_CHUNK} ids a predicate
	 * (an empty list when there is no id). Pure.
	 */
	static List<String> anyOfChunks(final Path pField, final java.util.Collection<String> pIds)
	{
		final List<String> out = new ArrayList<String>();
		for (final List<String> chunk : SearchScope.chunks(pIds, CatalogMcpTools.ID_CHUNK))
		{
			final String predicate = SearchScope.anyOf(pField, chunk, CatalogMcpTools.ID_CHUNK);
			if (predicate != null) out.add(predicate);
		}
		return out;
	}

	/**
	 * Audit D2-10: the open data-health alerts of check_freshness: those of the assets or ports named, in as many predicates as the ids
	 * need; each one asks the engine for alerts that carry one of the ids and are neither acknowledged nor access requests, so nothing
	 * else is read. Pure.
	 */
	static List<String> freshnessAlertFilters(final java.util.Collection<String> pAssetIds, final java.util.Collection<String> pPortIds)
	{
		final List<String> out = new ArrayList<String>();
		final String open = "not(./status='ACKNOWLEDGED') and not(./kind='ACCESS')";
		for (final String p : CatalogMcpTools.anyOfChunks(CatalogPaths.Alert.ASSET, pAssetIds)) out.add(p + " and " + open);
		for (final String p : CatalogMcpTools.anyOfChunks(CatalogPaths.Alert.OUTPUT_PORT, pPortIds)) out.add(p + " and " + open);
		return out;
	}

	/** Marks an answer as cut: {@code truncated: true} and a sentence that says which list and how to get the rest. */
	static void truncated(final ObjectNode pOut, final String pWhat)
	{
		pOut.put("truncated", true);
		final String note = pOut.has("truncatedNote") ? pOut.get("truncatedNote").asText() + " " : "";
		pOut.put("truncatedNote", note + pWhat);
	}

	/** Number of rows of a table as the engine counts them, -1 when it cannot say. */
	long sizeOf(final Path pTable)
	{
		try
		{
			final Request request = this.data.getTable(pTable).createRequest();
			request.setSession(this.session);
			final RequestResult result = request.execute();
			try
			{
				return result.getSize();
			}
			finally
			{
				result.close();
			}
		}
		catch (final RuntimeException unknown)
		{
			return -1;
		}
	}

	Adaptation byKey(final Path pTable, final String pKey)
	{
		if (pKey == null || pKey.trim().isEmpty())
		{
			return null;
		}
		final AdaptationTable table = this.data.getTable(pTable);
		final Adaptation row;
		try
		{
			row = table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pKey.trim()));
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
		return row == null || this.hidden(row) ? null : row;
	}

	boolean hidden(final Adaptation pRow)
	{
		return this.permissions.getNodeAccessPermission(pRow.getContainerTable().getTableNode(), this.data).isHidden()
			|| this.permissions.getNodeAccessPermission(pRow.getSchemaNode(), pRow).isHidden();
	}

	boolean visible(final Adaptation pRow, final Path pField)
	{
		final SchemaNode node = pRow.getSchemaNode().getNode(pField);
		return node != null && !this.permissions.getNodeAccessPermission(node, pRow).isHidden();
	}

	/** A field's value as text, "" when hidden, absent or empty; dates in ISO form, lists comma-joined. */
	String text(final Adaptation pRow, final Path pField)
	{
		if (pRow == null || !this.visible(pRow, pField))
		{
			return "";
		}
		final Object v = pRow.get(pField);
		if (v == null) return "";
		if (v instanceof Date) return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss").format((Date) v);
		if (v instanceof List)
		{
			final StringBuilder sb = new StringBuilder();
			for (final Object o : (List<?>) v) sb.append(sb.length() == 0 ? "" : ", ").append(o);
			return sb.toString();
		}
		return String.valueOf(v).trim();
	}

	List<String> list(final Adaptation pRow, final Path pField)
	{
		final List<String> out = new ArrayList<String>();
		if (pRow != null && this.visible(pRow, pField) && pRow.get(pField) instanceof List)
		{
			for (final Object o : (List<?>) pRow.get(pField))
			{
				if (o != null && !String.valueOf(o).trim().isEmpty()) out.add(String.valueOf(o).trim());
			}
		}
		return out;
	}

	/** Puts a field when it is visible and not empty. */
	void put(final ObjectNode pOut, final String pName, final Adaptation pRow, final Path pField)
	{
		final String v = this.text(pRow, pField);
		if (!v.isEmpty()) pOut.put(pName, v);
	}

	void putNumber(final ObjectNode pOut, final String pName, final Adaptation pRow, final Path pField)
	{
		if (pRow == null || !this.visible(pRow, pField)) return;
		final Object v = pRow.get(pField);
		if (v instanceof Integer || v instanceof Long) pOut.put(pName, ((Number) v).longValue());
		else if (v instanceof Number) pOut.put(pName, ((Number) v).doubleValue());
		else if (v instanceof Boolean) pOut.put(pName, ((Boolean) v).booleanValue());
	}

	void putList(final ObjectNode pOut, final String pName, final Adaptation pRow, final Path pField)
	{
		final List<String> values = this.list(pRow, pField);
		if (!values.isEmpty())
		{
			final ArrayNode a = pOut.putArray(pName);
			for (final String v : values) a.add(v);
		}
	}

	/** The label of the record a foreign key names (a person, a domain...), or its key when the record is hidden or gone. */
	String labelOf(final Path pTable, final String pKey)
	{
		if (pKey == null || pKey.isEmpty()) return "";
		final Adaptation r = this.byKey(pTable, pKey);
		return r == null ? pKey : r.getLabel(this.locale);
	}

	void putRef(final ObjectNode pOut, final String pName, final Adaptation pRow, final Path pField, final Path pTable)
	{
		final String key = this.text(pRow, pField);
		if (!key.isEmpty()) pOut.put(pName, this.labelOf(pTable, key));
	}

	// ------------------------------------------------------------------ finding things by what the user typed

	static String norm(final String pText)
	{
		return pText == null ? "" : java.text.Normalizer.normalize(pText, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
			.toLowerCase(Locale.ENGLISH).replaceAll("[^a-z0-9]+", " ").trim();
	}

	Adaptation findProduct(final String pWhat)
	{
		final Adaptation exact = this.byKey(CatalogPaths.DATA_PRODUCT, pWhat);
		if (exact != null) return exact;
		final String n = CatalogMcpTools.norm(pWhat);
		// audit D2-10: narrowed by the words of the name, within a cap; read within the cap without the predicate when it finds nothing
		final int cap = SearchScope.cap(System.getProperty(SearchScope.CAP_PROPERTY));
		final List<String> words = new ArrayList<String>();
		for (final String w : n.split(" ")) if (w.length() >= 2) words.add(w);
		final String narrow = SearchScope.allWords(Arrays.asList(CatalogPaths.DataProduct.CODE, CatalogPaths.DataProduct.NAME), words);
		List<Adaptation> candidates = this.rowsUpTo(CatalogPaths.DATA_PRODUCT, narrow, cap, new boolean[1]);
		if (candidates.isEmpty() && narrow != null) candidates = this.rowsUpTo(CatalogPaths.DATA_PRODUCT, null, cap, new boolean[1]);
		for (final Adaptation p : candidates)
		{
			if (n.equals(CatalogMcpTools.norm(this.text(p, CatalogPaths.DataProduct.CODE))) || n.equals(CatalogMcpTools.norm(this.text(p, CatalogPaths.DataProduct.NAME))))
			{
				return p;
			}
		}
		throw new IllegalArgumentException("No data product \"" + pWhat + "\" you can see. Use " + CatalogMcpTools.T_SEARCH + " to find it.");
	}

	Adaptation findAsset(final String pWhat)
	{
		if (pWhat == null || pWhat.trim().isEmpty()) throw new IllegalArgumentException("asset is required");
		// audit D-07: the asset key (source:qualifiedName, what search answers as id) is the primary key: tried first
		final Adaptation byId = this.byKey(CatalogPaths.ASSET, pWhat);
		if (byId != null) return byId;
		final String n = CatalogMcpTools.norm(pWhat);
		final List<Adaptation> matches = new ArrayList<Adaptation>();
		// audit D-05: a catalog within the scan cap is read whole, as before; a larger one is narrowed by the words of the name, and read
		// within the cap when that finds nothing (an accent or a spelling the predicate cannot express)
		final int cap = SearchScope.cap(System.getProperty(SearchScope.CAP_PROPERTY));
		final List<String> nameWords = new ArrayList<String>();
		for (final String w : n.split(" ")) if (!w.isEmpty() && w.length() >= 2) nameWords.add(w);
		final String narrow = SearchScope.fitsCap(this.sizeOf(CatalogPaths.ASSET), cap) ? null
			: SearchScope.allWords(Arrays.asList(CatalogPaths.Asset.QUALIFIED_NAME, CatalogPaths.Asset.BUSINESS_NAME, CatalogPaths.Asset.PHYSICAL_NAME), nameWords);
		this.collectNamed(narrow, cap, n, matches);
		if (matches.isEmpty() && narrow != null) this.collectNamed(null, cap, n, matches);
		if (matches.size() == 1) return matches.get(0);
		if (matches.isEmpty()) throw new IllegalArgumentException("No table \"" + pWhat + "\" you can see. Use " + CatalogMcpTools.T_SEARCH + " to find it.");
		final StringBuilder sb = new StringBuilder("Several tables match \"" + pWhat + "\"; give the asset key: ");
		for (int i = 0; i < matches.size() && i < 10; i++)
		{
			sb.append(i == 0 ? "" : "; ").append(matches.get(i).getOccurrencePrimaryKey().format()).append(" = ").append(this.text(matches.get(i), CatalogPaths.Asset.QUALIFIED_NAME));
		}
		throw new IllegalArgumentException(sb.toString());
	}

	/** The assets read (all within {@code pCap}, or those that pass {@code pFilter}) whose normalised name is {@code pName} or ends with it. */
	void collectNamed(final String pFilter, final int pCap, final String pName, final List<Adaptation> pMatches)
	{
		for (final Adaptation a : this.rowsUpTo(CatalogPaths.ASSET, pFilter, pCap, new boolean[1]))
		{
			final String q = CatalogMcpTools.norm(this.text(a, CatalogPaths.Asset.QUALIFIED_NAME));
			if (pName.equals(q) || pName.equals(CatalogMcpTools.norm(this.text(a, CatalogPaths.Asset.BUSINESS_NAME)))
				|| pName.equals(CatalogMcpTools.norm(this.text(a, CatalogPaths.Asset.PHYSICAL_NAME))) || q.endsWith(" " + pName))
			{
				pMatches.add(a);
			}
		}
	}

	/** Terms whose code, label or a synonym is the given words; exact matches only. */
	List<Adaptation> findTerms(final String pWhat)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final Adaptation byCode = this.byKey(CatalogPaths.GLOSSARY_TERM, pWhat == null ? null : pWhat.trim().toUpperCase(Locale.ENGLISH));
		if (byCode != null)
		{
			out.add(byCode);
			return out;
		}
		final String n = CatalogMcpTools.norm(pWhat);
		// audit D2-10: narrowed by the words of the name (label, code, synonyms), within a cap, as findAsset does
		final int cap = SearchScope.cap(System.getProperty(SearchScope.CAP_PROPERTY));
		final List<String> words = new ArrayList<String>();
		for (final String w : n.split(" ")) if (w.length() >= 2) words.add(w);
		final String narrow = SearchScope.allWords(Arrays.asList(CatalogPaths.GlossaryTerm.LABEL, CatalogPaths.GlossaryTerm.CODE, CatalogPaths.GlossaryTerm.SYNONYMS), words);
		List<Adaptation> terms = this.rowsUpTo(CatalogPaths.GLOSSARY_TERM, narrow, cap, new boolean[1]);
		if (terms.isEmpty() && narrow != null) terms = this.rowsUpTo(CatalogPaths.GLOSSARY_TERM, null, cap, new boolean[1]);
		for (final Adaptation t : terms)
		{
			boolean hit = n.equals(CatalogMcpTools.norm(this.text(t, CatalogPaths.GlossaryTerm.LABEL))) || n.equals(CatalogMcpTools.norm(this.text(t, CatalogPaths.GlossaryTerm.CODE)));
			for (final String s : this.list(t, CatalogPaths.GlossaryTerm.SYNONYMS))
			{
				hit |= n.equals(CatalogMcpTools.norm(s));
			}
			if (hit) out.add(t);
		}
		return out;
	}

	// ------------------------------------------------------------------ catalog_search

	/** One row found, with its score (0 to 1.2) and why it was found. */
	static final class Hit
	{
		final Adaptation row;
		final double score;
		final String why;

		Hit(final Adaptation pRow, final double pScore, final String pWhy)
		{
			this.row = pRow;
			this.score = pScore;
			this.why = pWhy;
		}
	}

	static final Set<Path> TECHNICAL_NAMES = new HashSet<Path>(Arrays.asList(CatalogPaths.Asset.QUALIFIED_NAME, CatalogPaths.DataProduct.CODE,
		CatalogPaths.Column.NAME));

	/** One way to read the query: its own words, or a glossary term it names (label or synonym). */
	static final class Reading
	{
		final List<String> words;
		final double weight;
		final String via;

		Reading(final List<String> pWords, final double pWeight, final String pVia)
		{
			this.words = pWords;
			this.weight = pWeight;
			this.via = pVia;
		}
	}

	/** The best-scoring field of a row over every reading of the query: a name field counts fully, a description field at 0.7. */
	Hit best(final Adaptation pRow, final List<Reading> pReadings, final Path[] pNames, final Path[] pTexts)
	{
		double best = 0;
		String why = null;
		for (final Reading r : pReadings)
		{
			for (int k = 0; k < pNames.length + pTexts.length; k++)
			{
				final boolean name = k < pNames.length;
				final Path p = name ? pNames[k] : pTexts[k - pNames.length];
				if (r.via != null && CatalogMcpTools.TECHNICAL_NAMES.contains(p))
				{
					continue; // a word lent by the glossary ("sales") must not match a schema or a code (SALES.CUSTOMER)
				}
				final double s = SearchMatcher.score(r.words, SearchMatcher.words(this.text(pRow, p))) * (name ? 1 : 0.7) * r.weight;
				if (s > best)
				{
					best = s;
					why = "matches its " + p.getLastStep().format() + (r.via == null ? "" : " through the glossary term " + r.via);
				}
			}
		}
		return best < 0.45 ? null : new Hit(pRow, best, why);
	}

	/** A term's name-level match: its label, code or one synonym; 0 when none. */
	double termMatch(final Adaptation pTerm, final List<String> pQuery, final StringBuilder pWhy)
	{
		double best = 0;
		for (final Path p : new Path[] { CatalogPaths.GlossaryTerm.LABEL, CatalogPaths.GlossaryTerm.CODE })
		{
			final double s = SearchMatcher.names(pQuery, SearchMatcher.words(this.text(pTerm, p)));
			if (s > best) { best = s; pWhy.setLength(0); pWhy.append("matches its ").append(p.getLastStep().format()); }
		}
		for (final String syn : this.list(pTerm, CatalogPaths.GlossaryTerm.SYNONYMS))
		{
			final double s = SearchMatcher.names(pQuery, SearchMatcher.words(syn));
			if (s > best) { best = s; pWhy.setLength(0); pWhy.append("the synonym \"").append(syn).append('"'); }
		}
		return best;
	}

	ObjectNode search(final JsonNode pArgs)
	{
		final String query = pArgs.path("query").asText("").trim();
		final List<String> words = SearchMatcher.query(query);
		if (CatalogMcpTools.norm(query).length() < 2 || words.isEmpty()) throw new IllegalArgumentException("query needs at least two letters");
		final int limit = Math.max(1, Math.min(CatalogMcpTools.MAX_SEARCH, pArgs.path("limit").asInt(10)));
		final Set<String> kinds = new HashSet<String>();
		for (final String k : pArgs.path("kinds").asText("product,asset,column,term").split(","))
		{
			if (!k.trim().isEmpty()) kinds.add(k.trim().toLowerCase(Locale.ENGLISH));
		}
		final ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
		out.put("query", query);
		// audit D-05: a table of more rows than the cap is read through the words of the query, never whole
		final int cap = SearchScope.cap(System.getProperty(SearchScope.CAP_PROPERTY));
		final boolean[] cut = new boolean[1];
		boolean narrowed = false;
		// 1. the glossary: a term the query names by its label or a synonym lends its other words to the whole search
		final List<Hit> terms = new ArrayList<Hit>();
		final List<Reading> readings = new ArrayList<Reading>();
		readings.add(new Reading(words, 1, null));
		final Set<String> termCodes = new LinkedHashSet<String>();
		// 0. the ontology (2026-11-03): a concept the query names, and every concept below it ("vehicle" covers Car and Truck)
		final Ontology onto = this.ontology();
		final Map<String, Ontology.Concept> about = onto == null ? new HashMap<String, Ontology.Concept>()
			: onto.closure(onto.named(words, 5), CatalogMcpTools.MAX_CONCEPTS);
		if (onto != null && !about.isEmpty())
		{
			final ArrayNode a = out.putArray("concepts");
			for (final Ontology.Concept c : new LinkedHashSet<Ontology.Concept>(about.values())) a.add(c.label(this.french()) + " (" + onto.iri(c) + ")");
			// the names of the narrower concepts read the catalog too, a little below the query's own words
			for (final String id : about.keySet())
			{
				if (readings.size() >= 20) break;
				final Ontology.Concept c = onto.concepts.get(id);
				final String via = "the ontology concept " + about.get(id).label(this.french());
				for (final String n : c.names())
				{
					if (readings.size() < 20 && !n.equals(c.id)) readings.add(new Reading(SearchMatcher.words(n), 0.75, via));
				}
			}
		}
		for (final Adaptation t : this.rowsUpTo(CatalogPaths.GLOSSARY_TERM, "not(./status='DEPRECATED')", cap, cut))
		{
			final StringBuilder why = new StringBuilder();
			double byName = this.termMatch(t, words, why);
			final Ontology.Concept named = this.aboutConcept(onto, about, t, CatalogPaths.GlossaryTerm.CONCEPT);
			if (named != null && byName < 0.9)
			{
				byName = 0.9;
				why.setLength(0);
				why.append("its ontology concept is ").append(named.label(this.french())).append(" or below it");
			}
			if (byName >= 0.8)
			{
				terms.add(new Hit(t, byName + 0.1, why.toString()));
				final String label = this.text(t, CatalogPaths.GlossaryTerm.LABEL);
				termCodes.add(this.text(t, CatalogPaths.GlossaryTerm.CODE));
				if (readings.size() < 20)
				{
					readings.add(new Reading(SearchMatcher.words(label), 0.85, label));
					for (final String syn : this.list(t, CatalogPaths.GlossaryTerm.SYNONYMS))
					{
						if (readings.size() < 20) readings.add(new Reading(SearchMatcher.words(syn), 0.85, label));
					}
					// the term's concept knows more names (other languages, misspellings) than the term lists
					final Ontology.Concept own = onto == null ? null : onto.resolve(this.text(t, CatalogPaths.GlossaryTerm.CONCEPT));
					if (own != null)
					{
						for (final String n : own.names())
						{
							if (readings.size() < 20 && !n.equals(own.id)) readings.add(new Reading(SearchMatcher.words(n), 0.8, label));
						}
					}
				}
				continue;
			}
			final double byDefinition = SearchMatcher.score(words, SearchMatcher.words(this.text(t, CatalogPaths.GlossaryTerm.DEFINITION))) * 0.7;
			if (byDefinition >= 0.45) terms.add(new Hit(t, byDefinition, "matches its definition"));
		}
		CatalogMcpTools.sort(terms);
		// 2. the classification: a tag the query names (Personal data, IBAN...) finds the columns and tables that carry it
		final Map<String, String> tagLabels = new LinkedHashMap<String, String>();
		for (final Adaptation tag : this.rowsUpTo(CatalogPaths.TAG, null, cap, cut))
		{
			final double s = Math.max(SearchMatcher.score(words, SearchMatcher.words(this.text(tag, CatalogPaths.Tag.LABEL))),
				SearchMatcher.score(words, SearchMatcher.words(this.text(tag, CatalogPaths.Tag.CODE))));
			if (s >= 0.9) tagLabels.put(this.text(tag, CatalogPaths.Tag.CODE), this.text(tag, CatalogPaths.Tag.LABEL));
		}
		if (!tagLabels.isEmpty())
		{
			final ArrayNode a = out.putArray("tags");
			for (final Map.Entry<String, String> e : tagLabels.entrySet()) a.add(e.getValue() + " (" + e.getKey() + ")");
		}
		if (kinds.contains("term"))
		{
			final ArrayNode a = out.putArray("terms");
			for (int i = 0; i < terms.size() && i < limit; i++)
			{
				final Adaptation t = terms.get(i).row;
				final ObjectNode o = a.addObject();
				this.put(o, "code", t, CatalogPaths.GlossaryTerm.CODE);
				this.put(o, "label", t, CatalogPaths.GlossaryTerm.LABEL);
				o.put("definition", CatalogMcpTools.cut(this.text(t, CatalogPaths.GlossaryTerm.DEFINITION), 300));
				this.putList(o, "synonyms", t, CatalogPaths.GlossaryTerm.SYNONYMS);
				o.put("why", terms.get(i).why);
			}
		}
		if (kinds.contains("product"))
		{
			final List<Hit> products = new ArrayList<Hit>();
			for (final Adaptation p : this.rowsUpTo(CatalogPaths.DATA_PRODUCT, null, cap, cut))
			{
				final Hit h = this.best(p, readings, new Path[] { CatalogPaths.DataProduct.NAME, CatalogPaths.DataProduct.CODE }, new Path[] { CatalogPaths.DataProduct.DESCRIPTION });
				if (h != null) products.add(h);
			}
			CatalogMcpTools.sort(products);
			final ArrayNode a = out.putArray("products");
			for (int i = 0; i < products.size() && i < limit; i++)
			{
				final Adaptation p = products.get(i).row;
				final ObjectNode o = a.addObject();
				this.put(o, "code", p, CatalogPaths.DataProduct.CODE);
				this.put(o, "name", p, CatalogPaths.DataProduct.NAME);
				o.put("description", CatalogMcpTools.cut(this.text(p, CatalogPaths.DataProduct.DESCRIPTION), 300));
				this.put(o, "status", p, CatalogPaths.DataProduct.STATUS);
				this.putNumber(o, "trustScore", p, CatalogPaths.DataProduct.TRUST_SCORE);
				o.put("why", products.get(i).why);
			}
		}
		final Map<String, Adaptation> assets = new HashMap<String, Adaptation>();
		final List<Hit> assetHits = new ArrayList<Hit>();
		if (kinds.contains("asset") || kinds.contains("column"))
		{
			final boolean whole = SearchScope.fitsCap(this.sizeOf(CatalogPaths.ASSET), cap);
			if (whole)
			{
				this.collectAssets(null, cap, cut, readings, tagLabels, about, assets, assetHits);
			}
			else
			{
				narrowed = true;
				final String filter = SearchScope.filter(Arrays.asList(CatalogPaths.Asset.QUALIFIED_NAME, CatalogPaths.Asset.BUSINESS_NAME, CatalogPaths.Asset.DESCRIPTION),
					SearchScope.fragments(CatalogMcpTools.wordLists(readings)), new SearchScope.OneOf(CatalogPaths.Asset.TAGS, tagLabels.keySet()),
					new SearchScope.OneOf(CatalogPaths.Asset.CONCEPT, onto == null ? Collections.<String>emptySet() : onto.iris(about.keySet())));
				this.collectAssets(filter, cap, cut, readings, tagLabels, about, assets, assetHits);
				if (assetHits.size() < limit)
				{
					// typos, accents and words written as two cannot be put in the predicate: the first rows are read as well
					this.collectAssets(null, cap, cut, readings, tagLabels, about, assets, assetHits);
				}
			}
			CatalogMcpTools.sort(assetHits); // best first: the columns of the first ones are read with them
		}
		if (kinds.contains("asset"))
		{
			final List<Hit> hits = assetHits;
			final ArrayNode a = out.putArray("assets");
			for (int i = 0; i < hits.size() && i < limit; i++)
			{
				final ObjectNode o = this.assetSummary(hits.get(i).row, a.addObject());
				o.put("why", hits.get(i).why);
			}
			if (hits.size() > limit) out.put("moreAssets", hits.size() - limit);
		}
		if (kinds.contains("column"))
		{
			final List<Hit> hits = new ArrayList<Hit>();
			final boolean wholeColumns = SearchScope.fitsCap(this.sizeOf(CatalogPaths.COLUMN), cap);
			String columnFilter = null;
			if (!wholeColumns)
			{
				narrowed = true;
				// the tables found first: their columns are read with them ("customer email" is the EMAIL column of a customer table)
				final List<String> ownerIds = new ArrayList<String>();
				for (final Hit h : assetHits)
				{
					ownerIds.add(h.row.getOccurrencePrimaryKey().format());
				}
				columnFilter = SearchScope.filter(Arrays.asList(CatalogPaths.Column.NAME, CatalogPaths.Column.BUSINESS_NAME, CatalogPaths.Column.DESCRIPTION),
					SearchScope.fragments(CatalogMcpTools.wordLists(readings)), new SearchScope.OneOf(CatalogPaths.Column.TAGS, tagLabels.keySet()),
					new SearchScope.OneOf(CatalogPaths.Column.ASSET, ownerIds), new SearchScope.OneOf(CatalogPaths.Column.GLOSSARY_TERM, termCodes));
			}
			final Set<String> seenColumns = new HashSet<String>();
			for (final Adaptation c : this.rowsUpTo(CatalogPaths.COLUMN, columnFilter, cap, cut))
			{
				seenColumns.add(c.getOccurrencePrimaryKey().format());
				final Hit h = this.scoreColumn(c, words, readings, assets, termCodes, tagLabels);
				if (h != null) hits.add(h);
			}
			if (!wholeColumns && hits.size() < limit)
			{
				// typos, accents and words written as two cannot be put in the predicate: the first rows are read as well
				for (final Adaptation c : this.rowsUpTo(CatalogPaths.COLUMN, null, cap, cut))
				{
					if (!seenColumns.add(c.getOccurrencePrimaryKey().format())) continue;
					final Hit h = this.scoreColumn(c, words, readings, assets, termCodes, tagLabels);
					if (h != null) hits.add(h);
				}
			}
			CatalogMcpTools.sort(hits);
			final ArrayNode a = out.putArray("columns");
			for (int i = 0; i < hits.size() && i < limit; i++)
			{
				final Adaptation c = hits.get(i).row;
				final ObjectNode o = a.addObject();
				final Adaptation asset = this.cachedAsset(assets, this.text(c, CatalogPaths.Column.ASSET));
				o.put("asset", asset == null ? this.text(c, CatalogPaths.Column.ASSET) : this.text(asset, CatalogPaths.Asset.QUALIFIED_NAME));
				if (asset != null) o.put("assetId", asset.getOccurrencePrimaryKey().format());
				this.columnSummary(c, o);
				o.put("why", hits.get(i).why);
			}
			if (hits.size() > limit) out.put("moreColumns", hits.size() - limit);
		}
		if (narrowed || cut[0])
		{
			out.put("complete", false);
			out.put("note", SearchScope.note(cap));
		}
		return out;
	}

	/** The hit a column makes for the query, or null: its own words, its table's, its glossary term, its tags. */
	Hit scoreColumn(final Adaptation c, final List<String> words, final List<Reading> readings, final Map<String, Adaptation> assets, final Set<String> termCodes,
		final Map<String, String> tagLabels)
	{
		Hit h = this.best(c, readings, new Path[] { CatalogPaths.Column.BUSINESS_NAME, CatalogPaths.Column.NAME }, new Path[] { CatalogPaths.Column.DESCRIPTION });
		// the column read with its table: "customer email" is the EMAIL column of a customer table
		final Adaptation owner = this.cachedAsset(assets, this.text(c, CatalogPaths.Column.ASSET));
		final List<String> columnWords = new ArrayList<String>(SearchMatcher.words(this.text(c, CatalogPaths.Column.NAME)));
		columnWords.addAll(SearchMatcher.words(this.text(c, CatalogPaths.Column.BUSINESS_NAME)));
		final List<String> tableWords = new ArrayList<String>();
		if (owner != null)
		{
			tableWords.addAll(SearchMatcher.words(this.text(owner, CatalogPaths.Asset.QUALIFIED_NAME)));
			tableWords.addAll(SearchMatcher.words(this.text(owner, CatalogPaths.Asset.BUSINESS_NAME)));
		}
		// what the table adds to the column ("customer" + EMAIL), never what the column already says
		final double context = words.size() > 1 ? SearchMatcher.added(words, columnWords, tableWords) : 0;
		if (context > 0)
		{
			final List<String> both = new ArrayList<String>(columnWords);
			both.addAll(tableWords);
			final double together = SearchMatcher.score(words, both);
			if (together > 0 && (h == null || together > h.score)) h = new Hit(c, together, "matches the column and its table");
		}
		final String term = this.text(c, CatalogPaths.Column.GLOSSARY_TERM);
		if (!term.isEmpty() && termCodes.contains(term))
		{
			// the more of the query the column and its table cover together, the higher
			final List<String> both = new ArrayList<String>(columnWords);
			both.addAll(tableWords);
			final double linked = 1.1 + 0.3 * (words.size() > 1 ? SearchMatcher.covered(words, both) : 0);
			if (h == null || h.score < linked)
			{
				h = new Hit(c, linked, "linked to the glossary term " + this.labelOf(CatalogPaths.GLOSSARY_TERM, term) + (context > 0 ? ", in a matching table" : ""));
			}
		}
		final String tag = CatalogMcpTools.firstTag(this.list(c, CatalogPaths.Column.TAGS), tagLabels);
		if (tag != null && (h == null || h.score < 0.95)) h = new Hit(c, 0.95, "tagged " + tagLabels.get(tag));
		return h;
	}

	/** Scores the assets read (all of them within the cap, or those that pass the filter) into {@code pHits}; an asset already read is not scored twice. */
	void collectAssets(final String pFilter, final int pCap, final boolean[] pCut, final List<Reading> pReadings, final Map<String, String> pTagLabels,
		final Map<String, Ontology.Concept> pAbout, final Map<String, Adaptation> pAssets, final List<Hit> pHits)
	{
		final Ontology onto = pAbout.isEmpty() ? null : this.ontology();
		for (final Adaptation a : this.rowsUpTo(CatalogPaths.ASSET, pFilter, pCap, pCut))
		{
			final String key = a.getOccurrencePrimaryKey().format();
			if (pAssets.containsKey(key)) continue;
			pAssets.put(key, a);
			Hit h = this.best(a, pReadings, new Path[] { CatalogPaths.Asset.BUSINESS_NAME, CatalogPaths.Asset.QUALIFIED_NAME }, new Path[] { CatalogPaths.Asset.DESCRIPTION });
			final String tag = CatalogMcpTools.firstTag(this.list(a, CatalogPaths.Asset.TAGS), pTagLabels);
			if (tag != null && (h == null || h.score < 0.95)) h = new Hit(a, 0.95, "tagged " + pTagLabels.get(tag));
			final Ontology.Concept named = this.aboutConcept(onto, pAbout, a, CatalogPaths.Asset.CONCEPT);
			if (named != null && (h == null || h.score < 1.0))
			{
				h = new Hit(a, 1.0, "holds instances of the ontology class " + onto.resolve(this.text(a, CatalogPaths.Asset.CONCEPT)).label(this.french())
					+ (onto.resolve(this.text(a, CatalogPaths.Asset.CONCEPT)) == named ? "" : ", a kind of " + named.label(this.french())));
			}
			if (h != null) pHits.add(h);
		}
	}

	/** The concept of the query a row's concept field falls under (itself or below it), or null. */
	Ontology.Concept aboutConcept(final Ontology pOntology, final Map<String, Ontology.Concept> pAbout, final Adaptation pRow, final Path pField)
	{
		if (pOntology == null || pAbout.isEmpty()) return null;
		final Ontology.Concept c = pOntology.resolve(this.text(pRow, pField));
		return c == null ? null : pAbout.get(c.id);
	}

	/** An asset by key: the one already read, else looked up (and kept) when the search read only part of the table. */
	Adaptation cachedAsset(final Map<String, Adaptation> pAssets, final String pKey)
	{
		if (pKey == null || pKey.isEmpty()) return null;
		if (pAssets.containsKey(pKey)) return pAssets.get(pKey);
		final Adaptation found = this.byKey(CatalogPaths.ASSET, pKey);
		pAssets.put(pKey, found);
		return found;
	}

	/** The word lists of the readings of a query, for {@link SearchScope#fragments}. */
	static List<List<String>> wordLists(final List<Reading> pReadings)
	{
		final List<List<String>> out = new ArrayList<List<String>>();
		for (final Reading r : pReadings) out.add(r.words);
		return out;
	}

	static String firstTag(final List<String> pTags, final Map<String, String> pWanted)
	{
		for (final String t : pTags)
		{
			if (pWanted.containsKey(t)) return t;
		}
		return null;
	}

	static void sort(final List<Hit> pHits)
	{
		Collections.sort(pHits, new Comparator<Hit>()
		{
			@Override
			public int compare(final Hit pA, final Hit pB)
			{
				return Double.compare(pB.score, pA.score);
			}
		});
	}

	static String cut(final String pText, final int pMax)
	{
		return pText.length() <= pMax ? pText : pText.substring(0, pMax - 1) + "…";
	}

	ObjectNode assetSummary(final Adaptation pAsset, final ObjectNode pOut)
	{
		pOut.put("id", pAsset.getOccurrencePrimaryKey().format());
		this.put(pOut, "qualifiedName", pAsset, CatalogPaths.Asset.QUALIFIED_NAME);
		this.put(pOut, "businessName", pAsset, CatalogPaths.Asset.BUSINESS_NAME);
		this.put(pOut, "kind", pAsset, CatalogPaths.Asset.KIND);
		this.put(pOut, "source", pAsset, CatalogPaths.Asset.SOURCE);
		final String description = this.text(pAsset, CatalogPaths.Asset.DESCRIPTION);
		if (!description.isEmpty()) pOut.put("description", CatalogMcpTools.cut(description, 300));
		return pOut;
	}

	ObjectNode columnSummary(final Adaptation pColumn, final ObjectNode pOut)
	{
		this.put(pOut, "name", pColumn, CatalogPaths.Column.NAME);
		this.put(pOut, "businessName", pColumn, CatalogPaths.Column.BUSINESS_NAME);
		this.put(pOut, "dataType", pColumn, CatalogPaths.Column.DATA_TYPE);
		final String term = this.text(pColumn, CatalogPaths.Column.GLOSSARY_TERM);
		if (!term.isEmpty())
		{
			pOut.put("glossaryTerm", term);
			pOut.put("glossaryTermLabel", this.labelOf(CatalogPaths.GLOSSARY_TERM, term));
		}
		this.put(pOut, "sensitivity", pColumn, CatalogPaths.Column.SENSITIVITY);
		this.putList(pOut, "tags", pColumn, CatalogPaths.Column.TAGS);
		return pOut;
	}

	// ------------------------------------------------------------------ describe_product

	ObjectNode describeProduct(final JsonNode pArgs)
	{
		final Adaptation p = this.findProduct(pArgs.path("product").asText(""));
		final ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
		this.put(out, "code", p, CatalogPaths.DataProduct.CODE);
		this.put(out, "name", p, CatalogPaths.DataProduct.NAME);
		this.put(out, "description", p, CatalogPaths.DataProduct.DESCRIPTION);
		this.putRef(out, "domain", p, CatalogPaths.DataProduct.DOMAIN, CatalogPaths.DOMAIN);
		this.putRef(out, "owner", p, CatalogPaths.DataProduct.OWNER, CatalogPaths.PERSON);
		this.putRef(out, "technicalExpert", p, CatalogPaths.DataProduct.TECHNICAL_EXPERT, CatalogPaths.PERSON);
		this.put(out, "status", p, CatalogPaths.DataProduct.STATUS);
		this.putNumber(out, "trustScore", p, CatalogPaths.DataProduct.TRUST_SCORE);
		this.put(out, "refreshFrequency", p, CatalogPaths.DataProduct.REFRESH_FREQUENCY);
		this.put(out, "sla", p, CatalogPaths.DataProduct.SLA_DESCRIPTION);
		this.put(out, "lastRefreshedAt", p, CatalogPaths.DataProduct.LAST_REFRESHED_AT);
		this.putList(out, "tags", p, CatalogPaths.DataProduct.TAGS);
		this.putUsage(out, p);
		final ArrayNode members = out.putArray("tables");
		for (final String id : this.list(p, CatalogPaths.DataProduct.ASSETS))
		{
			final Adaptation a = this.byKey(CatalogPaths.ASSET, id);
			if (a != null) this.assetSummary(a, members.addObject());
		}
		final ArrayNode ports = out.putArray("outputPorts");
		final String code = p.getOccurrencePrimaryKey().format();
		for (final Adaptation port : this.rows(CatalogPaths.OUTPUT_PORT, "./dataProduct='" + code.replace("'", "''") + "'"))
		{
			final ObjectNode o = ports.addObject();
			this.put(o, "code", port, CatalogPaths.OutputPort.CODE);
			this.put(o, "kind", port, CatalogPaths.OutputPort.KIND);
			this.put(o, "description", port, CatalogPaths.OutputPort.DESCRIPTION);
			this.put(o, "target", port, CatalogPaths.OutputPort.TARGET_SOURCE);
			this.put(o, "schema", port, CatalogPaths.OutputPort.TARGET_SCHEMA);
			this.put(o, "tables", port, CatalogPaths.OutputPort.TABLES);
			this.put(o, "contractVersion", port, CatalogPaths.OutputPort.CONTRACT_VERSION);
			this.put(o, "accessMode", port, CatalogPaths.OutputPort.ACCESS_MODE);
			this.put(o, "status", port, CatalogPaths.OutputPort.STATUS);
			this.put(o, "freshness", port, CatalogPaths.OutputPort.FRESHNESS);
			this.put(o, "lastPublishedAt", port, CatalogPaths.OutputPort.LAST_PUBLISHED_AT);
			this.put(o, "lastStatus", port, CatalogPaths.OutputPort.LAST_STATUS);
			this.putNumber(o, "maxLagMinutes", port, CatalogPaths.OutputPort.MAX_LAG_MINUTES);
			final ArrayNode fields = o.putArray("fields");
			final List<Adaptation> rows = this.rows(CatalogPaths.PRODUCT_FIELD, "./outputPort='" + port.getOccurrencePrimaryKey().format().replace("'", "''") + "'");
			Collections.sort(rows, new Comparator<Adaptation>()
			{
				@Override
				public int compare(final Adaptation pA, final Adaptation pB)
				{
					final Object a = CatalogMcpTools.this.visible(pA, CatalogPaths.ProductField.POSITION) ? pA.get(CatalogPaths.ProductField.POSITION) : null, b = CatalogMcpTools.this.visible(pB, CatalogPaths.ProductField.POSITION) ? pB.get(CatalogPaths.ProductField.POSITION) : null; // a hidden position does not order the list
					return (a instanceof Number ? ((Number) a).intValue() : 0) - (b instanceof Number ? ((Number) b).intValue() : 0);
				}
			});
			for (final Adaptation f : rows)
			{
				final ObjectNode fo = fields.addObject();
				this.put(fo, "table", f, CatalogPaths.ProductField.TABLE_NAME);
				this.put(fo, "name", f, CatalogPaths.ProductField.NAME);
				this.put(fo, "type", f, CatalogPaths.ProductField.TYPE);
				if (Boolean.TRUE.equals(f.get(CatalogPaths.ProductField.KEY)) && this.visible(f, CatalogPaths.ProductField.KEY)) fo.put("key", true);
				this.put(fo, "businessName", f, CatalogPaths.ProductField.BUSINESS_NAME);
				final String term = this.text(f, CatalogPaths.ProductField.GLOSSARY_TERM);
				if (!term.isEmpty())
				{
					fo.put("glossaryTerm", term);
					fo.put("glossaryTermLabel", this.labelOf(CatalogPaths.GLOSSARY_TERM, term));
				}
				final String description = this.text(f, CatalogPaths.ProductField.DESCRIPTION);
				if (!description.isEmpty()) fo.put("description", CatalogMcpTools.cut(description, 300));
			}
		}
		return out;
	}

	/** How to use the product: the questions it answers, its limits, and whether the owner checked them. */
	void putUsage(final ObjectNode pOut, final Adaptation pProduct)
	{
		if (pProduct.getSchemaNode().getNode(CatalogPaths.DataProduct.USAGE_QUESTIONS) == null)
		{
			return;
		}
		final List<String> questions = this.list(pProduct, CatalogPaths.DataProduct.USAGE_QUESTIONS);
		final String limits = this.text(pProduct, CatalogPaths.DataProduct.USAGE_LIMITATIONS);
		if (questions.isEmpty() && limits.isEmpty())
		{
			return;
		}
		final ObjectNode usage = pOut.putObject("usage");
		if (!questions.isEmpty())
		{
			final ArrayNode q = usage.putArray("questionsItAnswers");
			for (final String x : questions) q.add(x);
		}
		if (!limits.isEmpty()) usage.put("limitations", limits);
		final String status = this.text(pProduct, CatalogPaths.DataProduct.USAGE_STATUS);
		usage.put("status", "APPROVED".equals(status) ? "approved by the owner" : "draft, not yet checked by the owner");
	}

	// ------------------------------------------------------------------ get_contract (ODCS v3)

	ObjectNode contracts(final JsonNode pArgs)
	{
		final String port = pArgs.path("port").asText("").trim();
		final String product = pArgs.path("product").asText("").trim();
		if (port.isEmpty() == product.isEmpty()) throw new IllegalArgumentException("Give either port or product.");
		if (!port.isEmpty())
		{
			return this.contract(this.findPort(port));
		}
		final Adaptation p = this.findProduct(product);
		final ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
		final ArrayNode list = out.putArray("contracts");
		for (final Adaptation o : this.rows(CatalogPaths.OUTPUT_PORT, "./dataProduct='" + p.getOccurrencePrimaryKey().format().replace("'", "''") + "'"))
		{
			list.add(this.contract(o));
		}
		return out;
	}

	Adaptation findPort(final String pWhat)
	{
		// audit D2-10: by key, then by code (case-insensitive), never a read of every port
		final Adaptation byKey = this.byKey(CatalogPaths.OUTPUT_PORT, pWhat);
		if (byKey != null) return byKey;
		final String byCode = "osd:is-equal-case-insensitive(" + CatalogPaths.OutputPort.CODE.format() + "," + SearchScope.quote(pWhat) + ")";
		for (final Adaptation o : this.rowsUpTo(CatalogPaths.OUTPUT_PORT, byCode, CatalogMcpTools.MAX_LOOKUP, new boolean[1]))
		{
			if (pWhat.equalsIgnoreCase(this.text(o, CatalogPaths.OutputPort.CODE)) || pWhat.equals(o.getOccurrencePrimaryKey().format())) return o;
		}
		throw new IllegalArgumentException("No output port \"" + pWhat + "\" you can see. describe_product lists the ports of a product.");
	}

	static String logicalType(final String pKind, final String pType)
	{
		final String k = (pKind == null || pKind.isEmpty() ? pType == null ? "" : pType : pKind).toUpperCase(Locale.ENGLISH);
		if (k.startsWith("INT") || k.startsWith("NUMBER(38,0)") || k.equals("BIGINT")) return "integer";
		if (k.startsWith("DEC") || k.startsWith("NUMBER") || k.startsWith("FLOAT") || k.startsWith("DOUBLE")) return "number";
		if (k.startsWith("BOOL")) return "boolean";
		if (k.startsWith("DATE") || k.startsWith("TIME")) return "date";
		if (k.startsWith("JSON") || k.startsWith("VARIANT") || k.startsWith("OBJECT")) return "object";
		if (k.startsWith("ARRAY")) return "array";
		return "string";
	}

	static String contractStatus(final String pPortStatus)
	{
		return pPortStatus == null || pPortStatus.isEmpty() ? "proposed" : pPortStatus.toLowerCase(Locale.ENGLISH);
	}

	static void custom(final ObjectNode pOut, final String pProperty, final Object pValue)
	{
		if (pValue == null || pValue instanceof String && ((String) pValue).isEmpty() || pValue instanceof List && ((List<?>) pValue).isEmpty()) return;
		final ArrayNode a = pOut.has("customProperties") ? (ArrayNode) pOut.get("customProperties") : pOut.putArray("customProperties");
		final ObjectNode o = a.addObject();
		o.put("property", pProperty);
		if (pValue instanceof List)
		{
			final ArrayNode v = o.putArray("value");
			for (final Object x : (List<?>) pValue) v.add(String.valueOf(x));
		}
		else if (pValue instanceof Number) o.put("value", ((Number) pValue).doubleValue());
		else o.put("value", String.valueOf(pValue));
	}

	/**
	 * The ODCS v3 contract of one output port: what the port publishes (its contract fields, else the columns of
	 * the product's tables for a native port), with the meaning of every field, the product's usage guidance,
	 * owner, SLA and target. Built from the catalog at each call: never stored.
	 */
	ObjectNode contract(final Adaptation pPort)
	{
		final Adaptation product = this.byKey(CatalogPaths.DATA_PRODUCT, this.text(pPort, CatalogPaths.OutputPort.DATA_PRODUCT));
		final ObjectNode c = CatalogMcpTools.MAPPER.createObjectNode();
		c.put("apiVersion", "v3.0.2");
		c.put("kind", "DataContract");
		c.put("id", this.text(pPort, CatalogPaths.OutputPort.CODE));
		final String portName = this.text(pPort, CatalogPaths.OutputPort.NAME);
		c.put("name", !portName.isEmpty() ? portName : product == null ? this.text(pPort, CatalogPaths.OutputPort.CODE) : this.text(product, CatalogPaths.DataProduct.NAME));
		final String version = this.text(pPort, CatalogPaths.OutputPort.CONTRACT_VERSION);
		c.put("version", version.isEmpty() ? "1" : version);
		c.put("status", CatalogMcpTools.contractStatus(this.text(pPort, CatalogPaths.OutputPort.STATUS)));
		if (product != null)
		{
			final String domain = this.text(product, CatalogPaths.DataProduct.DOMAIN);
			if (!domain.isEmpty()) c.put("domain", this.labelOf(CatalogPaths.DOMAIN, domain));
			c.put("dataProduct", this.text(product, CatalogPaths.DataProduct.CODE));
			final ObjectNode description = c.putObject("description");
			final String purpose = this.text(product, CatalogPaths.DataProduct.DESCRIPTION);
			if (!purpose.isEmpty()) description.put("purpose", purpose);
			if (product.getSchemaNode().getNode(CatalogPaths.DataProduct.USAGE_QUESTIONS) != null)
			{
				final List<String> questions = this.list(product, CatalogPaths.DataProduct.USAGE_QUESTIONS);
				if (!questions.isEmpty())
				{
					final StringBuilder sb = new StringBuilder("Questions this product answers:");
					for (final String q : questions) sb.append("\n- ").append(q);
					description.put("usage", sb.toString());
				}
				final String limits = this.text(product, CatalogPaths.DataProduct.USAGE_LIMITATIONS);
				if (!limits.isEmpty()) description.put("limitations", limits);
				CatalogMcpTools.custom(c, "usageGuidanceStatus", this.text(product, CatalogPaths.DataProduct.USAGE_STATUS));
			}
			final List<String> tags = this.list(product, CatalogPaths.DataProduct.TAGS);
			if (!tags.isEmpty())
			{
				final ArrayNode t = c.putArray("tags");
				for (final String x : tags) t.add(x);
			}
			final ArrayNode team = c.putArray("team");
			for (final Object[] member : new Object[][] { { CatalogPaths.DataProduct.OWNER, "owner" }, { CatalogPaths.DataProduct.TECHNICAL_EXPERT, "technical expert" } })
			{
				final String person = this.text(product, (Path) member[0]);
				if (person.isEmpty()) continue;
				final ObjectNode m = team.addObject();
				m.put("username", this.labelOf(CatalogPaths.PERSON, person));
				m.put("role", (String) member[1]);
			}
			if (team.size() == 0) c.remove("team");
		}
		// where it is published
		final String kind = this.text(pPort, CatalogPaths.OutputPort.KIND);
		final ArrayNode servers = c.putArray("servers");
		final ObjectNode server = servers.addObject();
		if ("NATIVE".equals(kind))
		{
			server.put("server", "on-ebx");
			server.put("type", "custom");
			server.put("description", "Read in place in ON EBX (the golden records), through its UI, REST or MCP.");
		}
		else
		{
			final String target = this.text(pPort, CatalogPaths.OutputPort.TARGET_SOURCE);
			final Adaptation source = this.byKey(CatalogPaths.SOURCE, target);
			server.put("server", target.isEmpty() ? "target" : target);
			final String platform = source == null ? "" : this.text(source, CatalogPaths.Source.PLATFORM).toLowerCase(Locale.ENGLISH);
			server.put("type", platform.isEmpty() || "other".equals(platform) ? "custom" : platform);
			// the account and warehouse of the target connector (ebx-connectors, read as data; secrets are never read)
			final String connector = source == null ? "" : this.text(source, CatalogPaths.Source.CONNECTOR);
			for (final String key : new String[] { "account", "warehouse" })
			{
				final String value = CatalogMcpTools.connectorProperty(this.data.getHome().getRepository(), this.session, connector, key);
				if (value != null && !value.isEmpty()) server.put(key, value);
			}
			final String schema = this.text(pPort, CatalogPaths.OutputPort.TARGET_SCHEMA);
			final int dot = schema.indexOf('.');
			if (dot > 0)
			{
				server.put("database", schema.substring(0, dot));
				server.put("schema", schema.substring(dot + 1));
			}
			else if (!schema.isEmpty()) server.put("schema", schema);
		}
		// what it publishes: the contract fields of the last publication, else the product's tables
		final ArrayNode schema = c.putArray("schema");
		final List<Adaptation> fields = this.rows(CatalogPaths.PRODUCT_FIELD, "./outputPort='" + pPort.getOccurrencePrimaryKey().format().replace("'", "''") + "'"
			+ (version.isEmpty() ? "" : " and ./contractVersion='" + version.replace("'", "''") + "'"));
		if (!fields.isEmpty())
		{
			Collections.sort(fields, new Comparator<Adaptation>()
			{
				@Override
				public int compare(final Adaptation pA, final Adaptation pB)
				{
					final Object a = CatalogMcpTools.this.visible(pA, CatalogPaths.ProductField.POSITION) ? pA.get(CatalogPaths.ProductField.POSITION) : null, b = CatalogMcpTools.this.visible(pB, CatalogPaths.ProductField.POSITION) ? pB.get(CatalogPaths.ProductField.POSITION) : null; // a hidden position does not order the list
					return (a instanceof Number ? ((Number) a).intValue() : 0) - (b instanceof Number ? ((Number) b).intValue() : 0);
				}
			});
			final Map<String, ObjectNode> tables = new LinkedHashMap<String, ObjectNode>();
			for (final Adaptation f : fields)
			{
				final String table = this.text(f, CatalogPaths.ProductField.TABLE_NAME);
				ObjectNode t = tables.get(table);
				if (t == null)
				{
					t = schema.addObject();
					t.put("name", table);
					t.put("physicalName", table);
					t.put("logicalType", "object");
					t.put("physicalType", "table");
					CatalogMcpTools.custom(t, "sourceTable", this.text(f, CatalogPaths.ProductField.SOURCE_TABLE));
					t.putArray("properties");
					tables.put(table, t);
				}
				final ObjectNode p = ((ArrayNode) t.get("properties")).addObject();
				final String name = this.text(f, CatalogPaths.ProductField.NAME);
				p.put("name", name);
				p.put("physicalName", name);
				p.put("logicalType", CatalogMcpTools.logicalType(this.text(f, CatalogPaths.ProductField.KIND), this.text(f, CatalogPaths.ProductField.TYPE)));
				this.put(p, "physicalType", f, CatalogPaths.ProductField.TYPE);
				if (Boolean.TRUE.equals(f.get(CatalogPaths.ProductField.KEY)) && this.visible(f, CatalogPaths.ProductField.KEY)) p.put("primaryKey", true);
				final Adaptation column = this.byKey(CatalogPaths.COLUMN, this.text(f, CatalogPaths.ProductField.SOURCE_COLUMN));
				String term = this.text(f, CatalogPaths.ProductField.GLOSSARY_TERM);
				if (term.isEmpty() && column != null) term = this.text(column, CatalogPaths.Column.GLOSSARY_TERM);
				this.meaning(p, this.text(f, CatalogPaths.ProductField.BUSINESS_NAME), this.text(f, CatalogPaths.ProductField.DESCRIPTION), term, column);
				CatalogMcpTools.custom(p, "sourcePath", this.text(f, CatalogPaths.ProductField.SOURCE_PATH));
			}
		}
		else if (product != null)
		{
			for (final String assetId : this.list(product, CatalogPaths.DataProduct.ASSETS))
			{
				final Adaptation asset = this.byKey(CatalogPaths.ASSET, assetId);
				if (asset == null) continue;
				final ObjectNode t = schema.addObject();
				t.put("name", this.text(asset, CatalogPaths.Asset.QUALIFIED_NAME));
				t.put("logicalType", "object");
				t.put("physicalType", "table");
				this.put(t, "businessName", asset, CatalogPaths.Asset.BUSINESS_NAME);
				this.put(t, "description", asset, CatalogPaths.Asset.DESCRIPTION);
				final ArrayNode props = t.putArray("properties");
				final boolean[] columnsCut = new boolean[1];
				final List<Adaptation> columns = this.rowsUpTo(CatalogPaths.COLUMN, "./asset='" + assetId.replace("'", "''") + "'", CatalogMcpTools.MAX_COLUMNS_PER_ASSET, columnsCut);
				if (columnsCut[0]) t.put("truncated", true);
				Collections.sort(columns, new Comparator<Adaptation>()
				{
					@Override
					public int compare(final Adaptation pA, final Adaptation pB)
					{
						final Object x = CatalogMcpTools.this.visible(pA, CatalogPaths.Column.POSITION) ? pA.get(CatalogPaths.Column.POSITION) : null, y = CatalogMcpTools.this.visible(pB, CatalogPaths.Column.POSITION) ? pB.get(CatalogPaths.Column.POSITION) : null; // a hidden position does not order the list
						return (x instanceof Number ? ((Number) x).intValue() : 0) - (y instanceof Number ? ((Number) y).intValue() : 0);
					}
				});
				for (final Adaptation col : columns)
				{
					final String status = this.text(col, CatalogPaths.Column.STATUS);
					if (!status.isEmpty() && !"ACTIVE".equals(status)) continue;
					final ObjectNode p = props.addObject();
					p.put("name", this.text(col, CatalogPaths.Column.NAME));
					p.put("logicalType", CatalogMcpTools.logicalType(this.text(col, CatalogPaths.Column.DATA_TYPE), null));
					this.put(p, "physicalType", col, CatalogPaths.Column.NATIVE_TYPE);
					if (Boolean.TRUE.equals(col.get(CatalogPaths.Column.PRIMARY_KEY)) && this.visible(col, CatalogPaths.Column.PRIMARY_KEY)) p.put("primaryKey", true);
					this.meaning(p, this.text(col, CatalogPaths.Column.BUSINESS_NAME), this.text(col, CatalogPaths.Column.DESCRIPTION),
						this.text(col, CatalogPaths.Column.GLOSSARY_TERM), col);
				}
			}
		}
		// service levels
		final ArrayNode sla = c.putArray("slaProperties");
		final Object lag = this.visible(pPort, CatalogPaths.OutputPort.MAX_LAG_MINUTES) ? pPort.get(CatalogPaths.OutputPort.MAX_LAG_MINUTES) : null;
		if (lag instanceof Number)
		{
			final ObjectNode l = sla.addObject();
			l.put("property", "latency");
			l.put("value", ((Number) lag).intValue());
			l.put("unit", "m");
		}
		if (product != null && !this.text(product, CatalogPaths.DataProduct.REFRESH_FREQUENCY).isEmpty())
		{
			final ObjectNode f = sla.addObject();
			f.put("property", "frequency");
			f.put("value", this.text(product, CatalogPaths.DataProduct.REFRESH_FREQUENCY));
		}
		if (sla.size() == 0) c.remove("slaProperties");
		CatalogMcpTools.custom(c, "accessMode", this.text(pPort, CatalogPaths.OutputPort.ACCESS_MODE));
		CatalogMcpTools.custom(c, "lastPublishedAt", this.text(pPort, CatalogPaths.OutputPort.LAST_PUBLISHED_AT));
		CatalogMcpTools.custom(c, "freshness", this.text(pPort, CatalogPaths.OutputPort.FRESHNESS));
		CatalogMcpTools.custom(c, "generatedBy", "ON EBX data catalog, from the catalog at the time of the request");
		return c;
	}

	/** One plain (non-secret) property of a connector of ebx-connectors, or null (module absent, connector or property unknown). */
	static String connectorProperty(final Repository pRepository, final String pConnector, final String pKey)
	{
		return CatalogMcpTools.connectorProperty(pRepository, null, pConnector, pKey);
	}

	/** Same, read under the caller's session (rule of 2026-10-14): a property row or value EBX hides from them is not given. */
	static String connectorProperty(final Repository pRepository, final Session pSession, final String pConnector, final String pKey)
	{
		if (pConnector == null || pConnector.isEmpty())
		{
			return null;
		}
		// audit D-18: the properties of a connector, named and checked in ConnectorsContract
		final Adaptation connectors = com.on.ebx.catalog.ebx.ConnectorsContract.dataset(pRepository, com.on.ebx.catalog.ebx.ConnectorsContract.Feature.CONNECTOR_PROPERTIES);
		if (connectors == null)
		{
			return null;
		}
		final Request request = connectors.getTable(com.on.ebx.catalog.ebx.ConnectorsContract.ConnectorProperty.TABLE).createRequest();
		if (pSession != null) request.setSession(pSession);
		request.setXPathFilter(com.on.ebx.catalog.ebx.ConnectorsContract.ConnectorProperty.CONNECTOR.format() + "='" + pConnector.replace("'", "''") + "' and "
			+ com.on.ebx.catalog.ebx.ConnectorsContract.ConnectorProperty.KEY.format() + "='" + pKey.replace("'", "''") + "'");
		final RequestResult rows;
		try
		{
			rows = request.execute();
		}
		catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
		{
			return null;
		}
		try
		{
			final Adaptation row = rows.nextAdaptation();
			final boolean shown = row != null && (pSession == null || !com.on.ebx.catalog.ebx.FieldAccess.of(pSession).hidden(row, com.on.ebx.catalog.ebx.ConnectorsContract.ConnectorProperty.VALUE));
			final Object value = shown ? row.get(com.on.ebx.catalog.ebx.ConnectorsContract.ConnectorProperty.VALUE) : null;
			return value == null ? null : String.valueOf(value).trim();
		}
		finally
		{
			rows.close();
		}
	}

	/** A field's meaning in ODCS terms: business name, description (else the term's definition), classification, tags, glossary term and synonyms. */
	void meaning(final ObjectNode pOut, final String pBusinessName, final String pDescription, final String pTerm, final Adaptation pColumn)
	{
		final Adaptation term = pTerm == null || pTerm.isEmpty() ? null : this.byKey(CatalogPaths.GLOSSARY_TERM, pTerm);
		String business = pBusinessName;
		if (business.isEmpty() && pColumn != null) business = this.text(pColumn, CatalogPaths.Column.BUSINESS_NAME);
		if (business.isEmpty() && term != null) business = this.text(term, CatalogPaths.GlossaryTerm.LABEL);
		if (!business.isEmpty()) pOut.put("businessName", business);
		final String definition = term == null ? "" : this.text(term, CatalogPaths.GlossaryTerm.DEFINITION);
		final String description = !pDescription.isEmpty() ? pDescription : definition;
		if (!description.isEmpty()) pOut.put("description", description);
		if (pColumn != null)
		{
			this.put(pOut, "classification", pColumn, CatalogPaths.Column.SENSITIVITY);
			this.putList(pOut, "tags", pColumn, CatalogPaths.Column.TAGS);
		}
		if (term != null)
		{
			CatalogMcpTools.custom(pOut, "glossaryTerm", this.text(term, CatalogPaths.GlossaryTerm.CODE) + " (" + this.text(term, CatalogPaths.GlossaryTerm.LABEL) + ")");
			if (!definition.isEmpty() && !definition.equals(description)) CatalogMcpTools.custom(pOut, "glossaryDefinition", definition);
			CatalogMcpTools.custom(pOut, "synonyms", this.list(term, CatalogPaths.GlossaryTerm.SYNONYMS));
		}
	}

	// ------------------------------------------------------------------ describe_asset

	ObjectNode describeAsset(final JsonNode pArgs)
	{
		final Adaptation a = this.findAsset(pArgs.path("asset").asText(""));
		final ObjectNode out = this.assetSummary(a, CatalogMcpTools.MAPPER.createObjectNode());
		this.put(out, "description", a, CatalogPaths.Asset.DESCRIPTION);
		this.putRef(out, "domain", a, CatalogPaths.Asset.DOMAIN, CatalogPaths.DOMAIN);
		final String concept = this.text(a, CatalogPaths.Asset.CONCEPT);
		if (!concept.isEmpty()) this.conceptNode(concept, out.putObject("concept"), false);
		this.putRef(out, "owner", a, CatalogPaths.Asset.OWNER, CatalogPaths.PERSON);
		this.putRef(out, "steward", a, CatalogPaths.Asset.STEWARD, CatalogPaths.PERSON);
		this.putRef(out, "technicalExpert", a, CatalogPaths.Asset.TECHNICAL_EXPERT, CatalogPaths.PERSON);
		this.put(out, "sensitivity", a, CatalogPaths.Asset.SENSITIVITY);
		this.putList(out, "tags", a, CatalogPaths.Asset.TAGS);
		this.putNumber(out, "trustScore", a, CatalogPaths.Asset.TRUST_SCORE);
		this.putNumber(out, "rowCount", a, CatalogPaths.Asset.ROW_COUNT);
		this.put(out, "refreshFrequency", a, CatalogPaths.Asset.REFRESH_FREQUENCY);
		this.put(out, "lastRefreshedAt", a, CatalogPaths.Asset.LAST_REFRESHED_AT);
		this.put(out, "status", a, CatalogPaths.Asset.STATUS);
		final String id = a.getOccurrencePrimaryKey().format();
		final ArrayNode products = out.putArray("dataProducts");
		// audit D2-10: the products that hold the asset, by the foreign key, not every product read and filtered here
		final boolean[] productsCut = new boolean[1];
		for (final Adaptation p : this.rowsUpTo(CatalogPaths.DATA_PRODUCT, "./assets=" + SearchScope.quote(id), CatalogMcpTools.MAX_LOOKUP, productsCut))
		{
			if (this.list(p, CatalogPaths.DataProduct.ASSETS).contains(id))
			{
				final ObjectNode o = products.addObject();
				this.put(o, "code", p, CatalogPaths.DataProduct.CODE);
				this.put(o, "name", p, CatalogPaths.DataProduct.NAME);
			}
		}
		if (productsCut[0]) CatalogMcpTools.truncated(out, "dataProducts lists the first " + CatalogMcpTools.MAX_LOOKUP + " products that hold this table.");
		if (pArgs.path("columns").asBoolean(true))
		{
			final boolean[] columnsCut = new boolean[1];
			final List<Adaptation> columns = this.rowsUpTo(CatalogPaths.COLUMN, "./asset='" + id.replace("'", "''") + "'", CatalogMcpTools.MAX_COLUMNS_PER_ASSET, columnsCut);
			if (columnsCut[0]) CatalogMcpTools.truncated(out, "columns lists the first " + CatalogMcpTools.MAX_COLUMNS_PER_ASSET + " columns of this table.");
			Collections.sort(columns, new Comparator<Adaptation>()
			{
				@Override
				public int compare(final Adaptation pA, final Adaptation pB)
				{
					final Object x = CatalogMcpTools.this.visible(pA, CatalogPaths.Column.POSITION) ? pA.get(CatalogPaths.Column.POSITION) : null, y = CatalogMcpTools.this.visible(pB, CatalogPaths.Column.POSITION) ? pB.get(CatalogPaths.Column.POSITION) : null; // a hidden position does not order the list
					return (x instanceof Number ? ((Number) x).intValue() : 0) - (y instanceof Number ? ((Number) y).intValue() : 0);
				}
			});
			final ArrayNode cols = out.putArray("columns");
			for (final Adaptation c : columns)
			{
				final String status = this.text(c, CatalogPaths.Column.STATUS);
				if (!status.isEmpty() && !"ACTIVE".equals(status)) continue;
				final ObjectNode o = this.columnSummary(c, cols.addObject());
				final String description = this.text(c, CatalogPaths.Column.DESCRIPTION);
				if (!description.isEmpty()) o.put("description", CatalogMcpTools.cut(description, 300));
				if (Boolean.TRUE.equals(c.get(CatalogPaths.Column.PRIMARY_KEY)) && this.visible(c, CatalogPaths.Column.PRIMARY_KEY)) o.put("primaryKey", true);
				this.putNumber(o, "nullRate", c, CatalogPaths.Column.LAST_NULL_RATE);
				this.putNumber(o, "distinctCount", c, CatalogPaths.Column.LAST_DISTINCT_COUNT);
				if (Boolean.TRUE.equals(c.get(CatalogPaths.Column.DRIFT_FLAG)) && this.visible(c, CatalogPaths.Column.DRIFT_FLAG))
				{
					o.put("drift", this.text(c, CatalogPaths.Column.DRIFT_REASON).isEmpty() ? "yes" : this.text(c, CatalogPaths.Column.DRIFT_REASON));
				}
			}
		}
		return out;
	}

	// ------------------------------------------------------------------ explain_term

	ObjectNode explainTerm(final JsonNode pArgs)
	{
		final String what = pArgs.path("term").asText("").trim();
		final int limit = Math.max(1, Math.min(100, pArgs.path("limit").asInt(25)));
		final List<Adaptation> found = this.findTerms(what);
		if (found.isEmpty())
		{
			throw new IllegalArgumentException("No glossary term is called \"" + what + "\" (code, label or synonym). Use " + CatalogMcpTools.T_SEARCH + " with kinds=term.");
		}
		if (found.size() > 1)
		{
			final ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
			out.put("ambiguous", "Several terms answer to \"" + what + "\": call again with a code.");
			final ArrayNode a = out.putArray("candidates");
			for (final Adaptation t : found)
			{
				final ObjectNode o = a.addObject();
				this.put(o, "code", t, CatalogPaths.GlossaryTerm.CODE);
				this.put(o, "label", t, CatalogPaths.GlossaryTerm.LABEL);
				o.put("definition", CatalogMcpTools.cut(this.text(t, CatalogPaths.GlossaryTerm.DEFINITION), 200));
			}
			return out;
		}
		final Adaptation t = found.get(0);
		final String code = t.getOccurrencePrimaryKey().format();
		final ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
		this.put(out, "code", t, CatalogPaths.GlossaryTerm.CODE);
		this.put(out, "label", t, CatalogPaths.GlossaryTerm.LABEL);
		this.put(out, "definition", t, CatalogPaths.GlossaryTerm.DEFINITION);
		this.putList(out, "synonyms", t, CatalogPaths.GlossaryTerm.SYNONYMS);
		this.putRef(out, "domain", t, CatalogPaths.GlossaryTerm.DOMAIN, CatalogPaths.DOMAIN);
		this.putRef(out, "owner", t, Path.parse("./owner"), CatalogPaths.PERSON);
		this.put(out, "status", t, CatalogPaths.GlossaryTerm.STATUS);
		final ArrayNode related = out.putArray("relatedTerms");
		for (final String r : this.list(t, Path.parse("./relatedTerms")))
		{
			related.add(this.labelOf(CatalogPaths.GLOSSARY_TERM, r) + " (" + r + ")");
		}
		if (t.getSchemaNode().getNode(CatalogPaths.GlossaryTerm.TAGS) != null) this.putList(out, "carriedTags", t, CatalogPaths.GlossaryTerm.TAGS);
		final String concept = this.text(t, CatalogPaths.GlossaryTerm.CONCEPT);
		if (!concept.isEmpty()) this.conceptNode(concept, out.putObject("concept"), true);
		// audit D2-10: the engine counts the columns of the term; at most TERM_COLUMN_SCAN of them are read (to list `limit` and to find the products)
		final String termFilter = "./glossaryTerm='" + code.replace("'", "''") + "'";
		final long columnTotal = this.countWhere(CatalogPaths.COLUMN, termFilter);
		final boolean[] scanCut = new boolean[1];
		final List<Adaptation> columns = this.rowsUpTo(CatalogPaths.COLUMN, termFilter, CatalogMcpTools.TERM_COLUMN_SCAN, scanCut);
		out.put("columnCount", columnTotal >= 0 ? columnTotal : columns.size());
		if (columnTotal > limit || scanCut[0]) CatalogMcpTools.truncated(out, "columns lists " + limit + " of " + (columnTotal >= 0 ? String.valueOf(columnTotal) : "more than " + columns.size())
			+ " columns" + (scanCut[0] ? "; the products below are found from the first " + CatalogMcpTools.TERM_COLUMN_SCAN + " only" : "") + ".");
		final ArrayNode cols = out.putArray("columns");
		final Map<String, String> assetNames = new HashMap<String, String>();
		final Set<String> assetIds = new HashSet<String>();
		for (final Adaptation c : columns)
		{
			final String assetId = this.text(c, CatalogPaths.Column.ASSET);
			assetIds.add(assetId);
			if (cols.size() >= limit) continue;
			if (!assetNames.containsKey(assetId))
			{
				final Adaptation a = this.byKey(CatalogPaths.ASSET, assetId);
				assetNames.put(assetId, a == null ? assetId : this.text(a, CatalogPaths.Asset.QUALIFIED_NAME));
			}
			final ObjectNode o = cols.addObject();
			o.put("asset", assetNames.get(assetId));
			o.put("assetId", assetId);
			this.put(o, "column", c, CatalogPaths.Column.NAME);
			this.put(o, "businessName", c, CatalogPaths.Column.BUSINESS_NAME);
		}
		// the products that carry the term: through a contract field, or through a member table holding it
		final ArrayNode products = out.putArray("dataProducts");
		final Set<String> productCodes = new LinkedHashSet<String>();
		final boolean[] fieldsCut = new boolean[1];
		for (final Adaptation f : this.rowsUpTo(CatalogPaths.PRODUCT_FIELD, termFilter, CatalogMcpTools.MAX_LOOKUP, fieldsCut))
		{
			final Adaptation port = this.byKey(CatalogPaths.OUTPUT_PORT, this.text(f, CatalogPaths.ProductField.OUTPUT_PORT));
			if (port != null) productCodes.add(this.text(port, CatalogPaths.OutputPort.DATA_PRODUCT));
		}
		final boolean[] membersCut = new boolean[1];
		for (final String memberFilter : CatalogMcpTools.anyOfChunks(CatalogPaths.DataProduct.ASSETS, assetIds))
		{
			for (final Adaptation p : this.rowsUpTo(CatalogPaths.DATA_PRODUCT, memberFilter, CatalogMcpTools.MAX_LOOKUP, membersCut))
			{
				productCodes.add(p.getOccurrencePrimaryKey().format());
			}
		}
		if (fieldsCut[0] || membersCut[0]) CatalogMcpTools.truncated(out, "dataProducts lists the products found within the first " + CatalogMcpTools.MAX_LOOKUP + " rows of each lookup.");
		for (final String pc : productCodes)
		{
			final Adaptation p = this.byKey(CatalogPaths.DATA_PRODUCT, pc);
			if (p == null) continue;
			final ObjectNode o = products.addObject();
			this.put(o, "code", p, CatalogPaths.DataProduct.CODE);
			this.put(o, "name", p, CatalogPaths.DataProduct.NAME);
		}
		return out;
	}

	// ------------------------------------------------------------------ get_lineage

	ObjectNode lineage(final JsonNode pArgs)
	{
		final Adaptation asset = this.findAsset(pArgs.path("asset").asText(""));
		final String direction = pArgs.path("direction").asText("both").trim().toLowerCase(Locale.ENGLISH);
		final int depth = Math.max(1, Math.min(5, pArgs.path("depth").asInt(2)));
		Adaptation column = null;
		final String columnName = pArgs.path("column").asText("").trim();
		if (!columnName.isEmpty())
		{
			for (final Adaptation c : this.rowsUpTo(CatalogPaths.COLUMN, "./asset='" + asset.getOccurrencePrimaryKey().format().replace("'", "''") + "'", CatalogMcpTools.MAX_COLUMNS_PER_ASSET, new boolean[1]))
			{
				if (CatalogMcpTools.norm(columnName).equals(CatalogMcpTools.norm(this.text(c, CatalogPaths.Column.NAME)))) column = c;
			}
			if (column == null) throw new IllegalArgumentException("Table " + this.text(asset, CatalogPaths.Asset.QUALIFIED_NAME) + " has no column \"" + columnName + "\" you can see.");
		}
		final boolean columnLevel = column != null;
		final ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
		out.put("asset", this.text(asset, CatalogPaths.Asset.QUALIFIED_NAME));
		if (columnLevel) out.put("column", this.text(column, CatalogPaths.Column.NAME));
		out.put("depth", depth);
		final Path from = columnLevel ? CatalogPaths.LineageEdge.FROM_COLUMN : CatalogPaths.LineageEdge.FROM_ASSET;
		final Path to = columnLevel ? CatalogPaths.LineageEdge.TO_COLUMN : CatalogPaths.LineageEdge.TO_ASSET;
		final String start = (columnLevel ? column : asset).getOccurrencePrimaryKey().format();
		// audit D-05: the active edges are read hop by hop, those that leave the nodes reached, never the whole table
		final boolean[] cut = new boolean[1];
		if (!"downstream".equals(direction)) out.set("upstream", this.walk(this.edgesFrom(to, cut), start, to, from, depth, columnLevel, cut));
		if (!"upstream".equals(direction)) out.set("downstream", this.walk(this.edgesFrom(from, cut), start, from, to, depth, columnLevel, cut));
		if (cut[0])
		{
			out.put("complete", false);
			out.put("note", "This table is very connected: the lineage is cut (at most " + SearchScope.MAX_EDGES_PER_HOP + " links and " + SearchScope.MAX_FRONTIER + " nodes per hop, 200 links in all). Ask for a smaller depth or a column.");
		}
		return out;
	}

	/** The active edges whose {@code pNear} end is one of the nodes given: one request per {@link SearchScope#EDGE_CHUNK} nodes. */
	interface EdgeSource
	{
		List<Adaptation> near(Set<String> pNodes);
	}

	EdgeSource edgesFrom(final Path pNear, final boolean[] pCut)
	{
		return new EdgeSource()
		{
			@Override
			public List<Adaptation> near(final Set<String> pNodes)
			{
				final List<Adaptation> out = new ArrayList<Adaptation>();
				final List<String> nodes = new ArrayList<String>(pNodes);
				if (nodes.size() > SearchScope.MAX_FRONTIER)
				{
					pCut[0] = true;
					nodes.subList(SearchScope.MAX_FRONTIER, nodes.size()).clear();
				}
				for (final List<String> chunk : SearchScope.chunks(nodes, SearchScope.EDGE_CHUNK))
				{
					final String in = SearchScope.anyOf(pNear, chunk, SearchScope.EDGE_CHUNK);
					if (in == null) continue;
					out.addAll(CatalogMcpTools.this.rowsUpTo(CatalogPaths.LINEAGE_EDGE, in + " and not(./active=false)", SearchScope.MAX_EDGES_PER_HOP, pCut));
				}
				return out;
			}
		};
	}

	/** Breadth-first over the edges: from the nodes reached, follow {@code pNear} to {@code pFar}. */
	ArrayNode walk(final EdgeSource pEdges, final String pStart, final Path pNear, final Path pFar, final int pDepth, final boolean pColumns, final boolean[] pCut)
	{
		final ArrayNode out = CatalogMcpTools.MAPPER.createArrayNode();
		Set<String> frontier = new HashSet<String>(Collections.singleton(pStart));
		final Set<String> seen = new HashSet<String>(frontier);
		final Set<String> edgesDone = new HashSet<String>();
		for (int hop = 1; hop <= pDepth && !frontier.isEmpty() && out.size() < 200; hop++)
		{
			final Set<String> next = new HashSet<String>();
			for (final Adaptation e : pEdges.near(frontier))
			{
				final String near = this.text(e, pNear), far = this.text(e, pFar);
				if (near.isEmpty() || far.isEmpty() || !frontier.contains(near) || !edgesDone.add(e.getOccurrencePrimaryKey().format())) continue;
				final ObjectNode o = out.addObject();
				o.put("hop", hop);
				o.put("from", this.nodeName(e, true, pColumns));
				o.put("to", this.nodeName(e, false, pColumns));
				this.put(o, "transformationType", e, CatalogPaths.LineageEdge.TRANSFORMATION_TYPE);
				final String transformation = this.text(e, CatalogPaths.LineageEdge.TRANSFORMATION);
				if (!transformation.isEmpty()) o.put("transformation", CatalogMcpTools.cut(transformation, 300));
				final String job = this.text(e, CatalogPaths.LineageEdge.JOB);
				if (!job.isEmpty()) o.put("job", this.labelOf(CatalogPaths.JOB, job));
				this.put(o, "origin", e, CatalogPaths.LineageEdge.ORIGIN);
				if (seen.add(far)) next.add(far);
			}
			frontier = next;
		}
		if (out.size() >= 200 && !frontier.isEmpty()) pCut[0] = true;
		return out;
	}

	final Map<String, String> names = new HashMap<String, String>();

	/** {@code SALES.ORDERS} or {@code SALES.ORDERS.AMOUNT}. */
	String nodeName(final Adaptation pEdge, final boolean pFrom, final boolean pColumns)
	{
		final String assetId = this.text(pEdge, pFrom ? CatalogPaths.LineageEdge.FROM_ASSET : CatalogPaths.LineageEdge.TO_ASSET);
		String name = this.names.get("A" + assetId);
		if (name == null)
		{
			final Adaptation a = this.byKey(CatalogPaths.ASSET, assetId);
			name = a == null ? "asset " + assetId : this.text(a, CatalogPaths.Asset.QUALIFIED_NAME);
			this.names.put("A" + assetId, name);
		}
		final String columnId = this.text(pEdge, pFrom ? CatalogPaths.LineageEdge.FROM_COLUMN : CatalogPaths.LineageEdge.TO_COLUMN);
		if (!pColumns && columnId.isEmpty() || columnId.isEmpty()) return name;
		final Adaptation c = this.byKey(CatalogPaths.COLUMN, columnId);
		return c == null ? name : name + "." + this.text(c, CatalogPaths.Column.NAME);
	}

	// ------------------------------------------------------------------ check_freshness

	ObjectNode freshness(final JsonNode pArgs)
	{
		final String product = pArgs.path("product").asText("").trim();
		final String assetArg = pArgs.path("asset").asText("").trim();
		if (product.isEmpty() == assetArg.isEmpty()) throw new IllegalArgumentException("Give either product or asset.");
		final ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
		final Set<String> assetIds = new LinkedHashSet<String>();
		final Set<String> portIds = new LinkedHashSet<String>();
		if (!product.isEmpty())
		{
			final Adaptation p = this.findProduct(product);
			this.put(out, "product", p, CatalogPaths.DataProduct.CODE);
			this.put(out, "refreshFrequency", p, CatalogPaths.DataProduct.REFRESH_FREQUENCY);
			this.put(out, "sla", p, CatalogPaths.DataProduct.SLA_DESCRIPTION);
			this.put(out, "lastRefreshedAt", p, CatalogPaths.DataProduct.LAST_REFRESHED_AT);
			this.putNumber(out, "trustScore", p, CatalogPaths.DataProduct.TRUST_SCORE);
			assetIds.addAll(this.list(p, CatalogPaths.DataProduct.ASSETS));
			final ArrayNode ports = out.putArray("outputPorts");
			for (final Adaptation port : this.rows(CatalogPaths.OUTPUT_PORT, "./dataProduct='" + p.getOccurrencePrimaryKey().format().replace("'", "''") + "'"))
			{
				portIds.add(port.getOccurrencePrimaryKey().format());
				final ObjectNode o = ports.addObject();
				this.put(o, "code", port, CatalogPaths.OutputPort.CODE);
				this.put(o, "freshness", port, CatalogPaths.OutputPort.FRESHNESS);
				this.put(o, "lastPublishedAt", port, CatalogPaths.OutputPort.LAST_PUBLISHED_AT);
				this.put(o, "lastStatus", port, CatalogPaths.OutputPort.LAST_STATUS);
				this.putNumber(o, "maxLagMinutes", port, CatalogPaths.OutputPort.MAX_LAG_MINUTES);
				this.putNumber(o, "rowsPublished", port, CatalogPaths.OutputPort.ROWS_PUBLISHED);
			}
		}
		else
		{
			final Adaptation a = this.findAsset(assetArg);
			assetIds.add(a.getOccurrencePrimaryKey().format());
		}
		final ArrayNode tables = out.putArray("tables");
		final List<String> lateTables = new ArrayList<String>();
		for (final String id : assetIds)
		{
			if (tables.size() >= CatalogMcpTools.MAX_TABLES)
			{
				CatalogMcpTools.truncated(out, "tables lists the first " + CatalogMcpTools.MAX_TABLES + " tables of the product.");
				break;
			}
			final Adaptation a = this.byKey(CatalogPaths.ASSET, id);
			if (a == null) continue;
			final ObjectNode o = tables.addObject();
			this.put(o, "qualifiedName", a, CatalogPaths.Asset.QUALIFIED_NAME);
			this.put(o, "lastRefreshedAt", a, CatalogPaths.Asset.LAST_REFRESHED_AT);
			this.put(o, "refreshFrequency", a, CatalogPaths.Asset.REFRESH_FREQUENCY);
			this.put(o, "sla", a, CatalogPaths.Asset.SLA_DESCRIPTION);
			this.putNumber(o, "trustScore", a, CatalogPaths.Asset.TRUST_SCORE);
			this.put(o, "lastScanned", a, CatalogPaths.Asset.LAST_SEEN);
			// 2026-10-01: the table's own freshness against its announced frequency (a port can be on time
			// while it republishes a table that stopped refreshing two weeks ago)
			final Object last = this.visible(a, CatalogPaths.Asset.LAST_REFRESHED_AT) ? a.get(CatalogPaths.Asset.LAST_REFRESHED_AT) : null;
			final String table = CatalogMcpTools.tableFreshness(this.text(a, CatalogPaths.Asset.REFRESH_FREQUENCY), last instanceof Date ? (Date) last : null, new Date());
			o.put("freshness", table);
			if (table.startsWith("LATE")) lateTables.add(this.text(a, CatalogPaths.Asset.QUALIFIED_NAME));
		}
		final ArrayNode alerts = out.putArray("openAlerts");
		// data health only: an access request waiting for a decision is not a freshness or quality signal
		// audit D2-10: the engine selects the alerts of these tables and ports (ids in chunks); never every open alert read and filtered here
		final Set<String> seenAlerts = new HashSet<String>();
		final List<Adaptation> openAlerts = new ArrayList<Adaptation>();
		for (final String alertFilter : CatalogMcpTools.freshnessAlertFilters(assetIds, portIds))
		{
			final boolean[] alertsCut = new boolean[1];
			for (final Adaptation al : this.rowsUpTo(CatalogPaths.ALERT, alertFilter, CatalogMcpTools.MAX_ALERTS, alertsCut))
			{
				if (seenAlerts.add(al.getOccurrencePrimaryKey().format())) openAlerts.add(al);
			}
			if (alertsCut[0]) CatalogMcpTools.truncated(out, "openAlerts lists at most " + CatalogMcpTools.MAX_ALERTS + " alerts per group of tables or ports; more are open.");
		}
		for (final Adaptation al : openAlerts)
		{
			final ObjectNode o = alerts.addObject();
			this.put(o, "kind", al, CatalogPaths.Alert.KIND);
			this.put(o, "severity", al, CatalogPaths.Alert.SEVERITY);
			// L7b (D2-12): a coded title is rendered in the caller's language
			final String alertTitle = com.on.ebx.catalog.ebx.CatalogAlerts.render(this.text(al, CatalogPaths.Alert.TITLE), this.locale);
			if (!alertTitle.isEmpty()) o.put("title", alertTitle);
			this.put(o, "createdAt", al, CatalogPaths.Alert.CREATED_AT);
			this.put(o, "status", al, CatalogPaths.Alert.STATUS);
		}
		// one sentence an agent can repeat without recomputing anything
		final StringBuilder verdict = new StringBuilder();
		if (!lateTables.isEmpty())
		{
			verdict.append(lateTables.size()).append(" table(s) late against their announced refresh frequency (").append(String.join(", ", lateTables)).append(")");
			boolean portOnTime = false;
			if (out.has("outputPorts")) for (final JsonNode port : out.get("outputPorts")) portOnTime |= "ON_TIME".equals(port.path("freshness").asText());
			if (portOnTime) verdict.append(": an output port is on time, but it republishes stale data");
		}
		if (alerts.size() > 0)
		{
			verdict.append(verdict.length() == 0 ? "" : "; ").append(alerts.size()).append(" open data-health alert(s)");
		}
		out.put("verdict", verdict.length() == 0 ? "Up to date: every table within its announced refresh frequency and no open data-health alert." : verdict.toString() + ".");
		return out;
	}

	/**
	 * ON_TIME, LATE (by how much) or UNKNOWN for a table refreshed at {@code pLast} that announces {@code pFrequency};
	 * a grace of half a period. REALTIME counts as hourly; ON_DEMAND and UNKNOWN cannot be late. Pure.
	 */
	static String tableFreshness(final String pFrequency, final Date pLast, final Date pNow)
	{
		final long hour = 3600000L;
		final long period;
		if ("REALTIME".equals(pFrequency) || "HOURLY".equals(pFrequency)) period = hour;
		else if ("DAILY".equals(pFrequency)) period = 24 * hour;
		else if ("WEEKLY".equals(pFrequency)) period = 7 * 24 * hour;
		else if ("MONTHLY".equals(pFrequency)) period = 31 * 24 * hour;
		else return "UNKNOWN (no refresh frequency announced)";
		if (pLast == null) return "UNKNOWN (never refreshed)";
		final long age = pNow.getTime() - pLast.getTime();
		if (age <= period + period / 2) return "ON_TIME";
		final long days = age / (24 * hour);
		return "LATE (last refreshed " + (days >= 1 ? days + " day(s)" : age / hour + " hour(s)") + " ago, expected " + pFrequency.toLowerCase(Locale.ENGLISH) + ")";
	}
}
