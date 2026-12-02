package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * The guided creation of a source (2026-12-01): the rules of the wizard and the write, apart from its page so that they
 * are tested without EBX. A source is created with the rights of the user, as from EBX's own form: the source trigger
 * ({@code SourceTrigger}) then creates its ebx-connectors flows, under the user's Connectors rights, exactly as it does
 * for a source typed in the table.
 * <p>
 * The connection list comes from the Connectors dataset read as data ({@link ConnectorsContract}): the two modules share
 * no foreign key, and the catalog never calls the Connectors code to list them.
 */
public final class SourceWizard
{
	public static final int STEP_CONNECTION = 1;
	public static final int STEP_DESCRIPTION = 2;
	public static final int STEP_SCOPE = 3;
	public static final int STEP_REVIEW = 4;

	/** The model's own bounds on the fields the wizard writes. */
	public static final int ID_MAX = 40;
	public static final int LABEL_MAX = 255;
	public static final int CONNECTOR_MAX = 40;
	public static final int SCHEMA_FILTER_MAX = 255;
	public static final int NAMESPACE_MAX = 500;
	public static final int DESCRIPTION_MAX = 4000;
	public static final int SQL_MAX = 4000;

	/** An identifier the flow labels ("Catalog scan: ID") and the asset keys ("ID:qualified name") can carry as it is. */
	static final Pattern ID = Pattern.compile("[A-Z][A-Z0-9_]{0,39}");

	/** The values of {@code Source/platform} and {@code Source/environment}, in the order the page offers them. */
	public static final List<String> PLATFORMS = Collections.unmodifiableList(java.util.Arrays.asList("SNOWFLAKE", "DATABRICKS", "BIGQUERY", "POSTGRESQL", "ORACLE", "SQLSERVER",
		"MYSQL", "H2", "SAP", "SALESFORCE", "EBX", "KAFKA", "FILES", "BI", "OTHER"));
	public static final List<String> ENVIRONMENTS = Collections.unmodifiableList(java.util.Arrays.asList("PROD", "PREPROD", "TEST", "DEV"));

	static final Path SOURCE_OWNER = Path.parse("./owner");

	private SourceWizard()
	{
	}

	/** What the page posts. */
	public static final class Draft
	{
		/** The Connectors connection; empty with {@link #noConnection} for a source known only from lineage events. */
		public String connector = "";
		public boolean noConnection;
		/**
		 * 2026-12-02: the source is filled from an OpenLineage file the user gives the page (no connection). The file never
		 * reaches this class: the page reads it in the browser, keeps it until the source exists, then posts it to
		 * {@code POST /rest/v1/openlineage}, whose events land on this source through {@link #lineageNamespace}, required here.
		 */
		public boolean olFile;
		public String id = "";
		public String label = "";
		public String description = "";
		public String platform = "";
		public String environment = "PROD";
		public String owner = "";
		public String schemaFilter = "";
		public String lineageNamespace = "";
		public String grantSql = "";
		public String revokeSql = "";
	}

	/** One refusal: the step that reopens, the field marked, the message key. */
	public static final class Problem
	{
		public final int step;
		public final String field;
		public final String key;

		Problem(final int pStep, final String pField, final String pKey)
		{
			this.step = pStep;
			this.field = pField;
			this.key = pKey;
		}

		@Override
		public String toString()
		{
			return this.step + "/" + this.field + ":" + this.key;
		}
	}

	/** What the checks compare with, read by the caller. */
	public static final class Reference
	{
		/** Every source id, readable or not: an id is unique in the table. */
		public Set<String> sourceIds = new TreeSet<String>();
		/** The connections the user may see. */
		public Set<String> connectors = new TreeSet<String>();
		/** The people the user may see. */
		public Set<String> people = new TreeSet<String>();
	}

	/** One connection of the Connectors module, as the page shows it. */
	public static final class Connection
	{
		public String id = "";
		public String label = "";
		public String type = "";
		public String host = "";
		public boolean active = true;
		/** The ids of the sources that already name this connection. */
		public List<String> sources = new ArrayList<String>();
	}

	public static final class Result
	{
		public Adaptation source;
		public String error;
	}

	// ------------------------------------------------------------------ rules

	/** Every refusal of a draft, in step order; empty when it can be created. */
	public static List<Problem> problems(final Draft pDraft, final Reference pReference)
	{
		final List<Problem> out = new ArrayList<Problem>();
		if (!pDraft.noConnection)
		{
			if (pDraft.connector.isEmpty()) out.add(new Problem(STEP_CONNECTION, "connector", "source.wizard.problem.connector"));
			else if (!pReference.connectors.contains(pDraft.connector)) out.add(new Problem(STEP_CONNECTION, "connector", "source.wizard.problem.connectorUnknown"));
		}
		if (pDraft.id.isEmpty()) out.add(new Problem(STEP_DESCRIPTION, "id", "source.wizard.problem.idRequired"));
		else if (!SourceWizard.ID.matcher(pDraft.id).matches()) out.add(new Problem(STEP_DESCRIPTION, "id", "source.wizard.problem.idInvalid"));
		else if (pReference.sourceIds.contains(pDraft.id)) out.add(new Problem(STEP_DESCRIPTION, "id", "source.wizard.problem.idTaken"));
		if (pDraft.label.isEmpty()) out.add(new Problem(STEP_DESCRIPTION, "label", "source.wizard.problem.labelRequired"));
		else if (pDraft.label.length() > LABEL_MAX) out.add(new Problem(STEP_DESCRIPTION, "label", "source.wizard.problem.tooLong"));
		if (!PLATFORMS.contains(pDraft.platform)) out.add(new Problem(STEP_DESCRIPTION, "platform", "source.wizard.problem.platform"));
		if (!ENVIRONMENTS.contains(pDraft.environment)) out.add(new Problem(STEP_DESCRIPTION, "environment", "source.wizard.problem.environment"));
		if (!pDraft.owner.isEmpty() && !pReference.people.contains(pDraft.owner)) out.add(new Problem(STEP_DESCRIPTION, "owner", "source.wizard.problem.owner"));
		if (pDraft.description.length() > DESCRIPTION_MAX) out.add(new Problem(STEP_DESCRIPTION, "description", "source.wizard.problem.tooLong"));
		if (pDraft.schemaFilter.length() > SCHEMA_FILTER_MAX) out.add(new Problem(STEP_SCOPE, "schemaFilter", "source.wizard.problem.tooLong"));
		if (pDraft.olFile && pDraft.lineageNamespace.isEmpty()) out.add(new Problem(STEP_SCOPE, "lineageNamespace", "source.wizard.problem.namespaceFile"));
		else if (pDraft.lineageNamespace.length() > NAMESPACE_MAX) out.add(new Problem(STEP_SCOPE, "lineageNamespace", "source.wizard.problem.tooLong"));
		else if (!pDraft.lineageNamespace.isEmpty() && !pDraft.lineageNamespace.contains("://")) out.add(new Problem(STEP_SCOPE, "lineageNamespace", "source.wizard.problem.namespace"));
		if (pDraft.grantSql.length() > SQL_MAX) out.add(new Problem(STEP_SCOPE, "grantSql", "source.wizard.problem.tooLong"));
		if (pDraft.revokeSql.length() > SQL_MAX) out.add(new Problem(STEP_SCOPE, "revokeSql", "source.wizard.problem.tooLong"));
		// an access opened by the catalog must be closable by it
		if (!pDraft.grantSql.isEmpty() && pDraft.revokeSql.isEmpty()) out.add(new Problem(STEP_SCOPE, "revokeSql", "source.wizard.problem.revokeMissing"));
		return out;
	}

	/**
	 * 2026-12-02: the platform an OpenLineage dataset namespace stands for, by its scheme ({@code snowflake://…}: SNOWFLAKE);
	 * {@code OTHER} when the scheme says nothing. The page proposes it for a source filled from a file (same table in
	 * {@code source-wizard.js}, kept equal by {@code SourceWizardTest}).
	 */
	public static String platformForNamespace(final String pNamespace)
	{
		final String n = pNamespace == null ? "" : pNamespace.trim().toLowerCase(Locale.ENGLISH);
		final int at = n.indexOf("://");
		final String scheme = at > 0 ? n.substring(0, at) : "";
		if (scheme.isEmpty()) return "OTHER";
		if (scheme.startsWith("snowflake")) return "SNOWFLAKE";
		if (scheme.startsWith("databricks")) return "DATABRICKS";
		if (scheme.startsWith("bigquery")) return "BIGQUERY";
		if (scheme.startsWith("postgres")) return "POSTGRESQL";
		if (scheme.startsWith("oracle")) return "ORACLE";
		if (scheme.equals("sqlserver") || scheme.equals("mssql") || scheme.equals("azuresql")) return "SQLSERVER";
		if (scheme.equals("mysql") || scheme.equals("mariadb")) return "MYSQL";
		if (scheme.equals("h2")) return "H2";
		if (scheme.equals("kafka")) return "KAFKA";
		if (scheme.equals("ebx")) return "EBX";
		if (scheme.equals("s3") || scheme.equals("s3a") || scheme.equals("gs") || scheme.equals("abfss") || scheme.equals("wasbs") || scheme.equals("hdfs") || scheme.equals("file")) return "FILES";
		return "OTHER";
	}

	/** The platform a connection type stands for; {@code OTHER} for a generic or unknown type. */
	public static String platformFor(final String pType)
	{
		final String type = pType == null ? "" : pType.trim().toLowerCase(Locale.ENGLISH);
		if (type.isEmpty()) return "OTHER";
		final Map<String, String> exact = SourceWizard.PLATFORM_BY_TYPE;
		if (exact.containsKey(type)) return exact.get(type);
		if (type.startsWith("sap")) return "SAP";
		return "OTHER";
	}

	static final Map<String, String> PLATFORM_BY_TYPE = new LinkedHashMap<String, String>();
	static
	{
		PLATFORM_BY_TYPE.put("snowflake", "SNOWFLAKE");
		PLATFORM_BY_TYPE.put("databricks", "DATABRICKS");
		PLATFORM_BY_TYPE.put("bigquery", "BIGQUERY");
		PLATFORM_BY_TYPE.put("postgresql", "POSTGRESQL");
		PLATFORM_BY_TYPE.put("oracle-database", "ORACLE");
		PLATFORM_BY_TYPE.put("sql-server", "SQLSERVER");
		PLATFORM_BY_TYPE.put("azure-sql", "SQLSERVER");
		PLATFORM_BY_TYPE.put("mysql", "MYSQL");
		PLATFORM_BY_TYPE.put("h2", "H2");
		PLATFORM_BY_TYPE.put("salesforce", "SALESFORCE");
		PLATFORM_BY_TYPE.put("ebx", "EBX");
		PLATFORM_BY_TYPE.put("kafka", "KAFKA");
		PLATFORM_BY_TYPE.put("powerbi", "BI");
		for (final String files : new String[] { "sftp", "ftp", "s3", "azure-blob", "gcs", "google-drive", "sharepoint", "onedrive", "sample-file", "hadoop-webhdfs" })
		{
			PLATFORM_BY_TYPE.put(files, "FILES");
		}
	}

	/** The family of a platform, which decides how the scope is asked: schemas, workspaces, dataspaces, or nothing. */
	public static String scopeFamily(final String pPlatform)
	{
		if ("BI".equals(pPlatform)) return "bi";
		if ("EBX".equals(pPlatform)) return "ebx";
		if ("FILES".equals(pPlatform) || "KAFKA".equals(pPlatform) || "SALESFORCE".equals(pPlatform) || "SAP".equals(pPlatform)) return "none";
		return "sql";
	}

	/** A proposed identifier from a connection id or a label: upper case, letters, digits and underscores. */
	public static String suggestId(final String pText)
	{
		if (pText == null) return "";
		// a camel-case connection id keeps its words apart (SnowDemo: SNOW_DEMO)
		String id = java.text.Normalizer.normalize(pText, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase(Locale.ENGLISH)
			.replaceAll("[^A-Z0-9]+", "_")
			.replaceAll("^_+|_+$", "");
		if (!id.isEmpty() && !Character.isLetter(id.charAt(0))) id = "S_" + id;
		if (id.length() > ID_MAX) id = id.substring(0, ID_MAX).replaceAll("_+$", "");
		return id;
	}

	/** The id proposed for a connection: its own id, made unique against the existing sources. */
	public static String suggestId(final String pText, final Set<String> pTaken)
	{
		final String base = SourceWizard.suggestId(pText);
		if (base.isEmpty() || !pTaken.contains(base)) return base;
		for (int i = 2; i < 100; i++)
		{
			final String suffix = "_" + i;
			final String candidate = (base.length() + suffix.length() > ID_MAX ? base.substring(0, ID_MAX - suffix.length()) : base) + suffix;
			if (!pTaken.contains(candidate)) return candidate;
		}
		return base;
	}

	/**
	 * The flows the catalog will most likely create for a connection type, by name ({@code scan}, {@code profile}...): read from
	 * the operations the type is known to offer ({@link CatalogFlows#DECLARED_OPERATIONS}). The real list comes from the
	 * connection itself at creation; an unknown type answers an empty set (the page then says it does not know).
	 */
	public static Set<String> expectedFlows(final String pType, final boolean pGrant)
	{
		final Set<String> out = new LinkedHashSet<String>();
		final Set<String> operations = pType == null ? null : CatalogFlows.DECLARED_OPERATIONS.get(pType.trim().toLowerCase(Locale.ENGLISH));
		if (operations == null) return out;
		if (operations.contains("catalog")) out.add("scan");
		if (operations.contains("profile")) out.add("profile");
		if (operations.contains("sample")) out.add("sample");
		if (operations.contains("usage")) out.add("usage");
		if (operations.contains("lineage")) out.add("lineage");
		if (operations.contains("refreshes")) out.add("jobs");
		if (operations.contains("execute") && pGrant)
		{
			out.add("grant");
			out.add("revoke");
		}
		return out;
	}

	/** Whether the type can run the access statements (an {@code execute} operation). */
	public static boolean canGrant(final String pType)
	{
		final Set<String> operations = pType == null ? null : CatalogFlows.DECLARED_OPERATIONS.get(pType.trim().toLowerCase(Locale.ENGLISH));
		return operations != null && operations.contains("execute");
	}

	/** Whether the type is known to be scannable by the catalog. */
	public static boolean scannable(final String pType)
	{
		final Set<String> operations = pType == null ? null : CatalogFlows.DECLARED_OPERATIONS.get(pType.trim().toLowerCase(Locale.ENGLISH));
		return operations != null && operations.contains("catalog");
	}

	/** The host of a base URL, for the card (never the path, the query or a user name). */
	public static String host(final String pBaseUrl)
	{
		if (pBaseUrl == null || pBaseUrl.trim().isEmpty()) return "";
		String rest = pBaseUrl.trim();
		final int scheme = rest.indexOf("://");
		if (scheme >= 0) rest = rest.substring(scheme + 3);
		else if (rest.startsWith("jdbc:")) return "";
		final int end = SourceWizard.firstOf(rest, '/', '?', '#', ';');
		if (end >= 0) rest = rest.substring(0, end);
		final int at = rest.lastIndexOf('@');
		if (at >= 0) rest = rest.substring(at + 1);
		return rest;
	}

	private static int firstOf(final String pText, final char... pChars)
	{
		int best = -1;
		for (final char c : pChars)
		{
			final int i = pText.indexOf(c);
			if (i >= 0 && (best < 0 || i < best)) best = i;
		}
		return best;
	}

	static String orNull(final String pValue)
	{
		return pValue == null || pValue.trim().isEmpty() ? null : pValue.trim();
	}

	// ------------------------------------------------------------------ reads

	/** The connections of the Connectors module the user may see, with the sources that already name each; empty without the module. */
	public static List<Connection> connections(final Adaptation pCatalog, final Session pSession)
	{
		final List<Connection> out = new ArrayList<Connection>();
		final Adaptation connectors = ConnectorsContract.dataset(pCatalog.getHome().getRepository(), ConnectorsContract.Feature.FLOWS);
		if (connectors == null) return out;
		final Map<String, List<String>> used = new LinkedHashMap<String, List<String>>();
		for (final Adaptation source : Tagging.rows(pCatalog.getTable(CatalogPaths.SOURCE).createRequest()))
		{
			final String connector = source.getString(CatalogPaths.Source.CONNECTOR);
			if (connector == null || connector.trim().isEmpty()) continue;
			if (!used.containsKey(connector.trim())) used.put(connector.trim(), new ArrayList<String>());
			used.get(connector.trim()).add(source.getString(CatalogPaths.Source.ID));
		}
		final AdaptationTable table = connectors.getTable(ConnectorsContract.Connector.TABLE);
		final com.onwbp.adaptation.Request request = table.createRequest();
		if (pSession != null) request.setSession(pSession);
		final java.util.List<Adaptation> rows;
		try
		{
			rows = Tagging.rows(request);
		}
		catch (final RuntimeException denied)
		{
			return out; // the table is hidden from the user: no connection to offer
		}
		for (final Adaptation row : rows)
		{
			final Connection c = new Connection();
			c.id = SourceWizard.text(row, ConnectorsContract.Connector.ID);
			c.label = SourceWizard.text(row, ConnectorsContract.Connector.LABEL);
			c.type = SourceWizard.text(row, ConnectorsContract.Connector.TYPE);
			c.host = SourceWizard.host(SourceWizard.text(row, ConnectorsContract.Connector.BASE_URL));
			c.active = !Boolean.FALSE.equals(row.get(ConnectorsContract.Connector.ACTIVE));
			if (used.containsKey(c.id)) c.sources = used.get(c.id);
			out.add(c);
		}
		return out;
	}

	static String text(final Adaptation pRecord, final Path pPath)
	{
		try
		{
			final Object value = pRecord.get(pPath);
			return value == null ? "" : String.valueOf(value).trim();
		}
		catch (final RuntimeException hidden)
		{
			return "";
		}
	}

	// ------------------------------------------------------------------ the write

	/** Creates the source with the user's rights; its trigger creates the flows. */
	public static Result create(final Adaptation pDataset, final Session pSession, final Draft pDraft)
	{
		final Result out = new Result();
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				final AdaptationTable sources = pDataset.getTable(CatalogPaths.SOURCE);
				final ValueContextForUpdate row = pContext.getContextForNewOccurrence(sources);
				row.setValue(pDraft.id, CatalogPaths.Source.ID);
				row.setValue(pDraft.label.trim(), CatalogPaths.Source.LABEL);
				row.setValue(SourceWizard.orNull(pDraft.description), CatalogPaths.Source.DESCRIPTION);
				row.setValue(pDraft.platform, CatalogPaths.Source.PLATFORM);
				row.setValue(pDraft.environment, CatalogPaths.Source.ENVIRONMENT);
				row.setValue(pDraft.noConnection ? null : SourceWizard.orNull(pDraft.connector), CatalogPaths.Source.CONNECTOR);
				row.setValue(SourceWizard.orNull(pDraft.schemaFilter), CatalogPaths.Source.SCHEMA_FILTER);
				row.setValue(SourceWizard.orNull(pDraft.lineageNamespace), CatalogPaths.Source.LINEAGE_NAMESPACE);
				row.setValue(SourceWizard.orNull(pDraft.grantSql), CatalogPaths.Source.GRANT_SQL);
				row.setValue(SourceWizard.orNull(pDraft.revokeSql), CatalogPaths.Source.REVOKE_SQL);
				if (pDataset.getTable(CatalogPaths.SOURCE).getTableOccurrenceRootNode().getNode(SourceWizard.SOURCE_OWNER) != null)
				{
					row.setValue(SourceWizard.orNull(pDraft.owner), SourceWizard.SOURCE_OWNER);
				}
				out.source = pContext.doCreateOccurrence(row, sources);
			}
		});
		if (result.hasFailed())
		{
			out.source = null;
			out.error = result.getExceptionFullMessage(pSession == null ? Locale.ENGLISH : pSession.getLocale());
		}
		return out;
	}
}
