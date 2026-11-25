package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Automatic classification of a column from its sampled values and its name:
 * <ul>
 * <li>every active {@code Tag} with a {@code detectionPattern} is matched against the sampled
 * values; a match rate at or above the tag's threshold makes a {@code TagSuggestion} (origin REGEX,
 * confidence = match rate);</li>
 * <li>the column name is matched against the {@code nameHints} of the active tags, within their
 * {@code dataTypes} and {@code peopleOnly} limits: the vocabulary is data of the Tag table, not code
 * ({@link NameHints}, origin NAME, confidence 60, 50 when only the group path gave the meaning);</li>
 * <li>a column neither settled, and without any tag yet, is queued for the language model
 * ({@link LlmTagging}, origin LLM, off unless {@code -Debx.catalog.llm.connector} is set);</li>
 * <li>a tag flagged {@code autoApply} whose suggestion reaches the threshold is applied at once
 * (status APPLIED); the others wait for a steward (PENDING).</li>
 * </ul>
 * Applying a tag adds it to the column's tags, adds the PERSONAL_DATA umbrella for the
 * PERSONAL_DATA family, and raises the column's sensitivity to the tag's. Evidence never contains a
 * raw value: examples are masked.
 */
public final class Tagging
{
	private Tagging()
	{
	}

	private static final String[] SENSITIVITY_ORDER = { "PUBLIC", "INTERNAL", "CONFIDENTIAL", "RESTRICTED" };

	/** A candidate produced by the engine before it is written. */
	static final class Candidate
	{
		final Adaptation tag;
		final String origin;
		final int confidence;
		final String evidence;

		Candidate(final Adaptation pTag, final String pOrigin, final int pConfidence, final String pEvidence)
		{
			this.tag = pTag;
			this.origin = pOrigin;
			this.confidence = pConfidence;
			this.evidence = pEvidence;
		}
	}

	/** Name agreement is supporting evidence, not another measurement of the sample match rate. */
	static Candidate withNameEvidence(final Candidate candidate, final String evidence)
	{
		return new Candidate(candidate.tag, candidate.origin, candidate.confidence,
			candidate.evidence + "; supporting name heuristic (does not change score): " + evidence);
	}

	/** Keep distinct measurement scores; dictionary involvement must never inherit regex auto-apply. */
	static Candidate dictionaryCandidate(final Adaptation tag,final DictionaryMatching.Result match,final Candidate previous) {
		String supporting=previous!=null&&"REGEX".equals(previous.origin)?"; independent regex observed match rate="+previous.confidence+"% (not combined with dictionary score)":"";
		return new Candidate(tag,"DICTIONARY",match.rate,match.evidence+supporting);
	}
	/** Classifies one column; returns a one-line summary. */
	public static String classify(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final List<String> pValues)
		throws OperationException
	{
		final Map<String, Candidate> candidates = new LinkedHashMap<String, Candidate>();
		final List<Adaptation> tags = Tagging.rows(pDataset.getTable(CatalogPaths.TAG).createRequest());
		final List<String> values = new ArrayList<String>();
		for (final String v : pValues)
		{
			if (v != null && !v.trim().isEmpty()) values.add(v.trim());
		}
		// lot 19: the values are blanked right after; the on-demand pass of the review may still want them
		LlmTagging.remember(pDataset.getHome().getRepository(), pColumn, values);
		// 1. patterns on the values
		int skippedRegex=0;
		if (!values.isEmpty())
		{
			for (final Adaptation tag : tags)
			{
				if (!Boolean.TRUE.equals(tag.get(CatalogPaths.Tag.ACTIVE))) continue;
				final String pattern = tag.getString(CatalogPaths.Tag.DETECTION_PATTERN);
				if (pattern == null || pattern.trim().isEmpty()) continue;
				final BoundedRegex.Result measured;
				try
				{
					measured = BoundedRegex.match(pattern.trim(),values);
				}
				catch (final IllegalArgumentException ex)
				{
					skippedRegex++;
					continue;
				}
				final int matched=measured.matched,rate=measured.rate;
				final Object thresholdValue = tag.get(CatalogPaths.Tag.DETECTION_THRESHOLD);
				final int threshold = thresholdValue instanceof Number ? ((Number) thresholdValue).intValue() : 80;
				if (matched > 0 && rate >= Math.min(threshold, 100) / 2)
				{
					// half the threshold is enough to be worth a look; the threshold itself decides auto-apply
					candidates.put(tag.getString(CatalogPaths.Tag.CODE), new Candidate(tag, "REGEX", rate,
						rate + "% observed match rate (" + matched + "/" + values.size()
							+ " non-blank sampled values); not a probability of correctness; no sample values retained in evidence"));
				}
			}
		}
		// Explicit value dictionaries are measured evidence, never name vocabularies or auto-applied.
		int invalidDictionaries=0;
		for (final Adaptation tag : tags) {
			if (!Boolean.TRUE.equals(tag.get(CatalogPaths.Tag.ACTIVE))) continue;
			final String config=tag.getString(CatalogPaths.Tag.DICTIONARY_CONFIG);
			if(config==null||config.trim().isEmpty())continue;
			try {
				final Object thresholdValue=tag.get(CatalogPaths.Tag.DETECTION_THRESHOLD);
				final int threshold=thresholdValue instanceof Number?((Number)thresholdValue).intValue():80;
				if(threshold<0||threshold>100)throw new IllegalArgumentException();
				final DictionaryMatching.Result match=DictionaryMatching.match(config,pValues);
				if(match.matched>0&&match.rate>=threshold) {
					String code=tag.getString(CatalogPaths.Tag.CODE);
					Candidate previous=candidates.get(code);
					candidates.put(code,dictionaryCandidate(tag,match,previous));
				}
			} catch (IllegalArgumentException invalid) {invalidDictionaries++;}
		}
		final String dictionaryNote=(invalidDictionaries==0?"":"; "+invalidDictionaries+" dictionary configuration(s) skipped: invalid configuration or sample bounds")
			+(skippedRegex==0?"":"; "+skippedRegex+" regex rule(s) skipped: invalid syntax, unsupported repetition or work/input limit");
		// 2. the column name, on whole words: nameHints, dataTypes and peopleOnly of the active tags (NameHints)
		final List<NameHints.Rule> rules = Tagging.nameRules(pDataset, tags);
		for (final NameHints.Hit hit : NameHints.match(pColumn.getString(CatalogPaths.Column.NAME), pColumn.getString(CatalogPaths.Column.DATA_TYPE),
			Tagging.describesPeople(pDataset, pColumn, rules), rules))
		{
			final Adaptation tag = pDataset.getTable(CatalogPaths.TAG).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(hit.tag));
			if (tag == null || !Boolean.TRUE.equals(tag.get(CatalogPaths.Tag.ACTIVE)))
			{
				continue;
			}
			final String evidence = hit.fromGroup ? "address part under the group \"" + hit.words + "\"" : "column name has the word(s) \"" + hit.words + "\"";
			final Candidate existing = candidates.get(hit.tag);
			if (existing == null)
			{
				candidates.put(hit.tag, new Candidate(tag, "NAME", hit.fromGroup ? 50 : 60,
					"Name heuristic score, not a probability of correctness: " + evidence));
			}
			else
			{
				candidates.put(hit.tag, Tagging.withNameEvidence(existing, evidence));
			}
		}
		// Keep the same conservative reference rules in sampling and interactive metadata passes.
		final String referenceAssetId = pColumn.getString(CatalogPaths.Column.ASSET);
		final Adaptation referenceAsset = referenceAssetId == null ? null : pDataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(referenceAssetId));
		if (referenceAsset != null && RuleClassification.reference(referenceAsset.getString(CatalogPaths.Asset.QUALIFIED_NAME),
			pColumn.getString(CatalogPaths.Column.NAME), pColumn.getString(CatalogPaths.Column.DATA_TYPE)))
			for (Adaptation tag : tags)
				if (Boolean.TRUE.equals(tag.get(CatalogPaths.Tag.ACTIVE)) && "REFERENCE_DATA".equals(tag.getString(CatalogPaths.Tag.CODE)) && !candidates.containsKey("REFERENCE_DATA"))
					candidates.put("REFERENCE_DATA", new Candidate(tag, "NAME", 70, "Built-in reference vocabulary: exact field and table context. Requires review; does not establish PUBLIC sensitivity."));
		// a name suggestion the engine no longer makes (an older, looser vocabulary) leaves the review
		Tagging.withdrawStale(pContext, pDataset, pColumn, candidates.keySet());
		if (candidates.isEmpty())
		{
			// 3. nothing settled: the language model, later and outside this transaction
			final boolean queued = !Tagging.hasAnyTag(pColumn) && LlmTagging.enqueue(pDataset.getHome().getRepository(), pContext.getSession(), pColumn, values);
			return "no new suggestion" + (queued ? "; queued for the language model" : "") + dictionaryNote + Tagging.termNote(pContext, pDataset, pColumn);
		}
		// 4. write suggestions, apply the automatic ones; a rejection is remembered
		final int[] counts = Tagging.write(pContext, pDataset, pColumn, candidates.values());
		final String rejectedNote = counts[2] == 0 ? "" : ", " + counts[2] + " rejected before and not proposed again";
		return (counts[0] == 0 ? "no new suggestion" : counts[0] + " suggestion(s), " + counts[1] + " applied automatically") + rejectedNote + dictionaryNote
			+ Tagging.termNote(pContext, pDataset, pColumn);
	}

	/** 2026-09-30: the glossary term, suggested once the tags are known (the tags a term carries are evidence). */
	static String termNote(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn) throws OperationException
	{
		final int terms = GlossaryMatching.suggest(pContext, pDataset, pColumn);
		return terms == 0 ? "" : "; " + terms + " glossary term suggestion(s)";
	}

	/**
	 * Writes the candidates of one column as suggestions and applies the automatic ones (REGEX only);
	 * skips a tag the column has, an open suggestion, and a rejection the confidence does not clearly
	 * beat. Returns {suggested, applied, kept rejected}.
	 */
	static int[] write(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final Collection<Candidate> pCandidates)
		throws OperationException
	{
		int suggested = 0, applied = 0, keptRejected = 0;
		for (final Candidate c : pCandidates)
		{
			final String code = c.tag.getString(CatalogPaths.Tag.CODE);
			if (Tagging.hasTag(pColumn, code))
			{
				continue;
			}
			final Previous previous = Tagging.previous(pDataset, pColumn, code);
			if (previous.open)
			{
				continue;
			}
			if (previous.rejected != null && c.confidence < previous.rejectedConfidence + Tagging.resuggestDelta())
			{
				keptRejected++;
				continue; // rejected before, and the evidence is not clearly stronger
			}
			final Object thresholdValue = c.tag.get(CatalogPaths.Tag.DETECTION_THRESHOLD);
			final int threshold = thresholdValue instanceof Number ? ((Number) thresholdValue).intValue() : 80;
			// a tag a steward rejected once is never applied again without a steward
			final boolean auto = previous.rejected == null && Boolean.TRUE.equals(c.tag.get(CatalogPaths.Tag.AUTO_APPLY)) && "REGEX".equals(c.origin) && c.confidence >= threshold;
			String evidence = c.evidence;
			if (previous.rejected != null)
			{
				final Object when = previous.rejected.get(CatalogPaths.TagSuggestion.DECIDED_AT);
				final String who = previous.rejected.getString(CatalogPaths.TagSuggestion.DECIDED_BY);
				evidence = "Suggested again: rejected" + (when instanceof Date ? " on " + new java.text.SimpleDateFormat("yyyy-MM-dd").format((Date) when) : "")
					+ (who == null ? "" : " by " + who) + " at " + previous.rejectedConfidence + "% confidence, now " + c.confidence + "%. " + evidence;
				if (evidence.length() > 2000) evidence = evidence.substring(0, 1999);
			}
			final AdaptationTable suggestions = pDataset.getTable(CatalogPaths.TAG_SUGGESTION);
			// audit D-07: (column, tag) is the primary key, one row per tag and column whatever its history: a tag suggested
			// again after a rejection reopens that row (the rejection stays told in the evidence) instead of adding one
			final ValueContextForUpdate row = previous.rejected == null ? pContext.getContextForNewOccurrence(suggestions)
				: pContext.getContext(previous.rejected.getAdaptationName());
			if (previous.rejected == null)
			{
				row.setValue(pColumn.getOccurrencePrimaryKey().format(), CatalogPaths.TagSuggestion.COLUMN);
				row.setValue(code, CatalogPaths.TagSuggestion.TAG);
			}
			row.setValue(c.origin, CatalogPaths.TagSuggestion.ORIGIN);
			row.setValue(Integer.valueOf(c.confidence), CatalogPaths.TagSuggestion.CONFIDENCE);
			row.setValue(evidence, CatalogPaths.TagSuggestion.EVIDENCE);
			row.setValue(auto ? "APPLIED" : "PENDING", CatalogPaths.TagSuggestion.STATUS);
			row.setValue(new Date(), CatalogPaths.TagSuggestion.SUGGESTED_AT);
			if (auto)
			{
				row.setValue("catalog", CatalogPaths.TagSuggestion.DECIDED_BY);
				row.setValue(new Date(), CatalogPaths.TagSuggestion.DECIDED_AT);
			}
			if (previous.rejected == null)
			{
				pContext.doCreateOccurrence(row, suggestions);
			}
			else
			{
				Tagging.clearDecision(row);
				pContext.doModifyContent(previous.rejected, row);
			}
			suggested++;
			if (auto)
			{
				Tagging.apply(pContext, pDataset, pColumn, c.tag);
				applied++;
			}
		}
		return new int[] { suggested, applied, keptRejected };
	}

	/**
	 * The name rules of the active tags that carry name hints: the vocabulary lives in the Tag table,
	 * not in the code. None when the deployed model predates the {@code nameHints} field.
	 */
	@SuppressWarnings("unchecked")
	static List<NameHints.Rule> nameRules(final Adaptation pDataset, final List<Adaptation> pTags)
	{
		final List<NameHints.Rule> out = new ArrayList<NameHints.Rule>();
		if (pDataset.getTable(CatalogPaths.TAG).getTableOccurrenceRootNode().getNode(CatalogPaths.Tag.NAME_HINTS) == null)
		{
			return out;
		}
		for (final Adaptation tag : pTags)
		{
			if (!Boolean.TRUE.equals(tag.get(CatalogPaths.Tag.ACTIVE))) continue;
			final Object hints = tag.get(CatalogPaths.Tag.NAME_HINTS);
			if (!(hints instanceof List) || ((List<Object>) hints).isEmpty()) continue;
			final Object types = tag.get(CatalogPaths.Tag.DATA_TYPES);
			out.add(new NameHints.Rule(tag.getString(CatalogPaths.Tag.CODE), tag.getString(CatalogPaths.Tag.FAMILY), tag.getString(CatalogPaths.Tag.SENSITIVITY),
				(List<String>) hints, types instanceof List ? (List<String>) types : null, Boolean.TRUE.equals(tag.get(CatalogPaths.Tag.PEOPLE_ONLY))));
		}
		return out;
	}

	/** Whether the column's asset describes people: its name, or the names of its columns (see {@link NameHints#describesPeople}). */
	static boolean describesPeople(final Adaptation pDataset, final Adaptation pColumn, final List<NameHints.Rule> pRules)
	{
		final String assetId = pColumn.getString(CatalogPaths.Column.ASSET);
		if (assetId == null)
		{
			return false;
		}
		final Adaptation asset = pDataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(assetId));
		final Request siblings = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		siblings.setXPathFilter("./asset='" + assetId.replace("'", "''") + "'");
		final List<String> names = new ArrayList<String>();
		for (final Adaptation sibling : Tagging.rows(siblings))
		{
			names.add(sibling.getString(CatalogPaths.Column.NAME));
		}
		return NameHints.describesPeople(asset == null ? null : asset.getString(CatalogPaths.Asset.QUALIFIED_NAME), pColumn.getString(CatalogPaths.Column.NAME), names, pRules);
	}

	/**
	 * Deletes the PENDING name suggestions of the column whose tag is not among the current candidates:
	 * nobody decided on them, and the engine would not make them today. Decided suggestions (accepted,
	 * applied, rejected) are never touched.
	 */
	static int withdrawStale(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final Collection<String> pCurrentTags)
		throws OperationException
	{
		final Request request = pDataset.getTable(CatalogPaths.TAG_SUGGESTION).createRequest();
		request.setXPathFilter("./column='" + pColumn.getOccurrencePrimaryKey().format().replace("'", "''") + "' and ./status='PENDING' and ./origin='NAME'");
		int withdrawn = 0;
		for (final Adaptation s : Tagging.rows(request))
		{
			if (!pCurrentTags.contains(s.getString(CatalogPaths.TagSuggestion.TAG)))
			{
				pContext.doDelete(s.getAdaptationName(), false);
				withdrawn++;
			}
		}
		return withdrawn;
	}

	@SuppressWarnings("unchecked")
	static boolean hasAnyTag(final Adaptation pColumn)
	{
		final Object current = pColumn.get(CatalogPaths.Column.TAGS);
		return current instanceof List && !((List<Object>) current).isEmpty();
	}

	/**
	 * How much higher than its strongest rejection a suggestion's confidence must be to be proposed
	 * again ({@code -Debx.catalog.tagging.resuggestDelta}, default 20 points).
	 */
	static int resuggestDelta()
	{
		try
		{
			return Integer.parseInt(System.getProperty("ebx.catalog.tagging.resuggestDelta", "20").trim());
		}
		catch (final NumberFormatException ex)
		{
			return 20;
		}
	}

	/** What a column already went through for a tag: an open suggestion (pending, accepted, applied), or its strongest rejection. */
	static final class Previous
	{
		boolean open;
		Adaptation rejected;
		int rejectedConfidence;
	}

	/** The suggestion of the tag on the column (audit D-07: one row per column and tag, read by primary key). */
	static Previous previous(final Adaptation pDataset, final Adaptation pColumn, final String pCode)
	{
		final Previous out = new Previous();
		final Adaptation s = CatalogRecords.tagSuggestion(pDataset, pColumn.getOccurrencePrimaryKey().format(), pCode);
		if (s == null)
		{
			return out;
		}
		if ("REJECTED".equals(s.getString(CatalogPaths.TagSuggestion.STATUS)))
		{
			final Object confidence = s.get(CatalogPaths.TagSuggestion.CONFIDENCE);
			out.rejected = s;
			out.rejectedConfidence = confidence instanceof Number ? ((Number) confidence).intValue() : 0;
		}
		else
		{
			out.open = true;
		}
		return out;
	}

	/** A reopened suggestion forgets its earlier decision: who, when, for whom and why are told in its evidence. */
	static void clearDecision(final ValueContextForUpdate pRow)
	{
		pRow.setValue(null, CatalogPaths.TagSuggestion.DECIDED_BY);
		pRow.setValue(null, CatalogPaths.TagSuggestion.DECIDED_AT);
		pRow.setValue(null, CatalogPaths.TagSuggestion.DECISION_COMMENT);
		if (pRow.getNode(CatalogPaths.TagSuggestion.ON_BEHALF_OF) != null)
		{
			pRow.setValue(null, CatalogPaths.TagSuggestion.ON_BEHALF_OF);
		}
	}

	/** True when the suggestion of the tag on the column is accepted or applied (read by primary key). */
	static boolean stillApplied(final Adaptation pDataset, final Adaptation pColumn, final String pCode)
	{
		final Adaptation s = CatalogRecords.tagSuggestion(pDataset, pColumn.getOccurrencePrimaryKey().format(), pCode);
		final String status = s == null ? null : s.getString(CatalogPaths.TagSuggestion.STATUS);
		return "ACCEPTED".equals(status) || "APPLIED".equals(status);
	}

	/**
	 * Takes back what {@link #apply} did when the accepted or applied suggestion of a tag is rejected:
	 * the tag leaves the column (unless another accepted suggestion still carries it), the
	 * PERSONAL_DATA umbrella goes when no personal-data tag is left, and a sensitivity that came from
	 * this tag falls back to the highest remaining one — on the column, then on the asset. A
	 * sensitivity set higher than the tag's (by hand) is kept.
	 */
	@SuppressWarnings("unchecked")
	public static void unapply(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final Adaptation pTag) throws OperationException
	{
		final Adaptation column = pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(pColumn.getOccurrencePrimaryKey());
		final String code = pTag.getString(CatalogPaths.Tag.CODE);
		if (column == null || Tagging.stillApplied(pDataset, column, code))
		{
			return;
		}
		final List<String> tags = new ArrayList<String>();
		final Object current = column.get(CatalogPaths.Column.TAGS);
		if (current instanceof List) for (final Object t : (List<Object>) current) tags.add(String.valueOf(t));
		boolean changed = tags.remove(code);
		final AdaptationTable tagTable = pDataset.getTable(CatalogPaths.TAG);
		if ("PERSONAL_DATA".equals(pTag.getString(CatalogPaths.Tag.FAMILY)) && !"PERSONAL_DATA".equals(code) && tags.contains("PERSONAL_DATA")
			&& !Tagging.stillApplied(pDataset, column, "PERSONAL_DATA"))
		{
			boolean otherPersonal = false;
			for (final String t : tags)
			{
				if ("PERSONAL_DATA".equals(t)) continue;
				final Adaptation other = tagTable.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(t));
				if (other != null && "PERSONAL_DATA".equals(other.getString(CatalogPaths.Tag.FAMILY)))
				{
					otherPersonal = true;
					break;
				}
			}
			if (!otherPersonal)
			{
				tags.remove("PERSONAL_DATA");
				changed = true;
			}
		}
		if (!changed)
		{
			return;
		}
		String remaining = null;
		for (final String t : tags)
		{
			final Adaptation other = tagTable.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(t));
			if (other != null) remaining = Tagging.max(remaining, other.getString(CatalogPaths.Tag.SENSITIVITY));
		}
		final String before = column.getString(CatalogPaths.Column.SENSITIVITY);
		String sensitivity = before;
		if (before != null && before.equals(pTag.getString(CatalogPaths.Tag.SENSITIVITY)) && Tagging.rank(remaining) < Tagging.rank(before))
		{
			sensitivity = remaining;
		}
		final ValueContextForUpdate update = pContext.getContext(column.getAdaptationName());
		update.setValue(tags, CatalogPaths.Column.TAGS);
		update.setValue(sensitivity, CatalogPaths.Column.SENSITIVITY);
		pContext.doModifyContent(column, update);
		if (before == null || before.equals(sensitivity))
		{
			return;
		}
		// the asset carries the highest sensitivity of its columns: lower it only if it came from this column
		final Adaptation asset = pDataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(column.getString(CatalogPaths.Column.ASSET)));
		if (asset == null || !before.equals(asset.getString(CatalogPaths.Asset.SENSITIVITY)))
		{
			return;
		}
		String highest = sensitivity;
		final Request siblings = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		siblings.setXPathFilter("./asset=" + com.on.ebx.catalog.core.CatalogKeys.literal(asset.getOccurrencePrimaryKey().format()));
		for (final Adaptation sibling : Tagging.rows(siblings))
		{
			if (!sibling.getOccurrencePrimaryKey().equals(column.getOccurrencePrimaryKey()))
			{
				highest = Tagging.max(highest, sibling.getString(CatalogPaths.Column.SENSITIVITY));
			}
		}
		if (Tagging.rank(highest) < Tagging.rank(before))
		{
			final ValueContextForUpdate a = pContext.getContext(asset.getAdaptationName());
			a.setValue(highest, CatalogPaths.Asset.SENSITIVITY);
			pContext.doModifyContent(asset, a);
		}
	}

	/** Position of a sensitivity in PUBLIC < INTERNAL < CONFIDENTIAL < RESTRICTED; -1 for none. */
	static int rank(final String pSensitivity)
	{
		for (int i = 0; i < Tagging.SENSITIVITY_ORDER.length; i++)
		{
			if (Tagging.SENSITIVITY_ORDER[i].equals(pSensitivity)) return i;
		}
		return -1;
	}

	/** Adds the tag (and the PERSONAL_DATA umbrella when relevant) to the column and raises its sensitivity. */
	@SuppressWarnings("unchecked")
	public static void apply(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final Adaptation pTag) throws OperationException
	{
		final Adaptation column = pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(pColumn.getOccurrencePrimaryKey());
		final List<String> tags = new ArrayList<String>();
		final Object current = column.get(CatalogPaths.Column.TAGS);
		if (current instanceof List) for (final Object t : (List<Object>) current) tags.add(String.valueOf(t));
		final String code = pTag.getString(CatalogPaths.Tag.CODE);
		boolean changed = false;
		if (!tags.contains(code))
		{
			tags.add(code);
			changed = true;
		}
		if ("PERSONAL_DATA".equals(pTag.getString(CatalogPaths.Tag.FAMILY)) && !"PERSONAL_DATA".equals(code) && !tags.contains("PERSONAL_DATA")
			&& pDataset.getTable(CatalogPaths.TAG).lookupAdaptationByPrimaryKey(PrimaryKey.parseString("PERSONAL_DATA")) != null)
		{
			tags.add("PERSONAL_DATA");
			changed = true;
		}
		final String sensitivity = Tagging.max(column.getString(CatalogPaths.Column.SENSITIVITY), pTag.getString(CatalogPaths.Tag.SENSITIVITY));
		if (!changed && (sensitivity == null ? column.getString(CatalogPaths.Column.SENSITIVITY) == null : sensitivity.equals(column.getString(CatalogPaths.Column.SENSITIVITY))))
		{
			return;
		}
		final ValueContextForUpdate update = pContext.getContext(column.getAdaptationName());
		update.setValue(tags, CatalogPaths.Column.TAGS);
		update.setValue(sensitivity, CatalogPaths.Column.SENSITIVITY);
		pContext.doModifyContent(column, update);
		// the asset carries the highest sensitivity of its columns
		final Adaptation asset = pDataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(column.getString(CatalogPaths.Column.ASSET)));
		if (asset != null)
		{
			final String assetSensitivity = Tagging.max(asset.getString(CatalogPaths.Asset.SENSITIVITY), sensitivity);
			if (assetSensitivity != null && !assetSensitivity.equals(asset.getString(CatalogPaths.Asset.SENSITIVITY)))
			{
				final ValueContextForUpdate a = pContext.getContext(asset.getAdaptationName());
				a.setValue(assetSensitivity, CatalogPaths.Asset.SENSITIVITY);
				pContext.doModifyContent(asset, a);
			}
		}
	}

	static String max(final String pA, final String pB)
	{
		int a = -1, b = -1;
		for (int i = 0; i < Tagging.SENSITIVITY_ORDER.length; i++)
		{
			if (Tagging.SENSITIVITY_ORDER[i].equals(pA)) a = i;
			if (Tagging.SENSITIVITY_ORDER[i].equals(pB)) b = i;
		}
		final int m = Math.max(a, b);
		return m < 0 ? null : Tagging.SENSITIVITY_ORDER[m];
	}

	@SuppressWarnings("unchecked")
	static boolean hasTag(final Adaptation pColumn, final String pCode)
	{
		final Object current = pColumn.get(CatalogPaths.Column.TAGS);
		if (current instanceof List)
		{
			for (final Object t : (List<Object>) current) if (pCode.equals(String.valueOf(t))) return true;
		}
		return false;
	}

	/**
	 * "user42@example.fr" becomes "aaaa99@aaaaaaa.aa": audit D3-11. Only the SHAPE of a value leaves EBX: its length (in characters, a
	 * surrogate pair counts once) and the class of each character, never a real letter or digit, not even the first or the last
	 * (keeping one is the whole value for a short one, and a grouped number gave away six digits of ten): a lower-case letter is
	 * {@code a}, an upper-case letter {@code A}, a letter without case (CJK, Arabic...) {@code a}, a digit of any script {@code 9}, white space
	 * a single space, ASCII punctuation (the separators of the shape: {@code @ . - + _ /}...) itself, anything else {@code *}.
	 * An empty value gives an empty shape. Callers cap the length before (80 characters).
	 */
	static String mask(final String pValue)
	{
		final StringBuilder sb = new StringBuilder(pValue.length());
		for (int i = 0; i < pValue.length();)
		{
			final int c = pValue.codePointAt(i);
			i += Character.charCount(c);
			if (Character.isDigit(c))
			{
				sb.append('9');
			}
			else if (Character.isLetter(c))
			{
				sb.append(Character.isUpperCase(c) || Character.isTitleCase(c) ? 'A' : 'a');
			}
			else if (Character.isWhitespace(c) || Character.isSpaceChar(c))
			{
				sb.append(' ');
			}
			else if (c > 32 && c < 127)
			{
				sb.append((char) c);
			}
			else
			{
				sb.append('*');
			}
		}
		return sb.toString();
	}

	static List<Adaptation> rows(final Request pRequest)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final RequestResult rows = pRequest.execute();
		try
		{
			for (Adaptation r = rows.nextAdaptation(); r != null; r = rows.nextAdaptation()) out.add(r);
		}
		finally
		{
			rows.close();
		}
		return out;
	}
}
