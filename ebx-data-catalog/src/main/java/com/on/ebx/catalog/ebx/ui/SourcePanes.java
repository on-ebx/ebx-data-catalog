package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.ConnectorsContract;
import com.on.ebx.catalog.ebx.CatalogFlows;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * The "Flows" tab of a source: the ebx-connectors mappings generated for it (scan, columns,
 * profile, sample, usage, lineage, jobs, grant, revoke), read from the Connectors dataset as
 * data — never through the Connectors Java API (one classloader per module). Each card links to
 * the mapping record and to the run service of ebx-connectors.
 */
final class SourcePanes
{
	// audit D-18: the mapping table of ebx-connectors, named and checked in ConnectorsContract
	static final Path MAPPING = ConnectorsContract.Mapping.TABLE;
	static final Path M_ID = ConnectorsContract.Mapping.ID;
	static final Path M_CONNECTOR = ConnectorsContract.Mapping.CONNECTOR;
	static final Path M_LABEL = ConnectorsContract.Mapping.LABEL;
	static final Path M_DESCRIPTION = ConnectorsContract.Mapping.DESCRIPTION;
	static final Path M_OPERATION = ConnectorsContract.Mapping.OPERATION;
	static final Path M_DIRECTION = ConnectorsContract.Mapping.DIRECTION;
	static final Path M_DATASPACE = ConnectorsContract.Mapping.DATASPACE;
	static final Path M_DATASET = ConnectorsContract.Mapping.DATASET;
	static final Path M_TABLE_PATH = ConnectorsContract.Mapping.TABLE_PATH;
	static final Path M_ACTIVE = ConnectorsContract.Mapping.ACTIVE;

	private SourcePanes()
	{
	}

	/** The flows of a source: mappings on its connector whose label names the source ("Catalog xxx: ID"). */
	static List<Adaptation> flows(final Repository pRepository, final Adaptation pSource, final com.orchestranetworks.service.Session pReader)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final String connector = FormHtml.text(pSource, CatalogPaths.Source.CONNECTOR).trim();
		if (connector.isEmpty()) return out;
		final Adaptation connectors = CatalogFlows.connectorsDataset(pRepository);
		if (connectors == null) return out;
		final String sourceId = FormHtml.text(pSource, CatalogPaths.Source.ID);
		// audit D-09: the mappings of ebx-connectors read under the reader's session (its dataset's permissions apply)
		final Request request = ExplorerReads.of(connectors.getTable(SourcePanes.MAPPING), pReader);
		request.setXPathFilter("./connector=" + FormHtml.quote(connector));
		final List<Adaptation> mappings;
		try
		{
			mappings = FormHtml.rows(request);
		}
		catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
		{
			return out; // the connector field of the mappings is hidden from the reader
		}
		for (final Adaptation m : mappings)
		{
			final String label = FormHtml.text(m, SourcePanes.M_LABEL);
			if (label.endsWith(": " + sourceId) || label.contains(": " + sourceId + " /")) out.add(m);
		}
		return out;
	}

	/** The scan flow of a source (label "Catalog scan: ID"), or null. */
	static Adaptation scanFlow(final List<Adaptation> pFlows, final String pSourceId)
	{
		for (final Adaptation m : pFlows)
		{
			if (("Catalog scan: " + pSourceId).equals(FormHtml.text(m, SourcePanes.M_LABEL))) return m;
		}
		return null;
	}

	/** The ebx-connectors service the run links open. */
	static final com.orchestranetworks.service.ServiceKey RUN_SERVICE = com.orchestranetworks.service.ServiceKey.parse("ebx-connectors@ConnectorSync");

	/**
	 * Rule of 2026-10-14: whether the reader may run the ebx-connectors service on the table of a flow, the permission EBX
	 * applies to that service in its own menus (the table is resolved from the flow's dataspace, dataset and table path).
	 */
	static boolean mayRun(final com.on.ebx.catalog.ebx.FieldAccess pAccess, final com.orchestranetworks.instance.Repository pRepository, final Adaptation pMapping)
	{
		if (pAccess == null || !pAccess.active()) return true;
		try
		{
			final com.onwbp.adaptation.AdaptationHome home = pRepository.lookupHome(com.orchestranetworks.instance.HomeKey.forBranchName(FormHtml.text(pMapping, SourcePanes.M_DATASPACE)));
			final Adaptation dataset = home == null ? null : home.findAdaptationOrNull(com.onwbp.adaptation.AdaptationName.forName(FormHtml.text(pMapping, SourcePanes.M_DATASET)));
			final com.orchestranetworks.schema.Path table = com.orchestranetworks.schema.Path.parse(FormHtml.text(pMapping, SourcePanes.M_TABLE_PATH));
			return dataset != null && dataset.getSchemaNode().getNode(table) != null && pAccess.mayRun(SourcePanes.RUN_SERVICE, dataset.getTable(table));
		}
		catch (final RuntimeException unknown)
		{
			return false;
		}
	}

	static String mappingURI(final Adaptation pMapping)
	{
		return FormHtml.recordURI(pMapping);
	}

	/** The ebx-connectors run service on the target table of the mapping, with the mapping selected. */
	static String runURI(final Adaptation pMapping)
	{
		return SourcePanes.runURI(pMapping, null);
	}

	/**
	 * The same with more input parameters of the service ({@code inputs}, {@code dryRun}). The ebx-ui
	 * routes drop plain query parameters of a service (seen 2026-09-14: {@code ui/advanced/…&mapping=159}
	 * opened the default mapping); they travel in {@code serviceParams}, the base64 of a JSON object —
	 * what EBX itself writes when it redirects a {@code /ebx/?…&service=…} web component URL.
	 */
	static String runURI(final Adaptation pMapping, final java.util.Map<String, String> pParams)
	{
		final String dataspace = FormHtml.text(pMapping, SourcePanes.M_DATASPACE);
		final String dataset = FormHtml.text(pMapping, SourcePanes.M_DATASET);
		final String table = FormHtml.text(pMapping, SourcePanes.M_TABLE_PATH);
		if (dataspace.isEmpty() || dataset.isEmpty() || table.isEmpty()) return "";
		final java.util.Map<String, String> params = new java.util.LinkedHashMap<String, String>();
		params.put("mapping", FormHtml.text(pMapping, SourcePanes.M_ID));
		if (pParams != null) params.putAll(pParams);
		final StringBuilder json = new StringBuilder("{");
		for (final java.util.Map.Entry<String, String> param : params.entrySet())
		{
			if (json.length() > 1) json.append(',');
			json.append(SourcePanes.jsonString(param.getKey())).append(':').append(SourcePanes.jsonString(param.getValue()));
		}
		json.append('}');
		final String encoded = java.util.Base64.getEncoder().encodeToString(json.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
		return MarketplaceUserService.EBX_UI_BASE_URI + "ui-node/data/" + MarketplaceUserService.pathSegment("B" + dataspace) + "/" + MarketplaceUserService.pathSegment(dataset)
			+ table + "?service=ebx-connectors@ConnectorSync&serviceMode=TABLE_VIEW&serviceParams=" + MarketplaceUserService.queryValue(encoded);
	}

	static String jsonString(final String pValue)
	{
		final StringBuilder out = new StringBuilder("\"");
		for (final char c : (pValue == null ? "" : pValue).toCharArray())
		{
			if (c == '"' || c == '\\') out.append('\\').append(c);
			else if (c < 0x20) out.append(String.format("\\u%04x", Integer.valueOf(c)));
			else out.append(c);
		}
		return out.append('"').toString();
	}

	static final class FlowsPane implements UIFormPane
	{
		@Override
		public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
		{
			FormHtml.head(pWriter, pContext);
			final Locale locale = pContext.getLocale();
			final Adaptation source = pContext.getCurrentRecord();
			if (source == null || pContext.isCreatingRecord())
			{
				pWriter.add("<div class=\"ftdc-empty\">").add(FormHtml.esc(Messages.get(SourcePanes.class, locale, "form.saveFirst"))).add("</div>");
				return;
			}
			final List<Adaptation> flows = SourcePanes.flows(source.getHome().getRepository(), source, pContext.getSession());
			pWriter.add("<div class=\"ftdc-related\"><header><h2>").add(FormHtml.esc(Messages.get(SourcePanes.class, locale, "form.rel.flows", Integer.valueOf(flows.size())))).add("</h2><p>")
				.add(FormHtml.esc(Messages.get(SourcePanes.class, locale, "form.rel.flows.help"))).add("</p></header>");
			if (flows.isEmpty())
			{
				// audit D-18: ebx-connectors absent, or without what the flows use: say so, not "no flow yet"
				final String unavailable = com.on.ebx.catalog.ebx.ConnectorsContract.unavailable(source.getHome().getRepository(),
					com.on.ebx.catalog.ebx.ConnectorsContract.Feature.FLOWS, locale);
				final String key = FormHtml.text(source, CatalogPaths.Source.CONNECTOR).trim().isEmpty() ? "form.flows.noConnector" : "form.flows.empty";
				// audit D-18 (wave 11): ebx-connectors refused to declare them (a Connectors right missing...): say why
				final String refused = com.on.ebx.catalog.ebx.CatalogFlows.problem(FormHtml.text(source, CatalogPaths.Source.ID), locale);
				pWriter.add("<div class=\"ftdc-empty\">").add(FormHtml.esc(unavailable != null ? unavailable : refused != null ? refused : Messages.get(SourcePanes.class, locale, key)))
					.add("</div></div>");
				return;
			}
			pWriter.add("<div class=\"ftdc-flow-grid\">");
			for (final Adaptation m : flows)
			{
				final boolean active = Boolean.TRUE.equals(FormHtml.value(m, SourcePanes.M_ACTIVE));
				final String direction = FormHtml.text(m, SourcePanes.M_DIRECTION);
				pWriter.add("<article class=\"ftdc-flow\"><div class=\"ftdc-flow-head\"><span class=\"ftdc-chip ftdc-dir-").add("OUTBOUND".equalsIgnoreCase(direction) ? "out" : "in").add("\">").add(FormHtml.esc(direction))
					.add("</span><span class=\"ftdc-chip ").add(active ? "ftdc-v-active-true" : "ftdc-v-active-false").add("\">")
					.add(FormHtml.esc(Messages.get(SourcePanes.class, locale, active ? "form.flows.active" : "form.flows.inactive"))).add("</span></div><h3>").add(FormHtml.esc(FormHtml.text(m, SourcePanes.M_LABEL)))
					.add("</h3><p class=\"muted small\">").add(FormHtml.esc(FormHtml.text(m, SourcePanes.M_DESCRIPTION))).add("</p><dl class=\"ftdc-facts\"><div><dt>")
					.add(FormHtml.esc(Messages.get(SourcePanes.class, locale, "form.flows.operation"))).add("</dt><dd><code>").add(FormHtml.esc(FormHtml.text(m, SourcePanes.M_OPERATION))).add("</code></dd></div><div><dt>")
					.add(FormHtml.esc(Messages.get(SourcePanes.class, locale, "form.flows.target"))).add("</dt><dd>").add(FormHtml.esc(FormHtml.text(m, SourcePanes.M_TABLE_PATH))).add("</dd></div></dl>")
					.add("<div class=\"ftdc-actions\"><a class=\"ftdc-btn\" target=\"_top\" href=\"").add(FormHtml.esc(SourcePanes.mappingURI(m))).add("\">").add(FormHtml.esc(Messages.get(SourcePanes.class, locale, "form.flows.edit"))).add("</a>");
				// second pass of 2026-10-14: Run only with EBX's permission on the ebx-connectors service for the flow's table
				final String run = SourcePanes.mayRun(com.on.ebx.catalog.ebx.FieldAccess.forSession(pContext.getSession()), source.getHome().getRepository(), m) ? SourcePanes.runURI(m) : "";
				if (!run.isEmpty()) pWriter.add("<a class=\"ftdc-btn ftdc-btn-primary\" target=\"_top\" href=\"").add(FormHtml.esc(run)).add("\">").add(FormHtml.esc(Messages.get(SourcePanes.class, locale, "form.flows.run"))).add("</a>");
				pWriter.add("</div></article>");
			}
			pWriter.add("</div></div>");
		}
	}
}
