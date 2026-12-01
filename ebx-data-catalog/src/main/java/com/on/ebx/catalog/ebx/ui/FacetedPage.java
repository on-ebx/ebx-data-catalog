package com.on.ebx.catalog.ebx.ui;

import java.util.Locale;
import java.util.Map;

import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.UIBodyWriter;
import com.orchestranetworks.userservice.UserServicePaneWriter;

/**
 * The faceted layout shared by the marketplace and the catalog explorers: check-box facets in a left rail, advanced
 * filters folded under the search line, a line of removable active filters, and card groups that show two full rows
 * before a "show more" button. The page writes its own search row and cards; this class writes the frame around them
 * and the client side that filters them.
 * <p>
 * Page order: search row ({@link #railToggle}, search box, {@link #sortControl}, {@link #advancedToggle}) →
 * {@link #openAdvanced} → {@link #pillRow}s → {@link #openRail} → {@link #facet}s → {@link #openMain} → groups ({@link #openGroup}, heading, {@link #closeGroupHeading}, cards,
 * {@link #closeGroup}) → {@link #closeMain} → {@link #script}.
 * <p>
 * Cards carry one {@code data-<filter>} attribute per filter; the attributes named in {@code pMultiValued} hold
 * space-separated values. Filters combine as OR inside a filter and AND between filters; each facet counts the cards that
 * pass every other filter, so a value that would give nothing is dimmed.
 * <p>
 * When the result is larger than the page the screen puts the page in server mode ({@link #serverAttributes}): the script
 * then no longer filters or counts its own cards; it asks the server, which answers the counts over the whole result and the
 * cards from an offset ({@link #SERVER_JS}).
 */
final class FacetedPage
{
	/** Full rows of cards shown per group before its "show more" button, and rows in list mode. */
	static final int GROUP_CARD_ROWS = 2;
	static final int GROUP_LIST_ROWS = 12;

	private final Locale locale;
	/** The EBX user the page is rendered for: the browser keys of its rail and filter preferences carry it ({@link BrowserStorage}). */
	private final String user;

	FacetedPage(final Locale pLocale, final String pUser)
	{
		this.locale = pLocale;
		this.user = pUser == null ? "" : pUser;
	}

	Locale locale()
	{
		return this.locale;
	}

	String message(final String pKey, final Object... pArgs)
	{
		return Messages.get(FacetedPage.class, this.locale, pKey, pArgs);
	}

	static String esc(final String pText)
	{
		return MarketplaceUserService.escape(pText);
	}

	static void stylesheets(final UserServicePaneWriter pWriter)
	{
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/marketplace.css")).add("?v=6\"/>");
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/facets.css")).add("?v=6\"/>");
	}

	/** The button that hides or shows the facet rail (remembered per browser), with a badge counting its active filters. */
	void railToggle(final UserServicePaneWriter pWriter)
	{
		pWriter.add("<button type=\"button\" id=\"ftcxRailToggle\" class=\"ftcx-rail-toggle\" aria-controls=\"ftcxRail\" aria-expanded=\"true\" data-show=\"").add(FacetedPage.esc(this.message("explorer.showFilters")))
			.add("\" data-hide=\"").add(FacetedPage.esc(this.message("explorer.hideFilters"))).add("\" title=\"").add(FacetedPage.esc(this.message("explorer.hideFilters")))
			.add("\"><i aria-hidden=\"true\"></i><span>").add(FacetedPage.esc(this.message("explorer.filters"))).add("</span><b hidden></b></button>");
	}

	/**
	 * A compact sort: the criterion (short labels, value → label) and a button that flips the direction. Names sort A→Z
	 * and figures highest first until the button is used; choosing another criterion restores its natural direction.
	 */
	void sortControl(final UserServicePaneWriter pWriter, final String pId, final Map<String, String> pOptions)
	{
		pWriter.add("<span class=\"ftcx-sort\"><select id=\"").add(pId).add("\" aria-label=\"").add(FacetedPage.esc(this.message("explorer.sort.by"))).add("\" title=\"").add(FacetedPage.esc(this.message("explorer.sort.by"))).add("\">");
		for (final Map.Entry<String, String> e : pOptions.entrySet()) pWriter.add("<option value=\"").add(FacetedPage.esc(e.getKey())).add("\">").add(FacetedPage.esc(e.getValue())).add("</option>");
		pWriter.add("</select><button type=\"button\" id=\"").add(pId).add("Dir\" class=\"ftcx-dir\" data-asc=\"").add(FacetedPage.esc(this.message("explorer.sort.asc"))).add("\" data-desc=\"")
			.add(FacetedPage.esc(this.message("explorer.sort.desc"))).add("\"></button></span>");
	}

	/** The button that unfolds the advanced filters, with a badge counting the active ones. */
	void advancedToggle(final UserServicePaneWriter pWriter)
	{
		pWriter.add("<button type=\"button\" id=\"ftcxMoreToggle\" class=\"ftcx-more-toggle\" aria-expanded=\"false\" aria-controls=\"ftcxMore\" data-more=\"").add(FacetedPage.esc(this.message("explorer.moreFilters")))
			.add("\" data-less=\"").add(FacetedPage.esc(this.message("explorer.lessFilters"))).add("\"><span>").add(FacetedPage.esc(this.message("explorer.moreFilters"))).add("</span><b id=\"ftcxActive\" hidden></b></button>");
	}

	/** Opens the folded advanced panel, right after the search row (still inside {@code .ftmk-tools}). */
	void openAdvanced(final UserServicePaneWriter pWriter)
	{
		pWriter.add("<div class=\"ftcx-more\" id=\"ftcxMore\" hidden>");
	}

	/** An advanced filter: a row of toggle pills. */
	void pillRow(final UserServicePaneWriter pWriter, final String pAttr, final String pLabel, final Map<String, String> pValues)
	{
		if (pValues.isEmpty()) return;
		pWriter.add("<div class=\"ftcx-pills\" data-filter=\"").add(pAttr).add("\" data-label=\"").add(FacetedPage.esc(pLabel)).add("\"><span class=\"ftmk-filter-label\">").add(FacetedPage.esc(pLabel)).add("</span>")
			.add("<button type=\"button\" class=\"active\" data-value=\"\">").add(FacetedPage.esc(this.message("marketplace.all"))).add("</button>");
		for (final Map.Entry<String, String> e : pValues.entrySet())
		{
			pWriter.add("<button type=\"button\" data-value=\"").add(FacetedPage.esc(e.getKey())).add("\" data-label=\"").add(FacetedPage.esc(e.getValue())).add("\" aria-pressed=\"false\">")
				.add(FacetedPage.esc(e.getValue())).add(" <i></i></button>");
		}
		pWriter.add("</div>");
	}

	/**
	 * Closes the advanced panel and the tools (active filters, then the page's links and the counter on the right), then
	 * opens the facet rail. {@code pLinksHtml} is ready-made HTML, possibly empty.
	 */
	void openRail(final UserServicePaneWriter pWriter, final String pLinksHtml)
	{
		pWriter.add("</div><div class=\"ftcx-activebar\"><span id=\"ftcxChips\" class=\"ftcx-chips\"></span><button type=\"button\" id=\"ftcxClear\" class=\"ftcx-clear\" hidden>")
			.add(FacetedPage.esc(this.message("explorer.clearAll"))).add("</button><span class=\"ftcx-links\">").add(pLinksHtml == null ? "" : pLinksHtml).add("</span><span id=\"ftcxCount\" class=\"ftmk-count\"></span></div></div>")
			.add("<div class=\"ftcx-body\"><aside class=\"ftcx-rail\" id=\"ftcxRail\" aria-label=\"").add(FacetedPage.esc(this.message("explorer.filters"))).add("\">");
	}

	/** A facet of the rail: check boxes, the most frequent values first, the rest behind a "show N more" link. */
	void facet(final UserServicePaneWriter pWriter, final String pAttr, final String pLabel, final Map<String, String> pValues, final int pTop)
	{
		if (pValues.isEmpty()) return;
		pWriter.add("<section class=\"ftcx-facet\" data-filter=\"").add(pAttr).add("\" data-label=\"").add(FacetedPage.esc(pLabel)).add("\" data-top=\"").add(String.valueOf(pTop))
			.add("\"><button type=\"button\" class=\"ftcx-facet-h\" aria-expanded=\"true\"><span>").add(FacetedPage.esc(pLabel)).add("</span><b class=\"ftcx-facet-n\"></b><i aria-hidden=\"true\"></i></button>");
		if (pValues.size() > 8) pWriter.add("<input type=\"search\" class=\"ftcx-find\" placeholder=\"").add(FacetedPage.esc(this.message("explorer.facet.find"))).add("\"/>");
		pWriter.add("<div class=\"ftcx-opts\">");
		int order = 0;
		for (final Map.Entry<String, String> e : pValues.entrySet())
		{
			pWriter.add("<label class=\"ftcx-opt\" data-value=\"").add(FacetedPage.esc(e.getKey())).add("\" data-label=\"").add(FacetedPage.esc(e.getValue())).add("\" data-order=\"").add(String.valueOf(order++))
				.add("\"><input type=\"checkbox\"/><span>").add(FacetedPage.esc(e.getValue())).add("</span><i></i></label>");
		}
		pWriter.add("</div><button type=\"button\" class=\"ftcx-moreopts\" data-tpl=\"").add(FacetedPage.esc(this.message("explorer.facet.more"))).add("\" data-less=\"")
			.add(FacetedPage.esc(this.message("explorer.facet.less"))).add("\" hidden></button></section>");
	}

	/** Closes the rail and opens the result column (empty-state first, then the groups). */
	void openMain(final UserServicePaneWriter pWriter, final String pEmptyMessage)
	{
		// the probe is an always-displayed empty grid: the script reads the column count on it, whatever group is hidden
		pWriter.add("</aside><div class=\"ftcx-main\"><div class=\"ftmk-grid ftcx-probe\" aria-hidden=\"true\"><i></i></div><div id=\"ftmkEmpty\" class=\"ftmk-empty\">").add(FacetedPage.esc(pEmptyMessage)).add("</div>");
	}

	/**
	 * Opens a result group and its heading title; the caller writes the title. Groups are ordered by how many cards they
	 * show, pinned groups first.
	 */
	void openGroup(final UIBodyWriter pWriter, final String pGroup, final int pOrder, final boolean pPinned)
	{
		pWriter.add("<section class=\"ftmk-group\" data-group=\"").add(FacetedPage.esc(pGroup)).add("\" data-order=\"").add(String.valueOf(pOrder)).add("\" data-pin=\"").add(pPinned ? "1" : "0")
			.add("\"><div class=\"ftmk-heading ftcx-heading\"><div><h2>");
	}

	void closeGroupHeading(final UIBodyWriter pWriter, final String pWord, final String pDescription)
	{
		pWriter.add(" <span class=\"ftcx-groupcount\"><span data-groupcount=\"1\"></span> ").add(FacetedPage.esc(pWord)).add("</span></h2>");
		if (pDescription != null && !pDescription.isEmpty()) pWriter.add("<p>").add(FacetedPage.esc(pDescription)).add("</p>");
		pWriter.add("</div></div><div class=\"ftmk-grid\">");
	}

	void closeGroup(final UIBodyWriter pWriter)
	{
		pWriter.add("</div><button type=\"button\" class=\"ftcx-showmore\" data-tpl=\"").add(FacetedPage.esc(this.message("explorer.showMore"))).add("\" hidden></button></section>");
	}

	// ------------------------------------------------------------------ the window (audit D-05 / D-06)

	/**
	 * What the server posts back when the user searches the whole table or widens the window: two hidden inputs, written once
	 * per page. The service reads them in the event of its hidden submit button ({@link #WINDOW_SUBMIT_ID}).
	 */
	void windowInputs(final UserServicePaneWriter pWriter, final String pQuery, final String pScope, final int pLimit)
	{
		pWriter.add("<span hidden><input type=\"hidden\" name=\"ftwQuery\" id=\"ftwQuery\" value=\"").add(FacetedPage.esc(pQuery)).add("\"/><input type=\"hidden\" name=\"ftwScope\" id=\"ftwScope\" value=\"")
			.add(FacetedPage.esc(pScope)).add("\"/><input type=\"hidden\" name=\"ftwLimit\" id=\"ftwLimit\" value=\"").add(String.valueOf(pLimit)).add("\"/></span>");
	}

	/** Id of the hidden submit button a service gives {@link #windowScript}. */
	static final String WINDOW_SUBMIT_ID = "ftwSubmit";

	/**
	 * The line above the results that says what the page holds: nothing when the whole table is on the page and no search was
	 * posted, else how many of how many are shown, that the search, the filters and their counts cover only those, and the
	 * ways out (search the whole table, widen the window, or refine when the limit is reached). {@code pUnit} is the plural word
	 * of the rows ("assets").
	 */
	void windowNotice(final UserServicePaneWriter pWriter, final ListWindow.View pView, final String pUnit)
	{
		pWriter.add(this.windowNoticeHtml(pView, pUnit));
	}

	/** The notice of {@link #windowNotice} as HTML text (empty when there is nothing to say), for the pages built as strings. */
	String windowNoticeHtml(final ListWindow.View pView, final String pUnit)
	{
		if (!pView.cut() && !pView.searching()) return "";
		final StringBuilder html = new StringBuilder();
		final String shown = ListWindow.count(pView.shown), total = ListWindow.count(pView.total);
		html.append("<div class=\"ftmk-notice ftw-notice\" role=\"status\"><p>");
		if (!pView.query.isEmpty()) html.append(FacetedPage.esc(this.message("window.searched", pView.query, pView.total < 0 ? shown : total, pUnit))).append(" ");
		if (!pView.scope.isEmpty()) html.append(FacetedPage.esc(this.message("window.scoped", pUnit, pView.scope, pView.total < 0 ? shown : total))).append(" ");
		if (pView.cut())
		{
			html.append(FacetedPage.esc(pView.total < 0 ? this.message("window.cutUnknown", shown, "", pUnit) : this.message("window.cut", shown, total, pUnit)));
			if (!pView.canWiden()) html.append(" ").append(FacetedPage.esc(this.message("window.maxed", ListWindow.count(pView.max), pView.total < 0 ? "" : ListWindow.count(pView.left()))));
		}
		html.append("</p><p class=\"ftw-actions\">");
		if (pView.canWiden())
		{
			html.append("<button type=\"button\" class=\"ftmk-btn\" data-win-more=\"").append(String.valueOf(pView.nextLimit())).append("\">")
				.append(FacetedPage.esc(this.message("window.more", ListWindow.count(Math.min(pView.step, pView.max - pView.limit))))).append("</button>");
		}
		if (pView.cut())
		{
			html.append("<button type=\"button\" class=\"ftmk-btn ftmk-btn-primary\" data-win-search=\"1\" data-hint=\"").append(FacetedPage.esc(this.message("window.searchHint", pUnit))).append("\" title=\"")
				.append(FacetedPage.esc(this.message("window.searchHint", pUnit))).append("\">").append(FacetedPage.esc(this.message("window.searchAll", pUnit))).append("</button>");
		}
		if (pView.searching())
		{
			html.append("<button type=\"button\" class=\"ftmk-btn\" data-win-clear=\"1\">").append(FacetedPage.esc(this.message("window.clear"))).append("</button>");
		}
		html.append("</p></div>");
		return html.toString();
	}

	/**
	 * The client side of the window: hides the service's submit button, and makes the three buttons of {@link #windowNotice}
	 * post the server search or the wider limit. {@code pSearchId} is the id of the page's search box, whose text is the
	 * server search ("search all" is disabled while it is empty).
	 */
	static String windowScript(final String pRoot, final String pSearchId)
	{
		return "(function(){var root=document.querySelector('" + pRoot + "');if(!root)return;var q=document.getElementById('ftwQuery'),n=document.getElementById('ftwLimit'),sc=document.getElementById('ftwScope'),s=document.getElementById('" + FacetedPage.WINDOW_SUBMIT_ID + "'),box=document.getElementById('" + pSearchId + "');"
			+ "if(s)s.style.display='none';if(!q||!n)return;"
			+ "function go(query,limit,scope){q.value=query;n.value=limit;if(sc)sc.value=scope===undefined?sc.value:scope;if(s)s.click();}root.ftWindow={go:go,scope:function(){return sc?sc.value:'';}};"
			+ "function sync(){root.querySelectorAll('[data-win-search]').forEach(function(b){var empty=!box||!box.value.trim();b.disabled=empty;b.title=empty?b.dataset.hint:'';});}"
			+ "if(box)box.addEventListener('input',sync);sync();"
			+ "root.addEventListener('click',function(e){var b=e.target.closest?e.target.closest('button'):null;if(!b||!root.contains(b))return;"
			+ "if(b.dataset.winMore!==undefined)go(q.value,b.dataset.winMore);"
			+ "else if(b.dataset.winSearch!==undefined&&box&&box.value.trim())go(box.value.trim(),'');"
			+ "else if(b.dataset.winClear!==undefined)go('','','');});})();";
	}

	// ------------------------------------------------------------------ server mode (a result larger than the page)

	/**
	 * The attributes of the page's root element that put its script in server mode: the address of the service's AJAX query
	 * ({@code data-server}) and the first answer ({@code data-server-init}: total, counts, group counts, the cards already on
	 * the page and the initial selection). In server mode the page no longer filters, counts or searches its own cards: every
	 * change of the search box, a facet, a pill or the sort asks the server, which answers the counts over the WHOLE result and
	 * the first cards; "show more" asks for the next ones by offset ({@link FacetIndex}).
	 */
	static String serverAttributes(final String pAjaxURL, final String pInitJson)
	{
		return " data-server=\"" + FacetedPage.esc(pAjaxURL) + "\" data-server-init=\"" + FacetedPage.esc(pInitJson) + "\"";
	}

	/** The first answer of {@link #serverAttributes}: {@code {"total":..,"loaded":..,"counts":..,"groups":..,"sel":{..}}}. Pure. */
	static String serverInit(final FacetIndex.Result pResult, final int pLoaded, final java.util.Map<String, java.util.Set<String>> pSelection)
	{
		final StringBuilder sb = new StringBuilder("{\"total\":").append(pResult.rows.size()).append(",\"loaded\":").append(pLoaded).append(',').append(FacetIndex.countsJson(pResult)).append(",\"sel\":{");
		boolean first = true;
		for (final java.util.Map.Entry<String, java.util.Set<String>> e : pSelection.entrySet())
		{
			sb.append(first ? "" : ",").append(FacetIndex.json(e.getKey())).append(":[");
			boolean firstValue = true;
			for (final String v : e.getValue())
			{
				sb.append(firstValue ? "" : ",").append(FacetIndex.json(v));
				firstValue = false;
			}
			sb.append(']');
			first = false;
		}
		return sb.append("}}").toString();
	}

	/**
	 * The notice of a page in server mode, filled by the script: how many of how many are on the page (the filters, the counts
	 * and the search covering them all), and the button that loads the next {@code pStep}; at {@code pMax} cards on the page
	 * the button gives way to "refine".
	 */
	void serverNotice(final UIBodyWriter pWriter, final String pUnit, final int pStep, final int pMax)
	{
		pWriter.add("<div class=\"ftmk-notice ftw-notice\" id=\"ftwServer\" role=\"status\" data-step=\"").add(String.valueOf(pStep)).add("\" data-max=\"").add(String.valueOf(pMax)).add("\" data-tpl=\"")
			.add(FacetedPage.esc(this.message("window.server", "{0}", "{1}", pUnit))).add("\" data-maxed=\"").add(FacetedPage.esc(this.message("window.maxed", ListWindow.count(pMax), "{1}"))).add("\"><p></p><p class=\"ftw-actions\"><button type=\"button\" class=\"ftmk-btn\" data-srv-more=\"1\" data-tpl=\"")
			.add(FacetedPage.esc(this.message("window.more", "{0}"))).add("\" hidden></button></p></div>");
	}

	/** What the page posts to the AJAX query of a page in server mode (see {@link #SERVER_JS}). */
	static final class Ask
	{
		final String query;
		final String selection;
		final String sort;
		final int dir;
		final int offset;
		final boolean countsOnly;

		Ask(final String pQuery, final String pSelection, final String pSort, final String pDir, final String pOffset, final String pCountsOnly)
		{
			this.query = ListWindow.normalise(pQuery);
			this.selection = pSelection == null ? "" : pSelection;
			this.sort = pSort == null ? "" : pSort;
			this.dir = "1".equals(pDir) ? 1 : "-1".equals(pDir) ? -1 : 0;
			int offset = 0;
			try
			{
				offset = pOffset == null ? 0 : Math.max(0, Integer.parseInt(pOffset.trim()));
			}
			catch (final NumberFormatException ex)
			{
				offset = 0;
			}
			this.offset = offset;
			this.countsOnly = "1".equals(pCountsOnly);
		}

		static Ask of(final com.orchestranetworks.userservice.UserServiceRequest pContext)
		{
			return new Ask(pContext.getParameter("q"), pContext.getParameter("sel"), pContext.getParameter("sort"), pContext.getParameter("dir"), pContext.getParameter("offset"), pContext.getParameter("countsOnly"));
		}
	}

	/** The first line of an answer: the result as JSON, then a line break; the cards' HTML follows (none for counts only). Pure. */
	static String answerHead(final FacetIndex.Result pResult, final int pOffset, final int pCount)
	{
		return "{\"total\":" + pResult.rows.size() + ",\"offset\":" + pOffset + ",\"count\":" + pCount + "," + FacetIndex.countsJson(pResult) + "}\n";
	}

	/** An answer that failed: the message the page shows in its notice. Pure. */
	static String answerError(final String pMessage)
	{
		return "{\"error\":" + FacetIndex.json(pMessage) + "}\n";
	}

	/** Server mode, at load: the state of the server answer (null in client mode) and the initial selection. */
	static final String SERVER_INIT_JS = "var srv=null;if(root.dataset.server){try{srv=JSON.parse(root.dataset.serverInit||'{}');}catch(e){srv={};}srv.url=root.dataset.server;srv.seq=0;"
		+ "if(srv.sel){for(var sk in srv.sel){if(state[sk]!==undefined)state[sk]=srv.sel[sk].slice();}}}";

	/**
	 * Server mode: {@code ask(offset, countsOnly)} sends the state (search box, facets, sort, direction, offset) to the service's
	 * AJAX query; the answer is one line of JSON (total, counts, group counts) then the cards' HTML, grouped like the page.
	 * Offset 0 replaces the cards, a later offset appends them to their groups. A late answer to an older question is dropped.
	 * Every card inserted is handed to the page's hooks ({@code ftFacets.onCards}) so that its buttons work.
	 */
	static final String SERVER_JS = "function selParam(){var parts=[];for(var k in state){if(state[k].length)parts.push(encodeURIComponent(k)+'='+state[k].map(encodeURIComponent).join('|'));}return parts.join(';');}"
		+ "function fmt(n){return String(n).replace(/\\B(?=(\\d{3})+(?!\\d))/g,',');}"
		+ "function ask(offset,countsOnly){if(!srv)return;var my=countsOnly?srv.seq:++srv.seq,u=new URL(srv.url,window.top.location.href);"
		+ "u.searchParams.set('q',q.value.trim());u.searchParams.set('sel',selParam());u.searchParams.set('sort',sort.value);u.searchParams.set('dir',String(sdir()));u.searchParams.set('offset',String(offset));if(countsOnly)u.searchParams.set('countsOnly','1');"
		+ "if(!countsOnly)root.classList.add('ftcx-busy');var h=new EBX_AJAXResponseHandler();"
		+ "h.handleAjaxResponseSuccess=function(t){if(my!==srv.seq)return;root.classList.remove('ftcx-busy');var i=t.indexOf('\\n'),d;try{d=JSON.parse(i<0?t:t.slice(0,i));}catch(x){return;}"
		+ "if(d.error){var nb=document.getElementById('ftwServer');if(nb){nb.hidden=false;nb.querySelector('p').textContent=d.error;}return;}"
		+ "srv.total=d.total;srv.counts=d.counts;srv.groups=d.groups;"
		+ "if(!countsOnly){if(!offset){groups.forEach(function(g){if(g.parentNode)g.parentNode.removeChild(g);});groups=[];limits={};}insert(i<0?'':t.slice(i+1));srv.loaded=offset+(d.count||0);}apply();};"
		+ "h.handleAjaxResponseFailed=function(){if(my===srv.seq)root.classList.remove('ftcx-busy');};h.sendRequest(u.href);}"
		+ "function insert(html){var tpl=document.createElement('div'),added=[];tpl.innerHTML=html;"
		+ "Array.prototype.slice.call(tpl.querySelectorAll('.ftmk-group')).forEach(function(sec){var have=null;groups.forEach(function(x){if(x.dataset.group===sec.dataset.group)have=x;});"
		+ "var cs=Array.prototype.slice.call(sec.querySelectorAll('.ftmk-card'));if(have){var grid=have.querySelector('.ftmk-grid');cs.forEach(function(c){grid.appendChild(c);});}else{main.appendChild(sec);groups.push(sec);}"
		+ "Array.prototype.push.apply(added,cs);});"
		+ "cards=Array.prototype.slice.call(root.querySelectorAll('.ftmk-card'));groups=Array.prototype.slice.call(root.querySelectorAll('.ftmk-group'));"
		+ "var scope={querySelectorAll:function(sel){var out=[];added.forEach(function(c){if(c.matches(sel))out.push(c);Array.prototype.push.apply(out,Array.prototype.slice.call(c.querySelectorAll(sel)));});return out;}};"
		+ "hooks.forEach(function(fn){fn(scope);});}"
		+ "function serverNotice(){var nb=document.getElementById('ftwServer');if(!nb||!srv)return;var loaded=cards.length,total=srv.total||0,max=+nb.dataset.max||0,step=+nb.dataset.step||0,left=total-loaded;"
		+ "nb.hidden=left<=0;nb.querySelector('p').textContent=nb.dataset.tpl.replace('{0}',fmt(loaded)).split('{1}').join(fmt(total))+(left>0&&loaded>=max?' '+nb.dataset.maxed.replace('{1}',fmt(left)):'');"
		+ "var b=nb.querySelector('[data-srv-more]');b.hidden=!(left>0&&loaded<max);b.textContent=b.dataset.tpl.replace('{0}',fmt(Math.max(0,Math.min(step,left,max-loaded))));}";

	/** Closes the result column and the body. */
	void closeMain(final UserServicePaneWriter pWriter)
	{
		pWriter.add("</div></div>");
	}

	/**
	 * The client side. Runs on the element matching {@code pRoot} and exposes {@code root.ftFacets} ({@code select(filter,
	 * value)}, {@code changed()}, {@code apply()}) for the page's own script. Sort values other than {@code name} are
	 * numeric card attributes, highest first.
	 */
	String script(final String pRoot, final String pSearchId, final String pSortId, final String... pMultiValued)
	{
		final StringBuilder multi = new StringBuilder();
		for (final String m : pMultiValued) multi.append(multi.length() == 0 ? "" : ",").append(m).append(":1");
		return "(function(){var root=document.querySelector('" + pRoot + "');if(!root)return;var q=document.getElementById('" + pSearchId + "'),sort=document.getElementById('" + pSortId + "'),main=root.querySelector('.ftcx-main');"
			+ "var cards=Array.prototype.slice.call(root.querySelectorAll('.ftmk-card')),groups=Array.prototype.slice.call(root.querySelectorAll('.ftmk-group'));"
			+ "var S=" + BrowserStorage.store(this.user) + ";"
			+ "var filters=Array.prototype.slice.call(root.querySelectorAll('[data-filter]')),state={},limits={},expanded={},hooks=[],MULTI={" + multi + "};"
			+ "filters.forEach(function(f){state[f.dataset.filter]=[];});"
			+ FacetedPage.SERVER_INIT_JS
			+ MarketplaceUserService.SEARCH_JS
			+ "function esc(s){return String(s).replace(/[&<>\"]/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;'}[c];});}"
			+ "function vals(c,k){var v=c.dataset[k]||'';return MULTI[k]?v.split(' '):[v];}"
			+ "function has(a,v){return a.indexOf(v)>=0;}"
			+ "function passes(c,terms,skip){if(srv)return true;if(!ftMatch(c,terms))return false;for(var k in state){if(k===skip||!state[k].length)continue;var cv=vals(c,k),ok=false;for(var i=0;i<state[k].length;i++){if(has(cv,state[k][i])){ok=true;break;}}if(!ok)return false;}return true;}"
			+ "function opts(f){return Array.prototype.slice.call(f.querySelectorAll('[data-value]')).filter(function(o){return o.dataset.value!=='';});}"
			+ "var dirBtn=document.getElementById('" + pSortId + "Dir'),dir=0;"
			+ "function sdir(){return dir||(sort.value==='name'?1:-1);}"
			+ "function showDir(){if(!dirBtn)return;var up=sdir()>0,t=up?dirBtn.dataset.asc:dirBtn.dataset.desc;dirBtn.textContent=up?'\u2191':'\u2193';dirBtn.title=t;dirBtn.setAttribute('aria-label',t);}"
			+ "function per(){if(root.classList.contains('ftcx-list'))return " + FacetedPage.GROUP_LIST_ROWS + ";var p=root.querySelector('.ftcx-probe'),t=p?getComputedStyle(p).gridTemplateColumns:'',n=t&&t!=='none'&&t.indexOf('repeat')<0?t.split(' ').length:3;return " + FacetedPage.GROUP_CARD_ROWS + "*Math.max(1,n);}"
			+ "function apply(){var terms=ftTerms(q.value),shown=0;"
			+ "cards.forEach(function(c){var ok=passes(c,terms,null);c.hidden=!ok;if(ok)shown++;});"
			+ "filters.forEach(function(f){var k=f.dataset.filter,counts={},all=f.querySelector('[data-value=\"\"]'),os=opts(f);"
			+ "if(srv)counts=(srv.counts||{})[k]||{};else cards.forEach(function(c){if(passes(c,terms,k))vals(c,k).forEach(function(v){counts[v]=(counts[v]||0)+1;});});"
			+ "os.forEach(function(o){var v=o.dataset.value,n=counts[v]||0,on=has(state[k],v),i=o.querySelector('i'),cb=o.querySelector('input');o.dataset.n=n;if(i)i.textContent=n;o.classList.toggle('ftcx-zero',!n&&!on);o.classList.toggle('active',on);if(cb)cb.checked=on;else o.setAttribute('aria-pressed',on?'true':'false');});"
			+ "if(all)all.classList.toggle('active',!state[k].length);"
			+ "var hn=f.querySelector('.ftcx-facet-n');if(hn)hn.textContent=state[k].length?state[k].length:'';"
			+ "var list=f.querySelector('.ftcx-opts');if(!list)return;var find=f.querySelector('.ftcx-find'),ft=find?ftTerms(find.value):[],top=+f.dataset.top||6,i=0,extra=0;"
			+ "os.sort(function(a,b){return (has(state[k],b.dataset.value)-has(state[k],a.dataset.value))||((+b.dataset.n)-(+a.dataset.n))||((+a.dataset.order)-(+b.dataset.order));});"
			+ "os.forEach(function(o){list.appendChild(o);var l=ftFold(o.dataset.label),m=ft.every(function(t){return l.indexOf(t)>=0;});var vis=m&&(ft.length>0||expanded[k]||i<top||has(state[k],o.dataset.value));if(m){i++;if(!vis)extra++;}o.hidden=!vis;});"
			+ "var mb=f.querySelector('.ftcx-moreopts');mb.hidden=ft.length>0||(!extra&&!expanded[k]);mb.textContent=expanded[k]?mb.dataset.less:mb.dataset.tpl.replace('{0}',extra);});"
			+ "groups.forEach(function(g){g.hidden=!g.querySelector('.ftmk-card:not([hidden])');});"
			+ "var s=sort.value,d=sdir(),lim0=per();"
			+ "groups.forEach(function(g){var grid=g.querySelector('.ftmk-grid'),v=Array.prototype.slice.call(grid.querySelectorAll('.ftmk-card:not([hidden])'));"
			+ "v.sort(function(a,b){if(s==='name')return d*(a.dataset.name<b.dataset.name?-1:a.dataset.name>b.dataset.name?1:0);return d*((+(a.dataset[s]||0))-(+(b.dataset[s]||0)));});"
			+ "v.forEach(function(c){grid.appendChild(c);});var lim=limits[g.dataset.group]||lim0;v.forEach(function(c,i){c.classList.toggle('ftcx-cut',i>=lim);});"
			+ "var n=g.querySelector('[data-groupcount]'),gt=srv&&srv.groups&&srv.groups[g.dataset.group]!=null?srv.groups[g.dataset.group]:v.length;if(n)n.textContent=gt;g.hidden=!v.length;g.dataset.n=gt;"
			+ "var b=g.querySelector('.ftcx-showmore'),rest=v.length-lim;b.hidden=rest<=0;if(rest>0)b.textContent=b.dataset.tpl.replace('{0}',Math.min(3*lim0,rest)).replace('{1}',rest);});"
			+ "groups.slice().sort(function(a,b){return ((+b.dataset.pin)-(+a.dataset.pin))||((+b.dataset.pin)?((+a.dataset.order)-(+b.dataset.order)):0)||((+b.dataset.n)-(+a.dataset.n))||((+a.dataset.order)-(+b.dataset.order));}).forEach(function(g){main.appendChild(g);});"
			+ "var html='',nf=0;filters.forEach(function(f){var k=f.dataset.filter;state[k].forEach(function(v){var o=opts(f).filter(function(x){return x.dataset.value===v;})[0];nf++;"
			+ "html+='<span class=\"ftcx-chip\">'+esc(f.dataset.label)+' : '+esc(o?o.dataset.label:v)+'<button type=\"button\" data-remove=\"'+esc(k)+'\" data-remove-value=\"'+esc(v)+'\" aria-label=\"" + MarketplaceUserService.js(FacetedPage.esc(this.message("explorer.removeFilter"))) + "\">&#215;</button></span>';});});"
			+ "document.getElementById('ftcxChips').innerHTML=html;document.getElementById('ftcxClear').hidden=!(nf||q.value.trim());"
			+ "document.getElementById('ftmkEmpty').style.display=shown?'none':'block';var tot=srv?(srv.total||0):cards.length;document.getElementById('ftcxCount').textContent=shown+' / '+tot+' '+(tot>1?'" + MarketplaceUserService.js(this.message("marketplace.results")) + "':'" + MarketplaceUserService.js(this.message("marketplace.result")) + "');badgeCount();serverNotice();}"
			+ "function changed(){limits={};if(srv){ask(0,false);return;}apply();}function relayout(){limits={};apply();}"
			+ FacetedPage.SERVER_JS
			+ "function toggle(k,v,on){var a=state[k],i=a.indexOf(v);if(on&&i<0)a.push(v);if(!on&&i>=0)a.splice(i,1);changed();}"
			+ "function select(k,v){if(state[k]===undefined)return;state[k]=[v];}"
			+ "root.addEventListener('change',function(e){var t=e.target,o=t.closest?t.closest('.ftcx-opt'):null;if(!o)return;toggle(o.closest('[data-filter]').dataset.filter,o.dataset.value,t.checked);});"
			+ "root.addEventListener('input',function(e){if(e.target.classList.contains('ftcx-find'))apply();});"
			+ "root.addEventListener('click',function(e){var b=e.target.closest?e.target.closest('button'):null;if(!b||!root.contains(b))return;var f=b.closest('[data-filter]');"
			+ "if(b.dataset.remove!==undefined){toggle(b.dataset.remove,b.dataset.removeValue,false);}"
			+ "else if(b.id==='ftcxClear'){for(var k in state)state[k]=[];q.value='';root.querySelectorAll('.ftcx-find').forEach(function(x){x.value='';});changed();}"
			+ "else if(b.dataset.srvMore!==undefined&&srv){ask(srv.loaded||cards.length,false);}"
			+ "else if(b.classList.contains('ftcx-showmore')){var g=b.closest('.ftmk-group').dataset.group;limits[g]=(limits[g]||per())+3*per();apply();}"
			+ "else if(b.classList.contains('ftcx-moreopts')){expanded[f.dataset.filter]=!expanded[f.dataset.filter];apply();}"
			+ "else if(b.classList.contains('ftcx-facet-h')){var c=f.classList.toggle('ftcx-folded');b.setAttribute('aria-expanded',c?'false':'true');}"
			+ "else if(f&&f.classList.contains('ftcx-pills')&&b.dataset.value!==undefined){var k2=f.dataset.filter;if(b.dataset.value==='')state[k2]=[];else{toggle(k2,b.dataset.value,!has(state[k2],b.dataset.value));return;}changed();}});"
			+ "var more=document.getElementById('ftcxMore'),tog=document.getElementById('ftcxMoreToggle'),badge=document.getElementById('ftcxActive');"
			+ "function setMore(open){if(!more||!tog)return;more.hidden=!open;tog.setAttribute('aria-expanded',open?'true':'false');tog.querySelector('span').textContent=open?tog.dataset.less:tog.dataset.more;S.set('local','ftcxMoreOpen','',open);}"
			+ "function badgeCount(){var rb=railBtn?railBtn.querySelector('b'):null;if(rb&&rail){var m=0;rail.querySelectorAll('[data-filter]').forEach(function(r){if(state[r.dataset.filter].length)m++;});rb.textContent=m;rb.hidden=!m;}"
			+ "if(!badge||!more)return;var n=0;more.querySelectorAll('[data-filter]').forEach(function(r){if(state[r.dataset.filter].length)n++;});badge.textContent=n;badge.hidden=!n;}"
			+ "if(!more||!more.querySelector('[data-filter]')){if(tog)tog.hidden=true;more=null;}else if(tog){tog.addEventListener('click',function(){setMore(more.hidden);});var open=S.get('local','ftcxMoreOpen')===true;setMore(open);}"
			+ "var qt=0;q.addEventListener('input',function(){if(!srv){changed();return;}clearTimeout(qt);qt=setTimeout(changed,400);});sort.addEventListener('change',function(){dir=0;showDir();if(srv)changed();else apply();});"
			+ "if(dirBtn)dirBtn.addEventListener('click',function(){dir=-sdir();showDir();if(srv)changed();else apply();});showDir();"
			+ "var rail=document.getElementById('ftcxRail'),railBtn=document.getElementById('ftcxRailToggle');"
			+ "function setRail(show,save){root.classList.toggle('ftcx-norail',!show);if(railBtn){railBtn.setAttribute('aria-expanded',show?'true':'false');railBtn.title=show?railBtn.dataset.hide:railBtn.dataset.show;railBtn.classList.toggle('active',show);}if(save)S.set('local','ftcxRail','',show);}"
			+ "if(railBtn&&rail){railBtn.addEventListener('click',function(){setRail(root.classList.contains('ftcx-norail'),true);relayout();});var shown=S.get('local','ftcxRail')!==false;setRail(shown,false);}"
			+ "root.ftFacets={select:function(k,v){select(k,v);if(more&&more.querySelector('[data-filter=\"'+k+'\"]'))setMore(true);},changed:changed,apply:apply,relayout:relayout,"
			+ "server:!!srv,recount:function(){if(srv&&!(state.fav||[]).length)ask(0,true);else changed();},onCards:function(fn){hooks.push(fn);fn(root);}};apply();})();";
	}
}
