package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * The ebx-connectors flows that feed the catalog for one {@code Source}: a scan feed
 * ({@code catalog} operation → Asset + Column) and a profile feed ({@code profile} → ProfileSnapshot).
 * <p>
 * Audit D-18 (wave 11): each flow is declared once ({@link FlowSpec}, {@link #specs}) and, when ebx-connectors offers its
 * contract ({@link ConnectorsContractClient}), sent to it by label ({@code flows.get} / {@code flows.put}): Connectors writes
 * the mapping with its own code and checks, under the session's Connectors rights. With an older ebx-connectors (or
 * {@code -Debx.catalog.flows.via=tables}) the same declaration is written as rows into the {@code Connectors} dataset
 * (Mapping, MappingInput, MappingRule), exactly as an administrator would in the UI; this class never calls ebx-connectors
 * Java code (each module has its own class loader). Idempotent either way: a flow whose label already exists keeps its id
 * and its administrator's changes, apart from the upgrades listed in {@link #edit}.
 */
public final class CatalogFlows
{
	private CatalogFlows()
	{
	}

	// audit D-18: every structure of ebx-connectors is named and checked in ConnectorsContract
	static final Path MAPPING = ConnectorsContract.Mapping.TABLE;
	static final Path MAPPING_INPUT = ConnectorsContract.MappingInput.TABLE;
	static final Path MAPPING_RULE = ConnectorsContract.MappingRule.TABLE;
	static final Path CONNECTOR = ConnectorsContract.Connector.TABLE;
	/**
	 * The {@code tables} input of the profile and sample flows: every table, unless the run passes the
	 * run-time input {@code tables} (the "Re-profile this table" button of an asset, a scheduled task
	 * or a REST call with {@code inputs=tables=SCHEMA.TABLE}).
	 */
	static final String TABLES_INPUT = "${param.tables|default(*)}";

	/**
	 * Audit D-07: a foreign key to an asset or a column holds its natural key ({@code assetKey}, {@code columnKey}), which
	 * is also what the catalog documents of ebx-connectors carry. The lookup still goes through the table so that a key
	 * the catalog does not know leaves the foreign key empty instead of dangling. For a single-field string key the
	 * formatted primary key EBX expects in the foreign key is the raw value, so the field itself is the right result.
	 */
	static final String ASSET_LOOKUP = "lookup(/root/Asset,./assetKey,./assetKey)";
	static final String COLUMN_LOOKUP = "lookup(/root/Column,./columnKey,./columnKey)";

	/**
	 * What the flows created before natural keys say (they looked the integer id up, or went from it to a field) and
	 * what they must say now. {@link #upgradeLegacyLookups} rewrites them in place, in the rules and the inputs of the
	 * catalog's own flows only: an administrator's own change of these texts is left alone.
	 */
	static final String[][] LEGACY_LOOKUPS = {
		{ "lookup(/root/Asset,./assetKey,./id)", CatalogFlows.ASSET_LOOKUP },
		{ "lookup(/root/Column,./columnKey,./id)", CatalogFlows.COLUMN_LOOKUP },
		{ "lookup(/root/Asset,./id,./qualifiedName)", "lookup(/root/Asset,./assetKey,./qualifiedName)" },
		{ "lookup(/root/Asset,./id,./source)", "lookup(/root/Asset,./assetKey,./source)" },
		{ "lookup(/root/Column,./id,./name)", "lookup(/root/Column,./columnKey,./name)" } };

	/** A transformation or input expression with its pre-D-07 lookups rewritten; the same text when it has none. Pure. */
	static String upgradedLookups(final String pText)
	{
		if (pText == null || pText.indexOf("./id") < 0)
		{
			return pText;
		}
		String out = pText;
		for (final String[] legacy : CatalogFlows.LEGACY_LOOKUPS)
		{
			out = out.replace(legacy[0], legacy[1]);
		}
		return out;
	}

	/**
	 * Rewrites the pre-D-07 lookups of the mappings with these labels (rules and inputs), in the current procedure.
	 * Idempotent, and a no-op once done; returns the number of rows changed.
	 */
	static int upgradeLegacyLookups(final ProcedureContext pContext, final Adaptation pConnectors, final String... pLabels) throws Exception
	{
		int changed = 0;
		for (final String label : pLabels)
		{
			final Adaptation mapping = CatalogFlows.byLabel(pConnectors, label);
			if (mapping == null)
			{
				continue;
			}
			final Object id = mapping.get(ConnectorsContract.Mapping.ID);
			changed += CatalogFlows.upgradeColumn(pContext, pConnectors.getTable(CatalogFlows.MAPPING_RULE), id, ConnectorsContract.MappingRule.TRANSFORMATION);
			changed += CatalogFlows.upgradeColumn(pContext, pConnectors.getTable(CatalogFlows.MAPPING_INPUT), id, ConnectorsContract.MappingInput.EXPRESSION);
		}
		return changed;
	}

	/**
	 * Audit D-07: the rules of existing flows that write a primary-key field (ProfileSnapshot column and profileDate,
	 * LineageEdge edgeKey) on every run become IF_EMPTY, so that a run never rewrites the key of a row it found. Returns
	 * the number of rules changed.
	 */
	static int upgradeKeyPolicies(final ProcedureContext pContext, final Adaptation pConnectors, final String pLabel, final String... pTargets) throws Exception
	{
		final Adaptation mapping = CatalogFlows.byLabel(pConnectors, pLabel);
		if (mapping == null)
		{
			return 0;
		}
		int changed = 0;
		final AdaptationTable table = pConnectors.getTable(CatalogFlows.MAPPING_RULE);
		for (final String target : pTargets)
		{
			final Request request = table.createRequest();
			request.setXPathFilter("./mapping='" + mapping.get(ConnectorsContract.Mapping.ID) + "' and ./targetPath='" + target + "' and ./policy='ALWAYS'");
			final List<Adaptation> rows = new ArrayList<Adaptation>();
			final RequestResult result = request.execute();
			try
			{
				for (Adaptation row = result.nextAdaptation(); row != null; row = result.nextAdaptation())
				{
					rows.add(row);
				}
			}
			finally
			{
				result.close();
			}
			for (final Adaptation row : rows)
			{
				final ValueContextForUpdate update = pContext.getContext(row.getAdaptationName());
				update.setValueFromXsString("IF_EMPTY", ConnectorsContract.MappingRule.POLICY);
				pContext.doModifyContent(row, update);
				changed++;
			}
		}
		return changed;
	}

	private static int upgradeColumn(final ProcedureContext pContext, final AdaptationTable pTable, final Object pMapping, final Path pField) throws Exception
	{
		final Request request = pTable.createRequest();
		request.setXPathFilter("./mapping='" + pMapping + "' and contains(" + pField.format() + ",'./id')");
		final List<Adaptation> rows = new ArrayList<Adaptation>();
		final RequestResult result = request.execute();
		try
		{
			for (Adaptation row = result.nextAdaptation(); row != null; row = result.nextAdaptation())
			{
				rows.add(row);
			}
		}
		finally
		{
			result.close();
		}
		int changed = 0;
		for (final Adaptation row : rows)
		{
			final String before = row.getString(pField);
			final String after = CatalogFlows.upgradedLookups(before);
			if (after != null && !after.equals(before))
			{
				final ValueContextForUpdate update = pContext.getContext(row.getAdaptationName());
				update.setValue(after, pField);
				pContext.doModifyContent(row, update);
				changed++;
			}
		}
		return changed;
	}

	static String scanLabel(final String pSourceId)
	{
		return "Catalog scan: " + pSourceId;
	}

	static String columnsLabel(final String pSourceId)
	{
		return "Catalog scan columns: " + pSourceId;
	}

	static String profileLabel(final String pSourceId)
	{
		return "Catalog profile: " + pSourceId;
	}

	static String sampleLabel(final String pSourceId)
	{
		return "Catalog sample: " + pSourceId;
	}

	/**
	 * The Connectors dataset for the flows, or null when the module is not installed on this repository or lacks a table or
	 * field the flows use (audit D-18: {@link ConnectorsContract#unavailable} says which).
	 */
	public static Adaptation connectorsDataset(final Repository pRepository)
	{
		return ConnectorsContract.dataset(pRepository, ConnectorsContract.Feature.FLOWS);
	}

	/**
	 * Creates the missing flows of a source. Returns a short report; never throws — a missing
	 * Connectors module or connector is reported and logged, the source itself stays valid.
	 */
	public static String ensure(final Repository pRepository, final Session pSession, final Adaptation pSource, final LoggingCategory pLog)
	{
		final String sourceId = pSource.getString(CatalogPaths.Source.ID);
		final String connectorId = pSource.getString(CatalogPaths.Source.CONNECTOR);
		if (connectorId == null || connectorId.trim().isEmpty())
		{
			return "source " + sourceId + ": no connector set, no flow created";
		}
		final Adaptation connectors = CatalogFlows.connectorsDataset(pRepository);
		if (connectors == null)
		{
			final String why = ConnectorsContract.unavailable(pRepository, ConnectorsContract.Feature.FLOWS);
			pLog.warn("[data-catalog] source " + sourceId + ": flows not created: " + why);
			return "source " + sourceId + ": no flow created: " + why;
		}
		if (connectors.getTable(CatalogFlows.CONNECTOR).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(connectorId.trim())) == null)
		{
			pLog.warn("[data-catalog] source " + sourceId + ": connector '" + connectorId + "' does not exist in the Connectors dataset");
			return "source " + sourceId + ": connector '" + connectorId + "' not found, no flow created";
		}
		if (CatalogFlows.viaContract())
		{
			// audit D-18 (wave 11): declared through ebx-connectors' contract, under the session's Connectors rights
			return CatalogFlows.ensureViaContract(pSession, connectors, pSource, connectorId.trim(), pLog);
		}
		final String schemas = pSource.getString(CatalogPaths.Source.SCHEMA_FILTER);
		final int[] created = new int[1];
		final int[] deactivated = new int[1];
		final int[] upgraded = new int[1];
		final boolean[] unavailable = new boolean[1];
		final String[] problem = { "" };
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, connectors.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				final String connector = connectorId.trim();
				final String schemaFilter = schemas == null ? "" : schemas.trim();
				// only the flows whose operation the connector offers: a Kafka topic has no grant, a REST API no catalog at all
				final java.util.Set<String> offered = CatalogFlows.operations(pContext, connectors, connector);
				problem[0] = CatalogFlows.operationsProblem;
				if (offered.isEmpty())
				{
					unavailable[0] = true;
					return;
				}
				deactivated[0] = CatalogFlows.deactivateUnsupported(pContext, connectors, sourceId, offered);
				// audit D-18 (wave 11): the flows are declared once (FlowSpec, specs); here they are written as mapping rows,
				// the fallback for an ebx-connectors that does not offer its contract (ensureViaContract otherwise)
				for (final FlowSpec spec : CatalogFlows.specs(SourceInfo.of(pSource, connector, CatalogFlows.connectorType(connectors, connector), offered)).values())
				{
					if (CatalogFlows.byLabel(connectors, spec.label) == null)
					{
						spec.write(pContext, connectors, connector);
						created[0] += spec.mappings();
					}
				}
				// flows that already existed follow a later change of the schema filter
				for (final String label : new String[] { CatalogFlows.scanLabel(sourceId), CatalogFlows.profileLabel(sourceId), CatalogFlows.sampleLabel(sourceId),
					CatalogFlows.usageLabel(sourceId), CatalogFlows.lineageLabel(sourceId), CatalogFlows.jobsLabel(sourceId) })
				{
					CatalogFlows.syncInput(pContext, connectors, label, "schemas", schemaFilter);
				}
				// audit D-07: flows created when assets and columns had integer ids look the natural key up instead
				upgraded[0] = CatalogFlows.upgradeLegacyLookups(pContext, connectors, CatalogFlows.profileLabel(sourceId), CatalogFlows.sampleLabel(sourceId),
					CatalogFlows.lineageLabel(sourceId), CatalogFlows.jobsLabel(sourceId), AccessRequests.grantLabel(sourceId), AccessRequests.revokeLabel(sourceId))
					+ CatalogFlows.upgradeKeyPolicies(pContext, connectors, CatalogFlows.profileLabel(sourceId), "./column", "./profileDate")
					+ CatalogFlows.upgradeKeyPolicies(pContext, connectors, CatalogFlows.lineageLabel(sourceId), "./edgeKey");
				// flows created before run-time inputs (lot 18) still say tables=*: they learn to read
				// ${param.tables}; a value customised by an administrator is left alone
				for (final String label : new String[] { CatalogFlows.profileLabel(sourceId), CatalogFlows.sampleLabel(sourceId) })
				{
					CatalogFlows.upgradeInput(pContext, connectors, label, "tables", "*", CatalogFlows.TABLES_INPUT);
				}

				// source-owned metadata stays separate from locally curated governance
				if (offered.contains("catalog"))
				{
					for (final String field : CatalogFlows.SCAN_SOURCE_FIELDS)
					{
						CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.scanLabel(sourceId), field, "./" + field, "ALWAYS");
					}
					for (final String field : CatalogFlows.COLUMN_SOURCE_FIELDS)
					{
						CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.columnsLabel(sourceId), field, "./" + field, "ALWAYS");
					}
					// gone columns (2026-10-17): flows created before learn the two rules that feed ColumnPresence
					CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.scanLabel(sourceId), "columnsComplete", "./columnsComplete", "ALWAYS");
					CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.scanLabel(sourceId), "scannedAt", "./columnsScannedAt", "ALWAYS");
				}
				if (offered.contains("glossary"))
				{
					for (final String field : CatalogFlows.GLOSSARY_SOURCE_FIELDS)
					{
						CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.glossaryLabel(sourceId), field, "./" + field, "ALWAYS");
					}
				}

				// profile flows created before the method was recorded (lot 20) learn its two rules
				CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.profileLabel(sourceId), "method", "./method", "ALWAYS");
				CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.profileLabel(sourceId), "sampleSize", "./sampleSize", "ALWAYS");
				// scan flows created before the read recipe existed (lot 27) learn its three rules: a re-scan of an
				// existing source fills readRecipe/scanOrigin/scanState from here on.
				CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.scanLabel(sourceId), "readRecipe", "./readRecipe", "ALWAYS");
				CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.scanLabel(sourceId), "scanOrigin", "./scanOrigin", "ALWAYS");
				CatalogFlows.ensureRule(pContext, connectors, CatalogFlows.scanLabel(sourceId), "scanState", "./scanState", "ALWAYS");
			}
		});
		if (result.hasFailed())
		{
			pLog.error("[data-catalog] source " + sourceId + ": flow creation failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			return "source " + sourceId + ": flow creation failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH);
		}
		if (unavailable[0])
		{
			CatalogFlows.warnOnce(pLog, "unavailable:" + sourceId + ":" + connectorId, "[data-catalog] source " + sourceId + ": the operations of connector '" + connectorId
				+ "' could not be read (" + problem[0] + "): no flow created");
			return "source " + sourceId + ": operations of connector '" + connectorId + "' unavailable, no flow created";
		}
		if (!problem[0].isEmpty())
		{
			CatalogFlows.warnOnce(pLog, "fallback:" + connectorId, "[data-catalog] connector " + connectorId + ": operations not taken from the value list of Mapping/operation (" + problem[0] + ")");
		}
		if (deactivated[0] > 0)
		{
			pLog.warn("[data-catalog] source " + sourceId + ": " + deactivated[0] + " flow(s) deactivated, their operation is not offered by connector " + connectorId);
		}
		if (created[0] > 0)
		{
			pLog.info("[data-catalog] source " + sourceId + ": " + created[0] + " Connectors flow(s) created for connector " + connectorId);
		}
		if (upgraded[0] > 0)
		{
			pLog.info("[data-catalog] source " + sourceId + ": " + upgraded[0] + " rule(s) or input(s) of its flows now look assets and columns up by their natural key (audit D-07)");
		}
		return "source " + sourceId + ": " + created[0] + " flow(s) created" + (created[0] == 0 ? " (already present)" : "")
			+ (deactivated[0] > 0 ? ", " + deactivated[0] + " deactivated (operation not offered)" : "");
	}

	// ------------------------------------------------------------------ audit D-18 (wave 11): the flows as declarations

	/** {@code -Debx.catalog.flows.via}: {@code auto} (default), {@code connectors} (the contract only) or {@code tables} (rows only). */
	public static final String VIA_PROPERTY = "ebx.catalog.flows.via";

	static ConnectorsContractClient.Via via()
	{
		return ConnectorsContractClient.Via.parse(System.getProperty(CatalogFlows.VIA_PROPERTY, "auto"), "tables");
	}

	/** True when the flows are declared and run through ebx-connectors' contract now. */
	static boolean viaContract()
	{
		return ConnectorsContractClient.route(CatalogFlows.via());
	}

	static String glossaryLabel(final String pSourceId)
	{
		return "Catalog glossary: " + pSourceId;
	}

	/** Rules the scan flow writes for source-owned metadata (kept apart from the catalog's curated fields), in this order. */
	static final String[] SCAN_SOURCE_FIELDS = { "sourceExtendedProperties", "sourceExtendedPropertiesStatus", "sourceUsage", "sourceUsageStatus", "originProvider",
		"originTenantId", "originContainerId", "originContainerName", "originItemId", "originSiteId", "originSiteName", "originSiteUrl", "originPath", "originListId",
		"originContentTypeId", "originContentTypeName", "sourceRetention", "sourceRetentionStatus", "sourceRetentionDetails", "sourceSensitivity",
		"sourceSensitivityStatus", "sourceSensitivityDetails", "sourceMetadataObservedAt", "sourceMetadataStatus", "sourceMetadataStructure" };
	/** The same for the columns sub-object of the scan. */
	static final String[] COLUMN_SOURCE_FIELDS = { "sourceExtendedProperties", "sourceExtendedPropertiesStatus", "sourceDefinitionId", "sourceDefinition",
		"sourceTermAssignments", "sourceRetention", "sourceSensitivity",
		// 2026-12-03: the relation the source declares on the column (ebx-connectors writes both, null when there is none)
		"referencedTable", "referencedColumn" };
	/** The same for the glossary flow (Term Store). */
	static final String[] GLOSSARY_SOURCE_FIELDS = { "sourceTermId", "sourceTermSetId", "sourceTermGroupId", "sourceTermStoreId", "sourceTermParentId",
		"sourceTermSource", "sourceTermObservedAt", "sourceTermDefinition" };

	/** What the flows of a source are made from. */
	static final class SourceInfo
	{
		String sourceId;
		String connector;
		/** the connector's type, lower case */
		String type;
		String schemaFilter;
		String grantSql;
		String revokeSql;
		/** the operations the connector offers */
		java.util.Set<String> offered;

		static SourceInfo of(final Adaptation pSource, final String pConnector, final String pType, final java.util.Set<String> pOffered)
		{
			final SourceInfo info = new SourceInfo();
			info.sourceId = pSource.getString(CatalogPaths.Source.ID);
			info.connector = pConnector;
			info.type = pType == null ? "" : pType;
			final String schemas = pSource.getString(CatalogPaths.Source.SCHEMA_FILTER);
			info.schemaFilter = schemas == null ? "" : schemas.trim();
			info.grantSql = pSource.getString(CatalogPaths.Source.GRANT_SQL);
			info.revokeSql = pSource.getString(CatalogPaths.Source.REVOKE_SQL);
			info.offered = pOffered;
			return info;
		}
	}

	/**
	 * The flows of a source the connector's operations call for, by label, in creation order: scan (with its columns),
	 * profile, sample, the platform feeds (usage, lineage, BI refresh jobs with their runs), the access flows (grant,
	 * revoke) and the Term Store glossary. Pure. Only the absent ones are created; an existing one is left as its
	 * administrator made it, apart from the edits of {@link #edit}.
	 */
	static java.util.Map<String, FlowSpec> specs(final SourceInfo pInfo)
	{
		final java.util.Map<String, FlowSpec> out = new java.util.LinkedHashMap<String, FlowSpec>();
		final String sourceId = pInfo.sourceId;
		final java.util.Set<String> offered = pInfo.offered;
		final boolean bi = CatalogFlows.BI_TYPES.contains(pInfo.type);
		if (offered.contains("catalog"))
		{
			final FlowSpec scan = FlowSpec.inbound(CatalogFlows.scanLabel(sourceId), "catalog",
				"Inventories the tables, views and columns of source " + sourceId + " into the Data catalog (Asset and Column).", CatalogPaths.ASSET)
				.feed("tables", "./assetKey='${assetKey}'").input("source", sourceId).input("schemas", pInfo.schemaFilter).input("types", "TABLE,VIEW")
				.input("rowCounts", "true").rules(new String[][] {
					{ "source", "./source", "", "IF_EMPTY" },
					{ "assetKey", "./assetKey", "", "IF_EMPTY" },
					{ "qualifiedName", "./qualifiedName", "", "ALWAYS" },
					{ "schema", "./schemaName", "nullifempty", "ALWAYS" },
					{ "name", "./physicalName", "", "ALWAYS" },
					{ "kind", "./kind", "", "ALWAYS" },
					{ "remarks", "./description", "", "IF_EMPTY" },
					{ "rowCount", "./rowCount", "", "ALWAYS" },
					{ "url", "./url", "", "ALWAYS" },
					{ "scannedAt", "./lastSeen", "", "ALWAYS" },
					{ "scannedAt", "./firstSeen", "", "IF_EMPTY" },
					{ "", "./status", "constant(ACTIVE)", "ALWAYS" },
					// Gone columns (2026-10-17): whether this scan re-read ALL the columns of the asset, and when (see ColumnPresence)
					{ "columnsComplete", "./columnsComplete", "", "ALWAYS" },
					{ "scannedAt", "./columnsScannedAt", "", "ALWAYS" },
					// Read recipe + deduced scan (2026-09-24): an official scan writes its own recipe/origin/state;
					// left out of the document by a connector that cannot produce one (rules only copy what is there).
					{ "readRecipe", "./readRecipe", "", "ALWAYS" },
					{ "scanOrigin", "./scanOrigin", "", "ALWAYS" },
					{ "scanState", "./scanState", "", "ALWAYS" } });
			scan.child(FlowSpec.inbound(CatalogFlows.columnsLabel(sourceId), "catalog", "Columns of each inventoried asset of source " + sourceId + " (sub-object of the scan flow).",
				CatalogPaths.COLUMN).rules(new String[][] {
					{ "name", "./name", "", "ALWAYS" },
					{ "columnKey", "./columnKey", "", "IF_EMPTY" },
					{ "position", "./position", "", "ALWAYS" },
					{ "dataType", "./dataType", "", "ALWAYS" },
					{ "nativeType", "./nativeType", "", "ALWAYS" },
					{ "nullable", "./nullable", "", "ALWAYS" },
					{ "primaryKey", "./primaryKey", "", "ALWAYS" },
					{ "expression", "./expression", "", "ALWAYS" },
					{ "remarks", "./description", "", "IF_EMPTY" },
					{ "scannedAt", "./lastSeen", "", "ALWAYS" },
					{ "scannedAt", "./firstSeen", "", "IF_EMPTY" },
					{ "", "./status", "constant(ACTIVE)", "ALWAYS" } }),
				"columns", "./asset", java.util.Arrays.asList("sharepoint", "onedrive").contains(pInfo.type) ? "./sourceDefinitionId" : "./name");
			out.put(scan.label, scan);
		}
		if (!bi && offered.contains("profile"))
		{
			final FlowSpec profile = FlowSpec.inbound(CatalogFlows.profileLabel(sourceId), "profile",
				"Daily column statistics of source " + sourceId + " into the Data catalog (one ProfileSnapshot per column and day).", CatalogPaths.PROFILE_SNAPSHOT)
				// EBX XPath: a date field is compared with date-equal(), never with '='
				.feed("columns", "./columnKey='${columnKey}' and date-equal(./profileDate,'${profileDate}')").input("source", sourceId)
				.input("schemas", pInfo.schemaFilter).input("tables", CatalogFlows.TABLES_INPUT).rules(new String[][] {
					// (column, profileDate) is the primary key (audit D-07): written at creation, never rewritten on an existing row
					{ "columnKey", "./column", CatalogFlows.COLUMN_LOOKUP, "IF_EMPTY" },
					{ "assetKey", "./asset", CatalogFlows.ASSET_LOOKUP, "ALWAYS" },
					{ "columnKey", "./columnKey", "", "ALWAYS" },
					{ "profiledAt", "./profiledAt", "", "ALWAYS" },
					{ "profileDate", "./profileDate", "", "IF_EMPTY" },
					{ "rowCount", "./rowCount", "", "ALWAYS" },
					{ "nullCount", "./nullCount", "", "ALWAYS" },
					{ "nullRate", "./nullRate", "", "ALWAYS" },
					{ "distinctCount", "./distinctCount", "", "ALWAYS" },
					{ "uniqueRate", "./uniqueRate", "", "ALWAYS" },
					{ "minValue", "./minValue", "", "ALWAYS" },
					{ "maxValue", "./maxValue", "", "ALWAYS" },
					{ "meanValue", "./meanValue", "", "ALWAYS" },
					{ "minLength", "./minLength", "", "ALWAYS" },
					{ "maxLength", "./maxLength", "", "ALWAYS" },
					{ "avgLength", "./avgLength", "", "ALWAYS" },
					// lot 20: FULL_SCAN from an aggregate query, SAMPLE when ON EBX computed the figures on the records it read
					{ "method", "./method", "", "ALWAYS" },
					{ "sampleSize", "./sampleSize", "", "ALWAYS" } });
			out.put(profile.label, profile);
		}
		if (!bi && offered.contains("sample"))
		{
			final FlowSpec sample = FlowSpec.inbound(CatalogFlows.sampleLabel(sourceId), "sample",
				"Sampled values of the text columns of source " + sourceId + ", for the automatic classification (one ColumnSample per column; the values are blanked once classified).",
				CatalogPaths.COLUMN_SAMPLE).feed("columns", "./columnKey='${columnKey}'").input("source", sourceId).input("schemas", pInfo.schemaFilter)
				.input("tables", CatalogFlows.TABLES_INPUT).input("limit", "100").rules(new String[][] {
					{ "columnKey", "./columnKey", "", "ALWAYS" },
					{ "columnKey", "./column", CatalogFlows.COLUMN_LOOKUP, "ALWAYS" },
					{ "assetKey", "./asset", CatalogFlows.ASSET_LOOKUP, "ALWAYS" },
					{ "sampledAt", "./sampledAt", "", "ALWAYS" },
					{ "sampleSize", "./sampleSize", "", "ALWAYS" },
					{ "valuesText", "./values", "", "ALWAYS" },
					{ "", "./processed", "constant(false)", "ALWAYS" } });
			out.put(sample.label, sample);
		}
		if (CatalogFlows.PLATFORM_TYPES.contains(pInfo.type))
		{
			if (!CatalogFlows.NO_USAGE_TYPES.contains(pInfo.type) && offered.contains("usage"))
			{
				final FlowSpec usage = FlowSpec.inbound(CatalogFlows.usageLabel(sourceId), "usage",
					"Reads of the last 30 days per asset of source " + sourceId + ", from the platform's query history (popularity ranking).", CatalogPaths.ASSET)
					.feed("items", "./assetKey='${assetKey}'").input("source", sourceId);
				if (bi)
				{
					usage.input("schemas", pInfo.schemaFilter);
				}
				// never create an asset from a usage row: the scan owns the inventory
				usage.rules(new String[][] { { "queryCount30d", "./queryCount30d", "", "ALWAYS" } }).createIfMissing(false);
				out.put(usage.label, usage);
			}
			if (offered.contains("lineage"))
			{
				final FlowSpec lineage = FlowSpec.inbound(CatalogFlows.lineageLabel(sourceId), "lineage",
					bi ? "Lineage of source " + sourceId + ": data sources -> semantic model tables (Power Query), columns -> measures (DAX), models -> reports and dashboards, dataflows -> models."
						: "ebx".equals(pInfo.type) ? "Foreign keys between the tables of the data models of source " + sourceId + " (one column edge per foreign key, origin PLATFORM)."
						: "Column lineage of the last 30 days of source " + sourceId + ", from the platform's lineage views (Snowflake ACCESS_HISTORY, Databricks system.access.column_lineage).",
					CatalogPaths.LINEAGE_EDGE).feed("edges", "./edgeKey='${edgeKey}'").input("source", sourceId);
				if (bi)
				{
					lineage.input("schemas", pInfo.schemaFilter);
				}
				lineage.rules(new String[][] {
					// the primary key (audit D-07): written at creation, never rewritten on an existing row
					{ "edgeKey", "./edgeKey", "", "IF_EMPTY" },
					{ "fromAssetKey", "./fromAsset", CatalogFlows.ASSET_LOOKUP, "ALWAYS" },
					{ "fromColumnKey", "./fromColumn", CatalogFlows.COLUMN_LOOKUP, "ALWAYS" },
					{ "toAssetKey", "./toAsset", CatalogFlows.ASSET_LOOKUP, "ALWAYS" },
					{ "toColumnKey", "./toColumn", CatalogFlows.COLUMN_LOOKUP, "ALWAYS" },
					{ "transformationType", "./transformationType", "", bi ? "ALWAYS" : "IF_EMPTY" },
					{ "transformation", "./transformation", "", bi ? "ALWAYS" : "IF_EMPTY" },
					{ "confidence", "./confidence", "", "IF_EMPTY" },
					{ "origin", "./origin", "", "IF_EMPTY" },
					{ "seenAt", "./lastSeen", "", "ALWAYS" },
					{ "seenAt", "./firstSeen", "", "IF_EMPTY" },
					{ "", "./active", "constant(true)", "ALWAYS" },
					{ "", "./confidence", "constant(90)", "IF_EMPTY" } });
				out.put(lineage.label, lineage);
			}
			if (bi && offered.contains("refreshes"))
			{
				final FlowSpec jobs = FlowSpec.inbound(CatalogFlows.jobsLabel(sourceId), "refreshes",
					"Refresh history of the semantic models and dataflows of source " + sourceId + " (one Job per object, one Run per refresh).", CatalogPaths.JOB)
					.feed("jobs", "./namespace='${namespace}' and ./name='${name}'").input("source", sourceId).input("schemas", pInfo.schemaFilter)
					.rules(new String[][] {
						{ "namespace", "./namespace", "", "ALWAYS" },
						{ "name", "./name", "", "ALWAYS" },
						{ "orchestrator", "./orchestrator", "", "IF_EMPTY" },
						// the model or dataflow the refresh reloads: JobTrigger sets its last refresh on a completed run
						{ "assetKey", "./asset", CatalogFlows.ASSET_LOOKUP, "ALWAYS" },
						{ "lastRunAt", "./lastRunAt", "", "ALWAYS" },
						{ "lastRunStatus", "./lastRunStatus", "", "ALWAYS" } });
				jobs.child(FlowSpec.inbound(CatalogFlows.jobsLabel(sourceId) + " / runs", "refreshes", "Runs of each refresh job of source " + sourceId + " (sub-object of the jobs flow).",
					CatalogPaths.RUN).rules(new String[][] {
						{ "externalRunId", "./externalRunId", "", "ALWAYS" },
						{ "startedAt", "./startedAt", "", "ALWAYS" },
						{ "endedAt", "./endedAt", "", "ALWAYS" },
						{ "status", "./status", "", "ALWAYS" },
						{ "message", "./message", "", "ALWAYS" },
						{ "", "./producer", "constant(powerbi)", "IF_EMPTY" } }),
					"runs", "./job", "./externalRunId");
				out.put(jobs.label, jobs);
			}
		}
		if (offered.contains("execute") && pInfo.connector != null && pInfo.grantSql != null && !pInfo.grantSql.trim().isEmpty())
		{
			// the access flows: OUTBOUND on /root/AccessRequest, the statement as the sql input of execute, ${asset} and
			// ${user} resolved on the request (asset's qualified name, request's account)
			out.put(AccessRequests.grantLabel(sourceId), FlowSpec.outbound(AccessRequests.grantLabel(sourceId), "execute",
				"Opens the access approved on a request: runs the grant statement of source " + sourceId + " (asset and account of the request).", CatalogPaths.ACCESS_REQUEST)
				.input("sql", CatalogFlows.accessSql(pInfo.grantSql)));
			if (pInfo.revokeSql != null && !pInfo.revokeSql.trim().isEmpty())
			{
				out.put(AccessRequests.revokeLabel(sourceId), FlowSpec.outbound(AccessRequests.revokeLabel(sourceId), "execute",
					"Closes an expired or revoked access: runs the revoke statement of source " + sourceId + ".", CatalogPaths.ACCESS_REQUEST)
					.input("sql", CatalogFlows.accessSql(pInfo.revokeSql)));
			}
		}
		if (offered.contains("glossary"))
		{
			final FlowSpec glossary = FlowSpec.inbound(CatalogFlows.glossaryLabel(sourceId), "glossary", "Reuse source Term Store definitions; preserve local enrichment.",
				CatalogPaths.GLOSSARY_TERM).feed("terms", "./code='${code}'").input("source", sourceId).rules(new String[][] {
					{ "code", "./code", "", "IF_EMPTY" }, { "label", "./label", "", "IF_EMPTY" }, { "definition", "./definition", "", "IF_EMPTY" } });
			out.put(glossary.label, glossary);
		}
		return out;
	}

	/** The root flows a source may have, by label (the keys of the contract), in the order they are looked at. */
	static String[] rootLabels(final String pSourceId)
	{
		return new String[] { CatalogFlows.scanLabel(pSourceId), CatalogFlows.profileLabel(pSourceId), CatalogFlows.sampleLabel(pSourceId),
			CatalogFlows.usageLabel(pSourceId), CatalogFlows.lineageLabel(pSourceId), CatalogFlows.jobsLabel(pSourceId), AccessRequests.grantLabel(pSourceId),
			AccessRequests.revokeLabel(pSourceId), CatalogFlows.glossaryLabel(pSourceId) };
	}

	/**
	 * Brings one flow document of a source up to date, the way the row path does it on the Connectors tables (in place;
	 * true when something changed): deactivates the mappings whose operation the connector does not offer (the flow and
	 * its columns or runs sub-object), follows the schema filter, rewrites the pre-D-07 lookups, keeps the key rules
	 * IF_EMPTY, teaches {@code tables=*} to read {@code ${param.tables}}, and adds the rules later versions write. Pure.
	 * {@code pDeactivated[0]} counts the mappings deactivated.
	 */
	static boolean edit(final String pKey, final ObjectNode pFlow, final SourceInfo pInfo, final int[] pDeactivated)
	{
		final String id = pInfo.sourceId;
		boolean changed = false;
		final java.util.List<String> deactivatable = java.util.Arrays.asList(CatalogFlows.scanLabel(id), CatalogFlows.profileLabel(id), CatalogFlows.sampleLabel(id),
			CatalogFlows.usageLabel(id), CatalogFlows.lineageLabel(id), CatalogFlows.jobsLabel(id), AccessRequests.grantLabel(id), AccessRequests.revokeLabel(id));
		if (deactivatable.contains(pKey) && !pInfo.offered.isEmpty())
		{
			changed |= CatalogFlows.deactivate(pFlow, pInfo.offered, pDeactivated);
			for (final String child : new String[] { CatalogFlows.columnsLabel(id), CatalogFlows.jobsLabel(id) + " / runs" })
			{
				final ObjectNode node = CatalogFlows.child(pFlow, child);
				if (node != null)
				{
					changed |= CatalogFlows.deactivate(node, pInfo.offered, pDeactivated);
				}
			}
		}
		if (java.util.Arrays.asList(CatalogFlows.scanLabel(id), CatalogFlows.profileLabel(id), CatalogFlows.sampleLabel(id), CatalogFlows.usageLabel(id),
			CatalogFlows.lineageLabel(id), CatalogFlows.jobsLabel(id)).contains(pKey))
		{
			// flows that already existed follow a later change of the schema filter
			changed |= CatalogFlows.syncInput(pFlow, "schemas", pInfo.schemaFilter);
		}
		if (java.util.Arrays.asList(CatalogFlows.profileLabel(id), CatalogFlows.sampleLabel(id), CatalogFlows.lineageLabel(id), CatalogFlows.jobsLabel(id),
			AccessRequests.grantLabel(id), AccessRequests.revokeLabel(id)).contains(pKey))
		{
			// audit D-07: flows created when assets and columns had integer ids look the natural key up instead
			changed |= CatalogFlows.upgradeLookups(pFlow);
		}
		if (CatalogFlows.profileLabel(id).equals(pKey))
		{
			changed |= CatalogFlows.keyPolicies(pFlow, "./column", "./profileDate");
			// flows created before run-time inputs (lot 18) still say tables=*; a value customised by an administrator is left alone
			changed |= CatalogFlows.upgradeInput(pFlow, "tables", "*", CatalogFlows.TABLES_INPUT);
			// profile flows created before the method was recorded (lot 20) learn its two rules
			changed |= CatalogFlows.ensureRule(pFlow, "method", "./method", "ALWAYS");
			changed |= CatalogFlows.ensureRule(pFlow, "sampleSize", "./sampleSize", "ALWAYS");
		}
		if (CatalogFlows.sampleLabel(id).equals(pKey))
		{
			changed |= CatalogFlows.upgradeInput(pFlow, "tables", "*", CatalogFlows.TABLES_INPUT);
		}
		if (CatalogFlows.lineageLabel(id).equals(pKey))
		{
			changed |= CatalogFlows.keyPolicies(pFlow, "./edgeKey");
		}
		if (CatalogFlows.scanLabel(id).equals(pKey))
		{
			if (pInfo.offered.contains("catalog"))
			{
				// source-owned metadata stays separate from locally curated governance
				for (final String field : CatalogFlows.SCAN_SOURCE_FIELDS)
				{
					changed |= CatalogFlows.ensureRule(pFlow, field, "./" + field, "ALWAYS");
				}
				final ObjectNode columns = CatalogFlows.child(pFlow, CatalogFlows.columnsLabel(id));
				if (columns != null)
				{
					for (final String field : CatalogFlows.COLUMN_SOURCE_FIELDS)
					{
						changed |= CatalogFlows.ensureRule(columns, field, "./" + field, "ALWAYS");
					}
				}
			}
			// scan flows created before the read recipe existed (lot 27) learn its three rules
			for (final String field : new String[] { "readRecipe", "scanOrigin", "scanState" })
			{
				changed |= CatalogFlows.ensureRule(pFlow, field, "./" + field, "ALWAYS");
			}
			// scan flows created before the gone columns (2026-10-17) learn the two rules that feed ColumnPresence
			changed |= CatalogFlows.ensureRule(pFlow, "columnsComplete", "./columnsComplete", "ALWAYS");
			changed |= CatalogFlows.ensureRule(pFlow, "scannedAt", "./columnsScannedAt", "ALWAYS");
		}
		if (CatalogFlows.glossaryLabel(id).equals(pKey) && pInfo.offered.contains("glossary"))
		{
			for (final String field : CatalogFlows.GLOSSARY_SOURCE_FIELDS)
			{
				changed |= CatalogFlows.ensureRule(pFlow, field, "./" + field, "ALWAYS");
			}
		}
		return changed;
	}

	/** The sub-object mapping of that label in a flow document; null when none. Pure. */
	static ObjectNode child(final ObjectNode pFlow, final String pLabel)
	{
		for (final JsonNode child : pFlow.path("children"))
		{
			if (child.isObject() && pLabel.equals(child.path("label").asText().trim()))
			{
				return (ObjectNode) child;
			}
		}
		return null;
	}

	/** Deactivates a mapping of a document whose operation is not offered; true when it did. Pure. */
	static boolean deactivate(final ObjectNode pMapping, final java.util.Set<String> pOffered, final int[] pCount)
	{
		final String operation = pMapping.path("operation").isTextual() ? pMapping.path("operation").asText() : null;
		if (operation == null || pOffered.contains(operation) || !pMapping.path("active").asBoolean(true))
		{
			return false;
		}
		pMapping.put("active", false);
		pCount[0]++;
		return true;
	}

	/** The inputs object of a document, created when absent. */
	private static ObjectNode inputs(final ObjectNode pFlow)
	{
		final JsonNode inputs = pFlow.get("inputs");
		return inputs != null && inputs.isObject() ? (ObjectNode) inputs : pFlow.putObject("inputs");
	}

	private static String text(final JsonNode pNode)
	{
		return pNode == null || pNode.isNull() || pNode.isMissingNode() ? null : pNode.asText();
	}

	/** Sets an input to an expression (empty = none) unless it already holds it; creates it when missing. Pure. */
	static boolean syncInput(final ObjectNode pFlow, final String pName, final String pExpression)
	{
		final ObjectNode inputs = CatalogFlows.inputs(pFlow);
		final String wanted = pExpression == null || pExpression.isEmpty() ? null : pExpression;
		final boolean present = inputs.has(pName);
		final String current = CatalogFlows.text(inputs.get(pName));
		if (present && (wanted == null ? current == null : wanted.equals(current)))
		{
			return false;
		}
		if (wanted == null)
		{
			inputs.putNull(pName);
		}
		else
		{
			inputs.put(pName, wanted);
		}
		return true;
	}

	/** Replaces an input only while it still holds {@code pFrom}. Pure. */
	static boolean upgradeInput(final ObjectNode pFlow, final String pName, final String pFrom, final String pTo)
	{
		final ObjectNode inputs = CatalogFlows.inputs(pFlow);
		if (!pFrom.equals(CatalogFlows.text(inputs.get(pName))))
		{
			return false;
		}
		inputs.put(pName, pTo);
		return true;
	}

	/** The pre-D-07 lookups of the rules' transformations and of the inputs, rewritten. Pure. */
	static boolean upgradeLookups(final ObjectNode pFlow)
	{
		boolean changed = false;
		for (final JsonNode rule : pFlow.path("rules"))
		{
			final String before = CatalogFlows.text(rule.get("transformation"));
			final String after = CatalogFlows.upgradedLookups(before);
			if (rule.isObject() && after != null && !after.equals(before))
			{
				((ObjectNode) rule).put("transformation", after);
				changed = true;
			}
		}
		final ObjectNode inputs = CatalogFlows.inputs(pFlow);
		for (final java.util.Iterator<String> it = inputs.fieldNames(); it.hasNext();)
		{
			final String name = it.next();
			final String before = CatalogFlows.text(inputs.get(name));
			final String after = CatalogFlows.upgradedLookups(before);
			if (after != null && !after.equals(before))
			{
				inputs.put(name, after);
				changed = true;
			}
		}
		return changed;
	}

	/** The rules writing a key field on every run (ALWAYS) become IF_EMPTY (audit D-07). Pure. */
	static boolean keyPolicies(final ObjectNode pFlow, final String... pTargets)
	{
		boolean changed = false;
		final java.util.List<String> targets = java.util.Arrays.asList(pTargets);
		for (final JsonNode rule : pFlow.path("rules"))
		{
			if (rule.isObject() && targets.contains(CatalogFlows.text(rule.get("targetPath"))) && "ALWAYS".equals(CatalogFlows.text(rule.get("policy"))))
			{
				((ObjectNode) rule).put("policy", "IF_EMPTY");
				changed = true;
			}
		}
		return changed;
	}

	/** Appends a rule unless one already writes {@code pTarget}; after the last position. Pure. */
	static boolean ensureRule(final ObjectNode pMapping, final String pSource, final String pTarget, final String pPolicy)
	{
		final JsonNode existing = pMapping.get("rules");
		final com.fasterxml.jackson.databind.node.ArrayNode rules = existing != null && existing.isArray() ? (com.fasterxml.jackson.databind.node.ArrayNode) existing
			: pMapping.putArray("rules");
		int position = 0;
		for (final JsonNode rule : rules)
		{
			if (pTarget.equals(CatalogFlows.text(rule.get("targetPath"))))
			{
				return false;
			}
			position = Math.max(position, rule.path("position").asInt(0));
		}
		final ObjectNode rule = rules.addObject();
		rule.put("position", position + 10);
		rule.put("sourcePath", pSource);
		rule.put("targetPath", pTarget);
		rule.put("policy", pPolicy);
		rule.put("active", true);
		return true;
	}

	/** Brings an existing flow document up to date; true when it changed. */
	interface Editor
	{
		boolean edit(String pKey, ObjectNode pFlow);
	}

	/** What a pass of {@link #declare} did. */
	static final class Declared
	{
		int created;
		int updated;
		final java.util.List<ConnectorsContractClient.Refusal> refusals = new ArrayList<ConnectorsContractClient.Refusal>();
		/** a refusal after which nothing more was tried (rights, contract absent or off) */
		boolean stopped;
	}

	/** Refusals after which the other flows are not tried either: they would be refused the same way. */
	static final java.util.Set<String> STOPPING = new java.util.HashSet<String>(java.util.Arrays.asList("ACCESS_DENIED", ConnectorsContractClient.ABSENT,
		ConnectorsContractClient.INCOMPATIBLE, "DISABLED", "SESSION_REQUIRED", "INTERNAL"));

	/**
	 * Through the contract, for each key in order: {@code flows.get}; an absent flow that {@code pWanted} declares is
	 * created ({@code flows.put} of its document, after the editor's pass); an existing one goes through the editor and is
	 * put back with the same key (Connectors updates the same mapping, its id kept) only when it changed. As the given
	 * session: Connectors asks READ to read, MANAGE to write.
	 */
	static Declared declare(final Session pSession, final String pConnector, final String[] pKeys, final java.util.Map<String, FlowSpec> pWanted, final Editor pEditor)
	{
		final Declared out = new Declared();
		for (final String key : pKeys)
		{
			try
			{
				final ObjectNode get = ConnectorsContractClient.MAPPER.createObjectNode();
				get.put("key", key);
				final JsonNode found = ConnectorsContractClient.call(pSession, "flows.get", get);
				final FlowSpec spec = pWanted.get(key);
				final boolean exists = found.path("found").asBoolean(false) && found.path("flow").isObject();
				if (!exists && spec == null)
				{
					continue;
				}
				final ObjectNode flow = exists ? (ObjectNode) found.path("flow").deepCopy() : spec.document(pConnector);
				final boolean changed = pEditor != null && pEditor.edit(key, flow);
				if (exists && !changed)
				{
					continue;
				}
				final ObjectNode put = ConnectorsContractClient.MAPPER.createObjectNode();
				put.put("key", key);
				put.set("flow", flow);
				ConnectorsContractClient.call(pSession, "flows.put", put);
				if (exists)
				{
					out.updated++;
				}
				else
				{
					out.created += spec.mappings();
				}
			}
			catch (final ConnectorsContractClient.Refusal ex)
			{
				out.refusals.add(ex);
				if (CatalogFlows.STOPPING.contains(ex.type()))
				{
					out.stopped = true;
					break;
				}
			}
		}
		return out;
	}

	/** The last refusal met while declaring a source's flows through the contract, by source id; cleared by a pass without one. */
	static final java.util.concurrent.ConcurrentHashMap<String, ConnectorsContractClient.Refusal> PROBLEMS = new java.util.concurrent.ConcurrentHashMap<String, ConnectorsContractClient.Refusal>();

	/** Why the flows of a source could not be declared the last time, in the reader's language; null when nothing was refused. */
	public static String problem(final String pSourceId, final java.util.Locale pLocale)
	{
		final ConnectorsContractClient.Refusal refusal = pSourceId == null ? null : CatalogFlows.PROBLEMS.get(pSourceId);
		return refusal == null ? null : ConnectorsContractClient.message(refusal, "flows.put", pLocale);
	}

	/**
	 * The flows of a source through the contract (audit D-18, wave 11): the same flows, labels, rules and edits as the row
	 * path, written by ebx-connectors' own code under the session's Connectors rights (MANAGE). The operations the connector
	 * offers are still read from the value list of {@code Mapping/operation} (a read, in a procedure that writes nothing).
	 */
	static String ensureViaContract(final Session pSession, final Adaptation pConnectors, final Adaptation pSource, final String pConnector, final LoggingCategory pLog)
	{
		final String sourceId = pSource.getString(CatalogPaths.Source.ID);
		final java.util.Set<String> offered = new java.util.LinkedHashSet<String>();
		final String[] problem = { "" };
		final ProcedureResult read = ProgrammaticService.createForSession(pSession, pConnectors.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				// nothing is written here: the context of a new Mapping row only lets EBX evaluate its value list
				pContext.setAllPrivileges(true);
				offered.addAll(CatalogFlows.operations(pContext, pConnectors, pConnector));
				problem[0] = CatalogFlows.operationsProblem;
			}
		});
		if (read.hasFailed())
		{
			pLog.error("[data-catalog] source " + sourceId + ": the operations of connector '" + pConnector + "' could not be read: "
				+ read.getExceptionFullMessage(java.util.Locale.ENGLISH));
			return "source " + sourceId + ": flow creation failed: " + read.getExceptionFullMessage(java.util.Locale.ENGLISH);
		}
		if (offered.isEmpty())
		{
			CatalogFlows.warnOnce(pLog, "unavailable:" + sourceId + ":" + pConnector, "[data-catalog] source " + sourceId + ": the operations of connector '" + pConnector
				+ "' could not be read (" + problem[0] + "): no flow created");
			return "source " + sourceId + ": operations of connector '" + pConnector + "' unavailable, no flow created";
		}
		if (!problem[0].isEmpty())
		{
			CatalogFlows.warnOnce(pLog, "fallback:" + pConnector, "[data-catalog] connector " + pConnector + ": operations not taken from the value list of Mapping/operation (" + problem[0] + ")");
		}
		final SourceInfo info = SourceInfo.of(pSource, pConnector, CatalogFlows.connectorType(pConnectors, pConnector), offered);
		final int[] deactivated = new int[1];
		final Declared declared = CatalogFlows.declare(pSession, pConnector, CatalogFlows.rootLabels(sourceId), CatalogFlows.specs(info), new Editor()
		{
			@Override
			public boolean edit(final String pKey, final ObjectNode pFlow)
			{
				return CatalogFlows.edit(pKey, pFlow, info, deactivated);
			}
		});
		if (!declared.refusals.isEmpty())
		{
			final ConnectorsContractClient.Refusal first = declared.refusals.get(0);
			CatalogFlows.PROBLEMS.put(sourceId, first);
			CatalogFlows.warnOnce(pLog, "contract:" + sourceId + ":" + first.type(), "[data-catalog] source " + sourceId + ": ebx-connectors refused its flows ("
				+ first.type() + " on " + first.operation() + "): " + ConnectorsContractClient.message(first, "flows.put", java.util.Locale.ENGLISH));
		}
		else
		{
			CatalogFlows.PROBLEMS.remove(sourceId);
		}
		if (deactivated[0] > 0)
		{
			pLog.warn("[data-catalog] source " + sourceId + ": " + deactivated[0] + " flow(s) deactivated, their operation is not offered by connector " + pConnector);
		}
		if (declared.created > 0 || declared.updated > 0)
		{
			pLog.info("[data-catalog] source " + sourceId + ": through the ebx-connectors contract, " + declared.created + " flow(s) created and " + declared.updated
				+ " brought up to date for connector " + pConnector);
		}
		final String refused = declared.refusals.isEmpty() ? ""
			: ", refused by ebx-connectors: " + ConnectorsContractClient.message(declared.refusals.get(0), "flows.put", java.util.Locale.ENGLISH);
		return "source " + sourceId + ": " + declared.created + " flow(s) created" + (declared.created == 0 && declared.refusals.isEmpty() ? " (already present)" : "")
			+ (declared.updated > 0 ? ", " + declared.updated + " updated" : "") + (deactivated[0] > 0 ? ", " + deactivated[0] + " deactivated (operation not offered)" : "")
			+ refused;
	}

	/**
	 * Runs a flow through the contract ({@code flows.run}, as {@code connectors_sync} would, under the session's Connectors
	 * right RUN), with run-time inputs ({@code tables=SCHEMA.TABLE}...); its answer (runId, status, counters). A Refusal when
	 * the contract is not offered or refuses: an older ebx-connectors runs flows from its own screen or workflow task only.
	 */
	public static JsonNode run(final Session pSession, final String pKey, final java.util.Map<String, String> pInputs, final boolean pDryRun)
		throws ConnectorsContractClient.Refusal
	{
		final ObjectNode params = ConnectorsContractClient.MAPPER.createObjectNode();
		params.put("key", pKey);
		if (pInputs != null && !pInputs.isEmpty())
		{
			final ObjectNode inputs = params.putObject("inputs");
			for (final java.util.Map.Entry<String, String> input : pInputs.entrySet())
			{
				inputs.put(input.getKey(), input.getValue());
			}
		}
		if (pDryRun)
		{
			params.put("dryRun", true);
		}
		return ConnectorsContractClient.call(pSession, "flows.run", params);
	}

	static String usageLabel(final String pSourceId)
	{
		return "Catalog usage: " + pSourceId;
	}

	static String lineageLabel(final String pSourceId)
	{
		return "Catalog lineage: " + pSourceId;
	}

	/** Connector types whose {@code usage} and {@code lineage} operations read the platform's own history and lineage views. */
	static final java.util.Set<String> PLATFORM_TYPES = new java.util.HashSet<String>(java.util.Arrays.asList("snowflake", "databricks", "powerbi", "ebx"));

	/** Connector types without a query history: no usage flow (the EBX connector reports its lineage from the foreign keys of the models). */
	static final java.util.Set<String> NO_USAGE_TYPES = new java.util.HashSet<String>(java.util.Arrays.asList("ebx"));

	/** BI connector types: no row profiling or sampling (no SQL on the objects), but a {@code refreshes} operation feeding Job and Run. */
	static final java.util.Set<String> BI_TYPES = new java.util.HashSet<String>(java.util.Arrays.asList("powerbi"));

	static String jobsLabel(final String pSourceId)
	{
		return "Catalog jobs: " + pSourceId;
	}

	/** The {@code type} of a connector row, lower-cased; empty when the row does not exist. */
	static String connectorType(final Adaptation pConnectors, final String pConnector)
	{
		final Adaptation row = pConnector == null ? null : pConnectors.getTable(CatalogFlows.CONNECTOR).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pConnector.trim()));
		final String type = row == null ? null : row.getString(ConnectorsContract.Connector.TYPE);
		return type == null ? "" : type.trim().toLowerCase(java.util.Locale.ENGLISH);
	}

	/** {@code ${asset}} / {@code ${user}} of a statement template → mapping input placeholders resolved on the request record. */
	static String accessSql(final String pTemplate)
	{
		return pTemplate.trim().replace("${asset}", "${./asset|lookup(/root/Asset,./assetKey,./qualifiedName)}").replace("${user}", "${./dbUser}");
	}

	/** Label of the outbound mapping that posts an Alert row through the chat-webhook connector. */
	public static final String ALERT_FLOW_LABEL = "Catalog alert: ChatWebhook";
	/** Connector the alert flow uses (seeded by ebx-connectors; {@code -Debx.catalog.alertConnector} overrides). */
	public static final String ALERT_CONNECTOR_PROPERTY = "ebx.catalog.alertConnector";

	/**
	 * The alert flow: an OUTBOUND mapping on {@code /root/Alert} calling {@code notify} on the
	 * chat-webhook connector (title → title, message → text), plus its inbound twin that marks the
	 * alert SENT from the answer. Idempotent; skipped with a log line when the connector is missing.
	 */
	public static void ensureAlertFlow(final Repository pRepository, final Session pSession, final LoggingCategory pLog)
	{
		final Adaptation connectors = CatalogFlows.connectorsDataset(pRepository);
		if (connectors == null)
		{
			return;
		}
		final String connector = System.getProperty(CatalogFlows.ALERT_CONNECTOR_PROPERTY, "ChatWebhook").trim();
		if (connectors.getTable(CatalogFlows.CONNECTOR).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(connector)) == null)
		{
			pLog.info("[data-catalog] alert flow not created: connector '" + connector + "' does not exist in the Connectors dataset");
			return;
		}
		final java.util.Map<String, FlowSpec> specs = CatalogFlows.alertSpecs(connector);
		if (CatalogFlows.viaContract())
		{
			// audit D-18 (wave 11): declared through ebx-connectors' contract
			final Declared declared = CatalogFlows.declare(pSession, connector, specs.keySet().toArray(new String[specs.size()]), specs, null);
			if (!declared.refusals.isEmpty())
			{
				pLog.warn("[data-catalog] alert flow not created: " + ConnectorsContractClient.message(declared.refusals.get(0), "flows.put", java.util.Locale.ENGLISH));
			}
			else if (declared.created > 0)
			{
				pLog.info("[data-catalog] alert flow '" + CatalogFlows.ALERT_FLOW_LABEL + "' created on connector " + connector + " through the ebx-connectors contract");
			}
			return;
		}
		if (CatalogFlows.byLabel(connectors, CatalogFlows.ALERT_FLOW_LABEL) != null)
		{
			return;
		}
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, connectors.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				for (final FlowSpec spec : specs.values())
				{
					spec.write(pContext, connectors, connector);
				}
			}
		});
		if (result.hasFailed())
		{
			pLog.error("[data-catalog] alert flow creation failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			return;
		}
		pLog.info("[data-catalog] alert flow '" + CatalogFlows.ALERT_FLOW_LABEL + "' created on connector " + connector);
	}

	/** The alert flow and its inbound twin, by label. Pure. */
	static java.util.Map<String, FlowSpec> alertSpecs(final String pConnector)
	{
		final java.util.Map<String, FlowSpec> out = new java.util.LinkedHashMap<String, FlowSpec>();
		// notify declares text as a required input: the framework checks inputs before building the document
		out.put(CatalogFlows.ALERT_FLOW_LABEL, FlowSpec.outbound(CatalogFlows.ALERT_FLOW_LABEL, "notify",
			"Posts a Data catalog alert (title and message) to the chat channel of connector " + pConnector + ".", CatalogPaths.ALERT)
			.input("text", "${./messageText}").input("title", "${./titleText}").rules(new String[][] {
				{ "./titleText", "title", "", "ALWAYS" },
				{ "./messageText", "text", "", "ALWAYS" } }));
		out.put(CatalogFlows.ALERT_FLOW_LABEL + " (answer)", FlowSpec.inbound(CatalogFlows.ALERT_FLOW_LABEL + " (answer)", "notify",
			"Response mapping of the alert flow: marks the alert SENT once the channel accepted it.", CatalogPaths.ALERT).rules(new String[][] {
				{ "", "./status", "constant(SENT)", "ALWAYS" } }));
		return out;
	}

	/** Creates the missing flows of every active source (startup self-healing; idempotent). */
	public static void ensureAll(final Repository pRepository, final Session pSession, final Adaptation pCatalog, final LoggingCategory pLog)
	{
		if (CatalogFlows.connectorsDataset(pRepository) == null)
		{
			return;
		}
		final RequestResult rows = pCatalog.getTable(CatalogPaths.SOURCE).createRequest().execute();
		try
		{
			for (Adaptation source = rows.nextAdaptation(); source != null; source = rows.nextAdaptation())
			{
				if (Boolean.FALSE.equals(source.get(CatalogPaths.Source.ACTIVE)))
				{
					continue;
				}
				CatalogFlows.ensure(pRepository, pSession, source, pLog);
			}
		}
		finally
		{
			rows.close();
		}
	}

	/** Ids of the flows of a source, in the Connectors dataset (scan, then profile); empty when none. */
	public static List<Integer> flowIds(final Repository pRepository, final String pSourceId)
	{
		final List<Integer> ids = new ArrayList<Integer>();
		final Adaptation connectors = CatalogFlows.connectorsDataset(pRepository);
		if (connectors == null)
		{
			return ids;
		}
		for (final String label : new String[] { CatalogFlows.scanLabel(pSourceId), CatalogFlows.profileLabel(pSourceId) })
		{
			final Adaptation mapping = CatalogFlows.byLabel(connectors, label);
			if (mapping != null)
			{
				ids.add((Integer) mapping.get(ConnectorsContract.Mapping.ID));
			}
		}
		return ids;
	}

	/** The profile flow of a source (label "Catalog profile: ID") in the Connectors dataset; null when there is none. */
	public static Adaptation profileFlow(final Repository pRepository, final String pSourceId)
	{
		final Adaptation connectors = CatalogFlows.connectorsDataset(pRepository);
		return connectors == null ? null : CatalogFlows.byLabel(connectors, CatalogFlows.profileLabel(pSourceId));
	}

	/** The sample flow of a source (label "Catalog sample: ID") in the Connectors dataset; null when there is none. */
	public static Adaptation sampleFlow(final Repository pRepository, final String pSourceId)
	{
		final Adaptation connectors = CatalogFlows.connectorsDataset(pRepository);
		return connectors == null ? null : CatalogFlows.byLabel(connectors, CatalogFlows.sampleLabel(pSourceId));
	}

	/** Replaces one input of an existing mapping (found by label) only while it still holds {@code pFrom}. */
	static void upgradeInput(final ProcedureContext pContext, final Adaptation pConnectors, final String pLabel, final String pName, final String pFrom,
		final String pTo) throws Exception
	{
		final Adaptation mapping = CatalogFlows.byLabel(pConnectors, pLabel);
		if (mapping == null)
		{
			return;
		}
		final Adaptation input = pConnectors.getTable(CatalogFlows.MAPPING_INPUT)
			.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(mapping.get(ConnectorsContract.Mapping.ID) + "|" + pName));
		if (input == null || !pFrom.equals(input.getString(ConnectorsContract.MappingInput.EXPRESSION)))
		{
			return;
		}
		final ValueContextForUpdate row = pContext.getContext(input.getAdaptationName());
		row.setValue(pTo, ConnectorsContract.MappingInput.EXPRESSION);
		pContext.doModifyContent(input, row);
	}

	/** Why the last operation lookup did not come from the value list, for the log; empty when it did. */
	static volatile String operationsProblem = "";

	/** Warnings already logged, by key, with their time: the REST resources re-run the installer on every call. */
	static final java.util.concurrent.ConcurrentHashMap<String, Long> WARNED = new java.util.concurrent.ConcurrentHashMap<String, Long>();

	/**
	 * The data-catalog operations of the connector types of ebx-connectors (its GUIDE §3.5, §3.8, §3.9), used
	 * only when the value list of {@code Mapping/operation} cannot be read. Keep in step with their
	 * {@code getOperations()}; a type missing here (an extension connector) then gets no flow.
	 */
	static final java.util.Map<String, java.util.Set<String>> DECLARED_OPERATIONS = new java.util.HashMap<String, java.util.Set<String>>();
	static
	{
		for (final String type : new String[] { "jdbc", "h2", "postgresql", "mysql", "oracle-database", "sql-server", "azure-sql" })
		{
			CatalogFlows.declare(type, "catalog", "profile", "sample", "execute");
		}
		CatalogFlows.declare("snowflake", "catalog", "profile", "sample", "usage", "lineage", "execute");
		CatalogFlows.declare("databricks", "catalog", "profile", "sample", "usage", "lineage", "execute");
		CatalogFlows.declare("powerbi", "catalog", "usage", "lineage", "refreshes");
		CatalogFlows.declare("ebx", "catalog", "profile", "sample", "lineage");
		CatalogFlows.declare("kafka", "catalog", "profile", "sample");
		CatalogFlows.declare("salesforce", "catalog", "profile", "sample");
		CatalogFlows.declare("google-drive", "catalog");
		CatalogFlows.declare("sharepoint", "catalog", "glossary");
		CatalogFlows.declare("onedrive", "catalog");
		CatalogFlows.declare("sftp", "catalog");
		CatalogFlows.declare("s3", "catalog");
		CatalogFlows.declare("azure-blob", "catalog");
		CatalogFlows.declare("gcs", "catalog");
		CatalogFlows.declare("ftp", "catalog");
		CatalogFlows.declare("sample-file", "catalog");
	}

	static void declare(final String pType, final String... pOperations)
	{
		CatalogFlows.DECLARED_OPERATIONS.put(pType, new java.util.LinkedHashSet<String>(java.util.Arrays.asList(pOperations)));
	}

	/** Logs a warning at most once an hour per key. */
	static void warnOnce(final LoggingCategory pLog, final String pKey, final String pMessage)
	{
		final long now = System.currentTimeMillis();
		final Long last = CatalogFlows.WARNED.get(pKey);
		if (last == null || now - last.longValue() > 3600000L)
		{
			CatalogFlows.WARNED.put(pKey, Long.valueOf(now));
			pLog.warn(pMessage);
		}
	}

	/**
	 * The operations the connector offers, read through the value list of {@code Mapping/operation}. EBX
	 * evaluates that enumeration inside ebx-connectors (its own classloader, extension connectors included),
	 * so the catalog never calls the Connectors Java code. The enumeration reads {@code ../connector} from the
	 * operation field, so it is first given a context positioned on that field, then the record's own; when
	 * neither answers, the declared operations of the connector's type. Empty when nothing is known.
	 */
	static java.util.Set<String> operations(final ProcedureContext pContext, final Adaptation pConnectors, final String pConnector)
	{
		final java.util.Set<String> out = new java.util.LinkedHashSet<String>();
		final StringBuilder problem = new StringBuilder();
		try
		{
			final AdaptationTable table = pConnectors.getTable(CatalogFlows.MAPPING);
			final com.orchestranetworks.schema.SchemaNode node = table.getTableOccurrenceRootNode().getNode(ConnectorsContract.Mapping.OPERATION);
			final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
			row.setValueFromXsString(pConnector, ConnectorsContract.Mapping.CONNECTOR);
			for (final com.orchestranetworks.instance.ValueContext context : new com.orchestranetworks.instance.ValueContext[] { new FieldContext(row, node), row })
			{
				final String name = context == row ? "record context" : "field context";
				try
				{
					final List<Object> values = node.<Object> getEnumerationList(context);
					if (values != null)
					{
						for (final Object value : values)
						{
							if (value != null) out.add(String.valueOf(value));
						}
					}
					if (!out.isEmpty())
					{
						CatalogFlows.operationsProblem = context == row ? "value list read through the record context" : "";
						return out;
					}
					problem.append(name).append(": empty list; ");
				}
				catch (final RuntimeException ex)
				{
					problem.append(name).append(": ").append(ex).append("; ");
				}
			}
		}
		catch (final RuntimeException ex)
		{
			problem.append(ex).append("; ");
		}
		final java.util.Set<String> declared = CatalogFlows.DECLARED_OPERATIONS.get(CatalogFlows.connectorType(pConnectors, pConnector));
		if (declared != null)
		{
			out.addAll(declared);
			problem.append("declared operations of type ").append(CatalogFlows.connectorType(pConnectors, pConnector)).append(" used");
		}
		CatalogFlows.operationsProblem = problem.toString();
		return out;
	}

	/** A record context seen from one of its fields: {@code ../sibling} resolves as a constraint on that field expects. */
	static final class FieldContext implements com.orchestranetworks.instance.ValueContext
	{
		final com.orchestranetworks.instance.ValueContext record;
		final com.orchestranetworks.schema.SchemaNode field;

		FieldContext(final com.orchestranetworks.instance.ValueContext pRecord, final com.orchestranetworks.schema.SchemaNode pField)
		{
			this.record = pRecord;
			this.field = pField;
		}

		static Path fromRecord(final Path pPath)
		{
			final String path = pPath.format();
			return path.startsWith("../") ? Path.parse("./" + path.substring(3)) : pPath;
		}

		@Override
		public com.onwbp.adaptation.AdaptationHome getHome()
		{
			return this.record.getHome();
		}

		@Override
		public com.orchestranetworks.schema.SchemaNode getNode()
		{
			return this.field;
		}

		@Override
		public com.orchestranetworks.schema.SchemaNode getNode(final Path pPath)
		{
			return this.record.getNode(FieldContext.fromRecord(pPath));
		}

		@Override
		public Object getValue(final com.orchestranetworks.schema.SchemaNode pNode)
		{
			return this.record.getValue(pNode);
		}

		@Override
		public Object getValue(final Path pPath)
		{
			return this.record.getValue(FieldContext.fromRecord(pPath));
		}

		@Override
		public Object getValue()
		{
			return this.record.getValue(this.field);
		}

		@Override
		public Adaptation getAdaptationInstance()
		{
			return this.record.getAdaptationInstance();
		}

		@Override
		public AdaptationTable getAdaptationTable()
		{
			return this.record.getAdaptationTable();
		}
	}

	/** True when no operation list is given (no restriction) or when it contains the operation. */
	static boolean offers(final java.util.Set<String> pOffered, final String pOperation)
	{
		return pOffered == null || pOffered.contains(pOperation);
	}

	/**
	 * Deactivates the catalog flows of a source that call an operation the connector does not offer (a
	 * flow created before the check existed, or after a change of connector): such a flow can only fail.
	 * Deactivated, not deleted; an administrator can reactivate or delete it. Returns the count.
	 */
	static int deactivateUnsupported(final ProcedureContext pContext, final Adaptation pConnectors, final String pSourceId, final java.util.Set<String> pOffered)
		throws Exception
	{
		int count = 0;
		for (final String label : new String[] { CatalogFlows.scanLabel(pSourceId), CatalogFlows.columnsLabel(pSourceId), CatalogFlows.profileLabel(pSourceId),
			CatalogFlows.sampleLabel(pSourceId), CatalogFlows.usageLabel(pSourceId), CatalogFlows.lineageLabel(pSourceId), CatalogFlows.jobsLabel(pSourceId),
			CatalogFlows.jobsLabel(pSourceId) + " / runs", AccessRequests.grantLabel(pSourceId), AccessRequests.revokeLabel(pSourceId) })
		{
			final Adaptation mapping = CatalogFlows.byLabel(pConnectors, label);
			if (mapping == null || Boolean.FALSE.equals(mapping.get(ConnectorsContract.Mapping.ACTIVE)))
			{
				continue;
			}
			final String operation = mapping.getString(ConnectorsContract.Mapping.OPERATION);
			if (operation == null || pOffered.contains(operation))
			{
				continue;
			}
			final ValueContextForUpdate row = pContext.getContext(mapping.getAdaptationName());
			row.setValue(Boolean.FALSE, ConnectorsContract.Mapping.ACTIVE);
			pContext.doModifyContent(mapping, row);
			count++;
		}
		return count;
	}

	/** Appends a rule to an existing mapping (found by label) unless a rule already writes {@code pTarget}; after the last position. */
	static void ensureRule(final ProcedureContext pContext, final Adaptation pConnectors, final String pLabel, final String pSource, final String pTarget,
		final String pPolicy) throws Exception
	{
		final Adaptation mapping = CatalogFlows.byLabel(pConnectors, pLabel);
		if (mapping == null)
		{
			return;
		}
		final Object id = mapping.get(ConnectorsContract.Mapping.ID);
		final AdaptationTable table = pConnectors.getTable(CatalogFlows.MAPPING_RULE);
		final Request request = table.createRequest();
		request.setXPathFilter("./mapping='" + id + "'");
		int position = 0;
		final RequestResult rows = request.execute();
		try
		{
			for (Adaptation rule = rows.nextAdaptation(); rule != null; rule = rows.nextAdaptation())
			{
				if (pTarget.equals(rule.getString(ConnectorsContract.MappingRule.TARGET_PATH)))
				{
					return;
				}
				final Object p = rule.get(ConnectorsContract.MappingRule.POSITION);
				if (p instanceof Number) position = Math.max(position, ((Number) p).intValue());
			}
		}
		finally
		{
			rows.close();
		}
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
		row.setValueFromXsString(String.valueOf(id), ConnectorsContract.MappingRule.MAPPING);
		row.setValueFromXsString(String.valueOf(position + 10), ConnectorsContract.MappingRule.POSITION);
		row.setValue(pSource, ConnectorsContract.MappingRule.SOURCE_PATH);
		row.setValueFromXsString(pTarget, ConnectorsContract.MappingRule.TARGET_PATH);
		row.setValueFromXsString(pPolicy, ConnectorsContract.MappingRule.POLICY);
		row.setValueFromXsString("true", ConnectorsContract.MappingRule.ACTIVE);
		pContext.doCreateOccurrence(row, table);
	}

	static Adaptation byLabel(final Adaptation pConnectors, final String pLabel)
	{
		final Request request = pConnectors.getTable(CatalogFlows.MAPPING).createRequest();
		request.setXPathFilter("./label='" + pLabel.replace("'", "''") + "'");
		final RequestResult rows = request.execute();
		try
		{
			return rows.nextAdaptation();
		}
		finally
		{
			rows.close();
		}
	}

	static int mapping(final ProcedureContext pContext, final Adaptation pConnectors, final String pConnector, final String pOperation,
		final String pLabel, final String pDescription, final Path pTable, final Integer pParent, final String pCollectionPath,
		final String pParentLinkField, final String pChildKeyFields, final String pItemsPath, final String pKeyPredicate) throws Exception
	{
		return CatalogFlows.mapping(pContext, pConnectors, pConnector, pOperation, pLabel, pDescription, pTable, pParent, pCollectionPath,
			pParentLinkField, pChildKeyFields, pItemsPath, pKeyPredicate, "INBOUND");
	}

	static int mapping(final ProcedureContext pContext, final Adaptation pConnectors, final String pConnector, final String pOperation,
		final String pLabel, final String pDescription, final Path pTable, final Integer pParent, final String pCollectionPath,
		final String pParentLinkField, final String pChildKeyFields, final String pItemsPath, final String pKeyPredicate, final String pDirection)
		throws Exception
	{
		final AdaptationTable table = pConnectors.getTable(CatalogFlows.MAPPING);
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
		row.setValueFromXsString(pConnector, ConnectorsContract.Mapping.CONNECTOR);
		row.setValueFromXsString(pOperation, ConnectorsContract.Mapping.OPERATION);
		row.setValueFromXsString(pDirection, ConnectorsContract.Mapping.DIRECTION);
		row.setValueFromXsString(pLabel, ConnectorsContract.Mapping.LABEL);
		row.setValueFromXsString(pDescription, ConnectorsContract.Mapping.DESCRIPTION);
		row.setValueFromXsString(CatalogPaths.DATASPACE, ConnectorsContract.Mapping.DATASPACE);
		row.setValueFromXsString(CatalogPaths.DATASET, ConnectorsContract.Mapping.DATASET);
		row.setValueFromXsString(pTable.format(), ConnectorsContract.Mapping.TABLE_PATH);
		row.setValueFromXsString("true", ConnectorsContract.Mapping.ACTIVE);
		if (pParent != null)
		{
			row.setValueFromXsString(String.valueOf(pParent), ConnectorsContract.Mapping.PARENT);
			row.setValueFromXsString(pCollectionPath, ConnectorsContract.Mapping.COLLECTION_PATH);
			row.setValueFromXsString(pParentLinkField, ConnectorsContract.Mapping.PARENT_LINK_FIELD);
			row.setValueFromXsString(pChildKeyFields, ConnectorsContract.Mapping.CHILD_KEY_FIELDS);
			row.setValueFromXsString("false", ConnectorsContract.Mapping.DELETE_MISSING);
		}
		else if (pItemsPath != null)
		{
			row.setValueFromXsString(pItemsPath, ConnectorsContract.Mapping.ITEMS_PATH);
			row.setValueFromXsString(pKeyPredicate, ConnectorsContract.Mapping.KEY_PREDICATE);
			row.setValueFromXsString("true", ConnectorsContract.Mapping.CREATE_IF_MISSING);
		}
		final Adaptation created = pContext.doCreateOccurrence(row, table);
		return ((Integer) created.get(ConnectorsContract.Mapping.ID)).intValue();
	}

	static void input(final ProcedureContext pContext, final Adaptation pConnectors, final int pMapping, final String pName, final String pExpression)
		throws Exception
	{
		final AdaptationTable table = pConnectors.getTable(CatalogFlows.MAPPING_INPUT);
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
		row.setValueFromXsString(String.valueOf(pMapping), ConnectorsContract.MappingInput.MAPPING);
		row.setValueFromXsString(pName, ConnectorsContract.MappingInput.NAME);
		row.setValue(pExpression == null || pExpression.isEmpty() ? null : pExpression, ConnectorsContract.MappingInput.EXPRESSION);
		pContext.doCreateOccurrence(row, table);
	}

	/** Updates one input of an existing mapping (found by label) when its expression differs; no-op otherwise. */
	static void syncInput(final ProcedureContext pContext, final Adaptation pConnectors, final String pLabel, final String pName, final String pExpression)
		throws Exception
	{
		final Adaptation mapping = CatalogFlows.byLabel(pConnectors, pLabel);
		if (mapping == null)
		{
			return;
		}
		final AdaptationTable table = pConnectors.getTable(CatalogFlows.MAPPING_INPUT);
		final Adaptation input = table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(mapping.get(ConnectorsContract.Mapping.ID) + "|" + pName));
		final String wanted = pExpression == null || pExpression.isEmpty() ? null : pExpression;
		if (input == null)
		{
			CatalogFlows.input(pContext, pConnectors, (Integer) mapping.get(ConnectorsContract.Mapping.ID), pName, pExpression);
			return;
		}
		final String current = input.getString(ConnectorsContract.MappingInput.EXPRESSION);
		if (wanted == null ? current == null : wanted.equals(current))
		{
			return;
		}
		final ValueContextForUpdate row = pContext.getContext(input.getAdaptationName());
		row.setValue(wanted, ConnectorsContract.MappingInput.EXPRESSION);
		pContext.doModifyContent(input, row);
	}

	/** Rules as {source path, target path, transformation, policy}; positions 10, 20, 30... */
	static void rules(final ProcedureContext pContext, final Adaptation pConnectors, final int pMapping, final String[][] pRules) throws Exception
	{
		final AdaptationTable table = pConnectors.getTable(CatalogFlows.MAPPING_RULE);
		int position = 10;
		for (final String[] rule : pRules)
		{
			final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
			row.setValueFromXsString(String.valueOf(pMapping), ConnectorsContract.MappingRule.MAPPING);
			row.setValueFromXsString(String.valueOf(position), ConnectorsContract.MappingRule.POSITION);
			// setValueFromXsString refuses null ("String can not be null"): plain setValue for the optional fields
			row.setValue(rule[0].isEmpty() ? null : rule[0], ConnectorsContract.MappingRule.SOURCE_PATH);
			row.setValueFromXsString(rule[1], ConnectorsContract.MappingRule.TARGET_PATH);
			row.setValue(rule[2].isEmpty() ? null : rule[2], ConnectorsContract.MappingRule.TRANSFORMATION);
			row.setValueFromXsString(rule[3], ConnectorsContract.MappingRule.POLICY);
			row.setValueFromXsString("true", ConnectorsContract.MappingRule.ACTIVE);
			pContext.doCreateOccurrence(row, table);
			position += 10;
		}
	}
}
