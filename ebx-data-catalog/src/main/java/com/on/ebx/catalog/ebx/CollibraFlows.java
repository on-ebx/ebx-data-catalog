package com.on.ebx.catalog.ebx;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;

/**
 * The Connectors flows between the Data catalog and Collibra, created once at startup when a
 * connector of type {@code collibra} exists (id from {@code -Debx.catalog.collibra.connector},
 * default {@code Collibra}); idempotent by label, editable afterwards in the Connectors designer.
 * <ul>
 * <li><b>Collibra → EBX</b> — {@code Catalog glossary: <connector>}: the business terms
 * ({@code terms} feed) into {@code /root/GlossaryTerm}, keyed by the Collibra id (the term's
 * {@code code}); label, definition, status; the domain resolved by label when a catalog domain of
 * the same name exists.</li>
 * <li><b>EBX → Collibra</b> — {@code Catalog publish assets / columns / lineage: <connector>}:
 * every asset as a Collibra asset (type from its kind, one domain per catalog source, description
 * and URL attributes), every column as {@code <table> > <column>} contained by its table with the
 * technical data type, the description, the DAX or SQL expression as a note and its business term,
 * and every lineage edge as a {@code is source for} relation between columns (or tables).</li>
 * </ul>
 * The outbound flows are run on demand (Connectors user service, REST or MCP {@code connectors_sync},
 * a scheduled task) — publishing is a decision, not a trigger.
 */
public final class CollibraFlows
{
	public static final String CONNECTOR_PROPERTY = "ebx.catalog.collibra.connector";
	public static final String DEFAULT_CONNECTOR = "Collibra";

	private CollibraFlows()
	{
	}

	public static String glossaryLabel(final String pConnector)
	{
		return "Catalog glossary: " + pConnector;
	}

	public static String assetsLabel(final String pConnector)
	{
		return "Catalog publish assets: " + pConnector;
	}

	public static String columnsLabel(final String pConnector)
	{
		return "Catalog publish columns: " + pConnector;
	}

	public static String lineageLabel(final String pConnector)
	{
		return "Catalog publish lineage: " + pConnector;
	}

	/** Creates the missing Collibra flows; skipped with a log line when the connector does not exist. Returns the number created. */
	public static int ensure(final Repository pRepository, final Session pSession, final LoggingCategory pLog)
	{
		final Adaptation connectors = CatalogFlows.connectorsDataset(pRepository);
		if (connectors == null)
		{
			return 0;
		}
		final String connector = System.getProperty(CollibraFlows.CONNECTOR_PROPERTY, CollibraFlows.DEFAULT_CONNECTOR).trim();
		final Adaptation row = connectors.getTable(CatalogFlows.CONNECTOR).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(connector));
		if (row == null)
		{
			pLog.info("[data-catalog] Collibra flows not created: connector '" + connector + "' does not exist in the Connectors dataset");
			return 0;
		}
		if (!"collibra".equals(CatalogFlows.connectorType(connectors, connector)))
		{
			pLog.warn("[data-catalog] Collibra flows not created: connector '" + connector + "' is of type " + CatalogFlows.connectorType(connectors, connector) + ", not collibra");
			return 0;
		}
		final java.util.Map<String, FlowSpec> specs = CollibraFlows.specs(connector);
		if (CatalogFlows.viaContract())
		{
			// audit D-18 (wave 11): declared through ebx-connectors' contract; existing flows learn the natural-key lookups (D-07)
			final java.util.List<String> upgraded = java.util.Arrays.asList(CollibraFlows.columnsLabel(connector), CollibraFlows.lineageLabel(connector));
			final CatalogFlows.Declared declared = CatalogFlows.declare(pSession, connector, specs.keySet().toArray(new String[specs.size()]), specs, new CatalogFlows.Editor()
			{
				@Override
				public boolean edit(final String pKey, final com.fasterxml.jackson.databind.node.ObjectNode pFlow)
				{
					return upgraded.contains(pKey) && CatalogFlows.upgradeLookups(pFlow);
				}
			});
			if (!declared.refusals.isEmpty())
			{
				pLog.warn("[data-catalog] Collibra flows not all declared: " + ConnectorsContractClient.message(declared.refusals.get(0), "flows.put", java.util.Locale.ENGLISH));
			}
			if (declared.created > 0)
			{
				pLog.info("[data-catalog] " + declared.created + " Collibra flow(s) created on connector " + connector + " through the ebx-connectors contract");
			}
			return declared.created;
		}
		final int[] created = new int[1];
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, connectors.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				// audit D-07: flows created when assets and columns had integer ids go from the natural key instead
				CatalogFlows.upgradeLegacyLookups(pContext, connectors, CollibraFlows.columnsLabel(connector), CollibraFlows.lineageLabel(connector));
				for (final FlowSpec spec : specs.values())
				{
					if (CatalogFlows.byLabel(connectors, spec.label) == null)
					{
						spec.write(pContext, connectors, connector);
						created[0]++;
					}
				}
			}
		});
		if (result.hasFailed())
		{
			pLog.error("[data-catalog] Collibra flow creation failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			return 0;
		}
		if (created[0] > 0)
		{
			pLog.info("[data-catalog] " + created[0] + " Collibra flow(s) created on connector " + connector);
		}
		return created[0];
	}

	/** The four Collibra flows, by label. Pure. */
	static java.util.Map<String, FlowSpec> specs(final String pConnector)
	{
		final java.util.Map<String, FlowSpec> out = new java.util.LinkedHashMap<String, FlowSpec>();
		final FlowSpec glossary = FlowSpec.inbound(CollibraFlows.glossaryLabel(pConnector), "terms",
			"Business terms of Collibra into the catalog glossary (one GlossaryTerm per term, keyed by the Collibra id; label, definition, status; domain by label when one matches).",
			CatalogPaths.GLOSSARY_TERM).feed("items", "./code='${code}'").input("community", "").input("domain", "").input("limit", "1000").rules(new String[][] {
				{ "code", "./code", "", "IF_EMPTY" },
				{ "name", "./label", "trim|left(120)", "ALWAYS" },
				{ "definition", "./definition", "left(4000)", "ALWAYS" },
				{ "description", "./definition", "left(4000)", "IF_EMPTY" },
				{ "status", "./status", "map(Accepted=APPROVED;Approved=APPROVED;Obsolete=DEPRECATED;Rejected=DEPRECATED;*=DRAFT)", "ALWAYS" },
				{ "domain", "./domain", "lookup(/root/Domain,./label,./code)", "IF_EMPTY" } });
		out.put(glossary.label, glossary);
		final FlowSpec assets = FlowSpec.outbound(CollibraFlows.assetsLabel(pConnector), "upsert",
			"Publishes the catalog assets to Collibra: one asset per row, named by the qualified name, typed from the kind, in a domain named after the catalog source (created on demand); description and URL as attributes.",
			CatalogPaths.ASSET).rules(new String[][] {
				{ "./qualifiedName", "name", "", "ALWAYS" },
				{ "./businessName", "displayName", "", "ALWAYS" },
				{ "./physicalName", "displayName", "", "ALWAYS" },
				{ "./kind", "type", "map(TABLE=Table;VIEW=Table;MATERIALIZED_VIEW=Table;REPORT=Report;DASHBOARD=Report;SEMANTIC_MODEL=Data Set;DATAFLOW=Data Set;MODEL=Data Set;TOPIC=Data Set;FILE=File;API=System;*=Data Set)", "ALWAYS" },
				{ "./source", "domain", "", "ALWAYS" },
				{ "./status", "status", "map(ACTIVE=Accepted;DEPRECATED=Obsolete;DELETED=Obsolete;*=Candidate)", "ALWAYS" },
				{ "./description", "attributes.description", "", "ALWAYS" },
				{ "./url", "attributes.url", "", "ALWAYS" } });
		out.put(assets.label, assets);
		final FlowSpec columns = FlowSpec.outbound(CollibraFlows.columnsLabel(pConnector), "upsert",
			"Publishes the catalog columns to Collibra: one Column asset per row named <table> > <column>, contained by its table, with the technical data type, the description, the expression as a note and its business term.",
			CatalogPaths.COLUMN).rules(new String[][] {
				{ "./name", "name", "", "ALWAYS" },
				{ "./name", "displayName", "", "ALWAYS" },
				{ "", "type", "constant(Column)", "ALWAYS" },
				{ "./asset", "parent", "lookup(/root/Asset,./assetKey,./qualifiedName)", "ALWAYS" },
				{ "./asset", "domain", "lookup(/root/Asset,./assetKey,./source)", "ALWAYS" },
				{ "./nativeType", "attributes.dataType", "", "ALWAYS" },
				{ "./dataType", "attributes.dataType", "", "ALWAYS" },
				{ "./description", "attributes.description", "", "ALWAYS" },
				{ "./expression", "attributes.note", "left(4000)", "ALWAYS" },
				{ "./glossaryTerm", "term", "lookup(/root/GlossaryTerm,./code,./label)", "ALWAYS" } });
		out.put(columns.label, columns);
		final FlowSpec lineage = FlowSpec.outbound(CollibraFlows.lineageLabel(pConnector), "relate",
			"Publishes the lineage edges to Collibra as 'is source for' relations between the columns (or the tables for a table-level edge) already published.",
			CatalogPaths.LINEAGE_EDGE).rules(new String[][] {
				{ "./fromColumn", "source", "lookup(/root/Column,./columnKey,./name)", "ALWAYS" },
				{ "./fromAsset", "sourceParent", "lookup(/root/Asset,./assetKey,./qualifiedName)", "ALWAYS" },
				{ "./fromAsset", "sourceDomain", "lookup(/root/Asset,./assetKey,./source)", "ALWAYS" },
				{ "./toColumn", "target", "lookup(/root/Column,./columnKey,./name)", "ALWAYS" },
				{ "./toAsset", "targetParent", "lookup(/root/Asset,./assetKey,./qualifiedName)", "ALWAYS" },
				{ "./toAsset", "targetDomain", "lookup(/root/Asset,./assetKey,./source)", "ALWAYS" } });
		out.put(lineage.label, lineage);
		return out;
	}
}
