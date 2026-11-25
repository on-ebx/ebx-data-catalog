package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * What follows the link between a column and its glossary term:
 * <ul>
 * <li>the tags the term carries ({@code GlossaryTerm.tags}) are applied to the column through a
 * {@code TagSuggestion} of origin {@code TERM}, status {@code APPLIED}, so {@link Tagging#unapply} takes them
 * back when the column leaves the term, unless another accepted suggestion (or a hand-set tag) keeps
 * them; a pending suggestion of the same tag is accepted on the way;</li>
 * <li>the {@code ProductField}s published from the column follow its term while theirs is empty or equal to
 * the previous one: a term a person chose on the field stays;</li>
 * <li>the column's pending term suggestions are settled: the linked term's becomes ACCEPTED, the others
 * SUPERSEDED.</li>
 * </ul>
 */
public final class GlossaryLinks
{
	private GlossaryLinks()
	{
	}

	static final String ORIGIN = "TERM";

	/** The column's term went from {@code pBefore} to {@code pAfter} (either may be null). */
	public static void termChanged(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final String pBefore, final String pAfter)
		throws OperationException
	{
		final List<String> oldTags = GlossaryLinks.tagsOf(pDataset, pBefore);
		final List<String> newTags = GlossaryLinks.tagsOf(pDataset, pAfter);
		final List<String> removed = new ArrayList<String>(oldTags);
		removed.removeAll(newTags);
		GlossaryLinks.removeTags(pContext, pDataset, pColumn, removed);
		GlossaryLinks.applyTags(pContext, pDataset, pColumn, pAfter, newTags);
		GlossaryLinks.followProductFields(pContext, pDataset, pColumn.getOccurrencePrimaryKey().format(), pBefore, pAfter);
		if (pAfter != null && GlossaryMatching.available(pDataset))
		{
			GlossaryLinks.settleSuggestions(pContext, pDataset, pColumn.getOccurrencePrimaryKey().format(), pAfter);
		}
	}

	/** The tags of a term changed: the columns linked to it get the added ones and lose the removed ones. */
	public static void termTagsChanged(final ProcedureContext pContext, final Adaptation pDataset, final String pTerm, final List<String> pAdded, final List<String> pRemoved)
		throws OperationException
	{
		final Request request = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		request.setXPathFilter("./glossaryTerm='" + pTerm.replace("'", "''") + "'");
		for (final Adaptation column : Tagging.rows(request))
		{
			GlossaryLinks.removeTags(pContext, pDataset, column, pRemoved);
			GlossaryLinks.applyTags(pContext, pDataset, column, pTerm, pAdded);
		}
	}

	/** The tag codes a term carries; empty for no term, an unknown one, or a model without the field. */
	static List<String> tagsOf(final Adaptation pDataset, final String pTerm)
	{
		if (pTerm == null)
		{
			return new ArrayList<String>();
		}
		final AdaptationTable terms = pDataset.getTable(CatalogPaths.GLOSSARY_TERM);
		if (terms.getTableOccurrenceRootNode().getNode(CatalogPaths.GlossaryTerm.TAGS) == null)
		{
			return new ArrayList<String>();
		}
		final Adaptation term = terms.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pTerm));
		return term == null ? new ArrayList<String>() : GlossaryMatching.strings(term.get(CatalogPaths.GlossaryTerm.TAGS));
	}

	static void applyTags(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final String pTerm, final List<String> pTags)
		throws OperationException
	{
		if (pTags.isEmpty())
		{
			return;
		}
		final String key = pColumn.getOccurrencePrimaryKey().format();
		final String evidence = "Carried by the glossary term " + GlossaryMatching.labelOf(pDataset, pTerm) + " (" + pTerm + ")";
		for (final String code : pTags)
		{
			final Adaptation tag = pDataset.getTable(CatalogPaths.TAG).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(code));
			final Adaptation column = pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(pColumn.getOccurrencePrimaryKey());
			if (tag == null || column == null)
			{
				continue;
			}
			if (Tagging.hasTag(column, code) && !Tagging.stillApplied(pDataset, column, code))
			{
				continue; // set by hand: not the term's to manage
			}
			// audit D-07: one suggestion per column and tag (primary key). None: the term's own, applied. A pending one of
			// another origin: the term settles it. A rejected one: the term carries the tag all the same (as it did when the
			// two were separate rows), the row becomes the term's. An accepted or applied one already carries the tag.
			final Adaptation existing = CatalogRecords.tagSuggestion(pDataset, key, code);
			final String status = existing == null ? null : existing.getString(CatalogPaths.TagSuggestion.STATUS);
			if (existing == null || "REJECTED".equals(status))
			{
				final AdaptationTable suggestions = pDataset.getTable(CatalogPaths.TAG_SUGGESTION);
				final ValueContextForUpdate row = existing == null ? pContext.getContextForNewOccurrence(suggestions) : pContext.getContext(existing.getAdaptationName());
				if (existing == null)
				{
					row.setValue(key, CatalogPaths.TagSuggestion.COLUMN);
					row.setValue(code, CatalogPaths.TagSuggestion.TAG);
				}
				row.setValue(GlossaryLinks.ORIGIN, CatalogPaths.TagSuggestion.ORIGIN);
				row.setValue(Integer.valueOf(100), CatalogPaths.TagSuggestion.CONFIDENCE);
				row.setValue(existing == null ? evidence : evidence + " (it had been rejected as a suggestion of origin "
					+ existing.getString(CatalogPaths.TagSuggestion.ORIGIN) + ")", CatalogPaths.TagSuggestion.EVIDENCE);
				row.setValue("APPLIED", CatalogPaths.TagSuggestion.STATUS);
				row.setValue(new Date(), CatalogPaths.TagSuggestion.SUGGESTED_AT);
				row.setValue("catalog", CatalogPaths.TagSuggestion.DECIDED_BY);
				row.setValue(new Date(), CatalogPaths.TagSuggestion.DECIDED_AT);
				if (existing == null)
				{
					pContext.doCreateOccurrence(row, suggestions);
				}
				else
				{
					row.setValue(null, CatalogPaths.TagSuggestion.DECISION_COMMENT);
					pContext.doModifyContent(existing, row);
				}
			}
			else if ("PENDING".equals(status))
			{
				// the term settles a suggestion of the same tag that was waiting for a steward
				final ValueContextForUpdate update = pContext.getContext(existing.getAdaptationName());
				update.setValue("ACCEPTED", CatalogPaths.TagSuggestion.STATUS);
				update.setValue(evidence + ": confirmed when the column was linked to the term.", CatalogPaths.TagSuggestion.DECISION_COMMENT);
				pContext.doModifyContent(existing, update);
			}
			Tagging.apply(pContext, pDataset, column, tag);
		}
	}

	static void removeTags(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final List<String> pTags)
		throws OperationException
	{
		final String key = pColumn.getOccurrencePrimaryKey().format();
		for (final String code : pTags)
		{
			final List<Adaptation> rows = GlossaryLinks.termRows(pDataset, key, code);
			if (rows.isEmpty())
			{
				continue; // the term never put it there
			}
			for (final Adaptation row : rows)
			{
				pContext.doDelete(row.getAdaptationName(), false);
			}
			final Adaptation tag = pDataset.getTable(CatalogPaths.TAG).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(code));
			if (tag != null)
			{
				Tagging.unapply(pContext, pDataset, pColumn, tag);
			}
		}
	}

	/** The TERM-origin suggestion of one tag on one column, as a list of zero or one (read by primary key, audit D-07). */
	static List<Adaptation> termRows(final Adaptation pDataset, final String pColumnKey, final String pTag)
	{
		final List<Adaptation> out = new java.util.ArrayList<Adaptation>(1);
		final Adaptation s = CatalogRecords.tagSuggestion(pDataset, pColumnKey, pTag);
		if (s != null && GlossaryLinks.ORIGIN.equals(s.getString(CatalogPaths.TagSuggestion.ORIGIN))) out.add(s);
		return out;
	}

	/** Product fields published from the column take its new term while theirs is empty or was the old one. */
	static void followProductFields(final ProcedureContext pContext, final Adaptation pDataset, final String pColumnKey, final String pBefore, final String pAfter)
		throws OperationException
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.PRODUCT_FIELD) == null
			|| pDataset.getTable(CatalogPaths.PRODUCT_FIELD).getTableOccurrenceRootNode().getNode(CatalogPaths.ProductField.GLOSSARY_TERM) == null)
		{
			return;
		}
		final Request request = pDataset.getTable(CatalogPaths.PRODUCT_FIELD).createRequest();
		request.setXPathFilter("./sourceColumn='" + pColumnKey.replace("'", "''") + "'");
		for (final Adaptation field : Tagging.rows(request))
		{
			final String current = field.getString(CatalogPaths.ProductField.GLOSSARY_TERM);
			if (current != null && !current.equals(pBefore) || GlossaryLinks.same(current, pAfter))
			{
				continue;
			}
			final ValueContextForUpdate update = pContext.getContext(field.getAdaptationName());
			update.setValue(pAfter, CatalogPaths.ProductField.GLOSSARY_TERM);
			pContext.doModifyContent(field, update);
		}
	}

	/** The column now has a term: its pending suggestion for that term is accepted, the others are superseded. */
	static void settleSuggestions(final ProcedureContext pContext, final Adaptation pDataset, final String pColumnKey, final String pTerm) throws OperationException
	{
		final Request request = pDataset.getTable(CatalogPaths.TERM_SUGGESTION).createRequest();
		request.setXPathFilter("./column='" + pColumnKey.replace("'", "''") + "' and ./status='PENDING'");
		for (final Adaptation s : Tagging.rows(request))
		{
			final boolean chosen = pTerm.equals(s.getString(CatalogPaths.TermSuggestion.TERM));
			final ValueContextForUpdate update = pContext.getContext(s.getAdaptationName());
			update.setValue(chosen ? "ACCEPTED" : "SUPERSEDED", CatalogPaths.TermSuggestion.STATUS);
			update.setValue(chosen ? "The column was linked to this term." : "The column was linked to " + GlossaryMatching.labelOf(pDataset, pTerm) + " (" + pTerm + ").",
				CatalogPaths.TermSuggestion.DECISION_COMMENT);
			pContext.doModifyContent(s, update);
		}
	}

	static boolean same(final String pA, final String pB)
	{
		return pA == null ? pB == null : pA.equals(pB);
	}
}
