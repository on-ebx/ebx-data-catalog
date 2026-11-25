package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Decisions on glossary term suggestions, shared by the two screens that take them:
 * <ul>
 * <li>the review of an asset ({@code TagReview}, opened by the {@code CatalogTagReview} workflow), where
 * the terms of the asset's columns sit next to its tags; the review stays open while either is pending;</li>
 * <li>the glossary review ({@code GlossaryReview}), catalog-wide, filtered by term, origin or confidence,
 * for the suggestions a term's creation or a catalog sweep produced (those open no workflow).</li>
 * </ul>
 * A column takes one term: accepting several suggestions of the same column keeps the strongest; the
 * trigger of the suggestions links the column, which supersedes its other pending suggestions.
 */
public final class GlossaryReviews
{
	private GlossaryReviews()
	{
	}

	/** The term suggestions of an asset's columns in the given statuses (all when none given), strongest first. */
	public static List<Adaptation> suggestions(final Adaptation pDataset, final Adaptation pAsset, final String... pStatuses)
	{
		if (pAsset == null || !GlossaryMatching.available(pDataset))
		{
			return Collections.emptyList();
		}
		final Set<String> columns = new HashSet<String>();
		final Request byAsset = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		byAsset.setXPathFilter("./asset='" + pAsset.getOccurrencePrimaryKey().format().replace("'", "''") + "'");
		for (final Adaptation c : Tagging.rows(byAsset))
		{
			columns.add(c.getOccurrencePrimaryKey().format());
		}
		final List<Adaptation> out = new ArrayList<Adaptation>();
		if (columns.isEmpty())
		{
			return out;
		}
		for (final Adaptation s : GlossaryReviews.rows(pDataset, GlossaryReviews.statusFilter(pStatuses)))
		{
			if (columns.contains(s.getString(CatalogPaths.TermSuggestion.COLUMN))) out.add(s);
		}
		return out;
	}

	/**
	 * Catalog-wide PENDING suggestions, strongest first, optionally of one term, one origin and from a
	 * minimum confidence.
	 */
	public static List<Adaptation> pending(final Adaptation pDataset, final String pTerm, final String pOrigin, final int pMinConfidence)
	{
		if (!GlossaryMatching.available(pDataset))
		{
			return Collections.emptyList();
		}
		final StringBuilder filter = new StringBuilder("./status='PENDING'");
		if (pTerm != null && !pTerm.isEmpty())
		{
			filter.append(" and ./term='").append(pTerm.replace("'", "''")).append('\'');
		}
		if (pOrigin != null && !pOrigin.isEmpty())
		{
			filter.append(" and ./origin='").append(pOrigin.replace("'", "''")).append('\'');
		}
		if (pMinConfidence > 0)
		{
			filter.append(" and ./confidence>=").append(pMinConfidence);
		}
		return GlossaryReviews.rows(pDataset, filter.toString());
	}

	static String statusFilter(final String... pStatuses)
	{
		final StringBuilder filter = new StringBuilder();
		if (pStatuses != null)
		{
			for (final String status : pStatuses)
			{
				filter.append(filter.length() == 0 ? "" : " or ").append("./status='").append(status).append('\'');
			}
		}
		return filter.toString();
	}

	static List<Adaptation> rows(final Adaptation pDataset, final String pFilter)
	{
		final Request request = pDataset.getTable(CatalogPaths.TERM_SUGGESTION).createRequest();
		if (pFilter != null && !pFilter.isEmpty())
		{
			request.setXPathFilter(pFilter);
		}
		final RequestSortCriteria order = new RequestSortCriteria();
		order.add(CatalogPaths.TermSuggestion.CONFIDENCE, false);
		order.add(CatalogPaths.TermSuggestion.SUGGESTED_AT, false);
		request.setSortCriteria(order);
		return Tagging.rows(request);
	}

	static int confidence(final Adaptation pSuggestion)
	{
		final Object value = pSuggestion.get(CatalogPaths.TermSuggestion.CONFIDENCE);
		return value instanceof Number ? ((Number) value).intValue() : 0;
	}

	/**
	 * Moves term suggestions to ACCEPTED or REJECTED with an optional comment. Accepting takes only
	 * PENDING rows and, per column, the strongest of those selected; rejecting takes PENDING and
	 * ACCEPTED rows (an accepted one unlinks the column). Returns {changed, unchanged, one-per-column
	 * skips}.
	 */
	public static int[] decide(final ProcedureContext pContext, final Adaptation pDataset, final List<String> pIds, final String pStatus, final String pComment)
		throws OperationException
	{
		if (!"ACCEPTED".equals(pStatus) && !"REJECTED".equals(pStatus))
		{
			throw OperationException.createError("A decision is ACCEPTED or REJECTED, not " + pStatus);
		}
		final AdaptationTable table = pDataset.getTable(CatalogPaths.TERM_SUGGESTION);
		final List<Adaptation> selected = new ArrayList<Adaptation>();
		for (final String id : pIds)
		{
			final Adaptation s = id == null || id.trim().isEmpty() ? null : table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(id.trim()));
			if (s != null) selected.add(s);
		}
		Collections.sort(selected, new Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation pA, final Adaptation pB)
			{
				return GlossaryReviews.confidence(pB) - GlossaryReviews.confidence(pA);
			}
		});
		int changed = 0, unchanged = 0, oneTerm = 0;
		final Set<String> columnsDone = new HashSet<String>();
		final String comment = pComment == null || pComment.trim().isEmpty() ? null : pComment.trim().length() > 1000 ? pComment.trim().substring(0, 1000) : pComment.trim();
		for (final Adaptation selectedRow : selected)
		{
			// an earlier decision of this loop may have superseded it: read it again
			final Adaptation s = table.lookupAdaptationByPrimaryKey(selectedRow.getOccurrencePrimaryKey());
			final String status = s == null ? null : s.getString(CatalogPaths.TermSuggestion.STATUS);
			final boolean accept = "ACCEPTED".equals(pStatus);
			if (s == null || pStatus.equals(status) || accept && !"PENDING".equals(status) || !accept && !"PENDING".equals(status) && !"ACCEPTED".equals(status))
			{
				unchanged++;
				continue;
			}
			final String column = s.getString(CatalogPaths.TermSuggestion.COLUMN);
			if (accept && !columnsDone.add(column))
			{
				oneTerm++;
				continue;
			}
			final ValueContextForUpdate update = pContext.getContext(s.getAdaptationName());
			update.setValue(pStatus, CatalogPaths.TermSuggestion.STATUS);
			if (comment != null)
			{
				update.setValue(comment, CatalogPaths.TermSuggestion.DECISION_COMMENT);
			}
			pContext.doModifyContent(s, update);
			changed++;
		}
		return new int[] { changed, unchanged, oneTerm };
	}
}
