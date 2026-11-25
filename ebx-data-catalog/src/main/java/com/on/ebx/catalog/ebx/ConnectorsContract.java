package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.LoggingCategory;

/**
 * Audit D-18 (wave 10, the smallest safe step): every data structure of ebx-connectors the catalog reads or writes, in one
 * place. The catalog never calls the Java code of ebx-connectors (each module has its own class loader): it reads the
 * Connectors dataset as data (connectors, their properties, mappings, publication reports) and writes its own flows
 * there as mappings. Those tables are not a versioned contract of ebx-connectors, so this class names each table and field
 * the catalog uses, grouped by the feature that needs them ({@link Feature}), and checks them against the model actually
 * installed:
 * <ul>
 * <li>at startup ({@link #check}): one log line, INFO when everything is there, WARN listing what is missing and which
 * features are therefore off;</li>
 * <li>at each use ({@link #dataset(Repository, Feature)}): the dataset only when the feature's tables and fields exist, so
 * that a feature whose structures changed is turned off with a message ({@link #unavailable}) instead of failing later on
 * an unknown path (a {@code PathAccessException}, a field silently not written).</li>
 * </ul>
 * No path of the Connectors model appears anywhere else in the module: add it here, to the feature that needs it.
 * <p>
 * What ebx-connectors should offer instead (reported to its owner): an in-JVM call "ask the language model" taking the
 * connector, the system and user prompts, the answer size and the timeout, under a right a catalog steward holds; and a
 * versioned "flows" API to declare and run a mapping by label, so that the catalog no longer writes mapping rows.
 */
public final class ConnectorsContract
{
	private ConnectorsContract()
	{
	}

	/** Where ebx-connectors keeps its configuration (its own default; the module has no property to move it). */
	public static final String DATASPACE = "Connectors";
	public static final String DATASET = "Connectors";

	/** {@code /root/Connector}: one connection. */
	public static final class Connector
	{
		public static final Path TABLE = Path.parse("/root/Connector");
		public static final Path ID = Path.parse("./id");
		public static final Path LABEL = Path.parse("./label");
		public static final Path TYPE = Path.parse("./type");
		public static final Path ACTIVE = Path.parse("./active");
		public static final Path BASE_URL = Path.parse("./baseUrl");
		public static final Path AUTH_TYPE = Path.parse("./authType");
		public static final Path API_KEY_HEADER = Path.parse("./apiKeyHeader");
		public static final Path API_KEY = Path.parse("./apiKey");
		public static final Path CONNECT_TIMEOUT_MS = Path.parse("./connectTimeoutMs");
		public static final Path READ_TIMEOUT_MS = Path.parse("./readTimeoutMs");
	}

	/** {@code /root/ConnectorProperty}: the free properties of a connector (model, provider, account...). */
	public static final class ConnectorProperty
	{
		public static final Path TABLE = Path.parse("/root/ConnectorProperty");
		public static final Path CONNECTOR = Path.parse("./connector");
		public static final Path KEY = Path.parse("./key");
		public static final Path VALUE = Path.parse("./value");
	}

	/** {@code /root/Mapping}: a flow (connector operation bound to an EBX table). */
	public static final class Mapping
	{
		public static final Path TABLE = Path.parse("/root/Mapping");
		public static final Path ID = Path.parse("./id");
		public static final Path CONNECTOR = Path.parse("./connector");
		public static final Path OPERATION = Path.parse("./operation");
		public static final Path DIRECTION = Path.parse("./direction");
		public static final Path LABEL = Path.parse("./label");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path DATASPACE = Path.parse("./dataspace");
		public static final Path DATASET = Path.parse("./dataset");
		public static final Path TABLE_PATH = Path.parse("./tablePath");
		public static final Path ACTIVE = Path.parse("./active");
		public static final Path PARENT = Path.parse("./parent");
		public static final Path COLLECTION_PATH = Path.parse("./collectionPath");
		public static final Path PARENT_LINK_FIELD = Path.parse("./parentLinkField");
		public static final Path CHILD_KEY_FIELDS = Path.parse("./childKeyFields");
		public static final Path CHILD_FILTER = Path.parse("./childFilter");
		public static final Path DELETE_MISSING = Path.parse("./deleteMissing");
		public static final Path ITEMS_PATH = Path.parse("./itemsPath");
		public static final Path KEY_PREDICATE = Path.parse("./keyPredicate");
		public static final Path CREATE_IF_MISSING = Path.parse("./createIfMissing");
	}

	/** {@code /root/MappingInput}: an input of a flow (key {@code <mapping>|<name>}). */
	public static final class MappingInput
	{
		public static final Path TABLE = Path.parse("/root/MappingInput");
		public static final Path MAPPING = Path.parse("./mapping");
		public static final Path NAME = Path.parse("./name");
		public static final Path EXPRESSION = Path.parse("./expression");
	}

	/** {@code /root/MappingRule}: a field rule of a flow. */
	public static final class MappingRule
	{
		public static final Path TABLE = Path.parse("/root/MappingRule");
		public static final Path MAPPING = Path.parse("./mapping");
		public static final Path POSITION = Path.parse("./position");
		public static final Path SOURCE_PATH = Path.parse("./sourcePath");
		public static final Path TARGET_PATH = Path.parse("./targetPath");
		public static final Path TRANSFORMATION = Path.parse("./transformation");
		public static final Path POLICY = Path.parse("./policy");
		public static final Path ACTIVE = Path.parse("./active");
	}

	/** {@code /root/Publication}: the run of a data product publication, with its report. */
	public static final class Publication
	{
		public static final Path TABLE = Path.parse("/root/Publication");
		public static final Path REPORT = Path.parse("./report");
	}

	/**
	 * The demonstration connector the installer creates when {@code -Debx.catalog.seedDemo=true}: field (relative path of
	 * {@code /root/Connector}) and value. A field the installed model lacks is skipped (a demo, not a feature).
	 */
	static final String[][] DEMO_H2_CONNECTOR = {
		{ "./id", "CatalogDemoH2" }, { "./label", "Data catalog demo warehouse (H2)" }, { "./type", "h2" },
		// NONE, not BASIC: the H2 "sa" account has no password and BASIC is validated as incomplete without one
		{ "./baseUrl", "jdbc:h2:tcp://localhost:9092/catalogdemo" }, { "./authType", "NONE" }, { "./username", "sa" },
		{ "./active", "true" }, { "./trust", "60" }, { "./category", "DATABASE" },
		{ "./description", "Demonstration warehouse of the Data catalog: schemas SALES, FINANCE, HR, PRODUCT, MARKETING and REFERENCE of the catalogdemo H2 database "
			+ "(created by data-catalog-module/demo/load_demo.sh). Scanned and profiled by the DEMO_H2 source." } };

	/** What the catalog does with ebx-connectors, each feature with the structures it needs. */
	public enum Feature
	{
		/** the flows of a source (scan, profile, sample, usage, lineage, grant, revoke, alerts, Collibra), their screens and the coverage of a port */
		FLOWS,
		/** the language-model passes and the choice of their connector */
		LANGUAGE_MODEL,
		/** the field contract of an output port, read from the report of its publication */
		PUBLICATION_REPORT,
		/** the plain properties of a connector (the account and warehouse of a publication target, in the MCP contract) */
		CONNECTOR_PROPERTIES
	}

	private static final Map<Feature, Map<Path, Path[]>> REQUIRED = new EnumMap<Feature, Map<Path, Path[]>>(Feature.class);
	static
	{
		final Map<Path, Path[]> flows = new LinkedHashMap<Path, Path[]>();
		flows.put(Connector.TABLE, new Path[] { Connector.ID, Connector.TYPE });
		flows.put(Mapping.TABLE, new Path[] { Mapping.ID, Mapping.CONNECTOR, Mapping.OPERATION, Mapping.DIRECTION, Mapping.LABEL, Mapping.DESCRIPTION,
			Mapping.DATASPACE, Mapping.DATASET, Mapping.TABLE_PATH, Mapping.ACTIVE, Mapping.PARENT, Mapping.COLLECTION_PATH, Mapping.PARENT_LINK_FIELD,
			Mapping.CHILD_KEY_FIELDS, Mapping.CHILD_FILTER, Mapping.DELETE_MISSING, Mapping.ITEMS_PATH, Mapping.KEY_PREDICATE, Mapping.CREATE_IF_MISSING });
		flows.put(MappingInput.TABLE, new Path[] { MappingInput.MAPPING, MappingInput.NAME, MappingInput.EXPRESSION });
		flows.put(MappingRule.TABLE, new Path[] { MappingRule.MAPPING, MappingRule.POSITION, MappingRule.SOURCE_PATH, MappingRule.TARGET_PATH,
			MappingRule.TRANSFORMATION, MappingRule.POLICY, MappingRule.ACTIVE });
		ConnectorsContract.REQUIRED.put(Feature.FLOWS, flows);
		final Map<Path, Path[]> model = new LinkedHashMap<Path, Path[]>();
		model.put(Connector.TABLE, new Path[] { Connector.ID, Connector.LABEL, Connector.TYPE, Connector.ACTIVE, Connector.BASE_URL, Connector.AUTH_TYPE,
			Connector.API_KEY_HEADER, Connector.API_KEY, Connector.CONNECT_TIMEOUT_MS, Connector.READ_TIMEOUT_MS });
		model.put(ConnectorProperty.TABLE, new Path[] { ConnectorProperty.CONNECTOR, ConnectorProperty.KEY, ConnectorProperty.VALUE });
		ConnectorsContract.REQUIRED.put(Feature.LANGUAGE_MODEL, model);
		final Map<Path, Path[]> report = new LinkedHashMap<Path, Path[]>();
		report.put(Publication.TABLE, new Path[] { Publication.REPORT });
		ConnectorsContract.REQUIRED.put(Feature.PUBLICATION_REPORT, report);
		final Map<Path, Path[]> properties = new LinkedHashMap<Path, Path[]>();
		properties.put(ConnectorProperty.TABLE, new Path[] { ConnectorProperty.CONNECTOR, ConnectorProperty.KEY, ConnectorProperty.VALUE });
		ConnectorsContract.REQUIRED.put(Feature.CONNECTOR_PROPERTIES, properties);
	}

	/** The tables and fields a feature needs, table by table. */
	public static Map<Path, Path[]> required(final Feature pFeature)
	{
		return Collections.unmodifiableMap(ConnectorsContract.REQUIRED.get(pFeature));
	}

	/** Answers whether a node exists in the installed model; the EBX schema in production, a set of paths in the tests. */
	interface Model
	{
		boolean has(Path pTable, Path pField);
	}

	/** What a feature lacks in a model, as {@code /root/Table} or {@code /root/Table/field}; empty when nothing. Pure. */
	static List<String> missing(final Model pModel, final Feature pFeature)
	{
		final List<String> out = new ArrayList<String>();
		for (final Map.Entry<Path, Path[]> table : ConnectorsContract.REQUIRED.get(pFeature).entrySet())
		{
			if (!pModel.has(table.getKey(), null))
			{
				out.add(table.getKey().format());
				continue;
			}
			for (final Path field : table.getValue())
			{
				if (!pModel.has(table.getKey(), field))
				{
					out.add(table.getKey().format() + "/" + field.format().substring(2));
				}
			}
		}
		return out;
	}

	/** The model of an installed Connectors dataset. */
	static Model modelOf(final Adaptation pDataset)
	{
		final SchemaNode root = pDataset.getSchemaNode();
		return new Model()
		{
			@Override
			public boolean has(final Path pTable, final Path pField)
			{
				final SchemaNode table = root.getNode(pTable);
				if (table == null || !table.isTableNode())
				{
					return false;
				}
				return pField == null || table.getTableOccurrenceRootNode().getNode(pField) != null;
			}
		};
	}

	/** Schema already checked, and what each feature lacked in it: EBX answers the same SchemaNode until the model is recompiled. */
	private static volatile Object checkedSchema;
	private static volatile Map<Feature, List<String>> checkedMissing = Collections.emptyMap();

	private static Map<Feature, List<String>> missing(final Adaptation pDataset)
	{
		final SchemaNode schema = pDataset.getSchemaNode();
		if (schema == ConnectorsContract.checkedSchema)
		{
			return ConnectorsContract.checkedMissing;
		}
		final Model model = ConnectorsContract.modelOf(pDataset);
		final Map<Feature, List<String>> out = new EnumMap<Feature, List<String>>(Feature.class);
		for (final Feature feature : Feature.values())
		{
			out.put(feature, Collections.unmodifiableList(ConnectorsContract.missing(model, feature)));
		}
		ConnectorsContract.checkedMissing = out;
		ConnectorsContract.checkedSchema = schema;
		return out;
	}

	/** The Connectors dataset as installed, null when ebx-connectors is not installed on this repository (no check of the features). */
	public static Adaptation installed(final Repository pRepository)
	{
		final AdaptationHome home = pRepository == null ? null : pRepository.lookupHome(HomeKey.forBranchName(ConnectorsContract.DATASPACE));
		return home == null ? null : home.findAdaptationOrNull(AdaptationName.forName(ConnectorsContract.DATASET));
	}

	/** The Connectors dataset when the feature's tables and fields exist in it; null when the module is absent or the feature is off. */
	public static Adaptation dataset(final Repository pRepository, final Feature pFeature)
	{
		final Adaptation dataset = ConnectorsContract.installed(pRepository);
		return dataset == null || !ConnectorsContract.missing(dataset).get(pFeature).isEmpty() ? null : dataset;
	}

	/** What the feature lacks in the installed Connectors model; empty when it is usable or when the module is absent. */
	public static List<String> missing(final Repository pRepository, final Feature pFeature)
	{
		final Adaptation dataset = ConnectorsContract.installed(pRepository);
		return dataset == null ? Collections.<String> emptyList() : ConnectorsContract.missing(dataset).get(pFeature);
	}

	/**
	 * Why the feature cannot be used, in the user's language (the module absent, or the structures it lacks); null when it
	 * can. For a notice on a screen or an error of a route.
	 */
	public static String unavailable(final Repository pRepository, final Feature pFeature, final Locale pLocale)
	{
		if (ConnectorsContract.installed(pRepository) == null)
		{
			return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, "connectors.absent");
		}
		final List<String> missing = ConnectorsContract.missing(pRepository, pFeature);
		return missing.isEmpty() ? null
			: com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, "connectors.incompatible",
				com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, "connectors.feature." + pFeature.name()), ConnectorsContract.join(missing));
	}

	/** The same in English, for the log and the reports of the installer. */
	public static String unavailable(final Repository pRepository, final Feature pFeature)
	{
		return ConnectorsContract.unavailable(pRepository, pFeature, Locale.ENGLISH);
	}

	/** Repository startup: says once what the installed ebx-connectors offers the catalog. Never throws. */
	public static void check(final Repository pRepository, final LoggingCategory pLog)
	{
		try
		{
			final Adaptation dataset = ConnectorsContract.installed(pRepository);
			if (dataset == null)
			{
				pLog.info("[data-catalog] ebx-connectors contract: the Connectors dataset is not installed (yet: ebx-connectors may create it at its own start);"
					+ " until it is, flows, language-model passes and publication reports are off");
				return;
			}
			final Map<Feature, List<String>> missing = ConnectorsContract.missing(dataset);
			final StringBuilder off = new StringBuilder();
			for (final Map.Entry<Feature, List<String>> entry : missing.entrySet())
			{
				if (!entry.getValue().isEmpty())
				{
					off.append(off.length() > 0 ? "; " : "").append(entry.getKey()).append(" off, missing ").append(ConnectorsContract.join(entry.getValue()));
				}
			}
			if (off.length() == 0)
			{
				pLog.info("[data-catalog] ebx-connectors contract: every table and field the catalog uses exists (" + Feature.values().length + " features)");
			}
			else
			{
				pLog.warn("[data-catalog] ebx-connectors contract: the installed ebx-connectors does not have what the catalog uses: " + off
					+ ". Those features are turned off and say so on screen; install the ebx-connectors build that goes with this catalog.");
			}
		}
		catch (final RuntimeException ex)
		{
			pLog.warn("[data-catalog] ebx-connectors contract not checked: " + ex);
		}
	}

	private static String join(final List<String> pItems)
	{
		final StringBuilder sb = new StringBuilder();
		for (final String item : pItems)
		{
			sb.append(sb.length() > 0 ? ", " : "").append(item);
		}
		return sb.toString();
	}
}
