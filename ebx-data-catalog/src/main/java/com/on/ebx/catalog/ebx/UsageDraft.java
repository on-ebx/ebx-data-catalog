package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * A first draft of a data product's usage guidance (2026-10-01): the language model of the tagging settings
 * reads the product (name, description, domain, refresh and SLA, output ports) and its tables with their
 * columns, business names and glossary terms, and proposes the business questions the product answers and its
 * limits. Metadata only: no data value leaves ON EBX. The draft is written with status DRAFT, and only when the
 * product has no questions and no limits yet: the owner checks it and sets APPROVED; a person's text is never
 * replaced.
 */
public final class UsageDraft
{
	private UsageDraft()
	{
	}

	static final String SYSTEM = "You write the usage guidance of a data product for the people and AI agents who will query it. "
		+ "You only use what the metadata says; you never invent a table, a column or a figure. Answer with a single JSON object and nothing else." + PromptData.RULE;

	/** What one draft did. */
	public static final class Report
	{
		public String product;
		public String model;
		public boolean dryRun;
		public boolean written;
		public String skipped;
		public final List<String> questions = new ArrayList<String>();
		public String limitations = "";
		public final List<String> errors = new ArrayList<String>();

		public ObjectNode toJson()
		{
			final ObjectNode out = LlmTagging.MAPPER.createObjectNode();
			out.put("product", this.product);
			out.put("model", this.model);
			out.put("dryRun", this.dryRun);
			out.put("written", this.written);
			if (this.skipped != null) out.put("skipped", this.skipped);
			final ArrayNode q = out.putArray("questions");
			for (final String x : this.questions) q.add(x);
			out.put("limitations", this.limitations);
			final ArrayNode e = out.putArray("errors");
			for (final String x : this.errors) e.add(x);
			return out;
		}
	}

	public static Report run(final Repository pRepository, final Session pSession, final String pProduct, final String pConnector, final boolean pDryRun)
	{
		final Report report = new Report();
		report.product = pProduct;
		report.dryRun = pDryRun;
		final Adaptation catalog = CatalogInstaller.dataset(pRepository);
		final Adaptation product = catalog == null || pProduct == null ? null
			: catalog.getTable(CatalogPaths.DATA_PRODUCT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pProduct.trim()));
		if (product == null)
		{
			report.errors.add("data product " + pProduct + " not found");
			return report;
		}
		if (product.getSchemaNode().getNode(CatalogPaths.DataProduct.USAGE_QUESTIONS) == null)
		{
			report.errors.add("the deployed model has no usage fields: restart EBX after installing the module");
			return report;
		}
		final LlmTagging.Provider provider;
		try
		{
			provider = LlmTagging.Provider.load(pRepository, pConnector, pSession);
		}
		catch (final IllegalStateException ex)
		{
			report.errors.add(ex.getMessage());
			return report;
		}
		report.model = provider.connector + " (" + provider.model + ")";
		CatalogJobs.step(0, 1); // audit D-24: a cancelled job stops before the call
		try
		{
			final JsonNode answer = LlmTagging.jsonOf(provider.ask(UsageDraft.SYSTEM, UsageDraft.prompt(catalog, product, provider.language)));
			if (answer == null)
			{
				report.errors.add("the model did not answer with JSON");
				return report;
			}
			for (final JsonNode q : answer.path("questions"))
			{
				final String text = q.asText("").trim();
				if (!text.isEmpty() && report.questions.size() < 10) report.questions.add(text.length() > 300 ? text.substring(0, 300) : text);
			}
			final String limits = answer.path("limitations").asText("").trim();
			report.limitations = limits.length() > 4000 ? limits.substring(0, 4000) : limits;
		}
		catch (final Exception ex)
		{
			report.errors.add(String.valueOf(ex.getMessage()));
			return report;
		}
		CatalogJobs.step(1, 1); // and a job cancelled during the call writes nothing
		if (pDryRun || report.questions.isEmpty() && report.limitations.isEmpty())
		{
			return report;
		}
		final Object existing = product.get(CatalogPaths.DataProduct.USAGE_QUESTIONS);
		final String existingLimits = product.getString(CatalogPaths.DataProduct.USAGE_LIMITATIONS);
		if (existing instanceof List && !((List<?>) existing).isEmpty() || existingLimits != null && !existingLimits.trim().isEmpty())
		{
			report.skipped = "the product already has usage guidance: the draft is only returned, not written";
			return report;
		}
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, catalog.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				final ValueContextForUpdate update = pContext.getContext(product.getAdaptationName());
				update.setValue(new ArrayList<String>(report.questions), CatalogPaths.DataProduct.USAGE_QUESTIONS);
				update.setValue(report.limitations.isEmpty() ? null : report.limitations, CatalogPaths.DataProduct.USAGE_LIMITATIONS);
				update.setValue("DRAFT", CatalogPaths.DataProduct.USAGE_STATUS);
				pContext.doModifyContent(product, update);
			}
		});
		if (result.hasFailed())
		{
			report.errors.add("writing the draft failed: " + result.getExceptionFullMessage(Locale.ENGLISH));
		}
		else
		{
			report.written = true;
		}
		return report;
	}

	static String prompt(final Adaptation pCatalog, final Adaptation pProduct, final String pLanguage)
	{
		final StringBuilder sb = new StringBuilder();
		PromptData.open(sb);
		sb.append("Data product: ").append(LlmTagging.text(pProduct, CatalogPaths.DataProduct.NAME, 255)).append(" (").append(PromptData.clean(pProduct.getOccurrencePrimaryKey().format())).append(")\n");
		UsageDraft.line(sb, "Description", LlmTagging.text(pProduct, CatalogPaths.DataProduct.DESCRIPTION, 2000));
		UsageDraft.line(sb, "Refresh frequency", LlmTagging.text(pProduct, CatalogPaths.DataProduct.REFRESH_FREQUENCY, 40));
		UsageDraft.line(sb, "SLA", LlmTagging.text(pProduct, CatalogPaths.DataProduct.SLA_DESCRIPTION, 500));
		final Request ports = pCatalog.getTable(CatalogPaths.OUTPUT_PORT).createRequest();
		ports.setXPathFilter("./dataProduct='" + pProduct.getOccurrencePrimaryKey().format().replace("'", "''") + "'");
		for (final Adaptation port : Tagging.rows(ports))
		{
			sb.append("Output port: ").append(LlmTagging.text(port, CatalogPaths.OutputPort.CODE, 120)).append(" (").append(LlmTagging.text(port, CatalogPaths.OutputPort.KIND, 20))
				.append(LlmTagging.text(port, CatalogPaths.OutputPort.TARGET_SCHEMA, 120).isEmpty() ? "" : ", " + LlmTagging.text(port, CatalogPaths.OutputPort.TARGET_SCHEMA, 120))
				.append(port.get(CatalogPaths.OutputPort.MAX_LAG_MINUTES) == null ? "" : ", at most " + port.get(CatalogPaths.OutputPort.MAX_LAG_MINUTES) + " minutes late").append(")\n");
		}
		final Object assets = pProduct.get(CatalogPaths.DataProduct.ASSETS);
		int columnsWritten = 0;
		if (assets instanceof List)
		{
			for (final Object id : (List<?>) assets)
			{
				final Adaptation asset = pCatalog.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(String.valueOf(id)));
				if (asset == null) continue;
				sb.append("\nTable ").append(LlmTagging.text(asset, CatalogPaths.Asset.QUALIFIED_NAME, 300));
				final String business = LlmTagging.text(asset, CatalogPaths.Asset.BUSINESS_NAME, 200);
				if (!business.isEmpty()) sb.append(" (").append(business).append(')');
				final Object rows = asset.get(CatalogPaths.Asset.ROW_COUNT);
				if (rows != null) sb.append(", ").append(rows).append(" rows");
				final String description = LlmTagging.text(asset, CatalogPaths.Asset.DESCRIPTION, 500);
				if (!description.isEmpty()) sb.append(": ").append(description);
				sb.append("\nColumns:");
				final Request columns = pCatalog.getTable(CatalogPaths.COLUMN).createRequest();
				columns.setXPathFilter("./asset='" + String.valueOf(id).replace("'", "''") + "'");
				for (final Adaptation c : Tagging.rows(columns))
				{
					if (columnsWritten++ > 300) break;
					sb.append("\n- ").append(LlmTagging.text(c, CatalogPaths.Column.NAME, 200));
					final String cb = LlmTagging.text(c, CatalogPaths.Column.BUSINESS_NAME, 200);
					if (!cb.isEmpty()) sb.append(" (").append(cb).append(')');
					final String term = c.getString(CatalogPaths.Column.GLOSSARY_TERM);
					if (term != null)
					{
						final Adaptation t = pCatalog.getTable(CatalogPaths.GLOSSARY_TERM).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(term));
						if (t != null) sb.append(" = ").append(LlmTagging.text(t, CatalogPaths.GlossaryTerm.LABEL, 120)).append(": ").append(LlmTagging.text(t, CatalogPaths.GlossaryTerm.DEFINITION, 200));
					}
				}
			}
		}
		PromptData.close(sb);
		sb.append("Write 4 to 8 business questions this product answers well, as a person would ask them, each answerable from the columns above, ")
			.append("and a short paragraph of limits: what it does not cover (scope, history, grain, lag after the source, fields that are missing or often empty), ")
			.append("what it must not be used for, and where a figure could be misread. Stay factual and grounded in the metadata.");
		if (pLanguage != null && !pLanguage.isEmpty()) sb.append(" Write in ").append(pLanguage).append('.');
		sb.append("\nAnswer as JSON: {\"questions\": [\"...\"], \"limitations\": \"...\"}");
		return sb.toString();
	}

	static void line(final StringBuilder pSb, final String pLabel, final String pValue)
	{
		if (pValue != null && !pValue.isEmpty()) pSb.append(pLabel).append(": ").append(pValue).append('\n');
	}
}
