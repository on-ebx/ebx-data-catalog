package com.on.ebx.catalog.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the catalog offers to the promotion between environments (contract {@code ebx-promotion.provider} 1.0.0 of
 * ebx-connectors' {@code docs/PROMOTION.md}): which tables are hand-made configuration that moves, item by item, and which
 * are scanned, observed or personal data that never moves, with the reason. Every table of the model is in exactly one of
 * the two lists ({@code PromotionModelTest} reads DataCatalog.xsd), so a new table forces a decision. Pure: names only.
 * <p>
 * For each kind that moves: the table, the fields that make its business key (the same in every environment; never an
 * auto-increment number), the fields that never move (results of runs and scans, scores, stamps written by the module,
 * values that belong to one environment), the references the provider rewrites or checks, and the secrets.
 */
public final class PromotionModel
{
	/** The contract implemented (ebx-connectors' docs/PROMOTION.md). */
	public static final String CONTRACT = "1.0.0";
	/** The value written in place of a secret. */
	public static final String TO_BE_SET = "TO_BE_SET";

	/** The module that owns a dependency the provider names. */
	public static final String CONNECTORS = "ebx-connectors";

	/** What a reference field points at. */
	public enum Target
	{
		/** an item of this provider (its kind is {@link Ref#kind}): checked on the target, rewritten when that kind is numbered */
		ITEM,
		/** an asset found by a scan ({@code <sourceId>:<qualifiedName>}): kept, a warning when the target has not scanned it */
		ASSET,
		/** a column found by a scan ({@code <assetKey>.<column>}): kept, a warning when the target has not scanned it */
		COLUMN
	}

	/** One reference field of a moved table. */
	public static final class Ref
	{
		public final String field;
		public final Target target;
		/** the kind pointed at when {@link #target} is ITEM */
		public final String kind;
		/** true when the item is useless without it: an unresolved reference refuses the item instead of a warning */
		public final boolean required;

		Ref(final String pField, final Target pTarget, final String pKind, final boolean pRequired)
		{
			this.field = pField;
			this.target = pTarget;
			this.kind = pKind;
			this.required = pRequired;
		}
	}

	/** Rows of another table carried inside an item (the published fields of an output port). */
	public static final class Child
	{
		public final String table;
		/** the name the rows take in the item's data */
		public final String name;
		/** the field of the child that points at its parent (never moved: the parent is the item) */
		public final String parentField;
		public final List<String> keyFields;
		public final Set<String> excluded;
		public final List<Ref> refs;

		Child(final String pTable, final String pName, final String pParentField, final String[] pKey, final String[] pExcluded, final Ref... pRefs)
		{
			this.table = pTable;
			this.name = pName;
			this.parentField = pParentField;
			this.keyFields = Collections.unmodifiableList(Arrays.asList(pKey));
			final Set<String> excluded = new LinkedHashSet<String>(Arrays.asList(pExcluded));
			excluded.add(pParentField);
			this.excluded = Collections.unmodifiableSet(excluded);
			this.refs = Collections.unmodifiableList(Arrays.asList(pRefs));
		}
	}

	/** One kind of item. */
	public static final class Kind
	{
		public final String code;
		public final String table;
		/** the fields whose values, joined by {@link PromotionJson#key}, make the business key */
		public final List<String> keyFields;
		/** true when the table's own key is an auto-increment number: rows are found by their business key */
		public final boolean numbered;
		public final String labelField;
		public final String groupField;
		public final String detailField;
		public final Set<String> excluded;
		public final List<Ref> refs;
		public final Set<String> secrets;
		/** the field naming the Connectors connection the item uses, or null */
		public final String connectionField;
		public final Child child;

		Kind(final Builder pBuilder)
		{
			this.code = pBuilder.code;
			this.table = pBuilder.table;
			this.keyFields = Collections.unmodifiableList(pBuilder.key);
			this.numbered = pBuilder.numbered;
			this.labelField = pBuilder.label;
			this.groupField = pBuilder.group;
			this.detailField = pBuilder.detail;
			this.excluded = Collections.unmodifiableSet(pBuilder.excluded);
			this.refs = Collections.unmodifiableList(pBuilder.refs);
			this.secrets = Collections.unmodifiableSet(pBuilder.secrets);
			this.connectionField = pBuilder.connection;
			this.child = pBuilder.child;
		}

		/** The reference declared on a field, or null. */
		public Ref ref(final String pField)
		{
			for (final Ref ref : this.refs)
			{
				if (ref.field.equals(pField))
				{
					return ref;
				}
			}
			return null;
		}

		/** True when the field of this table never moves. */
		public boolean excludes(final String pField)
		{
			return this.excluded.contains(pField);
		}
	}

	static final class Builder
	{
		final String code;
		final String table;
		List<String> key;
		boolean numbered;
		String label;
		String group;
		String detail;
		final Set<String> excluded = new LinkedHashSet<String>();
		final List<Ref> refs = new ArrayList<Ref>();
		final Set<String> secrets = new LinkedHashSet<String>();
		String connection;
		Child child;

		Builder(final String pCode, final String pTable)
		{
			this.code = pCode;
			this.table = pTable;
		}

		Builder key(final String... pFields)
		{
			this.key = new ArrayList<String>(Arrays.asList(pFields));
			return this;
		}

		Builder numbered(final String... pFields)
		{
			this.numbered = true;
			return this.key(pFields);
		}

		Builder show(final String pLabel, final String pGroup, final String pDetail)
		{
			this.label = pLabel;
			this.group = pGroup;
			this.detail = pDetail;
			return this;
		}

		Builder exclude(final String... pFields)
		{
			this.excluded.addAll(Arrays.asList(pFields));
			return this;
		}

		Builder item(final String pField, final String pKind)
		{
			this.refs.add(new Ref(pField, Target.ITEM, pKind, false));
			return this;
		}

		Builder required(final String pField, final String pKind)
		{
			this.refs.add(new Ref(pField, Target.ITEM, pKind, true));
			return this;
		}

		Builder asset(final String pField)
		{
			this.refs.add(new Ref(pField, Target.ASSET, null, false));
			return this;
		}

		Builder column(final String pField)
		{
			this.refs.add(new Ref(pField, Target.COLUMN, null, false));
			return this;
		}

		Builder secret(final String... pFields)
		{
			this.secrets.addAll(Arrays.asList(pFields));
			return this;
		}

		Builder connection(final String pField)
		{
			this.connection = pField;
			return this;
		}

		Builder child(final Child pChild)
		{
			this.child = pChild;
			return this;
		}

		Kind build()
		{
			return new Kind(this);
		}
	}

	/** The data quality results every scored table carries (written by the scoring, never by hand). */
	private static final String[] DQ_SCORES = { "dqScore", "dqStatus", "dqRuleCount", "dqDimensions", "dqUpdatedAt" };

	/** Kind codes. */
	public static final String PERSON = "person", POLICY = "policy", CUSTOM_ATTRIBUTE = "customAttribute", DOMAIN = "domain", TAG = "tag",
		GLOSSARY_TERM = "glossaryTerm", DQ_DIMENSION = "dqDimension", DQ_TEMPLATE = "dqRuleTemplate", SOURCE = "source", DATA_PRODUCT = "dataProduct",
		OUTPUT_PORT = "outputPort", DQ_RULE = "dqRule", DQ_SCORECARD = "dqScorecard", AUTOMATION_RULE = "automationRule",
		PROCESS_WORKFLOW = "processWorkflow", TAGGING_SETTINGS = "taggingSettings", GOVERNANCE_SETTINGS = "governanceSettings",
		TRUST_SETTINGS = "trustSettings";

	/** The kinds that move, in the order an import writes them (what an item points at is written before it). */
	private static final List<Kind> KINDS;
	/** The tables that never move, and why. */
	private static final Map<String, String> NEVER;

	static
	{
		final List<Kind> kinds = new ArrayList<Kind>();
		kinds.add(new Builder(PERSON, "Person").key("code").show("displayName", "kind", "organisation").build());
		kinds.add(new Builder(POLICY, "Policy").key("id", "version").show("id", "type", "status").build());
		kinds.add(new Builder(CUSTOM_ATTRIBUTE, "CustomAttributeDefinition").key("key").show("key", "valueType", "description").build());
		kinds.add(new Builder(DOMAIN, "Domain").key("code").show("label", "parent", "description").exclude(DQ_SCORES)
			.item("owner", PERSON).item("steward", PERSON).item("parent", DOMAIN).build());
		kinds.add(new Builder(TAG, "Tag").key("code").show("label", "family", "sensitivity").build());
		kinds.add(new Builder(GLOSSARY_TERM, "GlossaryTerm").key("code").show("label", "domain", "status").exclude(DQ_SCORES)
			// when the term store's flow last saw the term: an observation of this environment
			.exclude("sourceTermObservedAt")
			.item("domain", DOMAIN).item("owner", PERSON).item("relatedTerms", GLOSSARY_TERM).item("tags", TAG).build());
		kinds.add(new Builder(DQ_DIMENSION, "DQDimension").key("code").show("label", null, "description").build());
		kinds.add(new Builder(DQ_TEMPLATE, "DQRuleTemplate").key("code").show("name", "dimension", "ruleType")
			.item("dimension", DQ_DIMENSION).item("glossaryTerms", GLOSSARY_TERM).item("owner", PERSON).item("secondaryTerm", GLOSSARY_TERM)
			.item("tags", TAG).item("followers", PERSON).build());
		kinds.add(new Builder(SOURCE, "Source").key("id").show("label", "platform", "connector")
			// the scans write these
			.exclude("lastScanAt", "lastScanStatus", "lastScanMessage", "dbtManifestFetchedAt").item("owner", PERSON).connection("connector").build());
		kinds.add(new Builder(DATA_PRODUCT, "DataProduct").key("code").show("name", "domain", "status").exclude(DQ_SCORES)
			// computed and stored scores, and the last refresh the publications saw
			.exclude("trustScoreStored", "trustScoreAt", "lastRefreshedAt")
			.item("domain", DOMAIN).item("owner", PERSON).item("technicalExpert", PERSON).item("tags", TAG).asset("assets").build());
		kinds.add(new Builder(OUTPUT_PORT, "OutputPort").numbered("dataProduct", "code").show("code", "dataProduct", "kind")
			// connectorsMappings holds Connectors mapping NUMBERS of this environment (free text, no key to rewrite them by):
			// never moved, the check says to set it on the target; the rest are the publications' results and the module's stamps
			.exclude("connectorsMappings", "slaLaunchedAt", "lastRunId", "lastPublishedAt", "lastStatus", "lastMessage", "rowsPublished", "tables",
				"lastLaunchedBy", "lastLaunchedAt", "lastChangedBy", "lastChangedAt")
			.required("dataProduct", DATA_PRODUCT).item("targetSource", SOURCE)
			.child(new Child("ProductField", "fields", "outputPort", new String[] { "tableName", "name" }, new String[0],
				new Ref("sourceColumn", Target.COLUMN, null, false), new Ref("glossaryTerm", Target.ITEM, GLOSSARY_TERM, false)))
			.build());
		kinds.add(new Builder(DQ_RULE, "DQRuleOccurrence").numbered("column", "name").show("name", "asset", "ruleType")
			// asset is set from the column by the rule's trigger; the rest is what the last run measured
			.exclude("asset", "score", "previousScore", "totalRows", "failedRows", "status", "lastRunAt", "lastMethod", "message", "exceptionFile")
			.column("column").column("secondaryColumn").item("template", DQ_TEMPLATE).item("dimension", DQ_DIMENSION).item("followers", PERSON).build());
		kinds.add(new Builder(DQ_SCORECARD, "DQScorecard").key("code").show("name", "owner", "description").exclude(DQ_SCORES)
			.item("owner", PERSON).asset("assets").item("glossaryTerms", GLOSSARY_TERM).item("rules", DQ_RULE).build());
		kinds.add(new Builder(AUTOMATION_RULE, "AutomationRule").key("code").show("name", "event", "active")
			// counters of the automation, and the last hand editor (stamped by the rule's trigger on the target)
			.exclude("fireCount", "lastFiredAt", "editedBy")
			.item("ifGlossaryTerms", GLOSSARY_TERM).item("ifDomain", DOMAIN).item("notify", PERSON).item("owner", PERSON).build());
		kinds.add(new Builder(PROCESS_WORKFLOW, "ProcessWorkflow").numbered("process", "domain", "source").show("process", "process", "publication")
			// shipped rows are the module's own (never offered); the contract check is recomputed by the trigger on the target
			.exclude("shipped", "contractCheck").item("domain", DOMAIN).item("source", SOURCE).build());
		kinds.add(new Builder(TAGGING_SETTINGS, "TaggingSettings").key("code").show("code", null, "llmConnector").connection("llmConnector").build());
		kinds.add(new Builder(GOVERNANCE_SETTINGS, "GovernanceSettings").key("code").show("code", null, "fallbackProfile")
			// the address of THIS environment's approval page: each environment keeps its own
			.exclude("publicBaseUrl").secret("linkSecret").build());
		kinds.add(new Builder(TRUST_SETTINGS, "TrustSettings").key("code").show("code", null, null).build());
		KINDS = Collections.unmodifiableList(kinds);

		final Map<String, String> never = new LinkedHashMap<String, String>();
		never.put("Asset", "found by the scans of the target environment (its curated fields travel with the target's own curation)");
		never.put("Column", "found by the scans of the target environment");
		never.put("Job", "scan and OpenLineage results");
		never.put("Run", "scan and OpenLineage results");
		never.put("LineageEdge", "scan and OpenLineage results");
		never.put("ProfileSnapshot", "profiling results");
		never.put("ColumnSample", "sample results");
		never.put("Alert", "raised by the module in each environment");
		never.put("TagSuggestion", "suggestions of the target's own scans, reviewed there");
		never.put("TermSuggestion", "suggestions of the target's own scans, reviewed there");
		never.put("AccessRequest", "requests and their decisions belong to the environment where they were filed");
		never.put("AssetView", "usage events");
		never.put("AssetAuditLog", "audit history of the environment");
		never.put("Favorite", "personal: each user's own stars");
		never.put("SavedSearch", "personal: each user's own searches");
		never.put("DashboardWidget", "personal: each user's own dashboard");
		never.put("BackgroundTask", "background tasks of the module");
		never.put("DQRuleRun", "quality execution evidence");
		never.put("DQScoreSnapshot", "quality score history");
		never.put("DQIssue", "tickets raised by the runs of the environment");
		never.put("AssetVolumeSnapshot", "volume and freshness readings");
		never.put("PipelineGateCheck", "answers given to pipelines");
		never.put("MetadataPush", "pushes prepared, approved and applied in one environment (four eyes)");
		never.put("AutomationRun", "automation log");
		never.put("StructureChange", "a plan approved by four eyes for the platform of one environment: moving it would carry decisions taken by others,"
			+ " or reset them; the DDL, dbt and contract files it produces are what travels");
		never.put("StructureChangeItem", "rows of a planned structure change (see StructureChange)");
		never.put("AccessRight", "who uses the catalog: decided by the administrator of each environment (roles differ between environments)");
		NEVER = Collections.unmodifiableMap(never);
	}

	private PromotionModel()
	{
	}

	/** The kinds that move, in import order. */
	public static List<Kind> kinds()
	{
		return PromotionModel.KINDS;
	}

	/** The kind of this code, or null. */
	public static Kind kind(final String pCode)
	{
		for (final Kind kind : PromotionModel.KINDS)
		{
			if (kind.code.equals(pCode))
			{
				return kind;
			}
		}
		return null;
	}

	/** The tables that never move, with the reason. */
	public static Map<String, String> never()
	{
		return PromotionModel.NEVER;
	}

	/** Every table the model decided about: moved or never moved, the children of a moved kind included. */
	public static Set<String> decidedTables()
	{
		final Set<String> out = new LinkedHashSet<String>();
		for (final Kind kind : PromotionModel.KINDS)
		{
			out.add(kind.table);
			if (kind.child != null)
			{
				out.add(kind.child.table);
			}
		}
		out.addAll(PromotionModel.NEVER.keySet());
		return out;
	}

	/** The position of a kind in the import order, or -1. */
	public static int order(final String pCode)
	{
		for (int i = 0; i < PromotionModel.KINDS.size(); i++)
		{
			if (PromotionModel.KINDS.get(i).code.equals(pCode))
			{
				return i;
			}
		}
		return -1;
	}

	/**
	 * What the check announces for an item: {@code created} when the target lacks it, {@code unchanged} when its data hashes the
	 * same, {@code kept} when it differs and {@code keepExisting} asks to leave existing items alone, {@code updated} otherwise.
	 */
	public static String action(final boolean pExists, final boolean pSame, final boolean pKeepExisting)
	{
		if (!pExists)
		{
			return "created";
		}
		if (pSame)
		{
			return "unchanged";
		}
		return pKeepExisting ? "kept" : "updated";
	}

	/**
	 * A key of an asset or column of an EBX source ({@code <sourceId>:<dataspace>/<dataset>/root/...}) with its dataspace replaced
	 * by the one the import maps it to; any other key unchanged. An empty target leaves the key unchanged.
	 */
	public static String mapDataspace(final String pKey, final Map<String, String> pDataspaces)
	{
		if (pKey == null || pDataspaces == null || pDataspaces.isEmpty())
		{
			return pKey;
		}
		final int colon = pKey.indexOf(':');
		final int slash = colon < 0 ? -1 : pKey.indexOf('/', colon + 1);
		if (colon <= 0 || slash <= colon + 1)
		{
			return pKey;
		}
		final String dataspace = pKey.substring(colon + 1, slash);
		final String target = pDataspaces.get(dataspace);
		if (target == null || target.trim().isEmpty() || target.trim().equals(dataspace))
		{
			return pKey;
		}
		return pKey.substring(0, colon + 1) + target.trim() + pKey.substring(slash);
	}

	/** The dataspace a key of an EBX asset or column names, or null. */
	public static String dataspaceOf(final String pKey)
	{
		final int colon = pKey == null ? -1 : pKey.indexOf(':');
		final int slash = colon < 0 ? -1 : pKey.indexOf('/', colon + 1);
		return colon <= 0 || slash <= colon + 1 ? null : pKey.substring(colon + 1, slash);
	}
}
