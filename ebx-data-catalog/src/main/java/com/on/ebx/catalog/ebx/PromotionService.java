package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogVersion;
import com.on.ebx.catalog.core.PromotionJson;
import com.on.ebx.catalog.core.PromotionJson.Failure;
import com.on.ebx.catalog.core.PromotionModel;
import com.on.ebx.catalog.core.PromotionModel.Child;
import com.on.ebx.catalog.core.PromotionModel.Kind;
import com.on.ebx.catalog.core.PromotionModel.Ref;
import com.on.ebx.catalog.core.PromotionModel.Target;
import com.on.ebx.catalog.ebx.ui.Messages;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * The five operations of the promotion contract on the catalog dataset (ebx-connectors' {@code docs/PROMOTION.md}), with the
 * caller's session: what moves is {@link PromotionModel}.
 * <ul>
 * <li>An item's {@code data} holds every field of its row that moves, as text (a list as an array of texts, the published fields of
 * an output port as an array of objects), references by business key; a secret is {@value PromotionModel#TO_BE_SET}. The same
 * function gives the target's own version of an item, so {@code unchanged} is an equality of hashes.</li>
 * <li>{@code check} reads and decides, and never enters a write procedure; {@code import} runs the same plan, then writes every
 * item {@code created} or {@code updated} in ONE procedure with the caller's session (all or nothing), the triggers of the
 * tables applying as to a write made in the screens.</li>
 * </ul>
 */
final class PromotionService
{
	private final Session session;
	private final Repository repository;
	private final Locale locale;
	private Adaptation dataset;
	/** Rows of each kind on this environment, by business key (several rows: a key two rows share). */
	private final Map<String, Map<String, List<Adaptation>>> indexes = new HashMap<String, Map<String, List<Adaptation>>>();
	/** Whether a Connectors flow exists, by label; null values: not known (the contract does not answer). */
	private final Map<String, Boolean> flows = new HashMap<String, Boolean>();
	private boolean flowsUnknown;

	PromotionService(final Session pSession, final Repository pRepository)
	{
		this.session = pSession;
		this.repository = pRepository;
		this.locale = pSession == null || pSession.getLocale() == null ? Locale.ENGLISH : pSession.getLocale();
	}

	ObjectNode call(final String pMethod, final ObjectNode pParams) throws Failure
	{
		if ("describe".equals(pMethod))
		{
			return this.describe();
		}
		if (!"inventory".equals(pMethod) && !"export".equals(pMethod) && !"check".equals(pMethod) && !"import".equals(pMethod))
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "Unknown method '" + pMethod + "': describe, inventory, export, check or import.");
		}
		this.open();
		if ("inventory".equals(pMethod))
		{
			return this.inventory();
		}
		if ("export".equals(pMethod))
		{
			return this.export(pParams);
		}
		return this.checkOrImport(pParams, "import".equals(pMethod));
	}

	/** The session, its right and the dataset, or the refusal. Logs nothing (a check logs nothing). */
	private void open() throws Failure
	{
		if (this.session == null)
		{
			throw new Failure(PromotionJson.FORBIDDEN, "A session is required: pass the caller's EBX Session.");
		}
		if (!CatalogRights.has(this.session, PromotionProvider.RIGHT))
		{
			throw new Failure(PromotionJson.FORBIDDEN, CatalogRights.refusal("the promotion of the catalog's configuration", PromotionProvider.RIGHT));
		}
		this.dataset = this.repository == null ? null : CatalogInstaller.dataset(this.repository);
		if (this.dataset == null)
		{
			throw new Failure(PromotionJson.UNAVAILABLE, "The DataCatalog dataset of ebx-data-catalog does not exist on this environment: start the module once so that it installs it.");
		}
		if (this.session.getPermissions().getAdaptationAccessPermission(this.dataset).isHidden())
		{
			throw new Failure(PromotionJson.FORBIDDEN, "This session cannot read the DataCatalog dataset: grant it read access in the dataset's permissions.");
		}
	}

	// ------------------------------------------------------------------ describe

	private ObjectNode describe()
	{
		final ObjectNode out = PromotionJson.MAPPER.createObjectNode();
		out.put("module", CatalogPaths.MODULE_NAME);
		out.put("label", this.text("promotion.label"));
		out.put("version", CatalogVersion.current().version());
		out.put("contract", PromotionModel.CONTRACT);
		final ArrayNode kinds = out.putArray("kinds");
		for (final Kind kind : PromotionModel.kinds())
		{
			final ObjectNode k = kinds.addObject();
			k.put("kind", kind.code);
			k.put("label", this.text("promotion.kind." + kind.code));
			k.put("plural", this.text("promotion.kind." + kind.code + ".plural"));
		}
		return out;
	}

	private String text(final String pKey)
	{
		return Messages.get(Messages.class, this.locale, pKey);
	}

	// ------------------------------------------------------------------ inventory

	private ObjectNode inventory()
	{
		final ArrayNode items = PromotionJson.MAPPER.createArrayNode();
		for (final Kind kind : PromotionModel.kinds())
		{
			final Map<String, List<Adaptation>> index = this.index(kind);
			for (final Map.Entry<String, List<Adaptation>> entry : index.entrySet())
			{
				// one item per key: a key two rows share is listed once, with a detail saying to remove the duplicate
				Adaptation row = null;
				for (final Adaptation candidate : entry.getValue())
				{
					if (this.readable(kind, candidate))
					{
						row = candidate;
						break;
					}
				}
				if (row == null)
				{
					continue;
				}
				final ObjectNode item = items.addObject();
				item.put("kind", kind.code);
				item.put("key", entry.getKey());
				item.put("label", this.label(kind, row, entry.getKey()));
				final String group = kind.groupField == null ? null : this.text(row, kind.groupField);
				if (group != null)
				{
					item.put("group", group);
				}
				String detail = kind.detailField == null ? null : this.text(row, kind.detailField);
				if (entry.getValue().size() > 1)
				{
					detail = entry.getValue().size() + " rows share this key: remove the duplicate before exporting" + (detail == null ? "" : " (" + detail + ")");
				}
				if (detail != null)
				{
					item.put("detail", detail);
				}
				final ArrayNode depends = this.dependsOn(kind, row, entry.getKey());
				if (depends.size() > 0)
				{
					item.set("dependsOn", depends);
				}
			}
		}
		final ObjectNode out = PromotionJson.MAPPER.createObjectNode();
		out.set("items", items);
		return out;
	}

	// ------------------------------------------------------------------ export

	private ObjectNode export(final ObjectNode pParams) throws Failure
	{
		final JsonNode wanted = pParams.get("items");
		if (wanted == null || !wanted.isArray())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "export needs params.items: [{\"kind\", \"key\"}, ...].");
		}
		final ArrayNode items = PromotionJson.MAPPER.createArrayNode();
		final ArrayNode missing = PromotionJson.MAPPER.createArrayNode();
		final ArrayNode secrets = PromotionJson.MAPPER.createArrayNode();
		final List<String> ambiguous = new ArrayList<String>();
		final Set<String> seen = new HashSet<String>();
		for (final JsonNode want : wanted)
		{
			final String code = want.path("kind").asText("");
			final String key = want.path("key").asText("");
			final Kind kind = PromotionModel.kind(code);
			if (kind == null || key.isEmpty())
			{
				missing.add(code + " " + key);
				continue;
			}
			if (!seen.add(code + "\n" + key))
			{
				continue;
			}
			final List<Adaptation> rows = this.index(kind).get(key);
			if (rows == null || rows.isEmpty() || !this.readable(kind, rows.get(0)))
			{
				missing.add(code + " " + key);
				continue;
			}
			if (rows.size() > 1)
			{
				ambiguous.add(code + " " + key);
				continue;
			}
			final Adaptation row = rows.get(0);
			final ObjectNode data = this.data(kind, row);
			final ObjectNode item = items.addObject();
			item.put("kind", kind.code);
			item.put("key", key);
			item.put("label", this.label(kind, row, key));
			item.put("hash", PromotionJson.hash(data));
			item.set("dependsOn", this.dependsOn(kind, row, key));
			item.set("data", data);
			final ArrayNode names = PromotionJson.MAPPER.createArrayNode();
			for (final String secret : kind.secrets)
			{
				final Object value = row.get(Path.parse("./" + secret));
				if (value != null && !String.valueOf(value).trim().isEmpty())
				{
					names.add(secret);
				}
			}
			if (names.size() > 0)
			{
				final ObjectNode s = secrets.addObject();
				s.put("kind", kind.code);
				s.put("key", key);
				s.put("label", this.label(kind, row, key));
				s.set("names", names);
			}
		}
		if (!ambiguous.isEmpty())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "Several rows share the key of " + ambiguous
				+ ": an item must have one row; rename or remove the duplicate in the catalog, then export again.");
		}
		final ObjectNode section = PromotionJson.MAPPER.createObjectNode();
		section.put("module", CatalogPaths.MODULE_NAME);
		section.put("version", CatalogVersion.current().version());
		section.put("contract", PromotionModel.CONTRACT);
		section.set("items", items);
		final ObjectNode out = PromotionJson.MAPPER.createObjectNode();
		out.set("section", section);
		out.set("missing", missing);
		out.set("secrets", secrets);
		return out;
	}

	// ------------------------------------------------------------------ reading rows

	/** The rows of a kind on this environment by business key (shipped process workflows left out: they are the module's). */
	private Map<String, List<Adaptation>> index(final Kind pKind)
	{
		Map<String, List<Adaptation>> index = this.indexes.get(pKind.code);
		if (index != null)
		{
			return index;
		}
		index = new java.util.TreeMap<String, List<Adaptation>>();
		final AdaptationTable table = this.table(pKind.table);
		if (table != null)
		{
			final RequestResult rows = table.createRequest().execute();
			try
			{
				for (Adaptation row; (row = rows.nextAdaptation()) != null;)
				{
					if (PromotionModel.PROCESS_WORKFLOW.equals(pKind.code) && ProcessWorkflows.shipped(row))
					{
						continue;
					}
					final String key = this.key(pKind.keyFields, row);
					List<Adaptation> list = index.get(key);
					if (list == null)
					{
						list = new ArrayList<Adaptation>(1);
						index.put(key, list);
					}
					list.add(row);
				}
			}
			finally
			{
				rows.close();
			}
		}
		this.indexes.put(pKind.code, index);
		return index;
	}

	private AdaptationTable table(final String pTable)
	{
		final Path path = Path.parse("/root/" + pTable);
		return this.dataset.getSchemaNode().getNode(path) == null ? null : this.dataset.getTable(path);
	}

	private String key(final List<String> pFields, final Adaptation pRow)
	{
		final List<String> parts = new ArrayList<String>(pFields.size());
		for (final String field : pFields)
		{
			final String text = this.text(pRow, field);
			parts.add(text == null ? "" : text);
		}
		return PromotionJson.key(parts);
	}

	/** The value of a single field of a row as its XML text, null when empty or absent from the model. */
	private String text(final Adaptation pRow, final String pField)
	{
		final SchemaNode node = pRow.getSchemaNode().getNode(Path.parse("./" + pField));
		if (node == null)
		{
			return null;
		}
		final Object value = pRow.get(node);
		if (value == null)
		{
			return null;
		}
		if (value instanceof List)
		{
			return ((List<?>) value).isEmpty() ? null : String.valueOf(((List<?>) value).size());
		}
		final String text = node.formatToXsString(value);
		return text == null || text.isEmpty() ? null : text;
	}

	private String label(final Kind pKind, final Adaptation pRow, final String pKey)
	{
		if (PromotionModel.PROCESS_WORKFLOW.equals(pKind.code))
		{
			final String domain = this.text(pRow, "domain"), source = this.text(pRow, "source");
			return this.text(pRow, "process") + " - " + (domain == null && source == null ? "whole catalog"
				: (domain == null ? "" : "domain " + domain) + (domain != null && source != null ? ", " : "") + (source == null ? "" : "source " + source));
		}
		final String label = pKind.labelField == null ? null : this.text(pRow, pKind.labelField);
		return label == null ? pKey : label;
	}

	/** True when the session may read the row and every field of it that moves (an item is never offered in part). */
	private boolean readable(final Kind pKind, final Adaptation pRow)
	{
		if (this.session.getPermissions().getAdaptationAccessPermission(pRow).isHidden())
		{
			return false;
		}
		for (final SchemaNode node : this.movedNodes(pRow.getContainerTable(), pKind.excluded))
		{
			if (this.session.getPermissions().getNodeAccessPermission(node, pRow).isHidden())
			{
				return false;
			}
		}
		return true;
	}

	/**
	 * The fields of a table that move: every value field but the excluded ones, the automatic numbers, the computed values and the
	 * associations (inside a group as well; a repeated group is left out: no moved table has one).
	 */
	private List<SchemaNode> movedNodes(final AdaptationTable pTable, final Set<String> pExcluded)
	{
		final List<SchemaNode> out = new ArrayList<SchemaNode>();
		PromotionService.collect(pTable.getTableOccurrenceRootNode().getNodeChildren(), pExcluded, out);
		return out;
	}

	private static void collect(final SchemaNode[] pNodes, final Set<String> pExcluded, final List<SchemaNode> pOut)
	{
		for (final SchemaNode node : pNodes)
		{
			final String name = PromotionService.name(node);
			if (pExcluded.contains(name) || pExcluded.contains(name.split("/")[0]) || node.isAssociationNode() || node.isSelectNode() || node.isValueFunction()
				|| node.isAutoIncrement())
			{
				continue;
			}
			if (node.isTerminalValue())
			{
				if (!node.isComplex())
				{
					pOut.add(node);
				}
			}
			else if (node.isComplex())
			{
				PromotionService.collect(node.getNodeChildren(), pExcluded, pOut);
			}
		}
	}

	/** The name of a field in an item's data: its path in the record without the leading slash ({@code code}, {@code group/field}). */
	static String name(final SchemaNode pNode)
	{
		final String path = pNode.getPathInAdaptation().format();
		return path.startsWith("/") ? path.substring(1) : path;
	}

	/** The data of an item as this environment holds it (also the target's version, compared by hash). */
	private ObjectNode data(final Kind pKind, final Adaptation pRow)
	{
		final ObjectNode data = this.fields(pRow, pKind.excluded, pKind.refs, pKind.secrets);
		final Child child = pKind.child;
		if (child != null)
		{
			final ArrayNode rows = data.putArray(child.name);
			for (final ObjectNode row : this.children(child, pRow).values())
			{
				rows.add(row);
			}
		}
		return data;
	}

	/** The child rows of an item by child key (sorted: the data hashes the same whatever the order EBX returns them in). */
	private Map<String, ObjectNode> children(final Child pChild, final Adaptation pParent)
	{
		final Map<String, ObjectNode> out = new java.util.TreeMap<String, ObjectNode>();
		for (final Adaptation row : this.childRows(pChild, pParent).values())
		{
			out.put(this.key(pChild.keyFields, row), this.fields(row, pChild.excluded, pChild.refs, Collections.<String> emptySet()));
		}
		return out;
	}

	/** The child rows of a parent by child key; a key two rows share keeps the first (the others are deleted by an update). */
	private Map<String, Adaptation> childRows(final Child pChild, final Adaptation pParent)
	{
		final Map<String, Adaptation> out = new LinkedHashMap<String, Adaptation>();
		final AdaptationTable table = this.table(pChild.table);
		if (table == null)
		{
			return out;
		}
		final RequestResult rows = this.childRequest(pChild, pParent).execute();
		try
		{
			for (Adaptation row; (row = rows.nextAdaptation()) != null;)
			{
				final String key = this.key(pChild.keyFields, row);
				if (!out.containsKey(key))
				{
					out.put(key, row);
				}
			}
		}
		finally
		{
			rows.close();
		}
		return out;
	}

	private ObjectNode fields(final Adaptation pRow, final Set<String> pExcluded, final List<Ref> pRefs, final Set<String> pSecrets)
	{
		final ObjectNode data = PromotionJson.MAPPER.createObjectNode();
		for (final SchemaNode node : this.movedNodes(pRow.getContainerTable(), pExcluded))
		{
			final String name = PromotionService.name(node);
			if (pSecrets.contains(name))
			{
				data.put(name, PromotionModel.TO_BE_SET);
				continue;
			}
			final Ref ref = PromotionService.ref(pRefs, name);
			final Kind numbered = ref != null && ref.target == Target.ITEM && PromotionModel.kind(ref.kind).numbered ? PromotionModel.kind(ref.kind) : null;
			final Object value = pRow.get(node);
			if (value instanceof List || node.getMaxOccurs() != 1)
			{
				final ArrayNode list = data.putArray(name);
				if (value instanceof List)
				{
					for (final Object o : (List<?>) value)
					{
						final String text = o == null ? null : numbered != null ? this.keyOfNumber(numbered, String.valueOf(o)) : node.formatToXsString(o);
						if (text != null)
						{
							list.add(text);
						}
					}
				}
				continue;
			}
			final String text = value == null ? null : numbered != null ? this.keyOfNumber(numbered, String.valueOf(value)) : node.formatToXsString(value);
			if (text == null)
			{
				data.putNull(name);
			}
			else
			{
				data.put(name, text);
			}
		}
		return data;
	}

	static Ref ref(final List<Ref> pRefs, final String pField)
	{
		for (final Ref ref : pRefs)
		{
			if (ref.field.equals(pField))
			{
				return ref;
			}
		}
		return null;
	}

	/** The business key of the row of a numbered kind whose automatic number is given, null when there is no such row. */
	private String keyOfNumber(final Kind pKind, final String pNumber)
	{
		final Adaptation row = CatalogRecords.byKey(this.dataset, Path.parse("/root/" + pKind.table), pNumber);
		return row == null ? null : this.key(pKind.keyFields, row);
	}

	// ------------------------------------------------------------------ dependencies

	private ArrayNode dependsOn(final Kind pKind, final Adaptation pRow, final String pKey)
	{
		final Set<String> seen = new LinkedHashSet<String>();
		final ArrayNode out = PromotionJson.MAPPER.createArrayNode();
		final ObjectNode data = this.data(pKind, pRow);
		this.itemDependencies(pKind.refs, data, pKind.code, pKey, seen, out);
		if (pKind.child != null)
		{
			for (final JsonNode child : data.path(pKind.child.name))
			{
				this.itemDependencies(pKind.child.refs, (ObjectNode) child, pKind.code, pKey, seen, out);
			}
		}
		if (PromotionModel.TAG.equals(pKind.code))
		{
			for (final String policy : PromotionService.policyKeys(this.text(pRow, "policyBindings")))
			{
				this.add(out, seen, CatalogPaths.MODULE_NAME, PromotionModel.POLICY, policy, this.index(PromotionModel.kind(PromotionModel.POLICY)).containsKey(policy));
			}
		}
		if (pKind.connectionField != null)
		{
			final String connection = this.text(pRow, pKind.connectionField);
			if (connection != null)
			{
				this.add(out, seen, PromotionModel.CONNECTORS, "connection", connection.trim(), true);
			}
		}
		if (PromotionModel.SOURCE.equals(pKind.code) && this.text(pRow, "connector") != null)
		{
			for (final String label : this.sourceFlows(pKey, this.text(pRow, "grantSql"), this.text(pRow, "revokeSql")))
			{
				this.add(out, seen, PromotionModel.CONNECTORS, "flow", label, true);
			}
		}
		return out;
	}

	private void itemDependencies(final List<Ref> pRefs, final ObjectNode pData, final String pSelfKind, final String pSelfKey, final Set<String> pSeen, final ArrayNode pOut)
	{
		for (final Ref ref : pRefs)
		{
			if (ref.target != Target.ITEM)
			{
				continue;
			}
			final Map<String, List<Adaptation>> index = this.index(PromotionModel.kind(ref.kind));
			for (final String value : PromotionService.values(pData.get(ref.field)))
			{
				if (!(ref.kind.equals(pSelfKind) && value.equals(pSelfKey)))
				{
					this.add(pOut, pSeen, CatalogPaths.MODULE_NAME, ref.kind, value, index.containsKey(value));
				}
			}
		}
	}

	private void add(final ArrayNode pOut, final Set<String> pSeen, final String pModule, final String pKind, final String pKey, final boolean pExists)
	{
		if (pExists && pSeen.add(pModule + "\n" + pKind + "\n" + pKey))
		{
			final ObjectNode d = pOut.addObject();
			d.put("module", pModule);
			d.put("kind", pKind);
			d.put("key", pKey);
		}
	}

	/** The texts of a value of an item's data: one text, the texts of an array, nothing for null. */
	static List<String> values(final JsonNode pValue)
	{
		final List<String> out = new ArrayList<String>();
		if (pValue == null || pValue.isNull())
		{
			return out;
		}
		if (pValue.isArray())
		{
			for (final JsonNode v : pValue)
			{
				if (v != null && v.isTextual() && !v.asText().isEmpty())
				{
					out.add(v.asText());
				}
			}
		}
		else if (pValue.isTextual() && !pValue.asText().isEmpty())
		{
			out.add(pValue.asText());
		}
		return out;
	}

	/** The keys ({@code id|version}) of the policies a tag's bindings name; nothing for an unreadable value. */
	static List<String> policyKeys(final String pBindings)
	{
		final List<String> out = new ArrayList<String>();
		if (pBindings == null || pBindings.trim().isEmpty())
		{
			return out;
		}
		try
		{
			final JsonNode bindings = PromotionJson.MAPPER.readTree(pBindings);
			if (bindings != null && bindings.isArray())
			{
				for (final JsonNode b : bindings)
				{
					final String id = b.path("id").asText(""), version = b.path("version").asText("");
					if (!id.isEmpty() && !version.isEmpty())
					{
						out.add(PromotionJson.key(java.util.Arrays.asList(id, version)));
					}
				}
			}
		}
		catch (final Exception ex)
		{
			// not JSON: the tag's trigger refuses such a value anyway
		}
		return out;
	}

	/**
	 * The root Connectors flows of a source, by label, as the catalog names them ({@link CatalogFlows#rootLabels}): the grant and
	 * revoke flows only when the source has the statement. When ebx-connectors' contract answers, only the flows that exist there;
	 * otherwise every candidate (the Connectors export reports a flow that does not exist as missing).
	 */
	private List<String> sourceFlows(final String pSourceId, final String pGrantSql, final String pRevokeSql)
	{
		final List<String> out = new ArrayList<String>();
		for (final String label : CatalogFlows.rootLabels(pSourceId))
		{
			if (label.equals(AccessRequests.grantLabel(pSourceId)) && pGrantSql == null || label.equals(AccessRequests.revokeLabel(pSourceId)) && pRevokeSql == null)
			{
				continue;
			}
			final Boolean exists = this.flowExists(label);
			if (exists == null || exists.booleanValue())
			{
				out.add(label);
			}
		}
		return out;
	}

	/** Whether ebx-connectors holds a root flow of this label, through its contract ({@code flows.get}); null when it does not say. */
	private Boolean flowExists(final String pLabel)
	{
		if (this.flowsUnknown)
		{
			return null;
		}
		if (this.flows.containsKey(pLabel))
		{
			return this.flows.get(pLabel);
		}
		if (!ConnectorsContractClient.state().usable())
		{
			this.flowsUnknown = true;
			return null;
		}
		Boolean exists;
		try
		{
			final ObjectNode params = ConnectorsContractClient.MAPPER.createObjectNode();
			params.put("key", pLabel);
			exists = Boolean.valueOf(ConnectorsContractClient.call(this.session, "flows.get", params).path("found").asBoolean(false));
		}
		catch (final ConnectorsContractClient.Refusal ex)
		{
			// no right to read the flows, the contract stopped, an ambiguous label: not known; the other labels would answer the same
			if (CatalogFlows.STOPPING.contains(ex.type()))
			{
				this.flowsUnknown = true;
			}
			exists = null;
		}
		this.flows.put(pLabel, exists);
		return exists;
	}

	// ------------------------------------------------------------------ check and import

	/** One item of a section, as the plan decided it. */
	static final class Planned
	{
		Kind kind;
		/** the kind as the file names it */
		String kindCode;
		String key;
		String label;
		String action;
		final List<String> notes = new ArrayList<String>();
		/** the data as the file holds it, with the dataspaces of the import's mapping applied */
		ObjectNode data;
		Adaptation existing;
		int position;
	}

	private ObjectNode checkOrImport(final ObjectNode pParams, final boolean pImport) throws Failure
	{
		final JsonNode section = pParams.get("section");
		if (section == null || !section.isObject())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "params.section is required: the section of ebx-data-catalog an export produced.");
		}
		if (!CatalogPaths.MODULE_NAME.equals(section.path("module").asText("")))
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "This section belongs to '" + section.path("module").asText("") + "', not to " + CatalogPaths.MODULE_NAME + ".");
		}
		final String contract = section.path("contract").asText(PromotionModel.CONTRACT);
		if (!contract.split("\\.")[0].equals(PromotionModel.CONTRACT.split("\\.")[0]))
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "The section follows contract " + contract + ", this catalog reads " + PromotionModel.CONTRACT
				+ ": export it again with a catalog of the same major version.");
		}
		if (!section.path("items").isArray())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "The section has no items array.");
		}
		final JsonNode options = pParams.path("options");
		final boolean keepExisting = options.path("keepExisting").asBoolean(true);
		final Map<String, String> dataspaces = new HashMap<String, String>();
		for (final Iterator<Map.Entry<String, JsonNode>> it = options.path("dataspaces").fields(); it.hasNext();)
		{
			final Map.Entry<String, JsonNode> e = it.next();
			dataspaces.put(e.getKey(), e.getValue().asText(""));
		}
		final List<String> warnings = new ArrayList<String>();
		// the dataspaces the file names, as written there (before options.dataspaces): the import screen lists them to be changed
		final ArrayNode named = PromotionJson.dataspaces(section.get("items"), new java.util.function.Predicate<String>()
		{
			@Override
			public boolean test(final String pName)
			{
				return PromotionService.this.repository.lookupHome(HomeKey.forBranchName(pName)) != null;
			}
		});
		final List<Planned> plan = this.plan(section.get("items"), keepExisting, dataspaces, warnings);
		final ArrayNode toEnter = PromotionJson.MAPPER.createArrayNode();
		for (final Planned p : plan)
		{
			if (p.kind == null || "refused".equals(p.action))
			{
				continue;
			}
			for (final String secret : p.kind.secrets)
			{
				final boolean held = p.existing != null && p.existing.get(Path.parse("./" + secret)) != null
					&& !String.valueOf(p.existing.get(Path.parse("./" + secret))).trim().isEmpty();
				if (!held)
				{
					toEnter.add(p.kind.code + " " + p.key);
				}
			}
		}
		String error = null;
		if (pImport)
		{
			error = this.write(plan);
		}
		final ObjectNode out = PromotionJson.MAPPER.createObjectNode();
		final ArrayNode items = out.putArray("items");
		for (final Planned p : plan)
		{
			final ObjectNode item = items.addObject();
			item.put("kind", p.kindCode);
			item.put("key", p.key);
			item.put("label", p.label);
			item.put("action", p.action);
			if (!p.notes.isEmpty())
			{
				item.put("note", PromotionService.join(p.notes));
			}
		}
		final ArrayNode w = out.putArray("warnings");
		for (final String warning : new LinkedHashSet<String>(warnings))
		{
			w.add(warning);
		}
		out.set("secretsToEnter", toEnter);
		out.set("dataspaces", named);
		if (error != null)
		{
			out.put("error", error);
		}
		return out;
	}

	private static String join(final List<String> pNotes)
	{
		final StringBuilder out = new StringBuilder();
		for (final String note : pNotes)
		{
			out.append(out.length() == 0 ? "" : " ").append(note);
		}
		return out.toString();
	}

	/** Reads the section and decides each item; reads only (the check and the import share it). */
	private List<Planned> plan(final JsonNode pItems, final boolean pKeepExisting, final Map<String, String> pDataspaces, final List<String> pWarnings)
	{
		final List<Planned> plan = new ArrayList<Planned>();
		final Map<String, Set<String>> inSection = new HashMap<String, Set<String>>();
		int position = 0;
		for (final JsonNode item : pItems)
		{
			final Planned p = new Planned();
			p.position = position++;
			p.kindCode = item.path("kind").asText("");
			p.kind = PromotionModel.kind(p.kindCode);
			p.key = item.path("key").asText("");
			p.label = item.path("label").asText(p.key);
			plan.add(p);
			if (p.kind == null)
			{
				p.action = "refused";
				p.notes.add("Unknown kind '" + item.path("kind").asText("") + "': this catalog does not offer it (a newer version exported it?).");
				continue;
			}
			final JsonNode data = item.get("data");
			if (data == null || !data.isObject())
			{
				p.action = "refused";
				p.notes.add("The item has no data object.");
				continue;
			}
			if (item.hasNonNull("hash") && !item.path("hash").asText().equals(PromotionJson.hash(data)))
			{
				// a file edited by hand after the export: the edited data is imported, and the check says so (contract 1.0.0, section 3)
				pWarnings.add(p.kindCode + " " + p.key + ": changed after the export (its data no longer matches its fingerprint); the data of the file is used");
			}
			p.data = this.mapped(p.kind, (ObjectNode) data.deepCopy(), pDataspaces);
			p.key = this.keyOf(p.kind, p.data);
			final Set<String> keys = PromotionService.keys(inSection, p.kind.code);
			if (!keys.add(p.key))
			{
				p.action = "refused";
				p.notes.add("The section holds this item twice: only the first is imported.");
				p.data = null;
			}
		}
		// what an item points at is written before it
		final List<Planned> ordered = new ArrayList<Planned>(plan);
		Collections.sort(ordered, new Comparator<Planned>()
		{
			@Override
			public int compare(final Planned pA, final Planned pB)
			{
				final int a = pA.kind == null ? -1 : PromotionModel.order(pA.kind.code), b = pB.kind == null ? -1 : PromotionModel.order(pB.kind.code);
				return a != b ? Integer.compare(a, b) : Integer.compare(pA.position, pB.position);
			}
		});
		// an item refused makes the items that count on it in the file see it as missing: decided again until nothing more is refused
		final List<Planned> pending = new ArrayList<Planned>();
		for (final Planned p : ordered)
		{
			if (p.action == null)
			{
				pending.add(p);
			}
		}
		for (int round = 0;; round++)
		{
			final List<String> warnings = new ArrayList<String>();
			final List<Planned> refused = new ArrayList<Planned>();
			for (final Planned p : pending)
			{
				p.action = null;
				p.notes.clear();
				this.decide(p, inSection, pKeepExisting, warnings);
				if ("refused".equals(p.action))
				{
					refused.add(p);
				}
			}
			if (refused.isEmpty() || round >= 10)
			{
				pWarnings.addAll(warnings);
				break;
			}
			for (final Planned p : refused)
			{
				PromotionService.keys(inSection, p.kind.code).remove(p.key);
				pending.remove(p);
			}
		}
		return plan;
	}

	/** Decides one item of the section against this environment. Reads only. */
	private void decide(final Planned p, final Map<String, Set<String>> pInSection, final boolean pKeepExisting, final List<String> pWarnings)
	{
		final List<Adaptation> rows = this.index(p.kind).get(p.key);
		if (rows != null && rows.size() > 1)
		{
			p.action = "refused";
			p.notes.add("Several rows of this environment share this key: remove the duplicate here first.");
			return;
		}
		p.existing = rows == null || rows.isEmpty() ? null : rows.get(0);
		if (this.refuses(p, pInSection, pWarnings))
		{
			p.action = "refused";
			return;
		}
		final boolean same = p.existing != null && PromotionJson.hash(this.data(p.kind, p.existing)).equals(PromotionJson.hash(p.data));
		p.action = PromotionModel.action(p.existing != null, same, pKeepExisting);
		if (p.existing == null && PromotionModel.SOURCE.equals(p.kind.code))
		{
			p.notes.add("Creating the source creates its missing Connectors flows, as a source created by hand does: import the ebx-connectors section first.");
		}
		if (PromotionModel.OUTPUT_PORT.equals(p.kind.code) && ("created".equals(p.action) || "updated".equals(p.action)))
		{
			p.notes.add("Its Connectors mappings (connectorsMappings, numbers of each environment) are not moved: "
				+ (p.existing == null ? "set them on this port once its flows exist here." : "this port keeps its own."));
		}
	}

	private static Set<String> keys(final Map<String, Set<String>> pByKind, final String pKind)
	{
		Set<String> keys = pByKind.get(pKind);
		if (keys == null)
		{
			keys = new HashSet<String>();
			pByKind.put(pKind, keys);
		}
		return keys;
	}

	/** The item's key, read from its data (after the dataspaces are mapped: the key of a rule names its column). */
	private String keyOf(final Kind pKind, final ObjectNode pData)
	{
		final List<String> parts = new ArrayList<String>();
		for (final String field : pKind.keyFields)
		{
			final JsonNode v = pData.get(field);
			parts.add(v == null || v.isNull() ? "" : v.asText());
		}
		return PromotionJson.key(parts);
	}

	/** The data with the asset and column keys of EBX sources moved to the dataspaces the import maps them to. */
	private ObjectNode mapped(final Kind pKind, final ObjectNode pData, final Map<String, String> pDataspaces)
	{
		PromotionService.mapRefs(pKind.refs, pData, pDataspaces);
		if (pKind.child != null && pData.path(pKind.child.name).isArray())
		{
			for (final JsonNode child : pData.path(pKind.child.name))
			{
				if (child.isObject())
				{
					PromotionService.mapRefs(pKind.child.refs, (ObjectNode) child, pDataspaces);
				}
			}
		}
		return pData;
	}

	private static void mapRefs(final List<Ref> pRefs, final ObjectNode pData, final Map<String, String> pDataspaces)
	{
		for (final Ref ref : pRefs)
		{
			if (ref.target == Target.ITEM)
			{
				continue;
			}
			final JsonNode value = pData.get(ref.field);
			if (value != null && value.isTextual())
			{
				pData.put(ref.field, PromotionModel.mapDataspace(value.asText(), pDataspaces));
			}
			else if (value != null && value.isArray())
			{
				final ArrayNode list = PromotionJson.MAPPER.createArrayNode();
				for (final JsonNode v : value)
				{
					list.add(v.isTextual() ? PromotionModel.mapDataspace(v.asText(), pDataspaces) : v.asText());
				}
				pData.set(ref.field, list);
			}
		}
	}

	/**
	 * True when the item cannot be written (its notes say why); adds the warnings of the references this environment lacks and of the
	 * fields its model does not have or that a value does not fit.
	 */
	private boolean refuses(final Planned pItem, final Map<String, Set<String>> pInSection, final List<String> pWarnings)
	{
		boolean refused = false;
		final String who = pItem.kind.code + " " + pItem.key;
		refused |= this.checkRefs(pItem, pItem.kind.refs, pItem.data, pInSection, pWarnings, who);
		final AdaptationTable table = this.table(pItem.kind.table);
		if (table == null)
		{
			pItem.notes.add("The table " + pItem.kind.table + " does not exist in this version of the catalog.");
			return true;
		}
		refused |= this.checkValues(pItem, table, pItem.kind, pItem.data, pWarnings, who);
		if (pItem.kind.child != null)
		{
			final AdaptationTable children = this.table(pItem.kind.child.table);
			for (final JsonNode child : pItem.data.path(pItem.kind.child.name))
			{
				if (!child.isObject())
				{
					continue;
				}
				refused |= this.checkRefs(pItem, pItem.kind.child.refs, (ObjectNode) child, pInSection, pWarnings, who);
				if (children != null)
				{
					refused |= this.checkValues(pItem, children, null, (ObjectNode) child, pWarnings, who);
				}
			}
		}
		if (PromotionModel.TAG.equals(pItem.kind.code))
		{
			final JsonNode bindings = pItem.data.get("policyBindings");
			for (final String policy : PromotionService.policyKeys(bindings == null || bindings.isNull() ? null : bindings.asText()))
			{
				if (!this.index(PromotionModel.kind(PromotionModel.POLICY)).containsKey(policy) && !PromotionService.keys(pInSection, PromotionModel.POLICY).contains(policy))
				{
					pItem.notes.add("Its policy binding names policy " + policy + ", which is neither on this environment nor in the file: add the policy to the export.");
					refused = true;
				}
			}
		}
		if (!refused && PromotionModel.PROCESS_WORKFLOW.equals(pItem.kind.code) && !"false".equals(pItem.data.path("active").asText("true")))
		{
			final String problem = ProcessWorkflows.check(this.repository, this.session, pItem.data.path("process").asText(""), pItem.data.path("publication").asText(""))
				.problem();
			if (problem != null)
			{
				pItem.notes.add("Active, and its workflow cannot run here: " + problem + " Publish the workflow on this environment first, or export the row inactive.");
				refused = true;
			}
		}
		return refused;
	}

	private boolean checkRefs(final Planned pItem, final List<Ref> pRefs, final ObjectNode pData, final Map<String, Set<String>> pInSection, final List<String> pWarnings,
		final String pWho)
	{
		boolean refused = false;
		for (final Ref ref : pRefs)
		{
			for (final String value : PromotionService.values(pData.get(ref.field)))
			{
				if (ref.target == Target.ITEM)
				{
					if (this.index(PromotionModel.kind(ref.kind)).containsKey(value) || PromotionService.keys(pInSection, ref.kind).contains(value))
					{
						continue;
					}
					if (ref.required)
					{
						pItem.notes.add("Its " + ref.field + " is " + ref.kind + " " + value + ", which is neither on this environment nor in the file: add it to the export.");
						refused = true;
					}
					else
					{
						pWarnings.add(pWho + ": its " + ref.field + " names " + ref.kind + " " + value + ", which is neither on this environment nor in the file: "
							+ (PromotionModel.kind(ref.kind).numbered ? "that reference is dropped." : "the reference is kept and EBX lists it in the validation report."));
					}
				}
				else if ((ref.target == Target.ASSET ? CatalogRecords.asset(this.dataset, value) : CatalogRecords.column(this.dataset, value)) == null)
				{
					final String dataspace = PromotionModel.dataspaceOf(value);
					final boolean noDataspace = dataspace != null && this.repository.lookupHome(HomeKey.forBranchName(dataspace)) == null;
					pWarnings.add(pWho + ": its " + ref.field + " names the " + (ref.target == Target.ASSET ? "asset " : "column ") + value
						+ ", which this environment has not scanned yet: the reference is kept and works once the source is scanned here."
						+ (noDataspace ? " The dataspace " + dataspace + " does not exist here: map it to the right one in the dataspaces option." : ""));
				}
			}
		}
		return refused;
	}

	/** Every field of the data must be a field of this model and its value must fit it (a refused value would stop the whole import). */
	private boolean checkValues(final Planned pItem, final AdaptationTable pTable, final Kind pKind, final ObjectNode pData, final List<String> pWarnings, final String pWho)
	{
		boolean refused = false;
		final SchemaNode root = pTable.getTableOccurrenceRootNode();
		for (final Iterator<Map.Entry<String, JsonNode>> it = pData.fields(); it.hasNext();)
		{
			final Map.Entry<String, JsonNode> field = it.next();
			if (pKind != null && pKind.child != null && pKind.child.name.equals(field.getKey()) || pKind != null && pKind.secrets.contains(field.getKey()))
			{
				continue;
			}
			final SchemaNode node = root.getNode(Path.parse("./" + field.getKey()));
			if (node == null)
			{
				pWarnings.add(pWho + ": its field " + field.getKey() + " is not in this version's model: not written.");
				continue;
			}
			final Ref ref = pKind == null ? null : PromotionService.ref(pKind.refs, field.getKey());
			if (ref != null && ref.target == Target.ITEM && PromotionModel.kind(ref.kind).numbered)
			{
				continue; // keys, turned into this environment's numbers when written
			}
			for (final String value : PromotionService.values(field.getValue()))
			{
				try
				{
					node.parseXsString(value);
				}
				catch (final Exception ex)
				{
					pItem.notes.add("Its field " + field.getKey() + " holds '" + value + "', which this model does not accept.");
					refused = true;
				}
			}
		}
		return refused;
	}

	/** Writes the plan in one procedure with the caller's session; null when it went through, the reason otherwise. */
	private String write(final List<Planned> pPlan)
	{
		final List<Planned> writes = new ArrayList<Planned>();
		for (final Planned p : pPlan)
		{
			if ("created".equals(p.action) || "updated".equals(p.action))
			{
				writes.add(p);
			}
		}
		if (writes.isEmpty())
		{
			return null;
		}
		Collections.sort(writes, new Comparator<Planned>()
		{
			@Override
			public int compare(final Planned pA, final Planned pB)
			{
				final int a = PromotionModel.order(pA.kind.code), b = PromotionModel.order(pB.kind.code);
				return a != b ? Integer.compare(a, b) : Integer.compare(pA.position, pB.position);
			}
		});
		final Map<String, Adaptation> written = new HashMap<String, Adaptation>();
		final int[] counts = new int[2];
		final ProcedureResult result = ProgrammaticService.createForSession(this.session, this.dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				for (final Planned p : writes)
				{
					final AdaptationTable table = PromotionService.this.table(p.kind.table);
					final Adaptation row = PromotionService.this.writeRow(pContext, table, p.existing, p.kind.refs, p.kind.secrets, p.kind.child == null ? null : p.kind.child.name,
						p.data, written);
					written.put(p.kind.code + "\n" + p.key, row);
					if (p.kind.child != null)
					{
						PromotionService.this.writeChildren(pContext, p.kind.child, row, p.data.path(p.kind.child.name), written);
					}
					counts[p.existing == null ? 0 : 1]++;
				}
			}
		});
		if (result.hasFailed())
		{
			return "Nothing was written: " + result.getExceptionFullMessage(Locale.ENGLISH);
		}
		try
		{
			LoggingCategory.getKernel().info("[data-catalog] promotion import by " + CatalogRights.userOf(this.session) + ": " + counts[0] + " item(s) created, " + counts[1]
				+ " updated");
		}
		catch (final RuntimeException ex)
		{
			// a log line is never worth a failure
		}
		return null;
	}

	/** Creates or updates one row from data: every field of the data that the model has, but the secrets, the child rows and the key of an existing row. */
	private Adaptation writeRow(final ProcedureContext pContext, final AdaptationTable pTable, final Adaptation pExisting, final List<Ref> pRefs, final Set<String> pSecrets,
		final String pChildName, final ObjectNode pData, final Map<String, Adaptation> pWritten) throws Exception
	{
		final ValueContextForUpdate values = pExisting == null ? pContext.getContextForNewOccurrence(pTable) : pContext.getContext(pExisting.getAdaptationName());
		final Set<String> keyFields = new HashSet<String>();
		for (final SchemaNode keyNode : pTable.getTableNode().getTablePrimaryKeyNodes())
		{
			keyFields.add(PromotionService.name(keyNode));
		}
		final SchemaNode root = pTable.getTableOccurrenceRootNode();
		for (final Iterator<Map.Entry<String, JsonNode>> it = pData.fields(); it.hasNext();)
		{
			final Map.Entry<String, JsonNode> field = it.next();
			final String name = field.getKey();
			final SchemaNode node = pSecrets.contains(name) || name.equals(pChildName) ? null : root.getNode(Path.parse("./" + name));
			if (node == null || pExisting != null && keyFields.contains(name))
			{
				continue;
			}
			final Ref ref = PromotionService.ref(pRefs, name);
			final Kind numbered = ref != null && ref.target == Target.ITEM && PromotionModel.kind(ref.kind).numbered ? PromotionModel.kind(ref.kind) : null;
			final JsonNode value = field.getValue();
			if (node.getMaxOccurs() != 1)
			{
				final List<Object> list = new ArrayList<Object>();
				for (final String text : PromotionService.values(value))
				{
					final Object parsed = numbered != null ? this.numberOf(numbered, text, pWritten) : node.parseXsString(text);
					if (parsed != null)
					{
						list.add(parsed);
					}
				}
				values.setValue(list.isEmpty() ? null : list, Path.parse("./" + name));
			}
			else
			{
				final List<String> texts = PromotionService.values(value);
				final String text = texts.isEmpty() ? null : texts.get(0);
				values.setValue(text == null ? null : numbered != null ? this.numberOf(numbered, text, pWritten) : node.parseXsString(text), Path.parse("./" + name));
			}
		}
		return pExisting == null ? pContext.doCreateOccurrence(values, pTable) : pContext.doModifyContent(pExisting, values);
	}

	/** The child rows of a written item become the data's: matched by child key, created, updated, and the others deleted. */
	private void writeChildren(final ProcedureContext pContext, final Child pChild, final Adaptation pParent, final JsonNode pRows, final Map<String, Adaptation> pWritten)
		throws Exception
	{
		final AdaptationTable table = this.table(pChild.table);
		if (table == null)
		{
			return;
		}
		final Map<String, Adaptation> existing = this.childRows(pChild, pParent);
		final Set<String> kept = new HashSet<String>();
		for (final JsonNode row : pRows)
		{
			if (!row.isObject())
			{
				continue;
			}
			final ObjectNode data = ((ObjectNode) row).deepCopy();
			final List<String> parts = new ArrayList<String>();
			for (final String field : pChild.keyFields)
			{
				parts.add(data.path(field).isNull() ? "" : data.path(field).asText(""));
			}
			final String key = PromotionJson.key(parts);
			kept.add(key);
			final Adaptation before = existing.get(key);
			if (before != null && PromotionJson.hash(this.fields(before, pChild.excluded, pChild.refs, Collections.<String> emptySet())).equals(PromotionJson.hash(data)))
			{
				continue;
			}
			data.put(pChild.parentField, pParent.getOccurrencePrimaryKey().format());
			this.writeRow(pContext, table, before, pChild.refs, Collections.<String> emptySet(), null, data, pWritten);
		}
		final RequestResult all = this.childRequest(pChild, pParent).execute();
		try
		{
			for (Adaptation row; (row = all.nextAdaptation()) != null;)
			{
				final String key = this.key(pChild.keyFields, row);
				// a row the data does not hold, or a second row of a key: the item's rows are those of the data
				if (!kept.contains(key) || existing.get(key) != null && !existing.get(key).getOccurrencePrimaryKey().equals(row.getOccurrencePrimaryKey()))
				{
					pContext.doDelete(row.getAdaptationName(), false);
				}
			}
		}
		finally
		{
			all.close();
		}
	}

	private Request childRequest(final Child pChild, final Adaptation pParent)
	{
		final Request request = this.table(pChild.table).createRequest();
		request.setXPathFilter("./" + pChild.parentField + "='" + pParent.getOccurrencePrimaryKey().format().replace("'", "''") + "'");
		return request;
	}

	/** The automatic number, on this environment, of the row of a numbered kind with this business key; null when there is none. */
	private String numberOf(final Kind pKind, final String pKey, final Map<String, Adaptation> pWritten)
	{
		Adaptation row = pWritten.get(pKind.code + "\n" + pKey);
		if (row == null)
		{
			final List<Adaptation> rows = this.index(pKind).get(pKey);
			row = rows == null || rows.size() != 1 ? null : rows.get(0);
		}
		return row == null ? null : row.getOccurrencePrimaryKey().format();
	}
}
