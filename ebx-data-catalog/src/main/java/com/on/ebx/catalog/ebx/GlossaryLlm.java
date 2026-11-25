package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;

/**
 * Language-model pass of the glossary: the columns of one asset that have no term are sent with the
 * glossary (code, label, synonyms, definition, carried tags) to the {@code llm} connector of the tagging
 * settings, which picks at most one term per column. Answers from the settings' minimum confidence become
 * {@code TermSuggestion} rows of origin {@code LLM}, always PENDING. On request only (REST), like the
 * on-demand tag pass: what leaves EBX is what {@link LlmTagging} sends (the table context, the column
 * names, types, business names, descriptions, tags, and the kept sample values masked as the settings say),
 * plus the glossary.
 */
public final class GlossaryLlm
{
	private GlossaryLlm()
	{
	}

	/** Terms sent in ONE call ({@code -Debx.catalog.llm.glossaryMaxTerms}); a larger glossary is narrowed per call to the terms closest to the columns of that call. */
	public static final String PROP_MAX_TERMS = "ebx.catalog.llm.glossaryMaxTerms";
	static final int DEFAULT_MAX_TERMS = 200;

	static int maxTerms()
	{
		try
		{
			return Math.max(1, Integer.parseInt(System.getProperty(GlossaryLlm.PROP_MAX_TERMS, String.valueOf(GlossaryLlm.DEFAULT_MAX_TERMS)).trim()));
		}
		catch (final RuntimeException ex)
		{
			return GlossaryLlm.DEFAULT_MAX_TERMS;
		}
	}

	/**
	 * The indexes of the terms to send for a call: all of them, in order, when they fit {@code pCap}; otherwise the {@code pCap} whose words (code, label,
	 * synonyms, tags) share the most with the words of the call's columns (name, business name, tags), the others filling up in glossary order, returned in
	 * glossary order. Pure (audit D3-10).
	 */
	static List<Integer> pick(final List<String> pTermTexts, final List<String> pColumnTexts, final int pCap)
	{
		final List<Integer> out = new ArrayList<Integer>();
		if (pTermTexts.size() <= pCap)
		{
			for (int i = 0; i < pTermTexts.size(); i++) out.add(Integer.valueOf(i));
			return out;
		}
		final java.util.Set<String> wanted = new java.util.HashSet<String>();
		for (final String text : pColumnTexts) wanted.addAll(GlossaryLlm.words(text));
		final int[] score = new int[pTermTexts.size()];
		final List<Integer> order = new ArrayList<Integer>();
		for (int i = 0; i < score.length; i++)
		{
			for (final String word : GlossaryLlm.words(pTermTexts.get(i)))
			{
				if (wanted.contains(word)) score[i]++;
			}
			order.add(Integer.valueOf(i));
		}
		java.util.Collections.sort(order, new java.util.Comparator<Integer>()
		{
			@Override
			public int compare(final Integer a, final Integer b)
			{
				return score[a.intValue()] != score[b.intValue()] ? score[b.intValue()] - score[a.intValue()] : a.intValue() - b.intValue();
			}
		});
		out.addAll(order.subList(0, pCap));
		java.util.Collections.sort(out);
		return out;
	}

	/** Lower-case words of at least 3 letters or digits, split at anything else and at camelCase. */
	static java.util.Set<String> words(final String pText)
	{
		final java.util.Set<String> out = new java.util.HashSet<String>();
		if (pText == null) return out;
		for (final String w : pText.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase(Locale.ENGLISH).split("[^a-z0-9]+"))
		{
			if (w.length() >= 3) out.add(w);
		}
		return out;
	}

	private static String termText(final Adaptation pTerm)
	{
		return pTerm.getString(CatalogPaths.GlossaryTerm.CODE) + " " + LlmTagging.text(pTerm, CatalogPaths.GlossaryTerm.LABEL, 120) + " "
			+ GlossaryLlm.joined(pTerm.get(CatalogPaths.GlossaryTerm.SYNONYMS)) + " "
			+ (pTerm.getSchemaNode().getNode(CatalogPaths.GlossaryTerm.TAGS) == null ? "" : GlossaryLlm.joined(pTerm.get(CatalogPaths.GlossaryTerm.TAGS)));
	}

	private static String columnText(final Adaptation pColumn)
	{
		return LlmTagging.text(pColumn, CatalogPaths.Column.NAME, 200) + " " + LlmTagging.text(pColumn, CatalogPaths.Column.BUSINESS_NAME, 200) + " "
			+ GlossaryLlm.joined(pColumn.get(CatalogPaths.Column.TAGS));
	}

	static final String SYSTEM = "You map the columns of a data catalog to the terms of a business glossary. You never invent a term code. "
		+ "Answer with a single JSON object and nothing else." + PromptData.RULE;

	/** What one pass did. */
	public static final class Report
	{
		public String connector;
		public String provider;
		public String model;
		public boolean dryRun;
		public int minConfidence;
		public int columnsSent;
		public int calls;
		public int suggested;
		public int keptRejected;
		public int rejectedEntries;
		/** Audit D3-10 (1.4.2): terms in the glossary, most terms sent in one call, terms sent in no call (0 unless the glossary is over the cap). */
		public int termsInGlossary;
		public int termsPerCall;
		public int termsNotSent;
		/** column id, column name, term, confidence, reason */
		public final List<String[]> proposals = new ArrayList<String[]>();
		public final List<String> errors = new ArrayList<String>();

		public ObjectNode toJson()
		{
			final ObjectNode out = GlossaryMatching.MAPPER.createObjectNode();
			out.put("pass", "llm");
			out.put("connector", this.connector);
			out.put("provider", this.provider);
			out.put("model", this.model);
			out.put("dryRun", this.dryRun);
			out.put("minConfidence", this.minConfidence);
			out.put("columnsSent", this.columnsSent);
			out.put("calls", this.calls);
			out.put("suggested", this.suggested);
			out.put("keptRejected", this.keptRejected);
			out.put("rejectedEntries", this.rejectedEntries);
			out.put("termsInGlossary", this.termsInGlossary);
			out.put("termsPerCall", this.termsPerCall);
			out.put("termsNotSent", this.termsNotSent);
			final ArrayNode items = out.putArray("proposals");
			for (final String[] p : this.proposals)
			{
				final ObjectNode item = items.addObject();
				item.put("column", p[0]);
				item.put("columnName", p[1]);
				item.put("term", p[2]);
				item.put("confidence", Integer.parseInt(p[3]));
				item.put("reason", p[4]);
			}
			final ArrayNode errors = out.putArray("errors");
			for (final String e : this.errors)
			{
				errors.add(e);
			}
			return out;
		}
	}

	/**
	 * @param pAllColumns also the columns that already have a term (the answer is reported, never written
	 *        on them)
	 */
	public static Report run(final Repository pRepository, final Session pSession, final String pAssetId, final String pConnector, final boolean pDryRun,
		final boolean pAllColumns)
	{
		final LlmTagging.Settings settings = LlmTagging.settings(pRepository);
		final Report report = new Report();
		report.connector = pConnector;
		report.dryRun = pDryRun;
		report.minConfidence = settings.minConfidence;
		final Adaptation catalog = CatalogInstaller.dataset(pRepository);
		if (catalog == null)
		{
			report.errors.add("dataset " + CatalogPaths.DATASET + " not found");
			return report;
		}
		if (!GlossaryMatching.available(catalog))
		{
			report.errors.add("the deployed model has no TermSuggestion table: restart EBX after installing the module");
			return report;
		}
		final Adaptation asset = pAssetId == null ? null : catalog.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pAssetId));
		if (asset == null)
		{
			report.errors.add("asset " + pAssetId + " not found");
			return report;
		}
		final Map<String, Adaptation> terms = new LinkedHashMap<String, Adaptation>();
		for (final Adaptation term : Tagging.rows(catalog.getTable(CatalogPaths.GLOSSARY_TERM).createRequest()))
		{
			if (!"DEPRECATED".equals(term.getString(CatalogPaths.GlossaryTerm.STATUS)))
			{
				terms.put(term.getString(CatalogPaths.GlossaryTerm.CODE).toUpperCase(Locale.ENGLISH), term);
			}
		}
		if (terms.isEmpty())
		{
			report.errors.add("the glossary has no term to propose");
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
		report.connector = provider.connector;
		report.provider = provider.name;
		report.model = provider.model;
		final Map<String, List<String>> values = LlmTagging.assetColumns(pRepository, pAssetId);
		final List<Adaptation> eligible = new ArrayList<Adaptation>();
		for (final String columnId : values.keySet())
		{
			final Adaptation column = catalog.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(columnId));
			final String status = column == null ? null : column.getString(CatalogPaths.Column.STATUS);
			if (column != null && (status == null || "ACTIVE".equals(status)) && !"BOOLEAN".equalsIgnoreCase(column.getString(CatalogPaths.Column.DATA_TYPE))
				&& (pAllColumns || column.getString(CatalogPaths.Column.GLOSSARY_TERM) == null))
			{
				eligible.add(column);
			}
		}
		final String evidencePrefix = "Language model " + provider.connector + " (" + provider.model + "): ";
		final Map<String, GlossaryMatching.Candidate> found = new LinkedHashMap<String, GlossaryMatching.Candidate>();
		final int calls = (eligible.size() + settings.batchSize - 1) / settings.batchSize;
		// audit D3-10: a glossary above the cap is narrowed per call; at or under it every call carries the whole glossary, as before
		final int cap = GlossaryLlm.maxTerms();
		final List<Adaptation> allTerms = new ArrayList<Adaptation>(terms.values());
		final List<String> termTexts = new ArrayList<String>();
		if (allTerms.size() > cap)
		{
			for (final Adaptation term : allTerms) termTexts.add(GlossaryLlm.termText(term));
		}
		final java.util.Set<Integer> everSent = new java.util.HashSet<Integer>();
		report.termsInGlossary = allTerms.size();
		for (int from = 0; from < eligible.size(); from += settings.batchSize)
		{
			// audit D-24: progress of the background job, and its stop when cancelled (outside the catch below)
			CatalogJobs.step(from / settings.batchSize, calls);
			final List<Adaptation> chunk = eligible.subList(from, Math.min(eligible.size(), from + settings.batchSize));
			report.columnsSent += chunk.size();
			try
			{
				final List<Adaptation> sent = new ArrayList<Adaptation>();
				if (allTerms.size() > cap)
				{
					final List<String> columnTexts = new ArrayList<String>();
					for (final Adaptation column : chunk) columnTexts.add(GlossaryLlm.columnText(column));
					for (final Integer i : GlossaryLlm.pick(termTexts, columnTexts, cap))
					{
						sent.add(allTerms.get(i.intValue()));
						everSent.add(i);
					}
				}
				else
				{
					sent.addAll(allTerms);
					for (int i = 0; i < allTerms.size(); i++) everSent.add(Integer.valueOf(i));
				}
				report.termsPerCall = Math.max(report.termsPerCall, sent.size());
				final String answer = provider.ask(GlossaryLlm.SYSTEM, GlossaryLlm.prompt(asset, chunk, values, sent, provider.language, settings.values));
				report.calls++;
				GlossaryLlm.parse(answer, chunk, terms, settings.minConfidence, evidencePrefix, report, found);
			}
			catch (final Exception ex)
			{
				report.errors.add(String.valueOf(ex.getMessage()));
			}
		}
		CatalogJobs.step(calls, calls);
		report.termsNotSent = calls == 0 ? 0 : allTerms.size() - everSent.size();
		if (pDryRun || found.isEmpty())
		{
			return report;
		}
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, catalog.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				int written = 0;
				for (final Map.Entry<String, GlossaryMatching.Candidate> entry : found.entrySet())
				{
					final Adaptation column = catalog.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(entry.getKey()));
					if (column == null || !GlossaryMatching.eligible(column))
					{
						continue;
					}
					final List<GlossaryMatching.Candidate> one = new ArrayList<GlossaryMatching.Candidate>();
					one.add(entry.getValue());
					final int[] counts = GlossaryMatching.write(pContext, catalog, entry.getKey(), one, GlossaryMatching.previous(catalog, entry.getKey()));
					report.suggested += counts[0];
					report.keptRejected += counts[1];
					written += counts[0];
				}
				if (written > 0)
				{
					// the model read this asset: its steward reviews the answers with the tags
					TagReviews.ensureReview(pContext, catalog, asset);
				}
			}
		});
		if (result.hasFailed())
		{
			report.suggested = 0;
			report.errors.add("writing the suggestions failed: " + result.getExceptionFullMessage(Locale.ENGLISH));
		}
		return report;
	}

	static String prompt(final Adaptation pAsset, final List<Adaptation> pColumns, final Map<String, List<String>> pValues, final Iterable<Adaptation> pTerms,
		final String pLanguage, final String pValuesMode)
	{
		final StringBuilder sb = new StringBuilder();
		PromptData.open(sb);
		sb.append("Glossary terms (code | label | synonyms | tags: definition):\n");
		for (final Adaptation term : pTerms)
		{
			sb.append("- ").append(PromptData.clean(term.getString(CatalogPaths.GlossaryTerm.CODE))).append(" | ").append(LlmTagging.text(term, CatalogPaths.GlossaryTerm.LABEL, 120));
			sb.append(" | ").append(PromptData.clean(GlossaryLlm.joined(term.get(CatalogPaths.GlossaryTerm.SYNONYMS))));
			sb.append(" | ").append(term.getSchemaNode().getNode(CatalogPaths.GlossaryTerm.TAGS) == null ? "" : PromptData.clean(GlossaryLlm.joined(term.get(CatalogPaths.GlossaryTerm.TAGS))));
			final String definition = LlmTagging.text(term, CatalogPaths.GlossaryTerm.DEFINITION, 300);
			if (!definition.isEmpty())
			{
				sb.append(": ").append(definition);
			}
			sb.append('\n');
		}
		LlmTagging.appendTableContext(sb, pAsset);
		sb.append("\n\nColumns:\n");
		for (final Adaptation column : pColumns)
		{
			sb.append("- name: ").append(LlmTagging.text(column, CatalogPaths.Column.NAME, 200));
			final String type = LlmTagging.text(column, CatalogPaths.Column.DATA_TYPE, 40);
			if (!type.isEmpty())
			{
				sb.append("; type: ").append(type);
			}
			final String business = LlmTagging.text(column, CatalogPaths.Column.BUSINESS_NAME, 200);
			if (!business.isEmpty())
			{
				sb.append("; business name: ").append(business);
			}
			final String description = LlmTagging.text(column, CatalogPaths.Column.DESCRIPTION, 300);
			if (!description.isEmpty())
			{
				sb.append("; description: ").append(description);
			}
			final String tags = GlossaryLlm.joined(column.get(CatalogPaths.Column.TAGS));
			if (!tags.isEmpty())
			{
				sb.append("; tags: ").append(PromptData.clean(tags));
			}
			final List<String> values = pValues.get(column.getOccurrencePrimaryKey().format());
			if (values != null && !values.isEmpty())
			{
				sb.append("; sample values").append("raw".equals(pValuesMode) ? "" : " (masked, * hides characters)").append(": ");
				for (int i = 0; i < values.size(); i++)
				{
					sb.append(i == 0 ? "" : ", ").append('"').append(PromptData.clean(values.get(i).replace("\"", "'"))).append('"');
				}
			}
			sb.append('\n');
		}
		PromptData.close(sb);
		sb.append("For each column, give the ONE glossary term whose concept the column holds, with a confidence from 0 to 100 and one short sentence of reason, ")
			.append("or an empty term when none fits: do not map on a vague resemblance, and use only the term codes listed above. ")
			.append("Read every column in the context of its table: the NAME of a COUNTRY table is the name of a country, not a customer. ")
			.append("A column that holds the identifier or a foreign key of an entity (CUSTOMER_ID in an ORDERS table) maps to that entity's term only when ")
			.append("no more specific term (an identifier term) exists; say it in the reason. A tag listed on a term and on a column is strong evidence.");
		if (pLanguage != null && !pLanguage.isEmpty())
		{
			sb.append(" Write the reasons in ").append(pLanguage).append('.');
		}
		sb.append("\nAnswer as JSON: {\"columns\": [{\"name\": \"<column name exactly as given>\", \"term\": \"<term code or empty>\", \"confidence\": <0-100>, \"reason\": \"<one sentence>\"}]}");
		return sb.toString();
	}

	static void parse(final String pAnswer, final List<Adaptation> pColumns, final Map<String, Adaptation> pTerms, final int pMinConfidence,
		final String pEvidencePrefix, final Report pReport, final Map<String, GlossaryMatching.Candidate> pFound)
	{
		final JsonNode root = LlmTagging.jsonOf(pAnswer);
		final JsonNode columns = root == null ? null : root.get("columns");
		if (columns == null || !columns.isArray())
		{
			final String text = pAnswer == null ? "" : pAnswer.trim();
			throw new IllegalStateException("the model did not answer with the expected JSON: " + (text.length() > 200 ? text.substring(0, 200) + "..." : text));
		}
		final Map<String, Adaptation> byName = new HashMap<String, Adaptation>();
		for (final Adaptation column : pColumns)
		{
			byName.put(LlmTagging.text(column, CatalogPaths.Column.NAME, 1000).toLowerCase(Locale.ENGLISH), column);
		}
		for (final JsonNode answer : columns)
		{
			final String name = answer.path("name").asText("").trim();
			final Adaptation column = byName.get(name.toLowerCase(Locale.ENGLISH));
			final String code = answer.path("term").asText("").trim().toUpperCase(Locale.ENGLISH);
			if (column == null)
			{
				pReport.rejectedEntries++;
				continue;
			}
			if (code.isEmpty())
			{
				continue; // no term fits: a valid answer
			}
			final Adaptation term = pTerms.get(code);
			final int confidence = LlmTagging.confidence(answer.get("confidence"));
			if (term == null || confidence < pMinConfidence)
			{
				pReport.rejectedEntries++;
				continue;
			}
			String reason = answer.path("reason").asText("").trim();
			if (reason.length() > 500)
			{
				reason = reason.substring(0, 500);
			}
			final String columnId = column.getOccurrencePrimaryKey().format();
			final String termCode = term.getString(CatalogPaths.GlossaryTerm.CODE);
			final GlossaryMatching.Candidate previous = pFound.get(columnId);
			if (previous == null || previous.confidence < confidence)
			{
				pFound.put(columnId, new GlossaryMatching.Candidate(termCode, "LLM", confidence, pEvidencePrefix + (reason.isEmpty() ? "no reason given" : reason)));
			}
			pReport.proposals.add(new String[] { columnId, name, termCode, String.valueOf(confidence), reason });
		}
	}

	static String joined(final Object pList)
	{
		final StringBuilder sb = new StringBuilder();
		for (final String s : GlossaryMatching.strings(pList))
		{
			sb.append(sb.length() == 0 ? "" : ", ").append(s);
		}
		return sb.toString();
	}
}
