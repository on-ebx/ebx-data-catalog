package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Suggests the glossary term of a column, the way {@link Tagging} suggests tags, and writes the
 * answers as {@code TermSuggestion} rows that a person decides (a term is never linked automatically):
 * <ul>
 * <li>NAME: the column name (its last segment) or its business name is the term's label or one of its
 * synonyms, on whole words (65 for the label, 60 for a synonym, 70 when the business name says it). The
 * label followed by one identifier word ({@code CUSTOMER_ID}, {@code CURRENCY_CODE}) is weaker (50): the
 * column names the concept by its key. Only after the label: a synonym is often a word with other meanings
 * ({@code ACCOUNT_CODE} is not the key of a customer);</li>
 * <li>TAG: the column carries (75) or has pending (55) a tag the term carries ({@code GlossaryTerm.tags}).
 * A tag several terms carry (PERSON_NAME for first name, last name, contact name) only supports a name
 * match: alone it would propose every sibling on every name column;</li>
 * <li>both kinds of evidence for the same term: the stronger plus 10, at most 90.</li>
 * </ul>
 * The language-model pass is {@link GlossaryLlm}. Only an active, non-boolean column without a term gets a
 * suggestion (a flag is never a business concept: {@code IsService} is not a department); DEPRECATED terms are never proposed; an open suggestion (pending or accepted) is not
 * written twice, and a rejected one comes back only when its confidence rises by
 * {@link Tagging#resuggestDelta()}.
 */
public final class GlossaryMatching
{
	private GlossaryMatching()
	{
	}

	/** A last word that makes the column the key of the concept rather than the concept's own name. */
	static final Set<String> KEY_WORDS = NameHints.set("id", "code", "key", "number", "no", "nr", "num", "ref", "identifier");

	static final ObjectMapper MAPPER = new ObjectMapper();

	/** A glossary term as the matcher reads it: plain data, no EBX type (the tests build it offline). */
	static final class Term
	{
		final String code;
		final String label;
		final List<String> synonyms;
		final List<String> tags;

		Term(final String pCode, final String pLabel, final List<String> pSynonyms, final List<String> pTags)
		{
			this.code = pCode;
			this.label = pLabel == null ? "" : pLabel;
			this.synonyms = pSynonyms == null ? new ArrayList<String>() : pSynonyms;
			this.tags = pTags == null ? new ArrayList<String>() : pTags;
		}
	}

	/** A term proposed for one column, before it is written. */
	static final class Candidate
	{
		final String term;
		final String origin;
		final int confidence;
		final String evidence;

		Candidate(final String pTerm, final String pOrigin, final int pConfidence, final String pEvidence)
		{
			this.term = pTerm;
			this.origin = pOrigin;
			this.confidence = pConfidence;
			this.evidence = pEvidence;
		}
	}

	/**
	 * The terms a column may mean, strongest first. Pure function.
	 *
	 * @param pAppliedTags the tag codes on the column
	 * @param pSuggestedTags tag code → confidence of a suggestion still waiting on the column
	 */
	static List<Candidate> candidates(final Collection<Term> pTerms, final String pColumnName, final String pBusinessName,
		final Collection<String> pAppliedTags, final Map<String, Integer> pSuggestedTags)
	{
		return GlossaryMatching.candidates(pTerms, pColumnName, pBusinessName, pAppliedTags, pSuggestedTags, null);
	}

	/** Same, for one term only when {@code pOnlyTerm} is set (the other terms still count as carriers of a shared tag). */
	static List<Candidate> candidates(final Collection<Term> pTerms, final String pColumnName, final String pBusinessName,
		final Collection<String> pAppliedTags, final Map<String, Integer> pSuggestedTags, final String pOnlyTerm)
	{
		final Map<String, Integer> carriers = new HashMap<String, Integer>();
		for (final Term term : pTerms)
		{
			for (final String tag : term.tags)
			{
				final Integer n = carriers.get(tag);
				carriers.put(tag, Integer.valueOf(n == null ? 1 : n.intValue() + 1));
			}
		}
		final String name = pColumnName == null ? "" : GlossaryMatching.phrase(NameHints.leaf(pColumnName));
		final String business = pBusinessName == null ? "" : GlossaryMatching.phrase(NameHints.words(pBusinessName));
		final List<Candidate> out = new ArrayList<Candidate>();
		for (final Term term : pTerms)
		{
			if (pOnlyTerm != null && !pOnlyTerm.equals(term.code))
			{
				continue;
			}
			Candidate byName = null;
			final List<String> phrases = new ArrayList<String>();
			phrases.add(term.label);
			phrases.addAll(term.synonyms);
			for (int i = 0; i < phrases.size(); i++)
			{
				final String raw = phrases.get(i) == null ? "" : phrases.get(i).trim();
				final String p = GlossaryMatching.phrase(NameHints.words(raw));
				if (p.isEmpty())
				{
					continue;
				}
				final String what = i == 0 ? "the term \"" + raw + "\"" : "the synonym \"" + raw + "\"";
				if (!business.isEmpty() && business.equals(p))
				{
					byName = GlossaryMatching.stronger(byName, new Candidate(term.code, "NAME", 70, "business name \"" + pBusinessName.trim() + "\" is " + what));
				}
				if (name.equals(p))
				{
					byName = GlossaryMatching.stronger(byName, new Candidate(term.code, "NAME", i == 0 ? 65 : 60, "column name is " + what));
				}
				else if (i == 0 && name.startsWith(p + " ") && GlossaryMatching.KEY_WORDS.contains(name.substring(p.length() + 1)))
				{
					byName = GlossaryMatching.stronger(byName, new Candidate(term.code, "NAME", 50,
						"column name is " + what + " followed by \"" + name.substring(p.length() + 1) + "\": it names the concept by its key"));
				}
			}
			Candidate byTag = null;
			boolean ownTag = false;
			for (final String tag : term.tags)
			{
				final int shared = carriers.get(tag).intValue();
				final boolean evidence = pAppliedTags != null && pAppliedTags.contains(tag) || pSuggestedTags != null && pSuggestedTags.containsKey(tag);
				ownTag |= evidence && shared == 1;
				final String others = shared > 1 ? " (and by " + (shared - 1) + " other term(s))" : "";
				if (pAppliedTags != null && pAppliedTags.contains(tag))
				{
					byTag = GlossaryMatching.stronger(byTag, new Candidate(term.code, "TAG", shared == 1 ? 75 : 55,
						"column carries tag " + tag + ", carried by this term" + others));
				}
				else if (pSuggestedTags != null && pSuggestedTags.containsKey(tag))
				{
					byTag = GlossaryMatching.stronger(byTag, new Candidate(term.code, "TAG", shared == 1 ? 55 : 45,
						"tag " + tag + " is suggested on the column (" + pSuggestedTags.get(tag) + "%), carried by this term" + others));
				}
			}
			if (byTag != null && byName == null && !ownTag)
			{
				byTag = null; // a shared tag alone does not tell which of its terms the column is
			}
			if (byName != null && byTag != null)
			{
				final Candidate first = byName.confidence >= byTag.confidence ? byName : byTag;
				out.add(new Candidate(term.code, first.origin, Math.min(90, first.confidence + 10), byName.evidence + "; " + byTag.evidence));
			}
			else if (byName != null || byTag != null)
			{
				out.add(byName != null ? byName : byTag);
			}
		}
		java.util.Collections.sort(out, new java.util.Comparator<Candidate>()
		{
			@Override
			public int compare(final Candidate pA, final Candidate pB)
			{
				return pB.confidence - pA.confidence;
			}
		});
		return out;
	}

	static Candidate stronger(final Candidate pA, final Candidate pB)
	{
		return pA == null || pB.confidence > pA.confidence ? pB : pA;
	}

	static String phrase(final List<String> pWords)
	{
		return NameHints.join(pWords, 0, pWords.size());
	}

	// ---- EBX side

	/** The terms that may be proposed: every term but the DEPRECATED ones. */
	@SuppressWarnings("unchecked")
	static List<Term> terms(final Adaptation pDataset)
	{
		final List<Term> out = new ArrayList<Term>();
		final boolean hasTags = pDataset.getTable(CatalogPaths.GLOSSARY_TERM).getTableOccurrenceRootNode().getNode(CatalogPaths.GlossaryTerm.TAGS) != null;
		for (final Adaptation row : Tagging.rows(pDataset.getTable(CatalogPaths.GLOSSARY_TERM).createRequest()))
		{
			if ("DEPRECATED".equals(row.getString(CatalogPaths.GlossaryTerm.STATUS)))
			{
				continue;
			}
			out.add(new Term(row.getString(CatalogPaths.GlossaryTerm.CODE), row.getString(CatalogPaths.GlossaryTerm.LABEL),
				GlossaryMatching.strings(row.get(CatalogPaths.GlossaryTerm.SYNONYMS)), hasTags ? GlossaryMatching.strings(row.get(CatalogPaths.GlossaryTerm.TAGS)) : null));
		}
		return out;
	}

	static List<String> strings(final Object pList)
	{
		final List<String> out = new ArrayList<String>();
		if (pList instanceof List)
		{
			for (final Object o : (List<?>) pList)
			{
				if (o != null && !String.valueOf(o).trim().isEmpty()) out.add(String.valueOf(o).trim());
			}
		}
		return out;
	}

	/** True when the deployed model has the TermSuggestion table (a module older than 2026-09-30 does not). */
	public static boolean available(final Adaptation pDataset)
	{
		return pDataset.getSchemaNode().getNode(CatalogPaths.TERM_SUGGESTION) != null;
	}

	/** An active, non-boolean column that has no term yet. */
	static boolean eligible(final Adaptation pColumn)
	{
		final String status = pColumn.getString(CatalogPaths.Column.STATUS);
		return (status == null || "ACTIVE".equals(status)) && pColumn.getString(CatalogPaths.Column.GLOSSARY_TERM) == null
			&& !"BOOLEAN".equalsIgnoreCase(pColumn.getString(CatalogPaths.Column.DATA_TYPE));
	}

	/** What a column went through for one term: an open suggestion, or its strongest rejection. */
	static final class Previous
	{
		boolean open;
		boolean rejected;
		int rejectedConfidence;
	}

	/** Tag code → confidence of the suggestions waiting on a column (PENDING or ACCEPTED). */
	static Map<String, Integer> waitingTags(final Adaptation pDataset, final String pColumnKey)
	{
		final Map<String, Integer> out = new HashMap<String, Integer>();
		final Request request = pDataset.getTable(CatalogPaths.TAG_SUGGESTION).createRequest();
		request.setXPathFilter("./column='" + pColumnKey.replace("'", "''") + "'");
		for (final Adaptation s : Tagging.rows(request))
		{
			GlossaryMatching.addWaiting(out, s);
		}
		return out;
	}

	static void addWaiting(final Map<String, Integer> pOut, final Adaptation pSuggestion)
	{
		final String status = pSuggestion.getString(CatalogPaths.TagSuggestion.STATUS);
		if (!"PENDING".equals(status) && !"ACCEPTED".equals(status))
		{
			return;
		}
		final Object c = pSuggestion.get(CatalogPaths.TagSuggestion.CONFIDENCE);
		final int value = c instanceof Number ? ((Number) c).intValue() : 0;
		final String tag = pSuggestion.getString(CatalogPaths.TagSuggestion.TAG);
		final Integer before = pOut.get(tag);
		if (tag != null && (before == null || before.intValue() < value)) pOut.put(tag, Integer.valueOf(value));
	}

	/** Term code → what the column already went through for that term. */
	static Map<String, Previous> previous(final Adaptation pDataset, final String pColumnKey)
	{
		final Map<String, Previous> out = new HashMap<String, Previous>();
		final Request request = pDataset.getTable(CatalogPaths.TERM_SUGGESTION).createRequest();
		request.setXPathFilter("./column='" + pColumnKey.replace("'", "''") + "'");
		for (final Adaptation s : Tagging.rows(request))
		{
			GlossaryMatching.addPrevious(out, s);
		}
		return out;
	}

	static void addPrevious(final Map<String, Previous> pOut, final Adaptation pSuggestion)
	{
		final String term = pSuggestion.getString(CatalogPaths.TermSuggestion.TERM);
		Previous p = pOut.get(term);
		if (p == null)
		{
			p = new Previous();
			pOut.put(term, p);
		}
		final String status = pSuggestion.getString(CatalogPaths.TermSuggestion.STATUS);
		if ("PENDING".equals(status) || "ACCEPTED".equals(status))
		{
			p.open = true;
		}
		else if ("REJECTED".equals(status))
		{
			final Object c = pSuggestion.get(CatalogPaths.TermSuggestion.CONFIDENCE);
			final int value = c instanceof Number ? ((Number) c).intValue() : 0;
			if (!p.rejected || value > p.rejectedConfidence)
			{
				p.rejected = true;
				p.rejectedConfidence = value;
			}
		}
	}

	/**
	 * Suggests terms for one column inside the caller's transaction (the sampling pass calls it after the
	 * tags). Returns the number of suggestions written.
	 */
	public static int suggest(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn) throws OperationException
	{
		if (!GlossaryMatching.available(pDataset))
		{
			return 0;
		}
		final Adaptation column = pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(pColumn.getOccurrencePrimaryKey());
		if (column == null || !GlossaryMatching.eligible(column))
		{
			return 0;
		}
		final List<Term> terms = GlossaryMatching.terms(pDataset);
		if (terms.isEmpty())
		{
			return 0;
		}
		final String key = column.getOccurrencePrimaryKey().format();
		final List<Candidate> found = GlossaryMatching.candidates(terms, column.getString(CatalogPaths.Column.NAME), column.getString(CatalogPaths.Column.BUSINESS_NAME),
			GlossaryMatching.strings(column.get(CatalogPaths.Column.TAGS)), GlossaryMatching.waitingTags(pDataset, key));
		final int written = GlossaryMatching.write(pContext, pDataset, key, found, GlossaryMatching.previous(pDataset, key))[0];
		if (written > 0)
		{
			// a sampled column goes through its asset's review, with its tags (a catalog-wide sweep does not: see GlossaryReviews)
			TagReviews.ensureReview(pContext, pDataset, TagReviews.assetOfColumn(pDataset, key));
		}
		return written;
	}

	/**
	 * Writes the candidates of one column as PENDING suggestions, skipping an open one and a rejection the
	 * confidence does not clearly beat. {@code pPrevious} is updated with what was written. Returns
	 * {written, kept rejected}.
	 */
	static int[] write(final ProcedureContext pContext, final Adaptation pDataset, final String pColumnKey, final List<Candidate> pCandidates,
		final Map<String, Previous> pPrevious) throws OperationException
	{
		int written = 0, keptRejected = 0;
		final AdaptationTable table = pDataset.getTable(CatalogPaths.TERM_SUGGESTION);
		for (final Candidate c : pCandidates)
		{
			Previous p = pPrevious.get(c.term);
			if (p == null)
			{
				p = new Previous();
				pPrevious.put(c.term, p);
			}
			if (p.open)
			{
				continue;
			}
			if (p.rejected && c.confidence < p.rejectedConfidence + Tagging.resuggestDelta())
			{
				keptRejected++;
				continue;
			}
			String evidence = (p.rejected ? "Suggested again: rejected before at " + p.rejectedConfidence + "% confidence, now " + c.confidence + "%. " : "") + c.evidence;
			if (evidence.length() > 2000)
			{
				evidence = evidence.substring(0, 1999);
			}
			final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
			row.setValue(pColumnKey, CatalogPaths.TermSuggestion.COLUMN);
			row.setValue(c.term, CatalogPaths.TermSuggestion.TERM);
			row.setValue(c.origin, CatalogPaths.TermSuggestion.ORIGIN);
			row.setValue(Integer.valueOf(c.confidence), CatalogPaths.TermSuggestion.CONFIDENCE);
			row.setValue(evidence, CatalogPaths.TermSuggestion.EVIDENCE);
			row.setValue("PENDING", CatalogPaths.TermSuggestion.STATUS);
			row.setValue(new Date(), CatalogPaths.TermSuggestion.SUGGESTED_AT);
			pContext.doCreateOccurrence(row, table);
			p.open = true;
			written++;
		}
		return new int[] { written, keptRejected };
	}

	/** What a sweep did. */
	public static final class Report
	{
		public int columnsRead;
		public int columnsWithCandidates;
		public int suggested;
		public int keptRejected;
		public boolean dryRun;
		public final List<String[]> proposals = new ArrayList<String[]>();
		public final List<String> errors = new ArrayList<String>();

		public ObjectNode toJson()
		{
			final ObjectNode out = GlossaryMatching.MAPPER.createObjectNode();
			out.put("pass", "rules");
			out.put("dryRun", this.dryRun);
			out.put("columnsRead", this.columnsRead);
			out.put("columnsWithCandidates", this.columnsWithCandidates);
			out.put("suggested", this.suggested);
			out.put("keptRejected", this.keptRejected);
			final ArrayNode items = out.putArray("proposals");
			for (final String[] p : this.proposals)
			{
				final ObjectNode item = items.addObject();
				item.put("column", p[0]);
				item.put("columnName", p[1]);
				item.put("term", p[2]);
				item.put("origin", p[3]);
				item.put("confidence", Integer.parseInt(p[4]));
				item.put("evidence", p[5]);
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
	 * Every active column without a term (of one asset, or of the whole catalog when {@code pAssetId} is
	 * null), in one transaction of the caller's session. {@code pOnlyTerm} keeps the candidates of one
	 * term (the sweep a term's creation or edit runs); null = every term.
	 */
	public static Report sweep(final Repository pRepository, final Session pSession, final String pAssetId, final String pOnlyTerm, final boolean pDryRun)
	{
		final Report report = new Report();
		report.dryRun = pDryRun;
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
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, catalog.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				GlossaryMatching.sweep(pContext, catalog, pAssetId, pOnlyTerm, report);
			}
		});
		if (result.hasFailed())
		{
			report.suggested = 0;
			report.errors.add("writing the suggestions failed: " + result.getExceptionFullMessage(Locale.ENGLISH));
		}
		return report;
	}

	/** The sweep inside the caller's transaction; every table read once. */
	public static void sweep(final ProcedureContext pContext, final Adaptation pDataset, final String pAssetId, final String pOnlyTerm, final Report pReport)
		throws OperationException
	{
		if (!GlossaryMatching.available(pDataset))
		{
			return;
		}
		final List<Term> terms = GlossaryMatching.terms(pDataset);
		if (terms.isEmpty())
		{
			return;
		}
		final Map<String, Map<String, Integer>> waiting = new HashMap<String, Map<String, Integer>>();
		for (final Adaptation s : Tagging.rows(pDataset.getTable(CatalogPaths.TAG_SUGGESTION).createRequest()))
		{
			final String column = s.getString(CatalogPaths.TagSuggestion.COLUMN);
			Map<String, Integer> forColumn = waiting.get(column);
			if (forColumn == null)
			{
				forColumn = new HashMap<String, Integer>();
				waiting.put(column, forColumn);
			}
			GlossaryMatching.addWaiting(forColumn, s);
		}
		final Map<String, Map<String, Previous>> previous = new HashMap<String, Map<String, Previous>>();
		for (final Adaptation s : Tagging.rows(pDataset.getTable(CatalogPaths.TERM_SUGGESTION).createRequest()))
		{
			final String column = s.getString(CatalogPaths.TermSuggestion.COLUMN);
			Map<String, Previous> forColumn = previous.get(column);
			if (forColumn == null)
			{
				forColumn = new HashMap<String, Previous>();
				previous.put(column, forColumn);
			}
			GlossaryMatching.addPrevious(forColumn, s);
		}
		final Request request = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		request.setXPathFilter("osd:is-null(./glossaryTerm)" + (pAssetId == null ? "" : " and ./asset='" + pAssetId.replace("'", "''") + "'"));
		for (final Adaptation column : Tagging.rows(request))
		{
			if (!GlossaryMatching.eligible(column))
			{
				continue;
			}
			pReport.columnsRead++;
			final String key = column.getOccurrencePrimaryKey().format();
			final List<Candidate> found = GlossaryMatching.candidates(terms, column.getString(CatalogPaths.Column.NAME),
				column.getString(CatalogPaths.Column.BUSINESS_NAME), GlossaryMatching.strings(column.get(CatalogPaths.Column.TAGS)), waiting.get(key), pOnlyTerm);
			if (found.isEmpty())
			{
				continue;
			}
			pReport.columnsWithCandidates++;
			for (final Candidate c : found)
			{
				pReport.proposals.add(new String[] { key, column.getString(CatalogPaths.Column.NAME), c.term, c.origin, String.valueOf(c.confidence), c.evidence });
			}
			if (pReport.dryRun)
			{
				continue;
			}
			Map<String, Previous> forColumn = previous.get(key);
			if (forColumn == null)
			{
				forColumn = new HashMap<String, Previous>();
				previous.put(key, forColumn);
			}
			final int[] counts = GlossaryMatching.write(pContext, pDataset, key, found, forColumn);
			pReport.suggested += counts[0];
			pReport.keptRejected += counts[1];
		}
	}

	/**
	 * Re-evaluates the PENDING suggestions of origin TAG against the glossary as it is now (2026-10-01): a tag
	 * that was carried by one term when the suggestion was written may be carried by several since (terms
	 * created in one batch are swept one by one, so the first one believed it was alone). A suggestion the
	 * rules no longer make is set SUPERSEDED, with the reason; returns how many.
	 */
	public static int revisitTagSuggestions(final ProcedureContext pContext, final Adaptation pDataset) throws OperationException
	{
		if (!GlossaryMatching.available(pDataset))
		{
			return 0;
		}
		final Request request = pDataset.getTable(CatalogPaths.TERM_SUGGESTION).createRequest();
		request.setXPathFilter("./status='PENDING' and ./origin='TAG'");
		final List<Adaptation> pending = Tagging.rows(request);
		if (pending.isEmpty())
		{
			return 0;
		}
		final List<Term> terms = GlossaryMatching.terms(pDataset);
		int superseded = 0;
		for (final Adaptation s : pending)
		{
			final String key = s.getString(CatalogPaths.TermSuggestion.COLUMN);
			final Adaptation column = key == null ? null : pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(key));
			final String term = s.getString(CatalogPaths.TermSuggestion.TERM);
			boolean still = false;
			if (column != null)
			{
				for (final Candidate c : GlossaryMatching.candidates(terms, column.getString(CatalogPaths.Column.NAME), column.getString(CatalogPaths.Column.BUSINESS_NAME),
					GlossaryMatching.strings(column.get(CatalogPaths.Column.TAGS)), GlossaryMatching.waitingTags(pDataset, key), term))
				{
					still |= term.equals(c.term);
				}
			}
			if (!still)
			{
				final ValueContextForUpdate update = pContext.getContext(s.getAdaptationName());
				update.setValue("SUPERSEDED", CatalogPaths.TermSuggestion.STATUS);
				update.setValue("Withdrawn: the tag behind it is now carried by several glossary terms, so it no longer tells which term the column is.",
					CatalogPaths.TermSuggestion.DECISION_COMMENT);
				pContext.doModifyContent(s, update);
				superseded++;
			}
		}
		return superseded;
	}

	/** The label of a term, or its code when it has none. */
	static String labelOf(final Adaptation pDataset, final String pCode)
	{
		final Adaptation term = pCode == null ? null : pDataset.getTable(CatalogPaths.GLOSSARY_TERM).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pCode));
		final String label = term == null ? null : term.getString(CatalogPaths.GlossaryTerm.LABEL);
		return label == null ? String.valueOf(pCode) : label;
	}
}
