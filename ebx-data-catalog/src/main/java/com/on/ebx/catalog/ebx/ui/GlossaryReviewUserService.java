package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.GlossaryReviews;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.UIButtonSpecNavigation;
import com.orchestranetworks.ui.UIButtonSpecSubmit;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.UserServiceDisplayConfigurator;
import com.orchestranetworks.userservice.UserServiceEvent;
import com.orchestranetworks.userservice.UserServiceEventContext;
import com.orchestranetworks.userservice.UserServiceEventOutcome;
import com.orchestranetworks.userservice.UserServiceObjectContextBuilder;
import com.orchestranetworks.userservice.UserServicePane;
import com.orchestranetworks.userservice.UserServicePaneContext;
import com.orchestranetworks.userservice.UserServicePaneWriter;
import com.orchestranetworks.userservice.UserServiceProcessEventOutcomeContext;
import com.orchestranetworks.userservice.UserServiceSetupDisplayContext;
import com.orchestranetworks.userservice.UserServiceSetupObjectContext;
import com.orchestranetworks.userservice.UserServiceValidateContext;

/**
 * The glossary review (2026-09-30): the pending glossary term suggestions of the whole catalog, filtered
 * by term, origin and minimum confidence, ticked and accepted or rejected in one transaction
 * ({@link GlossaryReviews#decide}). A column takes one term: ticking a suggestion unticks the other
 * suggestions of the same column. The suggestions a term's creation or a catalog sweep produce open no
 * workflow and are decided here; those of a sampled or model-read asset also show in its tag review.
 * Same page mechanics as the tag review: plain HTML posted back through a hidden submit button.
 */
public final class GlossaryReviewUserService implements UserService<TableViewEntitySelection>
{
	/** Rows shown at once; the filters narrow the rest. */
	static final int MAX_ROWS = 400;

	Adaptation dataset;
	Locale locale = Locale.ENGLISH;
	String notice;
	String noticeKind = "ok";
	String term = "";
	String origin = "";
	int minConfidence;

	/** Keeps one ticked term suggestion per column: ticking one unticks its siblings; "all" and "strong" keep the strongest (rows come strongest first). */
	static final String ONE_TERM_JS = "(function(){var root=document.querySelector('.ftrv');if(!root)return;"
		+ "function terms(){return Array.prototype.slice.call(root.querySelectorAll('.ftrv-check[data-column]'));}"
		+ "function off(c){c.checked=false;c.dispatchEvent(new Event('change'));}"
		+ "function dedupe(keep){var seen={};terms().forEach(function(c){if(!c.checked)return;var k=c.getAttribute('data-column');"
		+ "if(keep){if(c!==keep&&k===keep.getAttribute('data-column'))off(c);}else if(seen[k]){off(c);}else{seen[k]=1;}});}"
		+ "terms().forEach(function(c){c.addEventListener('change',function(){if(c.checked)dedupe(c);});});"
		+ "root.querySelectorAll('[data-select]').forEach(function(b){b.addEventListener('click',function(){dedupe(null);});});})();";

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pConfigurator)
	{
		this.locale = pContext.getSession().getLocale();
		pConfigurator.setTitle(this.message("glossaryReview.label"));
		final UIButtonSpecSubmit submit = pConfigurator.newSubmitButton(this.message("review.accept"), new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				GlossaryReviewUserService.this.submit(pEventContext);
				return null;
			}
		});
		submit.setId("ftrvSubmit");
		final UIButtonSpecNavigation close = pConfigurator.newCloseButton();
		close.setAskBeforeLeavingModifiedForm(false);
		pConfigurator.setLeftButtons(submit);
		pConfigurator.setRightButtons(close);
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext)); // audit D-26: the colours of the perspective that displays the screen
				// second pass of 2026-10-14: suggestions, columns, assets and terms as the reader may see them
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPaneContext.getSession()))
				{
					GlossaryReviewUserService.this.write(pWriter, pPaneContext.getSession());
				}
			}
		});
	}

	String message(final String pKey, final Object... pArgs)
	{
		return Messages.get(GlossaryReviewUserService.class, this.locale, pKey, pArgs);
	}

	// ------------------------------------------------------------------ the posted form

	void submit(final UserServiceEventContext pContext)
	{
		// the filters travel with every post: a decision keeps the list the reviewer was looking at
		this.term = MarketplaceUserService.param(pContext, "fgrTerm").trim();
		this.origin = MarketplaceUserService.param(pContext, "fgrOrigin").trim();
		try
		{
			this.minConfidence = Math.max(0, Math.min(100, Integer.parseInt(MarketplaceUserService.param(pContext, "fgrMin").trim())));
		}
		catch (final NumberFormatException ex)
		{
			this.minConfidence = 0;
		}
		this.notice = null;
		final String action = MarketplaceUserService.param(pContext, "ftrvAction");
		if ("FILTER".equals(action))
		{
			return;
		}
		final String status = "ACCEPT".equals(action) ? "ACCEPTED" : "REJECT".equals(action) ? "REJECTED" : null;
		final List<String> ids = new ArrayList<String>();
		for (final String id : MarketplaceUserService.param(pContext, "ftrvIds").split(","))
		{
			final String clean = id.trim().startsWith("T:") ? id.trim().substring(2) : id.trim();
			if (!clean.isEmpty()) ids.add(clean);
		}
		if (ids.isEmpty() || status == null || this.dataset == null)
		{
			this.noticeKind = "warn";
			this.notice = this.message("review.nothingSelected");
			return;
		}
		final String comment = MarketplaceUserService.param(pContext, "ftrvComment");
		final Adaptation catalog = this.dataset;
		// second pass of 2026-10-14: an id posted by the page is decided only when the reviewer may read that suggestion and its column
		try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pContext.getSession()))
		{
			ids.retainAll(GlossaryReviewUserService.visibleIds(catalog, CatalogPaths.TERM_SUGGESTION, CatalogPaths.TermSuggestion.COLUMN, ids));
		}
		final int[] counts = new int[3];
		final ProcedureResult result = ProgrammaticService.createForSession(pContext.getSession(), catalog.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				final int[] c = GlossaryReviews.decide(pProcedure, catalog, ids, status, comment);
				System.arraycopy(c, 0, counts, 0, 3);
			}
		});
		if (result.hasFailed())
		{
			this.noticeKind = "warn";
			this.notice = this.message("review.failed", result.getExceptionFullMessage(this.locale));
			return;
		}
		this.noticeKind = "ok";
		this.notice = this.message("glossaryReview.done." + status, Integer.valueOf(counts[0])) + (counts[1] > 0 ? " " + this.message("review.unchanged", Integer.valueOf(counts[1])) : "")
			+ (counts[2] > 0 ? " " + this.message("review.terms.oneTerm", Integer.valueOf(counts[2])) : "");
	}

	// ------------------------------------------------------------------ the page

	void write(final UserServicePaneWriter pWriter, final Session pSession)
	{
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/record-form.css")).add("?v=16\"/>");
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/tag-review.css")).add("?v=5\"/>");
		if (this.dataset == null)
		{
			pWriter.add("<div class=\"ftas-empty\">").add(FormHtml.esc(this.message("glossaryReview.unavailable"))).add("</div>");
			return;
		}
		final List<Adaptation> all = FormHtml.readableSuggestions(GlossaryReviews.pending(this.dataset, null, null, 0), CatalogPaths.TermSuggestion.COLUMN);
		// pending per term, strongest term first, for the term filter
		final Map<String, Integer> perTerm = new LinkedHashMap<String, Integer>();
		final Map<String, Integer> perColumn = new HashMap<String, Integer>();
		for (final Adaptation s : all)
		{
			final String t = FormHtml.str(s, CatalogPaths.TermSuggestion.TERM);
			perTerm.put(t, Integer.valueOf(perTerm.containsKey(t) ? perTerm.get(t).intValue() + 1 : 1));
			perColumn.put(FormHtml.str(s, CatalogPaths.TermSuggestion.COLUMN), Integer.valueOf(1));
		}
		final List<Map.Entry<String, Integer>> terms = new ArrayList<Map.Entry<String, Integer>>(perTerm.entrySet());
		java.util.Collections.sort(terms, new java.util.Comparator<Map.Entry<String, Integer>>()
		{
			@Override
			public int compare(final Map.Entry<String, Integer> pA, final Map.Entry<String, Integer> pB)
			{
				return pB.getValue().intValue() - pA.getValue().intValue();
			}
		});
		final List<Adaptation> shown = FormHtml.readableSuggestions(GlossaryReviews.pending(this.dataset, this.term, this.origin, this.minConfidence), CatalogPaths.TermSuggestion.COLUMN);

		pWriter.add("<div class=\"ftrv\"><header class=\"ftrv-head\"><div><h2>").add(FormHtml.esc(this.message("glossaryReview.label"))).add("</h2><p>")
			.add(FormHtml.esc(this.message("glossaryReview.help"))).add("</p></div></header>");
		if (this.notice != null)
		{
			pWriter.add("<div class=\"ftrv-notice ftrv-notice-").add(this.noticeKind).add("\">").add(FormHtml.esc(this.notice)).add("</div>");
		}
		pWriter.add("<div class=\"ftas-stats\"><div class=\"").add(all.isEmpty() ? "" : "ftas-warn").add("\"><b>").add(String.valueOf(all.size())).add("</b><span>")
			.add(FormHtml.esc(this.message("glossaryReview.stat.pending"))).add("</span></div><div><b>").add(String.valueOf(perColumn.size())).add("</b><span>")
			.add(FormHtml.esc(this.message("glossaryReview.stat.columns"))).add("</span></div><div><b>").add(String.valueOf(perTerm.size())).add("</b><span>")
			.add(FormHtml.esc(this.message("glossaryReview.stat.terms"))).add("</span></div></div>");

		// filters
		pWriter.add("<div class=\"ftrv-toolbar ftgr-filters\"><label>").add(FormHtml.esc(this.message("glossaryReview.filter.term"))).add(" <select name=\"fgrTerm\"><option value=\"\">")
			.add(FormHtml.esc(this.message("glossaryReview.filter.allTerms", Integer.valueOf(all.size())))).add("</option>");
		for (final Map.Entry<String, Integer> e : terms)
		{
			pWriter.add("<option value=\"").add(FormHtml.esc(e.getKey())).add(e.getKey().equals(this.term) ? "\" selected>" : "\">")
				.add(FormHtml.esc(GlossaryReviewUserService.termLabel(this.dataset, e.getKey()) + " (" + e.getValue() + ")")).add("</option>");
		}
		pWriter.add("</select></label><label>").add(FormHtml.esc(this.message("glossaryReview.filter.origin"))).add(" <select name=\"fgrOrigin\">");
		for (final String o : new String[] { "", "NAME", "TAG", "LLM", "MANUAL" })
		{
			pWriter.add("<option value=\"").add(o).add(o.equals(this.origin) ? "\" selected>" : "\">")
				.add(FormHtml.esc(o.isEmpty() ? this.message("glossaryReview.filter.allOrigins") : this.message("review.termOrigin." + o))).add("</option>");
		}
		pWriter.add("</select></label><label>").add(FormHtml.esc(this.message("glossaryReview.filter.min"))).add(" <select name=\"fgrMin\">");
		for (final int m : new int[] { 0, 50, 60, 65, 70, 80, 90 })
		{
			pWriter.add("<option value=\"").add(String.valueOf(m)).add(m == this.minConfidence ? "\" selected>" : "\">").add(m == 0 ? "—" : m + " %").add("</option>");
		}
		pWriter.add("</select></label><button type=\"button\" id=\"fgrApply\">").add(FormHtml.esc(this.message("glossaryReview.filter.apply"))).add("</button></div>");

		// selection and decision, same markup as the tag review
		pWriter.add("<div class=\"ftrv-toolbar\"><div class=\"ftrv-select\"><span>").add(FormHtml.esc(this.message("review.select"))).add("</span>")
			.add("<button type=\"button\" data-select=\"all\">").add(FormHtml.esc(this.message("review.select.all"))).add("</button>")
			.add("<button type=\"button\" data-select=\"strong\">").add(FormHtml.esc(this.message("review.select.strong", Integer.valueOf(TagReviewUserService.STRONG_CONFIDENCE)))).add("</button>")
			.add("<button type=\"button\" data-select=\"none\">").add(FormHtml.esc(this.message("review.select.none"))).add("</button>")
			.add("<span class=\"ftrv-count\"><b data-count>0</b> ").add(FormHtml.esc(this.message("review.selected"))).add("</span></div>")
			.add("<textarea name=\"ftrvComment\" rows=\"2\" placeholder=\"").add(FormHtml.esc(this.message("review.comment"))).add("\"></textarea>")
			.add("<div class=\"ftrv-actions\"><button type=\"button\" class=\"ftrv-accept\" data-action=\"ACCEPT\">").add(FormHtml.esc(this.message("review.accept")))
			.add("</button><button type=\"button\" class=\"ftrv-reject\" data-action=\"REJECT\">").add(FormHtml.esc(this.message("review.reject"))).add("</button></div></div>")
			.add("<input type=\"hidden\" name=\"ftrvAction\" id=\"ftrvAction\"/><input type=\"hidden\" name=\"ftrvIds\" id=\"ftrvIds\"/>");
		if (all.isEmpty())
		{
			pWriter.add("<div class=\"ftrv-done\">").add(FormHtml.esc(this.message("glossaryReview.nothingPending"))).add("</div>");
		}
		final List<Adaptation> rows = shown.size() > GlossaryReviewUserService.MAX_ROWS ? shown.subList(0, GlossaryReviewUserService.MAX_ROWS) : shown;
		GlossaryReviewUserService.termTable(pWriter, this.dataset, this.locale, "glossaryReview.section", rows, new HashMap<String, Adaptation>(), true);
		if (shown.size() > rows.size())
		{
			pWriter.add("<div class=\"ftas-empty\">").add(FormHtml.esc(this.message("glossaryReview.capped", Integer.valueOf(rows.size()), Integer.valueOf(shown.size())))).add("</div>");
		}
		pWriter.add("</div>");
		pWriter.addJS_cr(TagReviewUserService.SELECTION_JS);
		pWriter.addJS_cr(GlossaryReviewUserService.ONE_TERM_JS);
		pWriter.addJS_cr(FormHtml.perspectiveLinks(pSession)); // the column, asset and term links stay in the perspective
		pWriter.addJS_cr("(function(){var b=document.getElementById('fgrApply');if(!b)return;b.addEventListener('click',function(e){e.preventDefault();"
			+ "document.getElementById('ftrvAction').value='FILTER';var s=document.getElementById('ftrvSubmit');if(s)s.click();});})();");
	}

	/** Among posted suggestion ids, those the reader may read with their column (FieldAccess installed). */
	static List<String> visibleIds(final Adaptation pDataset, final com.orchestranetworks.schema.Path pTable, final com.orchestranetworks.schema.Path pColumnField, final List<String> pIds)
	{
		final List<Adaptation> rows = new ArrayList<Adaptation>();
		for (final String id : pIds)
		{
			final Adaptation row = FormHtml.lookup(pDataset, pTable, id);
			if (row != null) rows.add(row);
		}
		final List<String> out = new ArrayList<String>();
		for (final Adaptation row : FormHtml.readableSuggestions(rows, pColumnField))
			out.add(row.getOccurrencePrimaryKey().format());
		return out;
	}

	static String termLabel(final Adaptation pDataset, final String pCode)
	{
		final Adaptation term = FormHtml.lookup(pDataset, CatalogPaths.GLOSSARY_TERM, pCode);
		final String label = term == null ? null : FormHtml.str(term, CatalogPaths.GlossaryTerm.LABEL);
		return label == null || label.isEmpty() ? String.valueOf(pCode) : label;
	}

	/**
	 * One table of term suggestions, strongest first, ticked rows posted as {@code T:<id>}; used by this
	 * page and by the tag review of an asset. {@code pShowAsset}: the column's table under its name.
	 */
	static void termTable(final UserServicePaneWriter pWriter, final Adaptation pDataset, final Locale pLocale, final String pTitleKey, final List<Adaptation> pRows,
		final Map<String, Adaptation> pColumns, final boolean pShowAsset)
	{
		final Map<String, Adaptation> assets = new HashMap<String, Adaptation>();
		final Map<String, Adaptation> terms = new HashMap<String, Adaptation>();
		pWriter.add("<section class=\"ftrv-section ftrv-terms\"><h3>").add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, pTitleKey, Integer.valueOf(pRows.size()))))
			.add("</h3>");
		if (pRows.isEmpty())
		{
			pWriter.add("<div class=\"ftas-empty\">").add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.section.empty"))).add("</div></section>");
			return;
		}
		pWriter.add("<div class=\"ftrv-scroll\"><table class=\"ftas-table\"><thead><tr><th></th><th>")
			.add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.col.column"))).add("</th><th>")
			.add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.col.term"))).add("</th><th>")
			.add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.col.origin"))).add("</th><th>")
			.add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.col.confidence"))).add("</th><th>")
			.add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.col.evidence"))).add("</th><th>")
			.add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.col.decision"))).add("</th></tr></thead><tbody>");
		for (final Adaptation s : pRows)
		{
			final String id = s.getOccurrencePrimaryKey().format();
			final String status = FormHtml.text(s, CatalogPaths.TermSuggestion.STATUS);
			final String columnId = FormHtml.str(s, CatalogPaths.TermSuggestion.COLUMN);
			Adaptation column = pColumns.get(columnId);
			if (column == null && columnId != null)
			{
				column = FormHtml.lookup(pDataset, CatalogPaths.COLUMN, columnId);
				if (column != null) pColumns.put(columnId, column);
			}
			final String code = FormHtml.str(s, CatalogPaths.TermSuggestion.TERM);
			Adaptation term = terms.get(code);
			if (term == null && code != null)
			{
				term = FormHtml.lookup(pDataset, CatalogPaths.GLOSSARY_TERM, code);
				if (term != null) terms.put(code, term);
			}
			final Object c = FormHtml.value(s, CatalogPaths.TermSuggestion.CONFIDENCE);
			final int confidence = c instanceof Number ? Math.max(0, Math.min(100, ((Number) c).intValue())) : 0;
			final String origin = FormHtml.text(s, CatalogPaths.TermSuggestion.ORIGIN);
			pWriter.add("<tr><td><input type=\"checkbox\" class=\"ftrv-check\" value=\"T:").add(FormHtml.esc(id)).add("\" data-status=\"").add(FormHtml.esc(status))
				.add("\" data-confidence=\"").add(String.valueOf(confidence)).add("\" data-column=\"").add(FormHtml.esc(String.valueOf(columnId))).add("\"/></td><td>");
			if (column != null)
			{
				pWriter.add(FormHtml.link(column, FormHtml.text(column, CatalogPaths.Column.NAME)));
				final String type = FormHtml.text(column, CatalogPaths.Column.DATA_TYPE);
				final String business = FormHtml.text(column, CatalogPaths.Column.BUSINESS_NAME);
				pWriter.add("<div class=\"muted small\">");
				if (!type.isEmpty()) pWriter.add("<code>").add(FormHtml.esc(type)).add("</code> ");
				if (!business.isEmpty()) pWriter.add(FormHtml.esc(business));
				pWriter.add("</div>");
				if (pShowAsset)
				{
					final String assetId = FormHtml.str(column, CatalogPaths.Column.ASSET);
					Adaptation asset = assets.get(assetId);
					if (asset == null && assetId != null)
					{
						asset = FormHtml.lookup(pDataset, CatalogPaths.ASSET, assetId);
						if (asset != null) assets.put(assetId, asset);
					}
					if (asset != null) pWriter.add("<div class=\"muted small\">").add(FormHtml.link(asset, FormHtml.text(asset, CatalogPaths.Asset.QUALIFIED_NAME))).add("</div>");
				}
			}
			pWriter.add("</td><td>");
			if (term != null)
			{
				pWriter.add("<b>").add(FormHtml.link(term, FormHtml.text(term, CatalogPaths.GlossaryTerm.LABEL))).add("</b>");
				final String definition = FormHtml.text(term, CatalogPaths.GlossaryTerm.DEFINITION);
				if (!definition.isEmpty())
				{
					pWriter.add("<div class=\"muted small\">").add(FormHtml.esc(definition.length() > 140 ? definition.substring(0, 139) + "…" : definition)).add("</div>");
				}
			}
			else
			{
				pWriter.add(FormHtml.esc(String.valueOf(code)));
			}
			pWriter.add("</td><td>").add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.termOrigin." + (origin.isEmpty() ? "MANUAL" : origin))))
				.add("</td><td class=\"ftrv-confidence\"><span class=\"ftrv-bar\"><i style=\"width:").add(String.valueOf(confidence)).add("%\"></i></span>")
				.add(String.valueOf(confidence)).add(" %</td><td><div class=\"ftrv-evidence\">").add(FormHtml.esc(FormHtml.text(s, CatalogPaths.TermSuggestion.EVIDENCE)))
				.add("</div></td><td class=\"ftrv-decision\">");
			if (!"PENDING".equals(status))
			{
				pWriter.add("<b>").add(FormHtml.esc(Messages.get(GlossaryReviewUserService.class, pLocale, "review.status." + status))).add("</b>");
				final String who = FormHtml.text(s, CatalogPaths.TermSuggestion.DECIDED_BY);
				final Object when = FormHtml.value(s, CatalogPaths.TermSuggestion.DECIDED_AT);
				if (!who.isEmpty() || when != null) pWriter.add("<div>").add(FormHtml.esc(who)).add(when == null ? "" : " &middot; " + FormHtml.esc(TagReviewUserService.date(when))).add("</div>");
			}
			else
			{
				pWriter.add("<span class=\"muted small\">").add(FormHtml.esc(TagReviewUserService.date(FormHtml.value(s, CatalogPaths.TermSuggestion.SUGGESTED_AT)))).add("</span>");
			}
			pWriter.add("</td></tr>");
		}
		pWriter.add("</tbody></table></div></section>");
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}

	@Override
	public void validate(final UserServiceValidateContext<TableViewEntitySelection> pContext)
	{
		// nothing: the form is plain HTML read back from the request
	}
}
