package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.Favorites;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.Column;
import com.on.ebx.catalog.core.CatalogPaths.Source;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.UIBodyWriter;
import com.orchestranetworks.ui.UIButtonSpecNavigation;
import com.orchestranetworks.ui.UIButtonSpecSubmit;
import com.orchestranetworks.userservice.UserServiceEvent;
import com.orchestranetworks.userservice.UserServiceEventContext;
import com.orchestranetworks.ui.perspective.Perspective;
import com.orchestranetworks.ui.perspective.PerspectiveAction;
import com.orchestranetworks.ui.perspective.PerspectiveActionItem;
import com.orchestranetworks.ui.perspective.PerspectiveItem;
import com.orchestranetworks.ui.perspective.PerspectiveItemContainer;
import com.orchestranetworks.ui.perspective.PerspectiveItemWithIcon;
import com.orchestranetworks.ui.perspective.PerspectiveSectionItem;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserServiceAjaxContext;
import com.orchestranetworks.userservice.UserServiceAjaxRequest;
import com.orchestranetworks.userservice.UserServiceAjaxResponse;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.UserServiceDisplayConfigurator;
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
 * The catalog explorers (assets, sources): the same page construction as the marketplace — one
 * HTML page, client-side search / filters / sort over data attributes computed server-side, cards
 * that open the native record in the same workspace — but over the whole inventory, for the
 * people who maintain it rather than the people who shop in it. The two modes share the CSS of
 * the marketplace ({@code ftmk-*}) plus {@code explorer.css}.
 * <p>
 * Navigation: a source card jumps to the asset explorer filtered on that source (the filter is
 * handed over through sessionStorage, the target URL is the perspective action of the asset
 * explorer when the page runs in a perspective); every card records where it was opened from so
 * that the record form's Close button comes back here ({@link FormHtml#contextualReturn}).
 * <p>
 * Volume (audit D-05 at 100,000 assets and more): when the table holds more rows than the page shows, the page switches to
 * server mode ({@link FacetedPage#serverAttributes}): the facets, their counts, the search and the sort run on the server over
 * EVERY row, through a compact index kept per dataset and reader until a table it reads changes ({@link FacetIndex},
 * {@link CatalogFacts}, {@link IndexCache}), and "show more" asks for the next page by offset through {@link #queryRequest}.
 * The cards of a page read what they show in one keyed request per table (sources, domains, tags, members, columns), never a
 * whole reference table nor a lookup per row.
 */
public final class CatalogExplorerUserService implements UserService<TableViewEntitySelection>
{
	static final String ASSETS = "assets";
	static final String SOURCES = "sources";
	static final String PRODUCTS = "products";
	static final String FILTER_KEY = "ftcxFilter";
	/** Column rows one rendering reads for the assets of its window; beyond, the figures drawn from columns are partial and the page says so. */
	static final int MAX_COLUMNS = 100000;
	/** Ids of one search or scope in one predicate. */
	static final int MAX_IDS = 500;
	/** Member assets of the products of one window that one rendering looks up (names searched, trust scores). */
	static final int MAX_MEMBERS = 2000;

	final String mode;
	Adaptation dataset;
	Locale locale = Locale.ENGLISH;
	FacetedPage page = new FacetedPage(Locale.ENGLISH, "");
	String assetExplorerURI;
	String sourceExplorerURI;
	String productExplorerURI;
	/** Asset id → the space-separated tokens of the data products it belongs to (asset explorer's product facet). */
	Map<String, String> assetProducts = new HashMap<String, String>();
	Session session;
	/** What the user asked of the window on the table (audit D-05): server search, limit, scope. */
	final WindowState win = new WindowState();
	/** Target keys the current user pinned, loaded at each rendering. */
	java.util.Set<String> favorites = new java.util.HashSet<String>();
	/** The last server search of a page in server mode: its words, the index it ran against, the keys it found. */
	String searchedQuery;
	Object searchedIndex;
	java.util.Set<String> searchedKeys;

	/** Server mode (audit D-05): the counts over the whole result and the cards from an offset ({@link #answer}). */
	final UserServiceAjaxRequest queryRequest = new UserServiceAjaxRequest()
	{
		@Override
		public void processRequest(final UserServiceAjaxContext pContext, final UserServiceAjaxResponse pResponse)
		{
			final CatalogExplorerUserService service = CatalogExplorerUserService.this;
			synchronized (service)
			{
				service.session = pContext.getSession();
				service.locale = service.session == null ? Locale.ENGLISH : service.session.getLocale();
				service.page = new FacetedPage(service.locale, BrowserStorage.userId(service.session));
				// rule of 2026-10-14: every AJAX call re-reads the reader's rights (session taken from the EBX context only)
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(service.session))
				{
					service.answer(FacetedPage.Ask.of(pContext), pResponse.getWriter());
				}
				catch (final RuntimeException failure)
				{
					pResponse.getWriter().add(FacetedPage.answerError(service.message("window.serverFailed")));
				}
			}
		}
	};

	/** The star: toggles the favorite of one card and answers its new state (see {@link Favorites#toggle}). */
	final UserServiceAjaxRequest favoriteRequest = new UserServiceAjaxRequest()
	{
		@Override
		public void processRequest(final UserServiceAjaxContext pContext, final UserServiceAjaxResponse pResponse)
		{
			final Favorites.Outcome outcome = Favorites.toggle(CatalogExplorerUserService.this.dataset, pContext.getSession(), CatalogExplorerUserService.this.favoriteType(), pContext.getParameter("key"));
			final Locale userLocale = pContext.getSession() == null ? Locale.ENGLISH : pContext.getSession().getLocale();
			pResponse.getWriter().add(Favorites.json(outcome, outcome.error == null ? null : FavoriteStars.errorText(userLocale, outcome.error)));
		}
	};

	CatalogExplorerUserService(final String pMode)
	{
		this.mode = pMode;
	}

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
		this.assetExplorerURI = this.actionURI(pContext.getCurrentPerspective(), AssetExplorerServiceDeclaration.SERVICE_NAME, CatalogPaths.ASSET);
		this.sourceExplorerURI = this.actionURI(pContext.getCurrentPerspective(), SourceExplorerServiceDeclaration.SERVICE_NAME, CatalogPaths.SOURCE);
		this.productExplorerURI = this.actionURI(pContext.getCurrentPerspective(), ProductExplorerServiceDeclaration.SERVICE_NAME, CatalogPaths.DATA_PRODUCT);
	}

	/** The perspective action running the given service, else the service on the native table view. */
	String actionURI(final Perspective pPerspective, final String pService, final Path pTable)
	{
		return CatalogExplorerUserService.actionURI(this.dataset, pPerspective, pService, pTable);
	}

	static String actionURI(final Adaptation pDataset, final Perspective pPerspective, final String pService, final Path pTable)
	{
		if (pPerspective != null)
		{
			final PerspectiveActionItem item = CatalogExplorerUserService.find(pPerspective.getSectionItems(), pService);
			if (item != null) return MarketplaceUserService.EBX_UI_BASE_URI + "ui/custom/" + MarketplaceUserService.pathSegment(pPerspective.getName()) + "/action/" + item.getId();
		}
		return MarketplaceUserService.appendQuery(FormHtml.tableURI(pDataset, pTable), "service=" + pService + "&serviceMode=TABLE_VIEW");
	}

	static PerspectiveActionItem find(final List<? extends PerspectiveItem> pItems, final String pService)
	{
		if (pItems == null) return null;
		for (final PerspectiveItem item : pItems)
		{
			if (item instanceof PerspectiveActionItem)
			{
				final PerspectiveAction action = ((PerspectiveActionItem) item).getAction();
				final Map<String, String> params = action == null ? null : action.getParameters();
				if (params != null && pService.equals(params.get("service"))) return (PerspectiveActionItem) item;
				final String key = action == null || action.getServiceKey() == null ? "" : action.getServiceKey().format();
				if (key.endsWith("@" + pService)) return (PerspectiveActionItem) item;
			}
			if (item instanceof PerspectiveItemContainer)
			{
				final List<PerspectiveItemWithIcon> children = ((PerspectiveItemContainer) item).getItems();
				final PerspectiveActionItem found = CatalogExplorerUserService.find(children, pService);
				if (found != null) return found;
			}
		}
		return null;
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pConfigurator)
	{
		this.locale = pContext.getSession().getLocale();
		this.session = pContext.getSession();
		this.page = new FacetedPage(this.locale, BrowserStorage.userId(this.session));
		pConfigurator.setTitle(this.message("explorer." + this.mode + ".label"));
		final UIButtonSpecNavigation close = pConfigurator.newCloseButton();
		close.setAskBeforeLeavingModifiedForm(false);
		// the window's hidden submit button (audit D-05): the page's own buttons click it to post a server search or a wider limit
		final UIButtonSpecSubmit window = pConfigurator.newSubmitButton("Search", new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				CatalogExplorerUserService.this.win.read(pEventContext);
				return null;
			}
		});
		window.setId(FacetedPage.WINDOW_SUBMIT_ID);
		pConfigurator.setLeftButtons(window);
		pConfigurator.setRightButtons(close);
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext)); // audit D-26: the colours of the perspective that displays the screen
				// rule of 2026-10-14: the field layer of the reader's rights for the whole rendering (FormHtml.value consults it)
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPaneContext.getSession()))
				{
					CatalogExplorerUserService.this.session = pPaneContext.getSession();
					CatalogExplorerUserService.this.favorites = Favorites.keys(CatalogExplorerUserService.this.dataset, CatalogExplorerUserService.this.session, CatalogExplorerUserService.this.favoriteType());
					if (CatalogExplorerUserService.SOURCES.equals(CatalogExplorerUserService.this.mode)) CatalogExplorerUserService.this.writeSources(pWriter);
					else if (CatalogExplorerUserService.PRODUCTS.equals(CatalogExplorerUserService.this.mode)) CatalogExplorerUserService.this.writeProducts(pWriter);
					else CatalogExplorerUserService.this.writeAssets(pWriter);
				}
			}
		});
	}

	// ------------------------------------------------------------------ shared bits

	String message(final String pKey, final Object... pArgs)
	{
		return Messages.get(CatalogExplorerUserService.class, this.locale, pKey, pArgs);
	}

	static String esc(final String pText)
	{
		return MarketplaceUserService.escape(pText);
	}

	/** The field layer of the reader's rights (rule of 2026-10-14): the one installed for this rendering or AJAX call. */
	com.on.ebx.catalog.ebx.FieldAccess access()
	{
		return com.on.ebx.catalog.ebx.FieldAccess.forSession(this.session);
	}

	/** Whether EBX hides this field of the table from the reader in the whole dataset (facets, sorts, flags and search drop it). */
	boolean hidden(final Path pTable, final Path pField)
	{
		return this.access().hidden(this.dataset, pTable, pField);
	}

	/** {@code pValues}, or nothing when the facet reads a hidden field (an empty facet is not drawn). */
	static Map<String, String> unless(final boolean pHidden, final Map<String, String> pValues)
	{
		return pHidden ? new LinkedHashMap<String, String>() : pValues;
	}

	/** The sorts of a page the reader may use: a sort that reads a hidden field is not offered (nor applied, see {@link #sortOf}). */
	String[] sorts(final String[] pSorts, final java.util.Set<String> pHidden)
	{
		final List<String> out = new ArrayList<String>();
		for (final String sort : pSorts) if (!pHidden.contains(sort)) out.add(sort);
		return out.toArray(new String[0]);
	}

	/** The sort the server applies: the one asked unless it reads a hidden field (then the name). */
	static String sortOf(final String pAsked, final java.util.Set<String> pHidden)
	{
		return pAsked == null || pHidden.contains(pAsked) ? FacetIndex.NAME : pAsked;
	}

	/** The last index masked for this reader by {@link #exact}, its masks and the result (one request asks it several times). */
	private FacetIndex exactSource;
	private Map<String, FacetIndex.RowMask> exactMasks;
	private FacetIndex exactResult;

	/**
	 * Second pass of 2026-10-14: the index of the current mode as the reader sees it record by record. The index itself is
	 * built at the dataset level of the field rules; the fields EBX hides on single records (record-dependent rules) are
	 * applied here to the counts, the sorts, the names and the groups ({@link IndexCache#recordMasks}, kept 60 s with the
	 * visible keys, at most {@link IndexCache#EXACT_MAX_RECORDS} records per table: beyond, the dataset-level answer, logged once).
	 */
	FacetIndex exact(final FacetIndex pFacets)
	{
		final boolean sources = CatalogExplorerUserService.SOURCES.equals(this.mode), products = CatalogExplorerUserService.PRODUCTS.equals(this.mode);
		final ExplorerRights.MaskSpec spec = sources ? ExplorerRights.SOURCE_MASK : products ? ExplorerRights.PRODUCT_MASK : ExplorerRights.ASSET_MASK;
		final Map<String, FacetIndex.RowMask> masks = IndexCache.recordMasks(this.mode == null ? "assets" : this.mode, this.dataset, spec.table, this.session, spec.fields(),
			new IndexCache.Masker()
			{
				@Override
				public FacetIndex.RowMask mask(final Adaptation pRecord, final java.util.Set<Path> pHidden)
				{
					return spec.mask(pRecord, pHidden);
				}
			});
		if (pFacets == this.exactSource && masks == this.exactMasks && this.exactResult != null) return this.exactResult;
		this.exactSource = pFacets;
		this.exactMasks = masks;
		this.exactResult = pFacets.masked(masks);
		return this.exactResult;
	}

	/** The keys of the table the reader may read now (kept 60 s, {@link IndexCache#visibleKeys}) intersected with the search keys. */
	java.util.Set<String> allowed(final Path pTable, final java.util.Set<String> pSearchKeys)
	{
		return IndexCache.restrict(pSearchKeys, IndexCache.visibleKeys(this.dataset, pTable, this.session));
	}

	String favoriteType()
	{
		return CatalogExplorerUserService.SOURCES.equals(this.mode) ? Favorites.SOURCE : CatalogExplorerUserService.PRODUCTS.equals(this.mode) ? Favorites.DATA_PRODUCT : Favorites.ASSET;
	}

	String favoriteFlag(final Adaptation pRecord)
	{
		return this.favorites.contains(pRecord.getOccurrencePrimaryKey().format()) ? "1" : "0";
	}

	/** The star button of a card; the page script toggles it through {@link #favoriteRequest}. */
	String star(final Adaptation pRecord)
	{
		final String key = pRecord.getOccurrencePrimaryKey().format();
		return FavoriteStars.button(this.locale, this.favoriteType(), key, this.favorites.contains(key));
	}

	/** The first facet of the rail: keeps only the favorites; its count is the number of favorites among the cards shown. */
	void favoriteFacet(final UserServicePaneWriter pWriter)
	{
		final Map<String, String> mine = new LinkedHashMap<String, String>();
		mine.put("1", this.message("favorite.mine"));
		this.page.facet(pWriter, "fav", this.message("favorite.filter"), mine, 1);
	}

	/** The label of an enumerated value, from the schema of the record. */
	String enumLabel(final Adaptation pRecord, final Path pPath)
	{
		return FormHtml.stripTags(FormHtml.display(pRecord, pPath, this.locale));
	}

	/** The label of an enumerated value of a table, without a record (filter chips). */
	String enumLabel(final Path pTable, final Path pField, final String pValue)
	{
		final SchemaNode node = this.dataset.getSchemaNode().getNode(pTable).getTableOccurrenceRootNode().getNode(pField);
		if (node == null) return pValue;
		try
		{
			return node.displayOccurrence(pValue, true, this.dataset.createValueContext(), this.locale);
		}
		catch (final RuntimeException ex)
		{
			return pValue;
		}
	}

	void head(final UserServicePaneWriter pWriter)
	{
		FacetedPage.stylesheets(pWriter);
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/explorer.css")).add("?v=8\"/>");
		pWriter.add("<span id=\"ftcxFavEndpoint\" hidden data-url=\"").add(CatalogExplorerUserService.esc(pWriter.getURLForAjaxRequest(this.favoriteRequest))).add("\"></span>");
	}

	/**
	 * Opens the page: rail toggle, search, sort, view toggle and advanced-filter toggle on one line (the search box takes
	 * the room), then the folded advanced panel ({@link FacetedPage}).
	 */
	void openTools(final UserServicePaneWriter pWriter, final String pSearchKey, final String[] pSorts)
	{
		this.openTools(pWriter, pSearchKey, pSorts, "");
	}

	/** The same, with an action at the end of the search row ("New source"). */
	void openTools(final UserServicePaneWriter pWriter, final String pSearchKey, final String[] pSorts, final String pAction)
	{
		pWriter.add("<div class=\"ftmk-tools\"><div class=\"ftmk-search-row\">");
		this.page.railToggle(pWriter);
		pWriter.add("<label class=\"ftmk-search\"><span>&#128269;</span><input id=\"ftcxSearch\" type=\"search\" value=\"").add(CatalogExplorerUserService.esc(this.win.query)).add("\" placeholder=\"").add(CatalogExplorerUserService.esc(this.message(pSearchKey))).add("\"/></label>");
		final Map<String, String> sorts = new LinkedHashMap<String, String>();
		for (final String sort : pSorts) sorts.put(sort, this.message("explorer.sort." + sort));
		this.page.sortControl(pWriter, "ftcxSort", sorts);
		pWriter.add("<span class=\"ftcx-views\"><button type=\"button\" class=\"active\" data-view=\"cards\" title=\"").add(CatalogExplorerUserService.esc(this.message("explorer.view.cards"))).add("\">&#9638;</button><button type=\"button\" data-view=\"list\" title=\"")
			.add(CatalogExplorerUserService.esc(this.message("explorer.view.list"))).add("\">&#9776;</button></span>");
		this.page.advancedToggle(pWriter);
		pWriter.add(pAction).add("</div>");
		this.page.openAdvanced(pWriter);
	}

	/** The links shown on the active-filter line: the other explorer and the native table. */
	String links(final String pTableViewURI, final String pOtherURI, final String pOtherKey)
	{
		return "<a class=\"ftcx-link\" target=\"_top\" href=\"" + CatalogExplorerUserService.esc(pOtherURI) + "\">" + CatalogExplorerUserService.esc(this.message(pOtherKey)) + "</a>"
			// 2026-12-01: the native table view stays in the perspective the explorer runs in (the page script rewrites the link
			// like the record links). A /ui/custom/<perspective>/data/<table>
			// URL matching no menu action can draw the menu items on top of each other until the next full reload.
			+ "<a class=\"ftcx-link\" target=\"_top\" title=\"" + CatalogExplorerUserService.esc(this.message("explorer.tableView.title")) + "\" href=\""
			+ CatalogExplorerUserService.esc(pTableViewURI) + "\">" + CatalogExplorerUserService.esc(this.message("explorer.tableView")) + "</a>";
	}

	static void bump(final Map<String, Integer> pCounts, final String pKey)
	{
		pCounts.put(pKey, Integer.valueOf(pCounts.containsKey(pKey) ? pCounts.get(pKey).intValue() + 1 : 1));
	}

	void fact(final UIBodyWriter pWriter, final String pKey, final String pValue)
	{
		if (pValue == null || pValue.isEmpty()) return;
		pWriter.add("<div><dt>").add(CatalogExplorerUserService.esc(this.message(pKey))).add("</dt><dd>").add(CatalogExplorerUserService.esc(pValue)).add("</dd></div>");
	}

	static String origin(final Adaptation pRecord)
	{
		return pRecord.getContainerTable().getTablePath().format() + "|" + pRecord.getOccurrencePrimaryKey().format();
	}

	String dateLabel(final Object pDate)
	{
		return pDate instanceof Date ? FormHtml.date((Date) pDate, this.locale) : "";
	}

	// ------------------------------------------------------------------ the window (audit D-05)

	/** The hidden inputs of the window and, when the page holds only part of the table, the notice that says so. */
	void windowNotice(final UserServicePaneWriter pWriter, final ListWindow.View pView, final String pUnitKey, final boolean pColumnsCut)
	{
		this.page.windowInputs(pWriter, this.win.query, this.win.scope, this.win.limit);
		this.page.windowNotice(pWriter, pView, this.message(pUnitKey));
		if (pColumnsCut)
		{
			pWriter.add("<div class=\"ftmk-notice ftw-notice\" role=\"status\">").add(CatalogExplorerUserService.esc(this.message("window.columnsCut", ListWindow.count(CatalogExplorerUserService.MAX_COLUMNS)))).add("</div>");
		}
	}

	/** The predicate of the asset window: the server search words (in the asset's text, or in the name of one of its columns), and the scope. Null: every asset. */
	String assetFilter()
	{
		String filter = ExplorerReads.assetSearch(this.dataset, this.win.words(), CatalogExplorerUserService.MAX_IDS, this.session);
		final String kind = this.win.scopeKind(), value = this.win.scopeValue();
		if ("source".equals(kind)) filter = ListWindow.and(filter, Asset.SOURCE.format() + "=" + ListWindow.quote(value));
		else if ("product".equals(kind))
		{
			// the scope is a key posted by the page: only a product the reader may read gives its members (rule of 2026-10-14)
			final Adaptation found = this.dataset.getTable(CatalogPaths.DATA_PRODUCT).lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(value));
			final Adaptation product = this.access().readable(found) ? found : null;
			final java.util.Set<String> members = new java.util.LinkedHashSet<String>();
			if (product != null && FormHtml.value(product, CatalogPaths.DataProduct.ASSETS) instanceof List)
			{
				for (final Object id : (List<?>) FormHtml.value(product, CatalogPaths.DataProduct.ASSETS))
				{
					if (members.size() >= CatalogExplorerUserService.MAX_IDS) break;
					members.add(String.valueOf(id));
				}
			}
			// audit D-07: the members are asset keys (strings), quoted; no member matches no asset (a key is never null)
			final String ids = ListWindow.anyOf(Asset.ASSET_KEY, members);
			filter = ListWindow.and(filter, ids == null ? "osd:is-null(" + Asset.ASSET_KEY.format() + ")" : ids);
		}
		return filter;
	}

	/** The faceted client side ({@link FacetedPage#script}), then what only the explorers do. */
	void script(final UserServicePaneWriter pWriter, final String pFilterAttr)
	{
		final String user = BrowserStorage.userId(this.session);
		pWriter.addJS_cr(BrowserStorage.open(this.session));
		pWriter.addJS_cr(FormHtml.perspectiveLinks(user));
		pWriter.addJS_cr(this.page.script(".ftcx", "ftcxSearch", "ftcxSort", "flags", "product", "channel"));
		pWriter.addJS_cr(FacetedPage.windowScript(".ftcx", "ftcxSearch"));
		pWriter.addJS_cr("(function(){var root=document.querySelector('.ftcx'),F=root.ftFacets,S=" + BrowserStorage.store(user) + ";"
			+ "root.querySelectorAll('.ftcx-views button').forEach(function(b){b.addEventListener('click',function(){root.classList.toggle('ftcx-list',b.dataset.view==='list');root.querySelectorAll('.ftcx-views button').forEach(function(x){x.classList.toggle('active',x===b);});S.set('local','ftcxView','',b.dataset.view);F.relayout();});});"
			+ "var v=S.get('local','ftcxView');if(v==='list'){var lb=root.querySelector('.ftcx-views button[data-view=list]');if(lb)lb.click();}"
			// the buttons of the cards: bound now, and on every card the server adds (server mode)
			+ "F.onCards(function(root){"
			+ "root.querySelectorAll('.ftmk-card[data-origin]').forEach(function(card){card.querySelectorAll('a[target=_top]').forEach(function(a){a.addEventListener('click',function(){S.set('session','" + FormHtml.ORIGIN_KEY + "','',{id:card.dataset.origin,url:window.top.location.href});});});});"
			+ "root.querySelectorAll('[data-browse-source],[data-browse-product]').forEach(function(b){b.addEventListener('click',function(){var f=b.dataset.browseSource?{source:b.dataset.browseSource}:{product:b.dataset.browseProduct};S.set('session','" + CatalogExplorerUserService.FILTER_KEY + "','',f);window.top.location.href=b.dataset.href;});});"
			+ FavoriteStars.JS
			+ "root.querySelectorAll('[data-icon-fallback]').forEach(function(i){function fallback(){var f=i.getAttribute('data-icon-fallback');if(i.getAttribute('src')!==f)i.src=f;else i.hidden=true;}i.addEventListener('error',fallback);if(i.complete&&!i.naturalWidth)fallback();});"
			+ FormHtml.serviceReturnJs(user)
			+ "root.querySelectorAll('[data-jump-source]').forEach(function(b){b.addEventListener('click',function(e){e.preventDefault();F.select('source',b.dataset.jumpSource);F.changed();window.scrollTo(0,0);});});"
			+ FormHtml.perspectiveLinks(user)
			+ "});"
			// a filter handed over by another explorer (sessionStorage): posted as a scope when the page holds part of the table, else selected
			+ "try{var f=S.take('session','" + CatalogExplorerUserService.FILTER_KEY + "');if(f&&(f.source||f.product)&&root.dataset.cut==='1'&&root.ftWindow&&!root.ftWindow.scope()){root.ftWindow.go('','',f.source?'source:'+f.source:'product:'+f.product);f=null;}if(f){var any=false;for(var fk in f){if(f[fk]){F.select(fk,f[fk]);any=true;}}if(any)F.changed();}}catch(e){}"
			+ "})();");
	}

	// ------------------------------------------------------------------ assets

	/** What the asset cards of one page need besides the assets themselves, read for those assets only (audit D-05). */
	static final class AssetCards
	{
		/** The sources of the assets, by id, ordered by label. */
		final Map<String, Adaptation> sources = new LinkedHashMap<String, Adaptation>();
		/** The domains of the assets, by code, in the catalog's display order. */
		final Map<String, Adaptation> domains = new LinkedHashMap<String, Adaptation>();
		final Map<String, String> tagLabels = new HashMap<String, String>();
		final Map<String, String> tagFamilies = new HashMap<String, String>();
		final Map<String, int[]> columnStats = new HashMap<String, int[]>();
		final Map<String, StringBuilder> columnWords = new HashMap<String, StringBuilder>();
		final Map<String, List<String>> columnTags = new HashMap<String, List<String>>();
		final Map<String, List<Adaptation>> columnRows = new HashMap<String, List<Adaptation>>();
		final boolean[] columnsCut = new boolean[1];
		com.on.ebx.catalog.ebx.People.Cache people;
	}

	/** The people of the catalog (names of owners and stewards), read once and kept until the Person table changes. */
	com.on.ebx.catalog.ebx.People.Cache people()
	{
		final Adaptation ds = this.dataset;
		return IndexCache.get(IndexCache.key("people", ds, this.session, CatalogPaths.PERSON), IndexCache.token(ds, CatalogPaths.PERSON), new IndexCache.Builder<com.on.ebx.catalog.ebx.People.Cache>()
		{
			@Override
			public com.on.ebx.catalog.ebx.People.Cache build()
			{
				return new com.on.ebx.catalog.ebx.People.Cache(ds, CatalogExplorerUserService.this.session);
			}
		});
	}

	/** The domains of a table, by code, in the catalog's display order (one keyed read of the codes asked). */
	Map<String, Adaptation> domains(final java.util.Collection<String> pCodes)
	{
		final List<Adaptation> rows = new ArrayList<Adaptation>(ExplorerReads.byKey(this.dataset.getTable(CatalogPaths.DOMAIN), CatalogPaths.Domain.CODE, pCodes, this.session).values());
		Collections.sort(rows, new Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation a, final Adaptation b)
			{
				return MarketplaceUserService.number(FormHtml.value(a, CatalogPaths.Domain.DISPLAY_ORDER)) - MarketplaceUserService.number(FormHtml.value(b, CatalogPaths.Domain.DISPLAY_ORDER));
			}
		});
		final Map<String, Adaptation> out = new LinkedHashMap<String, Adaptation>();
		for (final Adaptation d : rows) out.put(FormHtml.str(d, CatalogPaths.Domain.CODE), d);
		return out;
	}

	/** The sources of the ids asked, by id, ordered by label (one keyed read). */
	Map<String, Adaptation> sources(final java.util.Collection<String> pIds)
	{
		final List<Adaptation> rows = new ArrayList<Adaptation>(ExplorerReads.byKey(this.dataset.getTable(CatalogPaths.SOURCE), Source.ID, pIds, this.session).values());
		Collections.sort(rows, new Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation a, final Adaptation b)
			{
				return FormHtml.text(a, Source.LABEL).compareTo(FormHtml.text(b, Source.LABEL));
			}
		});
		final Map<String, Adaptation> out = new LinkedHashMap<String, Adaptation>();
		for (final Adaptation s : rows) out.put(FormHtml.str(s, Source.ID), s);
		return out;
	}

	/** The labels and families of the tags asked (one keyed read). */
	void tags(final java.util.Collection<String> pCodes, final Map<String, String> pLabels, final Map<String, String> pFamilies)
	{
		for (final Adaptation t : ExplorerReads.byKey(this.dataset.getTable(CatalogPaths.TAG), CatalogPaths.Tag.CODE, pCodes, this.session).values())
		{
			pLabels.put(FormHtml.str(t, CatalogPaths.Tag.CODE), FormHtml.str(t, CatalogPaths.Tag.LABEL));
			pFamilies.put(FormHtml.str(t, CatalogPaths.Tag.CODE), FormHtml.str(t, CatalogPaths.Tag.FAMILY));
		}
	}

	/** Reads what the cards of these assets show: their columns, and the sources, domains and tags they name (never a whole table). */
	AssetCards assetCards(final List<Adaptation> pAssets)
	{
		final AssetCards cards = new AssetCards();
		final List<String> assetIds = new ArrayList<String>();
		final java.util.Set<String> sourceIds = new java.util.HashSet<String>(), domainCodes = new java.util.HashSet<String>(), tagCodes = new java.util.HashSet<String>();
		for (final Adaptation a : pAssets)
		{
			assetIds.add(a.getOccurrencePrimaryKey().format());
			sourceIds.add(FormHtml.text(a, Asset.SOURCE));
			domainCodes.add(FormHtml.text(a, Asset.DOMAIN));
			final Object own = FormHtml.value(a, Asset.TAGS);
			if (own instanceof List) for (final Object t : (List<?>) own) tagCodes.add(String.valueOf(t));
		}
		// columns per asset: count, drift, tags, names (search)
		for (final Adaptation c : ExplorerReads.whereIn(this.dataset.getTable(CatalogPaths.COLUMN), Column.ASSET, false, assetIds, null, CatalogExplorerUserService.MAX_COLUMNS, cards.columnsCut, this.session))
		{
			final String asset = FormHtml.str(c, Column.ASSET);
			if (!cards.columnStats.containsKey(asset))
			{
				cards.columnRows.put(asset, new ArrayList<Adaptation>());
				cards.columnStats.put(asset, new int[3]);
				cards.columnWords.put(asset, new StringBuilder());
				cards.columnTags.put(asset, new ArrayList<String>());
			}
			cards.columnRows.get(asset).add(c);
			final int[] stats = cards.columnStats.get(asset);
			stats[0]++;
			if (Boolean.TRUE.equals(FormHtml.value(c, Column.DRIFT_FLAG))) stats[1]++;
			// UX-004: figures without a recorded date still count as a profile
			if (com.on.ebx.catalog.ebx.ProfileDates.hasFigures(FormHtml.value(c, Column.LAST_PROFILED_AT), FormHtml.value(c, Column.LAST_NULL_RATE), FormHtml.value(c, Column.LAST_DISTINCT_COUNT))) stats[2]++;
			cards.columnWords.get(asset).append(' ').append(FormHtml.text(c, Column.NAME));
			final Object tags = FormHtml.value(c, Column.TAGS);
			if (tags instanceof List) for (final Object t : (List<?>) tags)
			{
				if (!cards.columnTags.get(asset).contains(String.valueOf(t))) cards.columnTags.get(asset).add(String.valueOf(t));
				tagCodes.add(String.valueOf(t));
			}
		}
		cards.sources.putAll(this.sources(sourceIds));
		cards.domains.putAll(this.domains(domainCodes));
		this.tags(tagCodes, cards.tagLabels, cards.tagFamilies);
		cards.people = this.people();
		return cards;
	}

	/** One group per source (the page orders them by size), then the assets without a known source. */
	void writeAssetGroups(final UIBodyWriter pWriter, final List<Adaptation> pAssets, final AssetCards pCards)
	{
		final List<String> order = new ArrayList<String>(pCards.sources.keySet());
		order.add("");
		int groupOrder = 0;
		for (final String sourceId : order)
		{
			boolean opened = false;
			for (final Adaptation a : pAssets)
			{
				final String assetSource = FormHtml.text(a, Asset.SOURCE);
				if (!sourceId.equals(assetSource) && !(sourceId.isEmpty() && !pCards.sources.containsKey(assetSource))) continue;
				if (!opened)
				{
					final Adaptation s = pCards.sources.get(sourceId);
					this.page.openGroup(pWriter, sourceId.isEmpty() ? "none" : sourceId, groupOrder++, false);
					if (s == null) pWriter.add(CatalogExplorerUserService.esc(this.message("explorer.noSource")));
					else
					{
						pWriter.add("<span class=\"ftcx-pf ftcx-pf-").add(CatalogExplorerUserService.esc(FormHtml.text(s, Source.PLATFORM).toLowerCase(Locale.ENGLISH))).add("\">").add(CatalogExplorerUserService.esc(this.enumLabel(s, Source.PLATFORM))).add("</span> ")
							.add("<a target=\"_top\" href=\"").add(CatalogExplorerUserService.esc(FormHtml.recordURI(s))).add("\">").add(CatalogExplorerUserService.esc(FormHtml.text(s, Source.LABEL))).add("</a>")
							.add(" <small class=\"ftcx-env ftcx-env-").add(CatalogExplorerUserService.esc(FormHtml.text(s, Source.ENVIRONMENT).toLowerCase(Locale.ENGLISH))).add("\">").add(CatalogExplorerUserService.esc(this.enumLabel(s, Source.ENVIRONMENT))).add("</small>");
					}
					this.page.closeGroupHeading(pWriter, this.message("explorer.assetsWord"), s == null ? "" : FormHtml.text(s, Source.DESCRIPTION));
					opened = true;
				}
				this.assetCard(pWriter, a, pCards.sources, pCards.domains, pCards.tagLabels, pCards.tagFamilies, pCards.columnStats, pCards.columnWords, pCards.columnTags, pCards.columnRows, pCards.people);
			}
			if (opened) this.page.closeGroup(pWriter);
		}
	}

	java.util.Set<String> assetHiddenSorts()
	{
		return ExplorerRights.hidden(this.access(), this.dataset, ExplorerRights.ASSET_SORTS, null);
	}

	java.util.Set<String> sourceHiddenSorts()
	{
		return ExplorerRights.hidden(this.access(), this.dataset, ExplorerRights.SOURCE_SORTS, null);
	}

	java.util.Set<String> productHiddenSorts()
	{
		return ExplorerRights.hidden(this.access(), this.dataset, ExplorerRights.PRODUCT_SORTS, null);
	}

	/**
	 * Whether the reader may publish a port from the card: the REST route asks write access on the port record, and EBX's launch
	 * right on the publication workflow the port resolves to ({@link com.on.ebx.catalog.ebx.ProcessWorkflows#forPort}).
	 */
	boolean mayPublish(final Adaptation pPort)
	{
		final com.on.ebx.catalog.ebx.FieldAccess access = this.access();
		if (!access.active()) return true;
		try
		{
			final com.orchestranetworks.service.AccessPermission write = this.session.getPermissions().getNodeAccessPermission(pPort.getSchemaNode(), pPort);
			if (write == null || !write.isReadWrite()) return false;
			return access.mayLaunch(this.dataset.getHome().getRepository(), com.on.ebx.catalog.ebx.ProcessWorkflows.forPort(com.on.ebx.catalog.ebx.ProcessWorkflows.PORT_PUBLISH, pPort).publication);
		}
		catch (final RuntimeException unknown)
		{
			return false;
		}
	}

	/** The name of the owner of a source, from the people the reader may read (empty when the owner field is hidden). */
	String ownerName(final Adaptation pSource)
	{
		final String code = FormHtml.text(pSource, Path.parse("./owner"));
		return code.isEmpty() ? "" : this.people().name(code);
	}

	/** Whether the reader may open the asset explorer (the service permission EBX applies to its own menus). */
	boolean mayBrowseAssets()
	{
		return this.access().mayRun(AssetExplorerServiceDeclaration.SERVICE_KEY, this.dataset.getTable(CatalogPaths.ASSET));
	}

	/** The health flags of the asset explorer, value → label. */
	Map<String, String> assetFlagValues()
	{
		final Map<String, String> flagValues = new LinkedHashMap<String, String>();
		for (final String f : new String[] { "drift", "lowTrust", "unclassified", "undocumented", "notProfiled", "noDomain" }) flagValues.put(f, this.message("explorer.flag." + f));
		return ExplorerRights.without(flagValues, ExplorerRights.hidden(this.access(), this.dataset, ExplorerRights.ASSET_FLAGS, null));
	}

	Map<String, String> sensitivityValues()
	{
		final Map<String, String> sensitivityValues = new LinkedHashMap<String, String>();
		if (this.hidden(CatalogPaths.ASSET, Asset.SENSITIVITY)) return sensitivityValues;
		for (final String s : new String[] { "PUBLIC", "INTERNAL", "CONFIDENTIAL", "RESTRICTED" }) sensitivityValues.put(s, this.enumLabel(CatalogPaths.ASSET, Asset.SENSITIVITY, s));
		return sensitivityValues;
	}

	/** The product facet: the products that have members, token → name (from the cached product facts, never a read of the table). */
	Map<String, String> productValues(final CatalogFacts.Products pProducts)
	{
		final Map<String, String> productValues = new TreeMap<String, String>();
		if (this.hidden(CatalogPaths.DATA_PRODUCT, CatalogPaths.DataProduct.ASSETS)) return productValues;
		for (final CatalogFacts.ProductFact p : pProducts.byKey.values()) if (!p.members.isEmpty()) productValues.put(p.token, p.name);
		return productValues;
	}

	/** The search row, the pills and the rail of the asset explorer (the same in both modes). */
	void writeAssetTools(final UserServicePaneWriter pWriter, final Map<String, String> pSourceValues, final Map<String, String> pKindValues, final Map<String, String> pDomainValues,
		final Map<String, String> pStatusValues, final Map<String, String> pProductValues)
	{
		this.openTools(pWriter, "explorer.assets.search", this.sorts(new String[] { "name", "trust", "columns", "rows", "recent", "popularity" }, this.assetHiddenSorts()));
		this.page.pillRow(pWriter, "sensitivity", this.message("explorer.filter.sensitivity"), this.sensitivityValues());
		this.page.pillRow(pWriter, "flags", this.message("explorer.filter.health"), this.assetFlagValues());
		if (pStatusValues.size() > 1 && !this.hidden(CatalogPaths.ASSET, Asset.STATUS)) this.page.pillRow(pWriter, "status", this.message("explorer.filter.status"), pStatusValues);
		this.page.openRail(pWriter, this.links(FormHtml.tableURI(this.dataset, CatalogPaths.ASSET), this.sourceExplorerURI, "explorer.sources.label"));
		this.favoriteFacet(pWriter);
		this.page.facet(pWriter, "source", this.message("explorer.filter.source"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.ASSET, Asset.SOURCE), pSourceValues), 6);
		this.page.facet(pWriter, "kind", this.message("marketplace.kind"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.ASSET, Asset.KIND), pKindValues), 7);
		this.page.facet(pWriter, "domain", this.message("marketplace.domain"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.ASSET, Asset.DOMAIN), pDomainValues), 6);
		this.page.facet(pWriter, "product", this.message("explorer.filter.product"), pProductValues, 6);
		this.page.openMain(pWriter, this.message("explorer.empty"));
	}

	void writeAssets(final UserServicePaneWriter pWriter)
	{
		this.head(pWriter);
		// audit D-05: a window of the assets (server-side search, limit, scope), the columns of those assets only
		final RequestSortCriteria byName = new RequestSortCriteria();
		byName.add(Asset.QUALIFIED_NAME, true);
		final ExplorerReads.Page assetPage = ExplorerReads.page(this.dataset.getTable(CatalogPaths.ASSET), this.assetFilter(), byName, this.win.limit, this.session);
		final ListWindow.View view = this.win.view(assetPage.rows.size(), assetPage.total);
		if (view.cut())
		{
			// more assets than the page holds: facets, counts, search and paging on the server, over every asset
			this.writeAssetsServer(pWriter);
			return;
		}
		// rule of 2026-10-14: a row found through a field hidden on it (record-dependent rule) is not a hit
		final List<Adaptation> assets = ExplorerReads.recheck(assetPage.rows, ExplorerReads.ASSET_SEARCHED, this.win.words(),
			ExplorerReads.columnOwners(this.dataset, this.win.words(), CatalogExplorerUserService.MAX_IDS, this.session), this.session);
		final AssetCards cards = this.assetCards(assets);
		// the data products each asset belongs to: a facet, and the target of a product card's "Browse assets" (cached facts)
		final CatalogFacts.Products products = CatalogFacts.products(this.dataset, this.session);
		this.assetProducts = products.tokensByAsset;
		// filter vocabularies present in the data (the page counts the cards itself)
		final Map<String, String> sourceValues = new LinkedHashMap<String, String>();
		final Map<String, String> kindValues = new TreeMap<String, String>();
		final Map<String, String> domainValues = new LinkedHashMap<String, String>();
		final Map<String, String> statusValues = new LinkedHashMap<String, String>();
		for (final Adaptation a : assets)
		{
			final String kind = FormHtml.fallback(FormHtml.text(a, Asset.KIND), "OTHER");
			if (!kindValues.containsKey(kind)) kindValues.put(kind, this.enumLabel(a, Asset.KIND));
			final String status = FormHtml.fallback(FormHtml.text(a, Asset.STATUS), "ACTIVE");
			if (!statusValues.containsKey(status)) statusValues.put(status, this.enumLabel(a, Asset.STATUS));
		}
		for (final Adaptation s : cards.sources.values()) sourceValues.put(FormHtml.str(s, Source.ID), FormHtml.text(s, Source.LABEL));
		for (final Adaptation d : cards.domains.values()) domainValues.put(FormHtml.str(d, CatalogPaths.Domain.CODE), FormHtml.text(d, CatalogPaths.Domain.LABEL));

		pWriter.add("<div class=\"ftmk ftcx ftcx-assets\"").add(view.cut() ? " data-cut=\"1\"" : "").add(">");
		this.writeAssetTools(pWriter, sourceValues, kindValues, domainValues, statusValues, this.productValues(products));
		this.windowNotice(pWriter, view, "explorer.assetsWord", cards.columnsCut[0]);
		this.writeAssetGroups(pWriter, assets, cards);
		this.page.closeMain(pWriter);
		pWriter.add("</div>");
		this.script(pWriter, "source");
	}

	// ------------------------------------------------------------------ assets, server mode (audit D-05 at 100,000 assets)

	/** The facet index of the assets and what it was built from. */
	static final class AssetIndex
	{
		final FacetIndex facets;
		final CatalogFacts.Products products;

		AssetIndex(final FacetIndex pFacets, final CatalogFacts.Products pProducts)
		{
			this.facets = pFacets;
			this.products = pProducts;
		}
	}

	/** The facets of the asset explorer, in the order of {@link FacetIndex.Row#values}. */
	static final List<String> ASSET_FILTERS = java.util.Arrays.asList("source", "kind", "domain", "product", "sensitivity", "status", "flags");
	static final List<String> ASSET_SORTS = java.util.Arrays.asList("trust", "columns", "rows", "recent", "popularity");

	/** Every asset the reader may read as a facet row (cached until Asset, Column, DataProduct or Source changes). */
	AssetIndex assetIndex()
	{
		final Adaptation ds = this.dataset;
		final Session reader = this.session;
		return IndexCache.get(IndexCache.key("assetIndex", ds, reader, CatalogPaths.ASSET, CatalogPaths.COLUMN, CatalogPaths.DATA_PRODUCT, CatalogPaths.SOURCE), IndexCache.token(ds, CatalogPaths.ASSET, CatalogPaths.COLUMN, CatalogPaths.DATA_PRODUCT, CatalogPaths.SOURCE), new IndexCache.Builder<AssetIndex>()
		{
			@Override
			public AssetIndex build()
			{
				final CatalogFacts.Assets assets = CatalogFacts.assets(ds, reader);
				final CatalogFacts.Products products = CatalogFacts.products(ds, reader);
				final java.util.Set<String> sources = new java.util.HashSet<String>();
				CatalogFacts.each(ds.getTable(CatalogPaths.SOURCE), reader, new CatalogFacts.RowAction()
				{
					@Override
					public void accept(final Adaptation pRow)
					{
						sources.add(FormHtml.str(pRow, Source.ID));
					}
				});
				final List<FacetIndex.Row> rows = new ArrayList<FacetIndex.Row>();
				for (final CatalogFacts.AssetFact f : assets.byKey.values())
				{
					final String[][] values = { FacetIndex.one(f.source), FacetIndex.one(f.kind), FacetIndex.one(f.domain), FacetIndex.words(products.tokensByAsset.get(f.key)), FacetIndex.one(f.sensitivity),
						FacetIndex.one(f.status), FacetIndex.words(f.flags) };
					rows.add(new FacetIndex.Row(f.key, sources.contains(f.source) ? f.source : "none", f.name, values, new long[] { f.trust, f.columns, f.rows, f.recent, f.popularity }));
				}
				return new AssetIndex(new FacetIndex(CatalogExplorerUserService.ASSET_FILTERS, CatalogExplorerUserService.ASSET_SORTS, rows), products);
			}
		});
	}

	/** The scope handed over by another screen (the assets of a source, of a product) as a selection of the facets. */
	Map<String, java.util.Set<String>> scopeSelection()
	{
		final Map<String, java.util.Set<String>> selection = new LinkedHashMap<String, java.util.Set<String>>();
		final String kind = this.win.scopeKind(), value = this.win.scopeValue();
		if ("source".equals(kind)) selection.put("source", new java.util.LinkedHashSet<String>(java.util.Collections.singleton(value)));
		else if ("product".equals(kind)) selection.put("product", new java.util.LinkedHashSet<String>(java.util.Collections.singleton(CatalogExplorerUserService.token(value))));
		return selection;
	}

	void writeAssetsServer(final UserServicePaneWriter pWriter)
	{
		final AssetIndex index = this.assetIndex();
		final java.util.Set<String> visible = IndexCache.visibleKeys(this.dataset, CatalogPaths.ASSET, this.session);
		final Map<String, java.util.Set<String>> selection = this.scopeSelection();
		final FacetIndex.Result result = this.exact(index.facets).query(selection, this.allowed(CatalogPaths.ASSET, this.searchKeys(this.win.query, index)), this.favorites, FacetIndex.NAME, 0);
		final List<FacetIndex.Row> first = result.page(0, this.win.window);
		final List<Adaptation> assets = this.rows(CatalogPaths.ASSET, Asset.ASSET_KEY, first);
		final AssetCards cards = this.assetCards(assets);
		this.assetProducts = index.products.tokensByAsset;
		// the facets list every value of every asset; their labels are read for those values only
		final Map<String, String> sourceValues = new LinkedHashMap<String, String>();
		for (final Adaptation s : this.sources(this.exact(index.facets).values("source", visible).keySet()).values()) sourceValues.put(FormHtml.str(s, Source.ID), FormHtml.text(s, Source.LABEL));
		final Map<String, String> kindValues = new TreeMap<String, String>();
		for (final String kind : this.exact(index.facets).values("kind", visible).keySet()) kindValues.put(kind, this.enumLabel(CatalogPaths.ASSET, Asset.KIND, kind));
		final Map<String, String> domainValues = new LinkedHashMap<String, String>();
		for (final Adaptation d : this.domains(this.exact(index.facets).values("domain", visible).keySet()).values()) domainValues.put(FormHtml.str(d, CatalogPaths.Domain.CODE), FormHtml.text(d, CatalogPaths.Domain.LABEL));
		final Map<String, String> statusValues = new LinkedHashMap<String, String>();
		for (final String status : this.exact(index.facets).values("status", visible).keySet()) statusValues.put(status, this.enumLabel(CatalogPaths.ASSET, Asset.STATUS, status));

		pWriter.add("<div class=\"ftmk ftcx ftcx-assets\"").add(FacetedPage.serverAttributes(pWriter.getURLForAjaxRequest(this.queryRequest), FacetedPage.serverInit(result, first.size(), selection))).add(">");
		this.writeAssetTools(pWriter, sourceValues, kindValues, domainValues, statusValues, this.productValues(index.products));
		this.page.windowInputs(pWriter, this.win.query, "", this.win.window);
		this.page.serverNotice(pWriter, this.message("explorer.assetsWord"), this.win.window, this.win.max);
		this.writeAssetGroups(pWriter, assets, cards);
		this.page.closeMain(pWriter);
		pWriter.add("</div>");
		this.script(pWriter, "source");
	}

	/** The records of the rows of a page, in the page's order: one keyed read per {@link ListWindow#CHUNK} keys. */
	List<Adaptation> rows(final Path pTable, final Path pKeyField, final List<FacetIndex.Row> pRows)
	{
		final List<String> keys = new ArrayList<String>();
		for (final FacetIndex.Row r : pRows) keys.add(r.key);
		return ExplorerReads.inOrder(this.dataset.getTable(pTable), pKeyField, keys, this.session);
	}

	/** The keys the server search finds (null without words), kept while the same search is asked of the same index. */
	java.util.Set<String> searchKeys(final String pQuery, final Object pIndex)
	{
		final List<String> words = ListWindow.words(pQuery);
		if (words.isEmpty()) return null;
		final String normalised = ListWindow.normalise(pQuery);
		if (normalised.equals(this.searchedQuery) && pIndex == this.searchedIndex && this.searchedKeys != null) return this.searchedKeys;
		final java.util.Set<String> keys;
		// rule of 2026-10-14: the words are searched in the fields the reader may see, each candidate re-checked against the fields hidden on it
		if (CatalogExplorerUserService.SOURCES.equals(this.mode)) keys = ExplorerReads.searchKeys(this.dataset.getTable(CatalogPaths.SOURCE), CatalogExplorerUserService.SOURCE_SEARCHED, words, null, this.session);
		else if (CatalogExplorerUserService.PRODUCTS.equals(this.mode)) keys = ExplorerReads.searchKeys(this.dataset.getTable(CatalogPaths.DATA_PRODUCT), CatalogExplorerUserService.PRODUCT_SEARCHED, words, null, this.session);
		else
		{
			keys = ExplorerReads.searchKeys(this.dataset.getTable(CatalogPaths.ASSET), ExplorerReads.ASSET_SEARCHED, words, null, this.session);
			// and the assets owning a column whose visible name matches (restricted to the readable assets by allowed())
			keys.addAll(ExplorerReads.columnOwners(this.dataset, words, CatalogExplorerUserService.MAX_IDS, this.session));
		}
		this.searchedQuery = normalised;
		this.searchedIndex = pIndex;
		this.searchedKeys = keys;
		return keys;
	}

	/**
	 * The AJAX query of a page in server mode: the counts of every facet over the whole result of the state posted, then (unless
	 * only the counts are asked) the cards from the offset, at most one window, never past the hard limit.
	 */
	void answer(final FacetedPage.Ask pAsk, final UIBodyWriter pWriter)
	{
		this.favorites = Favorites.keys(this.dataset, this.session, this.favoriteType());
		final FacetIndex facets;
		final Object index;
		if (CatalogExplorerUserService.SOURCES.equals(this.mode))
		{
			final SourceIndex sources = this.sourceIndex();
			facets = sources.facets;
			index = sources;
		}
		else if (CatalogExplorerUserService.PRODUCTS.equals(this.mode))
		{
			final ProductIndex products = this.productIndex();
			facets = products.facets;
			index = products;
		}
		else
		{
			final AssetIndex assets = this.assetIndex();
			facets = assets.facets;
			index = assets;
			this.assetProducts = assets.products.tokensByAsset;
		}
		// rule of 2026-10-14: counts, search and page over the records the reader may read now, never a sort on a hidden field
		final Path table = CatalogExplorerUserService.SOURCES.equals(this.mode) ? CatalogPaths.SOURCE : CatalogExplorerUserService.PRODUCTS.equals(this.mode) ? CatalogPaths.DATA_PRODUCT : CatalogPaths.ASSET;
		final java.util.Set<String> hiddenSorts = CatalogExplorerUserService.SOURCES.equals(this.mode) ? this.sourceHiddenSorts()
			: CatalogExplorerUserService.PRODUCTS.equals(this.mode) ? this.productHiddenSorts() : this.assetHiddenSorts();
		final FacetIndex.Result result = this.exact(facets).query(facets.parse(pAsk.selection), this.allowed(table, this.searchKeys(pAsk.query, index)), this.favorites, CatalogExplorerUserService.sortOf(pAsk.sort, hiddenSorts), pAsk.dir);
		final int limit = pAsk.countsOnly ? 0 : Math.max(0, Math.min(this.win.window, this.win.max - pAsk.offset));
		final List<FacetIndex.Row> page = result.page(pAsk.offset, limit);
		pWriter.add(FacetedPage.answerHead(result, pAsk.offset, page.size()));
		if (page.isEmpty()) return;
		if (CatalogExplorerUserService.SOURCES.equals(this.mode))
		{
			final List<Adaptation> sources = this.rows(CatalogPaths.SOURCE, Source.ID, page);
			this.writeSourceGroups(pWriter, sources, this.sourceCards(sources, (SourceIndex) index));
		}
		else if (CatalogExplorerUserService.PRODUCTS.equals(this.mode))
		{
			final List<Adaptation> products = this.rows(CatalogPaths.DATA_PRODUCT, CatalogPaths.DataProduct.CODE, page);
			this.writeProductGroups(pWriter, products, this.productCards(products, (ProductIndex) index));
		}
		else
		{
			final List<Adaptation> assets = this.rows(CatalogPaths.ASSET, Asset.ASSET_KEY, page);
			this.writeAssetGroups(pWriter, assets, this.assetCards(assets));
		}
	}

	void assetCard(final UIBodyWriter pWriter, final Adaptation pAsset, final Map<String, Adaptation> pSources, final Map<String, Adaptation> pDomains, final Map<String, String> pTagLabels,
		final Map<String, String> pTagFamilies, final Map<String, int[]> pColumnStats, final Map<String, StringBuilder> pColumnWords, final Map<String, List<String>> pColumnTags,
		final Map<String, List<Adaptation>> pColumnRows, final com.on.ebx.catalog.ebx.People.Cache pPeople)
	{
		final String id = pAsset.getOccurrencePrimaryKey().format();
		final String qualifiedName = FormHtml.text(pAsset, Asset.QUALIFIED_NAME);
		final String name = FormHtml.fallback(FormHtml.text(pAsset, Asset.BUSINESS_NAME), qualifiedName);
		final String description = FormHtml.text(pAsset, Asset.DESCRIPTION);
		final com.on.ebx.catalog.ebx.FieldAccess access = this.access();
		// a field hidden on this record reads empty (FormHtml.value); the defaults below never stand in for a hidden value
		final String kind = FormHtml.fallback(FormHtml.text(pAsset, Asset.KIND), access.hidden(pAsset, Asset.KIND) ? "" : "OTHER");
		final String domain = FormHtml.text(pAsset, Asset.DOMAIN);
		final String ownerCode = FormHtml.text(pAsset, Asset.OWNER);
		final String owner = ownerCode.isEmpty() ? "" : pPeople.name(ownerCode);
		final String status = FormHtml.fallback(FormHtml.text(pAsset, Asset.STATUS), access.hidden(pAsset, Asset.STATUS) ? "" : "ACTIVE");
		final String sensitivity = FormHtml.text(pAsset, Asset.SENSITIVITY);
		// from the columns already read: reading Asset.trustScore would run a column request per card
		final int trust = access.hidden(pAsset, Asset.TRUST_SCORE) ? 999 : com.on.ebx.catalog.ebx.TrustScoreFunction.score(pAsset, pColumnRows.get(id));
		final java.util.Set<String> hiddenFlags = ExplorerRights.hidden(access, this.dataset, ExplorerRights.ASSET_FLAGS, pAsset);
		final Adaptation source = pSources.get(FormHtml.text(pAsset, Asset.SOURCE));
		final int[] stats = pColumnStats.containsKey(id) ? pColumnStats.get(id) : new int[3];
		final List<Object> tags = new ArrayList<Object>();
		final Object own = FormHtml.value(pAsset, Asset.TAGS);
		if (own instanceof List) tags.addAll((List<?>) own);
		if (pColumnTags.containsKey(id)) for (final String t : pColumnTags.get(id)) if (!tags.contains(t)) tags.add(t);
		final StringBuilder flags = new StringBuilder();
		if (stats[1] > 0) flags.append(" drift");
		if (tags.isEmpty() && sensitivity.isEmpty()) flags.append(" unclassified");
		if (description.trim().isEmpty() || owner.trim().isEmpty()) flags.append(" undocumented");
		if (stats[2] == 0) flags.append(" notProfiled");
		if (trust != 999 && trust < 50) flags.append(" lowTrust");
		if (domain.isEmpty()) flags.append(" noDomain");
		final String shownFlags = ExplorerRights.strip(flags.toString().trim(), hiddenFlags);
		final StringBuilder tagWords = new StringBuilder();
		for (final Object t : tags) tagWords.append(' ').append(FormHtml.fallback(pTagLabels.get(String.valueOf(t)), String.valueOf(t)));
		final Adaptation d = pDomains.get(domain);
		final String stewardCode = FormHtml.text(pAsset, Asset.STEWARD);
		final String search = (name + " " + qualifiedName + " " + description + " " + owner + " " + (stewardCode.isEmpty() ? "" : pPeople.name(stewardCode)) + " " + FormHtml.text(pAsset, Asset.SCHEMA_NAME) + " "
			+ (source == null ? "" : FormHtml.text(source, Source.LABEL)) + " " + (d == null ? "" : FormHtml.text(d, CatalogPaths.Domain.LABEL)) + " " + this.enumLabel(pAsset, Asset.KIND) + tagWords
			+ (pColumnWords.containsKey(id) ? pColumnWords.get(id) : "")).toLowerCase(Locale.ENGLISH);
		final Object rows = FormHtml.value(pAsset, Asset.ROW_COUNT);
		final Object reads = FormHtml.value(pAsset, Asset.QUERY_COUNT_30D);
		final String recordURI = FormHtml.recordURI(pAsset);
		pWriter.add("<article class=\"ftmk-card ftcx-card ftcx-status-").add(status.toLowerCase(Locale.ENGLISH)).add("\" data-origin=\"").add(CatalogExplorerUserService.esc(CatalogExplorerUserService.origin(pAsset)))
			.add("\" data-fav=\"").add(this.favoriteFlag(pAsset)).add("\" data-product=\"").add(CatalogExplorerUserService.esc(FormHtml.fallback(this.assetProducts.get(id), ""))).add("\" data-source=\"").add(CatalogExplorerUserService.esc(FormHtml.text(pAsset, Asset.SOURCE))).add("\" data-kind=\"").add(CatalogExplorerUserService.esc(kind)).add("\" data-domain=\"").add(CatalogExplorerUserService.esc(domain))
			.add("\" data-sensitivity=\"").add(CatalogExplorerUserService.esc(sensitivity)).add("\" data-status=\"").add(CatalogExplorerUserService.esc(status)).add("\" data-flags=\"").add(shownFlags)
			.add("\" data-search=\"").add(CatalogExplorerUserService.esc(search)).add("\" data-name=\"").add(CatalogExplorerUserService.esc(name.toLowerCase(Locale.ENGLISH))).add("\" data-trust=\"").add(String.valueOf(trust == 999 ? 0 : trust))
			.add("\" data-columns=\"").add(String.valueOf(this.hidden(CatalogPaths.COLUMN, Column.ASSET) ? 0 : stats[0])).add("\" data-rows=\"").add(rows instanceof Number ? String.valueOf(((Number) rows).longValue()) : "0")
			.add("\" data-popularity=\"").add(reads instanceof Number ? String.valueOf(((Number) reads).longValue()) : "0").add("\" data-recent=\"").add(MarketplaceUserService.epoch(FormHtml.value(pAsset, Asset.LAST_SEEN))).add("\">");
		pWriter.add("<div class=\"ftmk-top\">");
		if (!kind.isEmpty()) pWriter.add("<span class=\"ftmk-kind ftmk-kind-").add(CatalogExplorerUserService.esc(kind.toLowerCase(Locale.ENGLISH))).add("\">").add(CatalogExplorerUserService.esc(this.enumLabel(pAsset, Asset.KIND))).add("</span>");
		if (trust != 999) pWriter.add("<span class=\"ftmk-trust ftmk-trust-").add(trust >= 75 ? "high" : trust >= 50 ? "mid" : "low").add("\" title=\"").add(CatalogExplorerUserService.esc(this.message("card.trust"))).add("\"><i></i>").add(String.valueOf(trust)).add("</span>");
		pWriter.add("</div><a class=\"ftmk-title\" href=\"").add(CatalogExplorerUserService.esc(recordURI)).add("\" target=\"_top\"><h3>").add(CatalogExplorerUserService.esc(name)).add("</h3></a>");
		if (!name.equals(qualifiedName)) pWriter.add("<code class=\"ftmk-qn\">").add(CatalogExplorerUserService.esc(qualifiedName)).add("</code>");
		pWriter.add("<p class=\"ftmk-desc\">").add(CatalogExplorerUserService.esc(FormHtml.fallback(description, this.message("marketplace.noDescription")))).add("</p><dl class=\"ftmk-facts\">");
		this.fact(pWriter, "explorer.fact.schema", FormHtml.text(pAsset, Asset.SCHEMA_NAME));
		this.fact(pWriter, "fact.columns", stats[0] == 0 || this.hidden(CatalogPaths.COLUMN, Column.ASSET) ? "" : String.valueOf(stats[0]));
		this.fact(pWriter, "explorer.fact.rows", rows instanceof Number ? CatalogForm.big(rows) : "");
		this.fact(pWriter, "fact.owner", owner);
		this.fact(pWriter, "fact.domain", d == null ? "" : FormHtml.text(d, CatalogPaths.Domain.LABEL));
		this.fact(pWriter, "explorer.fact.lastSeen", this.dateLabel(FormHtml.value(pAsset, Asset.LAST_SEEN)));
		pWriter.add("</dl><div class=\"ftmk-chips\">");
		if (!status.isEmpty() && !"ACTIVE".equals(status)) pWriter.add("<span class=\"ftmk-chip ftmk-chip-status\">").add(CatalogExplorerUserService.esc(this.enumLabel(pAsset, Asset.STATUS))).add("</span>");
		if (!sensitivity.isEmpty()) pWriter.add("<span class=\"ftmk-chip ftmk-sens-").add(sensitivity.toLowerCase(Locale.ENGLISH)).add("\">").add(CatalogExplorerUserService.esc(this.enumLabel(pAsset, Asset.SENSITIVITY))).add("</span>");
		if (stats[1] > 0 && !hiddenFlags.contains("drift")) pWriter.add("<span class=\"ftmk-chip ftmk-chip-drift\">").add(CatalogExplorerUserService.esc(this.message("card.drift", Integer.valueOf(stats[1])))).add("</span>");
		if (stats[2] == 0 && stats[0] > 0 && !hiddenFlags.contains("notProfiled")) pWriter.add("<span class=\"ftmk-chip\">").add(CatalogExplorerUserService.esc(this.message("explorer.flag.notProfiled"))).add("</span>");
		int shown = 0;
		for (final Object t : tags)
		{
			if (shown++ >= 3)
			{
				pWriter.add("<span class=\"ftmk-chip\">+").add(String.valueOf(tags.size() - 3)).add("</span>");
				break;
			}
			final String code = String.valueOf(t);
			pWriter.add("<span class=\"ftmk-chip ftmk-tag-").add(CatalogExplorerUserService.esc(FormHtml.fallback(pTagFamilies.get(code), "OTHER").toLowerCase(Locale.ENGLISH))).add("\">").add(CatalogExplorerUserService.esc(FormHtml.fallback(pTagLabels.get(code), code))).add("</span>");
		}
		pWriter.add("</div><div class=\"ftmk-actions\"><a class=\"ftmk-btn ftmk-btn-primary\" href=\"").add(CatalogExplorerUserService.esc(recordURI)).add("\" target=\"_top\">").add(CatalogExplorerUserService.esc(this.message("card.open"))).add("</a>");
		if (source != null) pWriter.add("<a class=\"ftmk-btn\" href=\"").add(CatalogExplorerUserService.esc(FormHtml.recordURI(source))).add("\" target=\"_top\">").add(CatalogExplorerUserService.esc(this.message("explorer.card.source"))).add("</a>");
		pWriter.add(this.star(pAsset)).add("</div></article>");
	}

	// ------------------------------------------------------------------ sources

	static enum SourceCategory
	{
		DATA_PLATFORMS("DATA_PLATFORMS", 10),
		DATABASE("DATABASE", 20),
		BUSINESS_APPS("BUSINESS_APPS", 30),
		MESSAGING("MESSAGING", 40),
		GOVERNANCE("GOVERNANCE", 50),
		CLOUD_STORAGE("CLOUD_STORAGE", 60),
		OTHER("OTHER", 90);

		final String code;
		final int order;

		SourceCategory(final String pCode, final int pOrder)
		{
			this.code = pCode;
			this.order = pOrder;
		}
	}

	static SourceCategory categorizeSource(final Adaptation s)
	{
		final String platform = FormHtml.fallback(FormHtml.text(s, Source.PLATFORM), "OTHER");
		final String connector = FormHtml.text(s, Source.CONNECTOR).trim();
		final String id = FormHtml.text(s, Source.ID);
		final String label = FormHtml.fallback(FormHtml.text(s, Source.LABEL), "");
		return categorizeSource(platform, connector, id, label);
	}

	static SourceCategory categorizeSource(final String pPlatform, final String pConnector, final String pId, final String pLabel)
	{
		final String platform = (pPlatform == null ? "OTHER" : pPlatform).toUpperCase(Locale.ENGLISH);
		final String connector = (pConnector == null ? "" : pConnector).trim().toLowerCase(Locale.ENGLISH);
		final String id = (pId == null ? "" : pId).toLowerCase(Locale.ENGLISH);
		final String label = (pLabel == null ? "" : pLabel).toLowerCase(Locale.ENGLISH);
		final String all = (id + " " + label + " " + connector + " " + platform).toLowerCase(Locale.ENGLISH);

		if ("SNOWFLAKE".equals(platform) || "DATABRICKS".equals(platform) || "BIGQUERY".equals(platform) || "REDSHIFT".equals(platform)
			|| all.contains("snowflake") || all.contains("databricks") || all.contains("bigquery") || all.contains("lakehouse") || all.contains("delta lake"))
			return SourceCategory.DATA_PLATFORMS;

		if ("POSTGRESQL".equals(platform) || "MYSQL".equals(platform) || "SQLSERVER".equals(platform) || "ORACLE".equals(platform) || "H2".equals(platform)
			|| all.contains("postgres") || all.contains("mysql") || all.contains("sqlserver") || all.contains("oracle") || all.contains("h2"))
			return SourceCategory.DATABASE;

		if ("SALESFORCE".equals(platform) || "SAP".equals(platform) || "SERVICENOW".equals(platform) || "WORKDAY".equals(platform)
			|| all.contains("salesforce") || all.contains("sap") || all.contains("jde") || all.contains("edwards") || all.contains("servicenow") || all.contains("workday"))
			return SourceCategory.BUSINESS_APPS;

		if ("KAFKA".equals(platform) || "RABBITMQ".equals(platform) || all.contains("kafka") || all.contains("rabbitmq") || all.contains("eventhub"))
			return SourceCategory.MESSAGING;

		if ("EBX".equals(platform) || "COLLIBRA".equals(platform) || all.contains("ebx") || all.contains("fasttrack") || all.contains("collibra") || all.contains("purview") || all.contains("alation"))
			return SourceCategory.GOVERNANCE;

		if ("S3".equals(platform) || "GCS".equals(platform) || "AZURE_BLOB".equals(platform) || "SHAREPOINT".equals(platform) || "ONEDRIVE".equals(platform) || "GOOGLE_DRIVE".equals(platform)
			|| all.contains("s3") || all.contains("gcs") || all.contains("blob") || all.contains("sharepoint") || all.contains("onedrive"))
			return SourceCategory.CLOUD_STORAGE;

		return SourceCategory.OTHER;
	}

	/** The predicate of the product window: the server search words in its name, code or description. Null: every product. */
	String productFilter(final List<String> pWords)
	{
		if (pWords.isEmpty()) return null;
		// rule of 2026-10-14: the fields the reader may see only; none left = nothing matches (a key is never null)
		final String filter = ListWindow.contains(this.access().visible(this.dataset, CatalogPaths.DATA_PRODUCT, CatalogExplorerUserService.PRODUCT_SEARCHED), pWords);
		return filter == null ? "osd:is-null(" + CatalogPaths.DataProduct.CODE.format() + ")" : filter;
	}

	static final List<Path> PRODUCT_SEARCHED = java.util.Arrays.asList(CatalogPaths.DataProduct.NAME, CatalogPaths.DataProduct.CODE, CatalogPaths.DataProduct.DESCRIPTION);
	static final List<Path> SOURCE_SEARCHED = java.util.Arrays.asList(Source.LABEL, Source.ID, Source.DESCRIPTION, Source.CONNECTOR, Source.LINEAGE_NAMESPACE);

	/** The predicate of the source window: the server search words in the text of a source. Null: every source. */
	String sourceFilter(final List<String> pWords)
	{
		if (pWords.isEmpty()) return null;
		final String filter = ListWindow.contains(this.access().visible(this.dataset, CatalogPaths.SOURCE, CatalogExplorerUserService.SOURCE_SEARCHED), pWords);
		return filter == null ? "osd:is-null(" + Source.ID.format() + ")" : filter;
	}

	/**
	 * The figures of every source drawn from its assets (exact, not a sample): number of assets, kinds, schemas, domains, the
	 * words searched (the first names of its assets) and the columns in drift. ONE streaming read of the Asset table and one of
	 * the drifted columns (a flag, few rows), joined in memory: never a request per source nor a lookup per column. Cached
	 * until Asset or Column changes.
	 */
	static final class SourceFigures
	{
		final Map<String, Long> assetCounts = new HashMap<String, Long>();
		final Map<String, Map<String, Integer>> kinds = new HashMap<String, Map<String, Integer>>();
		final Map<String, java.util.Set<String>> schemas = new HashMap<String, java.util.Set<String>>();
		final Map<String, java.util.Set<String>> domainSets = new HashMap<String, java.util.Set<String>>();
		final Map<String, StringBuilder> words = new HashMap<String, StringBuilder>();
		final Map<String, Integer> driftCounts = new HashMap<String, Integer>();
	}

	/** Characters of asset names kept per source for the page's own search. */
	static final int SOURCE_WORDS = 4000;

	SourceFigures sourceFigures()
	{
		final Adaptation ds = this.dataset;
		final Session reader = this.session;
		return IndexCache.get(IndexCache.key("sourceFigures", ds, reader, CatalogPaths.ASSET, CatalogPaths.COLUMN), IndexCache.token(ds, CatalogPaths.ASSET, CatalogPaths.COLUMN), new IndexCache.Builder<SourceFigures>()
		{
			@Override
			public SourceFigures build()
			{
				final SourceFigures figures = new SourceFigures();
				final Map<String, String> ownerSource = new HashMap<String, String>();
				CatalogFacts.each(ds.getTable(CatalogPaths.ASSET), reader, new CatalogFacts.RowAction()
				{
					@Override
					public void accept(final Adaptation a)
					{
						final String s = FormHtml.text(a, Asset.SOURCE);
						if (s.isEmpty()) return;
						ownerSource.put(a.getOccurrencePrimaryKey().format(), s);
						final Long n = figures.assetCounts.get(s);
						figures.assetCounts.put(s, Long.valueOf(n == null ? 1 : n.longValue() + 1));
						if (!figures.kinds.containsKey(s))
						{
							figures.kinds.put(s, new TreeMap<String, Integer>());
							figures.schemas.put(s, new java.util.HashSet<String>());
							figures.domainSets.put(s, new java.util.HashSet<String>());
							figures.words.put(s, new StringBuilder());
						}
						CatalogExplorerUserService.bump(figures.kinds.get(s), FormHtml.fallback(FormHtml.text(a, Asset.KIND), "OTHER"));
						if (!FormHtml.text(a, Asset.SCHEMA_NAME).isEmpty()) figures.schemas.get(s).add(FormHtml.text(a, Asset.SCHEMA_NAME));
						if (!FormHtml.text(a, Asset.DOMAIN).isEmpty()) figures.domainSets.get(s).add(FormHtml.text(a, Asset.DOMAIN));
						final StringBuilder w = figures.words.get(s);
						if (w.length() < CatalogExplorerUserService.SOURCE_WORDS) w.append(' ').append(FormHtml.text(a, Asset.QUALIFIED_NAME)).append(' ').append(FormHtml.text(a, Asset.BUSINESS_NAME));
					}
				});
				// the columns in drift, counted per source through the owner map above
				CatalogFacts.each(ds.getTable(CatalogPaths.COLUMN), reader, "./driftFlag=true", new CatalogFacts.RowAction()
				{
					@Override
					public void accept(final Adaptation c)
					{
						final String owner = ownerSource.get(FormHtml.str(c, Column.ASSET));
						if (owner != null) CatalogExplorerUserService.bump(figures.driftCounts, owner);
					}
				});
				return figures;
			}
		});
	}

	/** What the source cards of one page need: the figures (cached), the domains they name (one keyed read), the kind labels. */
	static final class SourceCards
	{
		SourceFigures figures;
		final Map<String, Adaptation> domains = new HashMap<String, Adaptation>();
		final Map<String, Map<String, String>> kindLabels = new HashMap<String, Map<String, String>>();
	}

	SourceCards sourceCards(final List<Adaptation> pSources, final SourceIndex pIndex)
	{
		final SourceCards cards = new SourceCards();
		cards.figures = pIndex != null ? pIndex.figures : this.sourceFigures();
		final java.util.Set<String> codes = new java.util.HashSet<String>();
		final Map<String, String> labels = new HashMap<String, String>();
		for (final Adaptation s : pSources)
		{
			final String id = FormHtml.str(s, Source.ID);
			if (cards.figures.domainSets.containsKey(id)) codes.addAll(cards.figures.domainSets.get(id));
			final Map<String, String> kindLabels = new HashMap<String, String>();
			if (cards.figures.kinds.containsKey(id)) for (final String kind : cards.figures.kinds.get(id).keySet())
			{
				if (!labels.containsKey(kind)) labels.put(kind, this.enumLabel(CatalogPaths.ASSET, Asset.KIND, kind));
				kindLabels.put(kind, labels.get(kind));
			}
			cards.kindLabels.put(id, kindLabels);
		}
		cards.domains.putAll(this.domains(codes));
		return cards;
	}

	/** Business source categories over the permission-filtered source window. */
	void writeSourceGroups(final UIBodyWriter pWriter, final List<Adaptation> pSources, final SourceCards pCards)
	{
		for (final SourceCategory group : SourceCategory.values())
		{
			boolean present = false;
			for (final Adaptation s : pSources) if (categorizeSource(s) == group) { present = true; break; }
			if (!present) continue;
			this.page.openGroup(pWriter, group.code, group.order, true);
			pWriter.add(CatalogExplorerUserService.esc(this.message("explorer.category." + group.code)));
			this.page.closeGroupHeading(pWriter, this.message("explorer.sourcesWord"), "");
			for (final Adaptation s : pSources)
			{
				if (categorizeSource(s) != group) continue;
				this.sourceCard(pWriter, s, pCards);
			}
			this.page.closeGroup(pWriter);
		}
	}

	void sourceCard(final UIBodyWriter pWriter, final Adaptation s, final SourceCards pCards)
	{
		final Map<String, Long> assetCounts = pCards.figures.assetCounts;
		final Map<String, Boolean> sampled = java.util.Collections.<String, Boolean>emptyMap(); // the figures are exact
		final Map<String, Map<String, Integer>> kinds = pCards.figures.kinds;
		final Map<String, Map<String, String>> kindLabels = pCards.kindLabels;
		final Map<String, java.util.Set<String>> schemas = pCards.figures.schemas;
		final Map<String, java.util.Set<String>> domainSets = pCards.figures.domainSets;
		final Map<String, StringBuilder> words = pCards.figures.words;
		final Map<String, Integer> driftCounts = pCards.figures.driftCounts;
		final Map<String, Adaptation> domains = pCards.domains;
			final String id = FormHtml.str(s, Source.ID);
			final com.on.ebx.catalog.ebx.FieldAccess access = this.access();
			final String label = FormHtml.fallback(FormHtml.text(s, Source.LABEL), id);
			final String platform = FormHtml.fallback(FormHtml.text(s, Source.PLATFORM), "OTHER");
			final boolean active = !Boolean.FALSE.equals(FormHtml.value(s, Source.ACTIVE));
			// rule of 2026-10-14: a state or a scan status hidden from the reader is not drawn (nor stood in for by a default)
			final boolean activeShown = !access.hidden(s, Source.ACTIVE);
			final boolean scanShown = !access.hidden(s, Source.LAST_SCAN_STATUS);
			final String scan = FormHtml.fallback(FormHtml.text(s, Source.LAST_SCAN_STATUS), scanShown ? "NEVER" : "");
			final String connector = FormHtml.text(s, Source.CONNECTOR).trim();
			final List<Adaptation> flows = SourcePanes.flows(this.dataset.getHome().getRepository(), s, this.session);
			final Adaptation scanFlow = SourcePanes.scanFlow(flows, id);
			final long assetCount = assetCounts.containsKey(id) ? assetCounts.get(id).longValue() : 0;
			final boolean fromSample = Boolean.TRUE.equals(sampled.get(id));
			final String more = fromSample ? "+" : "";
			final int drift = driftCounts.containsKey(id) ? driftCounts.get(id).intValue() : 0;
			final StringBuilder domainNames = new StringBuilder();
			if (domainSets.containsKey(id)) for (final String code : domainSets.get(id))
			{
				final Adaptation d = domains.get(code);
				if (domainNames.length() > 0) domainNames.append(", ");
				domainNames.append(d == null ? code : FormHtml.text(d, CatalogPaths.Domain.LABEL));
			}
			final String search = (label + " " + id + " " + FormHtml.text(s, Source.DESCRIPTION) + " " + this.enumLabel(s, Source.PLATFORM) + " " + connector + " " + this.ownerName(s) + " "
				+ FormHtml.text(s, Source.LINEAGE_NAMESPACE) + " " + FormHtml.text(s, Source.SCHEMA_FILTER) + " " + domainNames + (words.containsKey(id) ? words.get(id) : "")).toLowerCase(Locale.ENGLISH);
			final String recordURI = FormHtml.recordURI(s);
			pWriter.add("<article class=\"ftmk-card ftcx-card ftcx-source").add(active ? "" : " ftcx-inactive").add("\" data-origin=\"").add(CatalogExplorerUserService.esc(CatalogExplorerUserService.origin(s)))
				.add("\" data-category=\"").add(categorizeSource(s).code).add("\" data-fav=\"").add(this.favoriteFlag(s)).add("\" data-platform=\"").add(CatalogExplorerUserService.esc(platform)).add("\" data-environment=\"").add(CatalogExplorerUserService.esc(FormHtml.text(s, Source.ENVIRONMENT))).add("\" data-state=\"").add(!activeShown ? "" : active ? "active" : "inactive")
				.add("\" data-scan=\"").add(CatalogExplorerUserService.esc(scan)).add("\" data-search=\"").add(CatalogExplorerUserService.esc(search)).add("\" data-name=\"").add(CatalogExplorerUserService.esc(label.toLowerCase(Locale.ENGLISH)))
				.add("\" data-assets=\"").add(String.valueOf(assetCount)).add("\" data-recent=\"").add(MarketplaceUserService.epoch(FormHtml.value(s, Source.LAST_SCAN_AT))).add("\" data-recent-scan=\"").add(MarketplaceUserService.epoch(FormHtml.value(s, Source.LAST_SCAN_AT))).add("\">");
			pWriter.add("<div class=\"ftmk-top\"><span class=\"ftcx-pf ftcx-pf-").add(CatalogExplorerUserService.esc(platform.toLowerCase(Locale.ENGLISH))).add("\">").add(CatalogExplorerUserService.esc(this.enumLabel(s, Source.PLATFORM))).add("</span><span>");
			if (!FormHtml.text(s, Source.ENVIRONMENT).isEmpty()) pWriter.add("<span class=\"ftcx-env ftcx-env-").add(CatalogExplorerUserService.esc(FormHtml.text(s, Source.ENVIRONMENT).toLowerCase(Locale.ENGLISH))).add("\">").add(CatalogExplorerUserService.esc(this.enumLabel(s, Source.ENVIRONMENT))).add("</span> ");
			if (activeShown) pWriter.add("<span class=\"ftmk-chip ").add(active ? "ftcx-on" : "ftcx-off").add("\">").add(CatalogExplorerUserService.esc(this.message(active ? "explorer.state.active" : "explorer.state.inactive"))).add("</span>");
			pWriter.add("</span></div>");
			pWriter.add("<a class=\"ftmk-title\" href=\"").add(CatalogExplorerUserService.esc(recordURI)).add("\" target=\"_top\"><h3>").add(CatalogExplorerUserService.esc(label)).add("</h3></a><code class=\"ftmk-qn\">").add(CatalogExplorerUserService.esc(id)).add("</code>");
			pWriter.add("<p class=\"ftmk-desc\">").add(CatalogExplorerUserService.esc(FormHtml.fallback(FormHtml.text(s, Source.DESCRIPTION), this.message("marketplace.noDescription")))).add("</p>");
			pWriter.add("<div class=\"ftcx-numbers\"><div><b>").add(String.valueOf(assetCount)).add("</b><span>").add(CatalogExplorerUserService.esc(this.message("explorer.stat.assets"))).add("</span></div><div><b>").add(String.valueOf(kinds.containsKey(id) ? kinds.get(id).size() : 0)).add(more).add("</b><span>")
				.add(CatalogExplorerUserService.esc(this.message("explorer.stat.kinds"))).add("</span></div><div><b>").add(String.valueOf(schemas.containsKey(id) ? schemas.get(id).size() : 0)).add(more).add("</b><span>").add(CatalogExplorerUserService.esc(this.message("explorer.stat.schemas")))
				.add("</span></div><div class=\"").add(drift > 0 ? "ftcx-bad" : "").add("\"><b>").add(String.valueOf(drift)).add("</b><span>").add(CatalogExplorerUserService.esc(this.message("explorer.stat.drift"))).add("</span></div></div>");
			pWriter.add("<dl class=\"ftmk-facts\">");
			this.fact(pWriter, "explorer.fact.connector", connector.isEmpty() ? this.message("explorer.noConnector") : connector);
			this.fact(pWriter, "fact.owner", this.ownerName(s));
			this.fact(pWriter, "explorer.fact.lastScan", (this.enumLabel(s, Source.LAST_SCAN_STATUS) + " " + this.dateLabel(FormHtml.value(s, Source.LAST_SCAN_AT))).trim());
			this.fact(pWriter, "explorer.fact.domains", domainNames.toString());
			this.fact(pWriter, "explorer.fact.namespace", FormHtml.text(s, Source.LINEAGE_NAMESPACE));
			this.fact(pWriter, "explorer.fact.flows", flows.isEmpty() ? "" : this.message("explorer.flowsCount", Integer.valueOf(flows.size())));
			pWriter.add("</dl><div class=\"ftmk-chips\">");
			if (scanShown) pWriter.add("<span class=\"ftmk-chip ftcx-scan-").add(CatalogExplorerUserService.esc(scan.toLowerCase(Locale.ENGLISH))).add("\">").add(CatalogExplorerUserService.esc(this.enumLabel(s, Source.LAST_SCAN_STATUS))).add("</span>");
			if (kinds.containsKey(id))
			{
				int shown = 0;
				for (final Map.Entry<String, Integer> k : kinds.get(id).entrySet())
				{
					if (shown++ >= 4) break;
					pWriter.add("<span class=\"ftmk-chip\">").add(fromSample ? "" : String.valueOf(k.getValue()) + " ").add(CatalogExplorerUserService.esc(kindLabels.get(id).get(k.getKey()))).add("</span>");
				}
			}
			pWriter.add("</div><div class=\"ftmk-actions\"><a class=\"ftmk-btn ftmk-btn-primary\" href=\"").add(CatalogExplorerUserService.esc(recordURI)).add("\" target=\"_top\">").add(CatalogExplorerUserService.esc(this.message("card.open"))).add("</a>");
			if (assetCount > 0 && this.mayBrowseAssets()) pWriter.add("<button type=\"button\" class=\"ftmk-btn\" data-browse-source=\"").add(CatalogExplorerUserService.esc(id)).add("\" data-href=\"").add(CatalogExplorerUserService.esc(this.assetExplorerURI)).add("\">")
				.add(CatalogExplorerUserService.esc(this.message("explorer.card.browseAssets", Long.valueOf(assetCount)))).add("</button>");
			// the scan runs the ebx-connectors service on the flow's table: shown only when EBX lets the reader run it there
			if (scanFlow != null && !SourcePanes.runURI(scanFlow).isEmpty() && SourcePanes.mayRun(access, this.dataset.getHome().getRepository(), scanFlow)) pWriter.add("<a class=\"ftmk-btn\" href=\"").add(CatalogExplorerUserService.esc(SourcePanes.runURI(scanFlow))).add("\" target=\"_top\" title=\"")
				.add(CatalogExplorerUserService.esc(this.message("explorer.card.scanHint"))).add("\">").add(CatalogExplorerUserService.esc(this.message("explorer.card.scan"))).add("</a>");
			pWriter.add(this.star(s)).add("</div></article>");
	}

	/**
	 * 2026-12-01: "New source" opens the guided creation ({@link SourceWizardServiceDeclaration}), rewritten into the
	 * perspective by the page script; shown only when EBX lets the reader create a source AND run the wizard on the table.
	 */
	String newSourceButton()
	{
		final com.onwbp.adaptation.AdaptationTable sources = this.dataset.getTable(CatalogPaths.SOURCE);
		if (!this.access().mayCreate(sources) || !this.access().mayRun(SourceWizardServiceDeclaration.SERVICE_KEY, sources)) return "";
		final String createURI = MarketplaceUserService.appendQuery(FormHtml.tableURI(this.dataset, CatalogPaths.SOURCE), "service=" + SourceWizardServiceDeclaration.SERVICE_NAME + "&serviceMode=TABLE_VIEW");
		return "<a class=\"ftmk-btn ftmk-btn-primary ftcx-new\" target=\"_top\" data-origin-new=\"" + CatalogExplorerUserService.esc(CatalogPaths.SOURCE.format() + FormHtml.NEW_ORIGIN) + "\" href=\""
			+ CatalogExplorerUserService.esc(createURI) + "\" title=\"" + CatalogExplorerUserService.esc(this.message("explorer.sources.newHint")) + "\">+ "
			+ CatalogExplorerUserService.esc(this.message("explorer.sources.new")) + "</a>";
	}

	/** The search row, the pills and the rail of the source explorer (the same in both modes). */
	void writeSourceTools(final UserServicePaneWriter pWriter, final Map<String, String> pPlatformValues, final Map<String, String> pEnvValues, final Map<String, String> pScanValues)
	{
		final Map<String, String> stateValues = new LinkedHashMap<String, String>();
		stateValues.put("active", this.message("explorer.state.active"));
		stateValues.put("inactive", this.message("explorer.state.inactive"));
		this.openTools(pWriter, "explorer.sources.search", this.sorts(new String[] { "name", "assets", "recentScan" }, this.sourceHiddenSorts()), this.newSourceButton());
		this.page.pillRow(pWriter, "state", this.message("explorer.filter.state"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.SOURCE, Source.ACTIVE), stateValues));
		this.page.pillRow(pWriter, "scan", this.message("explorer.filter.scan"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.SOURCE, Source.LAST_SCAN_STATUS), pScanValues));
		this.page.openRail(pWriter, this.links(FormHtml.tableURI(this.dataset, CatalogPaths.SOURCE), this.assetExplorerURI, "explorer.assets.label"));
		this.favoriteFacet(pWriter);
		this.page.facet(pWriter, "platform", this.message("explorer.filter.platform"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.SOURCE, Source.PLATFORM), pPlatformValues), 10);
		this.page.facet(pWriter, "environment", this.message("explorer.filter.environment"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.SOURCE, Source.ENVIRONMENT), pEnvValues), 6);
		this.page.openMain(pWriter, this.message("explorer.empty"));
	}

	void writeSources(final UserServicePaneWriter pWriter)
	{
		this.head(pWriter);
		// audit D-05: a window of the sources, each one described by exact figures drawn from one grouped read of its assets
		final RequestSortCriteria byLabel = new RequestSortCriteria();
		byLabel.add(Source.LABEL, true);
		final ExplorerReads.Page sourcePage = ExplorerReads.page(this.dataset.getTable(CatalogPaths.SOURCE), this.sourceFilter(this.win.words()), byLabel, this.win.limit, this.session);
		final List<Adaptation> sources = ExplorerReads.recheck(sourcePage.rows, CatalogExplorerUserService.SOURCE_SEARCHED, this.win.words(), null, this.session);
		final ListWindow.View view = this.win.view(sourcePage.rows.size(), sourcePage.total);
		if (view.cut())
		{
			this.writeSourcesServer(pWriter);
			return;
		}
		final SourceCards cards = this.sourceCards(sources, null);
		final Map<String, String> platformValues = new TreeMap<String, String>();
		final Map<String, String> envValues = new LinkedHashMap<String, String>();
		final Map<String, String> scanValues = new LinkedHashMap<String, String>();
		for (final Adaptation s : sources)
		{
			final String platform = FormHtml.fallback(FormHtml.text(s, Source.PLATFORM), "OTHER");
			platformValues.put(platform, this.enumLabel(s, Source.PLATFORM));
			final String env = FormHtml.text(s, Source.ENVIRONMENT);
			if (!env.isEmpty()) envValues.put(env, this.enumLabel(s, Source.ENVIRONMENT));
			final String scan = FormHtml.fallback(FormHtml.text(s, Source.LAST_SCAN_STATUS), "NEVER");
			scanValues.put(scan, this.enumLabel(s, Source.LAST_SCAN_STATUS));
		}
		pWriter.add("<div class=\"ftmk ftcx ftcx-sources\"").add(view.cut() ? " data-cut=\"1\"" : "").add(">");
		this.writeSourceTools(pWriter, platformValues, envValues, scanValues);
		this.windowNotice(pWriter, view, "explorer.sourcesWord", false);
		this.writeSourceGroups(pWriter, sources, cards);
		this.page.closeMain(pWriter);
		pWriter.add("</div>");
		this.script(pWriter, "category");
		this.newOriginScript(pWriter, ".ftcx-sources");
	}

	/** The facet index of the sources, and the figures its sort on assets comes from. */
	static final class SourceIndex
	{
		final FacetIndex facets;
		final SourceFigures figures;

		SourceIndex(final FacetIndex pFacets, final SourceFigures pFigures)
		{
			this.facets = pFacets;
			this.figures = pFigures;
		}
	}

	static final List<String> SOURCE_FILTERS = java.util.Arrays.asList("platform", "environment", "state", "scan");
	static final List<String> SOURCE_SORTS = java.util.Arrays.asList("assets", "recentScan");

	SourceIndex sourceIndex()
	{
		final Adaptation ds = this.dataset;
		final Session reader = this.session;
		final SourceFigures figures = this.sourceFigures();
		return IndexCache.get(IndexCache.key("sourceIndex", ds, reader, CatalogPaths.SOURCE, CatalogPaths.ASSET, CatalogPaths.COLUMN), IndexCache.token(ds, CatalogPaths.SOURCE, CatalogPaths.ASSET, CatalogPaths.COLUMN), new IndexCache.Builder<SourceIndex>()
		{
			@Override
			public SourceIndex build()
			{
				final List<FacetIndex.Row> rows = new ArrayList<FacetIndex.Row>();
				CatalogFacts.each(ds.getTable(CatalogPaths.SOURCE), reader, new CatalogFacts.RowAction()
				{
					@Override
					public void accept(final Adaptation s)
					{
						final String id = FormHtml.str(s, Source.ID);
						final String platform = FormHtml.fallback(FormHtml.text(s, Source.PLATFORM), "OTHER");
						final String[][] values = { { platform }, FacetIndex.one(FormHtml.text(s, Source.ENVIRONMENT)), { Boolean.FALSE.equals(FormHtml.value(s, Source.ACTIVE)) ? "inactive" : "active" },
							{ FormHtml.fallback(FormHtml.text(s, Source.LAST_SCAN_STATUS), "NEVER") } };
						final Long assets = figures.assetCounts.get(id);
						final Object scanned = FormHtml.value(s, Source.LAST_SCAN_AT);
						rows.add(new FacetIndex.Row(s.getOccurrencePrimaryKey().format(), categorizeSource(s).code, FormHtml.fallback(FormHtml.text(s, Source.LABEL), id).toLowerCase(Locale.ENGLISH), values,
							new long[] { assets == null ? 0 : assets.longValue(), scanned instanceof Date ? ((Date) scanned).getTime() / 1000 : 0 }));
					}
				});
				return new SourceIndex(new FacetIndex(CatalogExplorerUserService.SOURCE_FILTERS, CatalogExplorerUserService.SOURCE_SORTS, rows), figures);
			}
		});
	}

	void writeSourcesServer(final UserServicePaneWriter pWriter)
	{
		final SourceIndex index = this.sourceIndex();
		final java.util.Set<String> visible = IndexCache.visibleKeys(this.dataset, CatalogPaths.SOURCE, this.session);
		final Map<String, java.util.Set<String>> selection = new LinkedHashMap<String, java.util.Set<String>>();
		final FacetIndex.Result result = this.exact(index.facets).query(selection, this.allowed(CatalogPaths.SOURCE, this.searchKeys(this.win.query, index)), this.favorites, FacetIndex.NAME, 0);
		final List<FacetIndex.Row> first = result.page(0, this.win.window);
		final List<Adaptation> sources = this.rows(CatalogPaths.SOURCE, Source.ID, first);
		final Map<String, String> platformValues = new TreeMap<String, String>();
		for (final String v : this.exact(index.facets).values("platform", visible).keySet()) platformValues.put(v, this.enumLabel(CatalogPaths.SOURCE, Source.PLATFORM, v));
		final Map<String, String> envValues = new LinkedHashMap<String, String>();
		for (final String v : this.exact(index.facets).values("environment", visible).keySet()) envValues.put(v, this.enumLabel(CatalogPaths.SOURCE, Source.ENVIRONMENT, v));
		final Map<String, String> scanValues = new LinkedHashMap<String, String>();
		for (final String v : this.exact(index.facets).values("scan", visible).keySet()) scanValues.put(v, this.enumLabel(CatalogPaths.SOURCE, Source.LAST_SCAN_STATUS, v));
		pWriter.add("<div class=\"ftmk ftcx ftcx-sources\"").add(FacetedPage.serverAttributes(pWriter.getURLForAjaxRequest(this.queryRequest), FacetedPage.serverInit(result, first.size(), selection))).add(">");
		this.writeSourceTools(pWriter, platformValues, envValues, scanValues);
		this.page.windowInputs(pWriter, this.win.query, "", this.win.window);
		this.page.serverNotice(pWriter, this.message("explorer.sourcesWord"), this.win.window, this.win.max);
		this.writeSourceGroups(pWriter, sources, this.sourceCards(sources, index));
		this.page.closeMain(pWriter);
		pWriter.add("</div>");
		this.script(pWriter, "category");
		this.newOriginScript(pWriter, ".ftcx-sources");
	}

	// ------------------------------------------------------------------ data products

	/** A facet or filter value made of a record key: the page splits multi-valued attributes on spaces. */
	static String token(final String pKey)
	{
		return pKey == null ? "" : pKey.trim().replaceAll("\\s+", "_");
	}

	/** What the product cards of one page need besides the products, read for those products only (audit D-05). */
	static final class ProductCards
	{
		final Map<String, Adaptation> domains = new LinkedHashMap<String, Adaptation>();
		final Map<String, Adaptation> assets = new HashMap<String, Adaptation>();
		final Map<String, String> tagLabels = new HashMap<String, String>();
		final Map<String, String> tagFamilies = new HashMap<String, String>();
		final Map<String, Adaptation> sources = new HashMap<String, Adaptation>();
		final Map<String, List<Adaptation>> portsByProduct = new HashMap<String, List<Adaptation>>();
		final Map<String, Integer> pendingByProduct = new HashMap<String, Integer>();
		final Map<String, Integer> trustByProduct = new HashMap<String, Integer>();
		final Map<String, String> flagsByProduct = new HashMap<String, String>();
		boolean membersCut;
		final boolean[] columnsCut = new boolean[1];
		com.on.ebx.catalog.ebx.People.Cache people;
	}

	/**
	 * Reads what the cards of these products show: their member assets, output ports, waiting requests, and the domains, tags
	 * and target sources they name, each in one keyed read (never a lookup per member). The trust scores and health flags come
	 * from the index in server mode, else are computed here from the members' columns.
	 */
	ProductCards productCards(final List<Adaptation> pProducts, final ProductIndex pIndex)
	{
		final ProductCards cards = new ProductCards();
		final Date now = new Date();
		final List<String> productKeys = new ArrayList<String>();
		final java.util.Set<String> memberIds = new java.util.LinkedHashSet<String>(), domainCodes = new java.util.HashSet<String>(), tagCodes = new java.util.HashSet<String>();
		for (final Adaptation p : pProducts)
		{
			productKeys.add(p.getOccurrencePrimaryKey().format());
			domainCodes.add(FormHtml.text(p, CatalogPaths.DataProduct.DOMAIN));
			final Object tags = FormHtml.value(p, CatalogPaths.DataProduct.TAGS);
			if (tags instanceof List) for (final Object t : (List<?>) tags) tagCodes.add(String.valueOf(t));
			final Object members = FormHtml.value(p, CatalogPaths.DataProduct.ASSETS);
			if (members instanceof List) for (final Object id : (List<?>) members)
			{
				if (memberIds.size() >= CatalogExplorerUserService.MAX_MEMBERS)
				{
					cards.membersCut = true;
					break;
				}
				memberIds.add(String.valueOf(id));
			}
		}
		// the member assets, in one keyed read per hundred keys (names searched, member counts)
		cards.assets.putAll(ExplorerReads.byKey(this.dataset.getTable(CatalogPaths.ASSET), Asset.ASSET_KEY, memberIds, this.session));
		// output ports per product, and which products have a live channel late or never run
		final Map<String, Boolean> lateByProduct = new HashMap<String, Boolean>();
		final java.util.Set<String> targetSources = new java.util.HashSet<String>();
		if (this.dataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) != null)
		{
			final List<Adaptation> ports = ExplorerReads.whereIn(this.dataset.getTable(CatalogPaths.OUTPUT_PORT), CatalogPaths.OutputPort.DATA_PRODUCT, false, productKeys, null, CatalogExplorerUserService.MAX_COLUMNS, null, this.session);
			Collections.sort(ports, new Comparator<Adaptation>()
			{
				@Override
				public int compare(final Adaptation a, final Adaptation b)
				{
					return FormHtml.text(a, CatalogPaths.OutputPort.CODE).compareToIgnoreCase(FormHtml.text(b, CatalogPaths.OutputPort.CODE));
				}
			});
			for (final Adaptation port : ports)
			{
				final String product = FormHtml.str(port, CatalogPaths.OutputPort.DATA_PRODUCT);
				if (product == null) continue;
				if (!cards.portsByProduct.containsKey(product)) cards.portsByProduct.put(product, new ArrayList<Adaptation>());
				cards.portsByProduct.get(product).add(port);
				if (!lateByProduct.containsKey(product)) lateByProduct.put(product, Boolean.FALSE);
				if (CatalogExplorerUserService.late(port, now)) lateByProduct.put(product, Boolean.TRUE);
				final String target = FormHtml.str(port, CatalogPaths.OutputPort.TARGET_SOURCE);
				if (target != null) targetSources.add(target);
			}
		}
		// waiting access requests per product shown
		for (final Adaptation r : ExplorerReads.whereIn(this.dataset.getTable(CatalogPaths.ACCESS_REQUEST), CatalogPaths.AccessRequest.DATA_PRODUCT, false, productKeys, "./status='PENDING'", CatalogExplorerUserService.MAX_COLUMNS, null, this.session))
		{
			final String product = FormHtml.str(r, CatalogPaths.AccessRequest.DATA_PRODUCT);
			if (product != null) CatalogExplorerUserService.bump(cards.pendingByProduct, product);
		}
		cards.domains.putAll(this.domains(domainCodes));
		this.tags(tagCodes, cards.tagLabels, cards.tagFamilies);
		cards.sources.putAll(ExplorerReads.byKey(this.dataset.getTable(CatalogPaths.SOURCE), Source.ID, targetSources, this.session));
		cards.people = this.people();
		if (pIndex != null)
		{
			for (final Adaptation p : pProducts)
			{
				// the index answers at the dataset level; the card applies the rules of its own record too
				final String key = p.getOccurrencePrimaryKey().format();
				final ProductIndex.Fact f = pIndex.facts.get(key);
				cards.trustByProduct.put(key, Integer.valueOf(f == null || this.access().hidden(p, CatalogPaths.DataProduct.TRUST_SCORE) ? 0 : f.trust));
				cards.flagsByProduct.put(key, f == null ? "" : ExplorerRights.strip(f.flags, ExplorerRights.hidden(this.access(), this.dataset, ExplorerRights.PRODUCT_FLAGS, p)));
			}
			return cards;
		}
		// trust scores from the members' columns (read for those members only)
		final Map<String, List<Adaptation>> columnRows = new HashMap<String, List<Adaptation>>();
		for (final Adaptation c : ExplorerReads.whereIn(this.dataset.getTable(CatalogPaths.COLUMN), Column.ASSET, false, cards.assets.keySet(), null, CatalogExplorerUserService.MAX_COLUMNS, cards.columnsCut, this.session))
		{
			final String asset = FormHtml.str(c, Column.ASSET);
			if (!columnRows.containsKey(asset)) columnRows.put(asset, new ArrayList<Adaptation>());
			columnRows.get(asset).add(c);
		}
		final Map<String, Integer> trustByAsset = new HashMap<String, Integer>();
		for (final Map.Entry<String, Adaptation> a : cards.assets.entrySet()) trustByAsset.put(a.getKey(), Integer.valueOf(com.on.ebx.catalog.ebx.TrustScoreFunction.score(a.getValue(), columnRows.get(a.getKey()))));
		for (final Adaptation p : pProducts)
		{
			final String key = p.getOccurrencePrimaryKey().format();
			final int trust = this.access().hidden(p, CatalogPaths.DataProduct.TRUST_SCORE) ? 0 : com.on.ebx.catalog.ebx.ProductTrustScoreFunction.score(p, trustByAsset, lateByProduct);
			cards.trustByProduct.put(key, Integer.valueOf(trust));
			final List<Adaptation> ports = cards.portsByProduct.containsKey(key) ? cards.portsByProduct.get(key) : new ArrayList<Adaptation>();
			boolean outside = false;
			for (final Adaptation port : ports)
				if (!"NATIVE".equals(FormHtml.text(port, CatalogPaths.OutputPort.KIND)) && !"RETIRED".equals(FormHtml.text(port, CatalogPaths.OutputPort.STATUS))) outside = true;
			final int pending = cards.pendingByProduct.containsKey(key) ? cards.pendingByProduct.get(key).intValue() : 0;
			cards.flagsByProduct.put(key, ExplorerRights.strip(CatalogExplorerUserService.productFlags(p, Boolean.TRUE.equals(lateByProduct.get(key)), pending, outside, trust),
				ExplorerRights.hidden(this.access(), this.dataset, ExplorerRights.PRODUCT_FLAGS, p)));
		}
		return cards;
	}

	/** The health flags of a product, space-separated; "attention" first when something blocks a consumer. */
	static String productFlags(final Adaptation p, final boolean pLate, final int pPending, final boolean pOutside, final int pTrust)
	{
		final Object members = FormHtml.value(p, CatalogPaths.DataProduct.ASSETS);
		final int memberCount = members instanceof List ? ((List<?>) members).size() : 0;
		final String owner = FormHtml.text(p, CatalogPaths.DataProduct.OWNER);
		final StringBuilder flags = new StringBuilder();
		if (pLate) flags.append(" portLate");
		if (pPending > 0) flags.append(" requests");
		if (!pOutside) flags.append(" noPort");
		if (memberCount == 0) flags.append(" noAssets");
		if (owner.isEmpty()) flags.append(" noOwner");
		if (FormHtml.text(p, CatalogPaths.DataProduct.DESCRIPTION).trim().isEmpty()) flags.append(" noDescription");
		if (FormHtml.text(p, CatalogPaths.DataProduct.DOMAIN).isEmpty()) flags.append(" noDomain");
		if (memberCount > 0 && pTrust < 50) flags.append(" lowTrust");
		// "needs attention": what blocks a consumer, not a product still being drafted without a channel
		if (pLate || pPending > 0 || memberCount == 0 || owner.isEmpty() || (memberCount > 0 && pTrust < 50)) flags.insert(0, " attention");
		return flags.toString().trim();
	}

	/** One group per domain (catalog order), then the products without a known domain. */
	void writeProductGroups(final UIBodyWriter pWriter, final List<Adaptation> pProducts, final ProductCards pCards)
	{
		final Date now = new Date();
		final List<String> order = new ArrayList<String>(pCards.domains.keySet());
		order.add("");
		int groupOrder = 0;
		for (final String domainCode : order)
		{
			boolean opened = false;
			for (final Adaptation p : pProducts)
			{
				final String productDomain = FormHtml.text(p, CatalogPaths.DataProduct.DOMAIN);
				if (!domainCode.equals(productDomain) && !(domainCode.isEmpty() && !pCards.domains.containsKey(productDomain))) continue;
				if (!opened)
				{
					final Adaptation d = pCards.domains.get(domainCode);
					this.page.openGroup(pWriter, domainCode.isEmpty() ? "none" : domainCode, groupOrder++, false);
					pWriter.add(CatalogExplorerUserService.esc(d == null ? this.message("explorer.noDomain") : FormHtml.text(d, CatalogPaths.Domain.LABEL)));
					this.page.closeGroupHeading(pWriter, this.message("explorer.productsWord"), d == null ? "" : FormHtml.text(d, CatalogPaths.Domain.DESCRIPTION));
					opened = true;
				}
				final String key = p.getOccurrencePrimaryKey().format();
				this.productCard(pWriter, p, pCards.domains, pCards.assets, pCards.tagLabels, pCards.tagFamilies, pCards.sources, pCards.portsByProduct.get(key),
					pCards.pendingByProduct.containsKey(key) ? pCards.pendingByProduct.get(key).intValue() : 0, pCards.trustByProduct.containsKey(key) ? pCards.trustByProduct.get(key).intValue() : 0,
					FormHtml.fallback(pCards.flagsByProduct.get(key), ""), pCards.people, now);
			}
			if (opened) this.page.closeGroup(pWriter);
		}
	}

	/** The health flags of the product explorer, value → label. */
	Map<String, String> productFlagValues()
	{
		final Map<String, String> flagValues = new LinkedHashMap<String, String>();
		for (final String f : new String[] { "attention", "portLate", "requests", "noPort", "noAssets", "noOwner", "noDescription", "noDomain", "lowTrust" }) flagValues.put(f, this.message("explorer.flag." + f));
		return ExplorerRights.without(flagValues, ExplorerRights.hidden(this.access(), this.dataset, ExplorerRights.PRODUCT_FLAGS, null));
	}

	/** The key figures, the search row, the pills and the rail of the product explorer (the same in both modes). */
	void writeProductTools(final UserServicePaneWriter pWriter, final long pTotal, final long pPublished, final long pDrafts, final int pAttention, final int pLate, final int pWaiting,
		final Map<String, String> pDomainValues, final Map<String, String> pOwners, final Map<String, String> pChannelValues, final boolean pEmpty)
	{
		final Map<String, String> statusValues = new LinkedHashMap<String, String>();
		final boolean statusHidden = this.hidden(CatalogPaths.DATA_PRODUCT, CatalogPaths.DataProduct.STATUS);
		if (!statusHidden) for (final String st : new String[] { "PUBLISHED", "DRAFT", "DEPRECATED" }) statusValues.put(st, this.enumLabel(CatalogPaths.DATA_PRODUCT, CatalogPaths.DataProduct.STATUS, st));
		// rule of 2026-10-14: a key figure that reads a field hidden from the reader is not drawn
		final java.util.Set<String> hiddenFlags = ExplorerRights.hidden(this.access(), this.dataset, ExplorerRights.PRODUCT_FLAGS, null);
		// key figures: each one filters the page; "New data product" opens the creation wizard
		pWriter.add("<div class=\"ftpx-kpis\">");
		this.kpi(pWriter, "", "", pTotal, "explorer.kpi.total", "");
		if (!statusHidden) this.kpi(pWriter, "status", "PUBLISHED", pPublished, "explorer.kpi.published", "");
		if (!statusHidden) this.kpi(pWriter, "status", "DRAFT", pDrafts, "explorer.kpi.draft", "");
		if (!hiddenFlags.contains("attention")) this.kpi(pWriter, "flags", "attention", pAttention, "explorer.kpi.attention", pAttention > 0 ? " ftpx-kpi-warn" : "");
		if (!hiddenFlags.contains("portLate")) this.kpi(pWriter, "flags", "portLate", pLate, "explorer.kpi.late", pLate > 0 ? " ftpx-kpi-bad" : "");
		if (!hiddenFlags.contains("requests")) this.kpi(pWriter, "flags", "requests", pWaiting, "explorer.kpi.requests", pWaiting > 0 ? " ftpx-kpi-warn" : "");
		// the guided creation (which offers EBX's own form too): rewritten into the perspective by the page script, Close comes back here
		final String createURI = MarketplaceUserService.appendQuery(FormHtml.tableURI(this.dataset, CatalogPaths.DATA_PRODUCT), "service=" + ProductWizardServiceDeclaration.SERVICE_NAME + "&serviceMode=TABLE_VIEW");
		// creation: only when EBX lets the reader create a product AND run the wizard on the table (its own "+" follows the same rights)
		final com.onwbp.adaptation.AdaptationTable productTable = this.dataset.getTable(CatalogPaths.DATA_PRODUCT);
		if (this.access().mayCreate(productTable) && this.access().mayRun(com.orchestranetworks.service.ServiceKey.forName(ProductWizardServiceDeclaration.SERVICE_NAME), productTable))
		{
			pWriter.add("<a class=\"ftmk-btn ftmk-btn-primary ftpx-new\" target=\"_top\" data-origin-new=\"").add(CatalogExplorerUserService.esc(CatalogPaths.DATA_PRODUCT.format() + FormHtml.NEW_ORIGIN)).add("\" href=\"").add(CatalogExplorerUserService.esc(createURI)).add("\" title=\"")
				.add(CatalogExplorerUserService.esc(this.message("explorer.products.newHint"))).add("\">+ ").add(CatalogExplorerUserService.esc(this.message("explorer.products.new"))).add("</a>");
		}
		pWriter.add("</div>");
		this.openTools(pWriter, "explorer.products.search", this.sorts(new String[] { "name", "trust", "assets", "ports", "recent" }, this.productHiddenSorts()));
		this.page.pillRow(pWriter, "flags", this.message("explorer.filter.health"), this.productFlagValues());
		this.page.openRail(pWriter, this.links(FormHtml.tableURI(this.dataset, CatalogPaths.DATA_PRODUCT), this.assetExplorerURI, "explorer.assets.label"));
		this.favoriteFacet(pWriter);
		this.page.facet(pWriter, "status", this.message("explorer.filter.status"), statusValues, 3);
		this.page.facet(pWriter, "domain", this.message("marketplace.domain"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.DATA_PRODUCT, CatalogPaths.DataProduct.DOMAIN), pDomainValues), 6);
		this.page.facet(pWriter, "owner", this.message("explorer.filter.owner"), CatalogExplorerUserService.unless(this.hidden(CatalogPaths.DATA_PRODUCT, CatalogPaths.DataProduct.OWNER), pOwners), 6);
		this.page.facet(pWriter, "channel", this.message("explorer.filter.channel"),
			CatalogExplorerUserService.unless(this.access().tableHidden(this.dataset, CatalogPaths.OUTPUT_PORT) || this.hidden(CatalogPaths.OUTPUT_PORT, CatalogPaths.OutputPort.DATA_PRODUCT), pChannelValues), 6);
		this.page.openMain(pWriter, this.message(pEmpty ? "explorer.products.none" : "explorer.empty"));
	}

	/** Owner code → name, ordered by name. */
	static Map<String, String> byName(final Map<String, String> pOwnerValues)
	{
		final Map<String, String> ownersByName = new LinkedHashMap<String, String>();
		final Map<String, String> byLabel = new TreeMap<String, String>();
		for (final Map.Entry<String, String> o : pOwnerValues.entrySet()) byLabel.put(o.getValue().toLowerCase(Locale.ENGLISH) + "|" + o.getKey(), o.getKey());
		for (final String code : byLabel.values()) ownersByName.put(code, pOwnerValues.get(code));
		return ownersByName;
	}

	/**
	 * Every data product, for the people who build and run them: key figures that filter on click, one card per product
	 * grouped by domain, with its members, its output ports (freshness, Publish / Simulate in place) and its waiting access
	 * requests. The health flags say what to fix; "Browse assets" opens the asset explorer on the product's members.
	 */
	void writeProducts(final UserServicePaneWriter pWriter)
	{
		this.head(pWriter);
		// audit D-05: a window of the products (server-side search, limit); everything else is read for those products only
		final RequestSortCriteria byName = new RequestSortCriteria();
		byName.add(CatalogPaths.DataProduct.NAME, true);
		final ExplorerReads.Page productPage = ExplorerReads.page(this.dataset.getTable(CatalogPaths.DATA_PRODUCT), this.productFilter(this.win.words()), byName, this.win.limit, this.session);
		final List<Adaptation> products = ExplorerReads.recheck(productPage.rows, CatalogExplorerUserService.PRODUCT_SEARCHED, this.win.words(), null, this.session);
		final ListWindow.View view = this.win.view(productPage.rows.size(), productPage.total);
		if (view.cut())
		{
			this.writeProductsServer(pWriter);
			return;
		}
		final ProductCards cards = this.productCards(products, null);
		final long publishedTotal = ExplorerReads.size(this.dataset.getTable(CatalogPaths.DATA_PRODUCT), "./status='PUBLISHED'", this.session);
		final long draftTotal = ExplorerReads.size(this.dataset.getTable(CatalogPaths.DATA_PRODUCT), "./status='DRAFT'", this.session);
		// filter vocabularies present in the data, and the key figures
		final Map<String, String> domainValues = new LinkedHashMap<String, String>();
		final Map<String, String> ownerValues = new TreeMap<String, String>();
		final Map<String, String> channelValues = new TreeMap<String, String>();
		int published = 0, drafts = 0, attention = 0, late = 0, waiting = 0;
		final java.util.Set<String> usedDomains = new java.util.HashSet<String>();
		for (final Adaptation p : products)
		{
			final String key = p.getOccurrencePrimaryKey().format();
			final String status = FormHtml.fallback(FormHtml.text(p, CatalogPaths.DataProduct.STATUS), "DRAFT");
			if ("PUBLISHED".equals(status)) published++;
			if ("DRAFT".equals(status)) drafts++;
			usedDomains.add(FormHtml.text(p, CatalogPaths.DataProduct.DOMAIN));
			final String owner = FormHtml.text(p, CatalogPaths.DataProduct.OWNER);
			if (!owner.isEmpty()) ownerValues.put(owner, FormHtml.fallback(cards.people.name(owner), owner));
			if (cards.portsByProduct.containsKey(key)) for (final Adaptation port : cards.portsByProduct.get(key)) channelValues.put(this.channel(port), this.channelLabel(port, cards.sources));
			final String flags = " " + cards.flagsByProduct.get(key) + " ";
			if (flags.contains(" portLate ")) late++;
			if (flags.contains(" attention ")) attention++;
			waiting += cards.pendingByProduct.containsKey(key) ? cards.pendingByProduct.get(key).intValue() : 0;
		}
		for (final Adaptation d : cards.domains.values()) domainValues.put(FormHtml.str(d, CatalogPaths.Domain.CODE), FormHtml.text(d, CatalogPaths.Domain.LABEL));
		for (final String used : usedDomains) if (!cards.domains.containsKey(used)) domainValues.put("none", this.message("explorer.noDomain"));

		pWriter.add("<div class=\"ftmk ftcx ftcx-products\"").add(view.cut() ? " data-cut=\"1\"" : "").add(">");
		this.writeProductTools(pWriter, productPage.total < 0 ? products.size() : productPage.total, publishedTotal < 0 ? published : publishedTotal, draftTotal < 0 ? drafts : draftTotal, attention, late, waiting,
			domainValues, CatalogExplorerUserService.byName(ownerValues), channelValues, products.isEmpty());
		this.windowNotice(pWriter, view, "explorer.productsWord", cards.columnsCut[0] || cards.membersCut);
		this.writeProductGroups(pWriter, products, cards);
		this.page.closeMain(pWriter);
		pWriter.add("</div>");
		this.productScripts(pWriter);
	}

	/** "New source": the wizard's Cancel and Close come back to this page (the same origin as a card's Open). */
	void newOriginScript(final UserServicePaneWriter pWriter, final String pRootSelector)
	{
		pWriter.addJS_cr("(function(){var root=document.querySelector('" + pRootSelector + "');if(!root)return;"
			+ "root.querySelectorAll('[data-origin-new]').forEach(function(a){a.addEventListener('click',function(){" + BrowserStorage.store(BrowserStorage.userId(this.session)) + ".set('session','"
			+ FormHtml.ORIGIN_KEY + "','',{id:a.dataset.originNew,url:window.top.location.href});});});})();");
	}

	void productScripts(final UserServicePaneWriter pWriter)
	{
		this.script(pWriter, "domain");
		pWriter.addJS_cr("(function(){var F=document.querySelector('.ftcx').ftFacets;F.onCards(function(){" + OutputPortsPane.publishJS(this.locale) + "});})();");
		// a key figure selects its filter (and only it), the first one clears every filter
		pWriter.addJS_cr("(function(){var root=document.querySelector('.ftcx-products');if(!root)return;var F=root.ftFacets;"
			+ "root.querySelectorAll('[data-origin-new]').forEach(function(a){a.addEventListener('click',function(){" + BrowserStorage.store(BrowserStorage.userId(this.session)) + ".set('session','" + FormHtml.ORIGIN_KEY + "','',{id:a.dataset.originNew,url:window.top.location.href});});});"
			+ "root.querySelectorAll('[data-kpi]').forEach(function(b){b.addEventListener('click',function(){var clear=document.getElementById('ftcxClear');if(clear)clear.click();"
			+ "if(b.dataset.kpi){F.select(b.dataset.kpi,b.dataset.kpiValue);F.changed();}});});})();");
	}

	// ------------------------------------------------------------------ data products, server mode

	/** The facet index of the products, the facts of each (trust, flags, waiting requests) and the channels it names. */
	static final class ProductIndex
	{
		static final class Fact
		{
			int trust;
			String flags;
			int pending;
		}

		final FacetIndex facets;
		final Map<String, Fact> facts;
		/** Channel token → {kind, target source} of one port that carries it (its label is computed in the reader's language). */
		final Map<String, String[]> channels;
		final Map<String, String> owners;

		ProductIndex(final FacetIndex pFacets, final Map<String, Fact> pFacts, final Map<String, String[]> pChannels, final Map<String, String> pOwners)
		{
			this.facets = pFacets;
			this.facts = pFacts;
			this.channels = pChannels;
			this.owners = pOwners;
		}
	}

	static final List<String> PRODUCT_FILTERS = java.util.Arrays.asList("status", "domain", "owner", "channel", "flags");
	static final List<String> PRODUCT_SORTS = java.util.Arrays.asList("trust", "assets", "ports", "recent");

	/**
	 * Every product the reader may read as a facet row: one streaming read of OutputPort, of the waiting AccessRequests, of
	 * Domain and of DataProduct, the member trust scores from the cached asset facts. Cached until one of those tables changes.
	 */
	ProductIndex productIndex()
	{
		final Adaptation ds = this.dataset;
		final Session reader = this.session;
		return IndexCache.get(IndexCache.key("productIndex", ds, reader, CatalogPaths.DATA_PRODUCT, CatalogPaths.OUTPUT_PORT, CatalogPaths.ACCESS_REQUEST, CatalogPaths.DOMAIN, CatalogPaths.ASSET, CatalogPaths.COLUMN), IndexCache.token(ds, CatalogPaths.DATA_PRODUCT, CatalogPaths.OUTPUT_PORT, CatalogPaths.ACCESS_REQUEST, CatalogPaths.DOMAIN, CatalogPaths.ASSET, CatalogPaths.COLUMN), new IndexCache.Builder<ProductIndex>()
		{
			@Override
			public ProductIndex build()
			{
				return CatalogExplorerUserService.this.buildProductIndex(ds, reader);
			}
		});
	}

	ProductIndex buildProductIndex(final Adaptation pDataset, final Session pReader)
	{
		final Date now = new Date();
		final Map<String, List<String>> channelsByProduct = new HashMap<String, List<String>>();
		final Map<String, Integer> portsByProduct = new HashMap<String, Integer>();
		final Map<String, Boolean> lateByProduct = new HashMap<String, Boolean>();
		final java.util.Set<String> outside = new java.util.HashSet<String>();
		final Map<String, String[]> channels = new HashMap<String, String[]>();
		if (pDataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) != null)
		{
			CatalogFacts.each(pDataset.getTable(CatalogPaths.OUTPUT_PORT), pReader, new CatalogFacts.RowAction()
			{
				@Override
				public void accept(final Adaptation port)
				{
					final String product = FormHtml.str(port, CatalogPaths.OutputPort.DATA_PRODUCT);
					if (product == null) return;
					CatalogExplorerUserService.bump(portsByProduct, product);
					final String channel = CatalogExplorerUserService.this.channel(port);
					if (!channelsByProduct.containsKey(product)) channelsByProduct.put(product, new ArrayList<String>());
					if (!channelsByProduct.get(product).contains(channel)) channelsByProduct.get(product).add(channel);
					if (!channels.containsKey(channel)) channels.put(channel, new String[] { FormHtml.text(port, CatalogPaths.OutputPort.KIND), FormHtml.str(port, CatalogPaths.OutputPort.TARGET_SOURCE) });
					if (!lateByProduct.containsKey(product)) lateByProduct.put(product, Boolean.FALSE);
					if (CatalogExplorerUserService.late(port, now)) lateByProduct.put(product, Boolean.TRUE);
					if (!"NATIVE".equals(FormHtml.text(port, CatalogPaths.OutputPort.KIND)) && !"RETIRED".equals(FormHtml.text(port, CatalogPaths.OutputPort.STATUS))) outside.add(product);
				}
			});
		}
		final Map<String, Integer> pending = new HashMap<String, Integer>();
		CatalogFacts.each(pDataset.getTable(CatalogPaths.ACCESS_REQUEST), pReader, "./status='PENDING'", new CatalogFacts.RowAction()
		{
			@Override
			public void accept(final Adaptation r)
			{
				final String product = FormHtml.str(r, CatalogPaths.AccessRequest.DATA_PRODUCT);
				if (product != null) CatalogExplorerUserService.bump(pending, product);
			}
		});
		final java.util.Set<String> domains = new java.util.HashSet<String>();
		CatalogFacts.each(pDataset.getTable(CatalogPaths.DOMAIN), pReader, new CatalogFacts.RowAction()
		{
			@Override
			public void accept(final Adaptation d)
			{
				domains.add(FormHtml.str(d, CatalogPaths.Domain.CODE));
			}
		});
		final CatalogFacts.Assets assets = CatalogFacts.assets(pDataset, pReader);
		final Map<String, Integer> trustByAsset = assets.trust();
		final Map<String, ProductIndex.Fact> facts = new HashMap<String, ProductIndex.Fact>();
		final Map<String, String> owners = new HashMap<String, String>();
		final List<FacetIndex.Row> rows = new ArrayList<FacetIndex.Row>();
		CatalogFacts.each(pDataset.getTable(CatalogPaths.DATA_PRODUCT), pReader, new CatalogFacts.RowAction()
		{
			@Override
			public void accept(final Adaptation p)
			{
				final String key = p.getOccurrencePrimaryKey().format();
				final ProductIndex.Fact f = new ProductIndex.Fact();
				final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.forSession(pReader);
				f.trust = access.hidden(p, CatalogPaths.DataProduct.TRUST_SCORE) ? 0 : com.on.ebx.catalog.ebx.ProductTrustScoreFunction.score(p, trustByAsset, lateByProduct);
				f.pending = pending.containsKey(key) ? pending.get(key).intValue() : 0;
				f.flags = ExplorerRights.strip(CatalogExplorerUserService.productFlags(p, Boolean.TRUE.equals(lateByProduct.get(key)), f.pending, outside.contains(key), f.trust),
					ExplorerRights.hidden(access, pDataset, ExplorerRights.PRODUCT_FLAGS, p));
				facts.put(key, f);
				final String domain = FormHtml.text(p, CatalogPaths.DataProduct.DOMAIN);
				final String group = domains.contains(domain) ? domain : "none";
				final String owner = FormHtml.text(p, CatalogPaths.DataProduct.OWNER);
				if (!owner.isEmpty()) owners.put(owner, owner);
				int members = 0;
				final Object list = FormHtml.value(p, CatalogPaths.DataProduct.ASSETS);
				if (list instanceof List) for (final Object id : (List<?>) list) if (assets.byKey.containsKey(String.valueOf(id))) members++;
				final List<String> channelList = channelsByProduct.containsKey(key) ? channelsByProduct.get(key) : java.util.Collections.<String>emptyList();
				final Object refreshed = FormHtml.value(p, CatalogPaths.DataProduct.LAST_REFRESHED_AT);
				final String code = FormHtml.text(p, CatalogPaths.DataProduct.CODE);
				final String[][] values = { { FormHtml.fallback(FormHtml.text(p, CatalogPaths.DataProduct.STATUS), "DRAFT") }, { group }, FacetIndex.one(owner), channelList.toArray(new String[0]), FacetIndex.words(f.flags) };
				rows.add(new FacetIndex.Row(key, group, FormHtml.fallback(FormHtml.text(p, CatalogPaths.DataProduct.NAME), code).toLowerCase(Locale.ENGLISH), values,
					new long[] { f.trust, members, portsByProduct.containsKey(key) ? portsByProduct.get(key).intValue() : 0, refreshed instanceof Date ? ((Date) refreshed).getTime() / 1000 : 0 }));
			}
		});
		return new ProductIndex(new FacetIndex(CatalogExplorerUserService.PRODUCT_FILTERS, CatalogExplorerUserService.PRODUCT_SORTS, rows), facts, channels, owners);
	}

	void writeProductsServer(final UserServicePaneWriter pWriter)
	{
		final ProductIndex index = this.productIndex();
		final java.util.Set<String> visible = IndexCache.visibleKeys(this.dataset, CatalogPaths.DATA_PRODUCT, this.session);
		final Map<String, java.util.Set<String>> selection = new LinkedHashMap<String, java.util.Set<String>>();
		final FacetIndex.Result result = this.exact(index.facets).query(selection, this.allowed(CatalogPaths.DATA_PRODUCT, this.searchKeys(this.win.query, index)), this.favorites, FacetIndex.NAME, 0);
		final List<FacetIndex.Row> first = result.page(0, this.win.window);
		final List<Adaptation> products = this.rows(CatalogPaths.DATA_PRODUCT, CatalogPaths.DataProduct.CODE, first);
		final ProductCards cards = this.productCards(products, index);
		// the key figures over every product (not the page)
		final FacetIndex.Result all = this.exact(index.facets).query(null, this.allowed(CatalogPaths.DATA_PRODUCT, null), null, FacetIndex.NAME, 0);
		final Map<String, Integer> statuses = all.counts.get("status"), flags = all.counts.get("flags");
		int waiting = 0;
		for (final Map.Entry<String, ProductIndex.Fact> f : index.facts.entrySet()) if (visible == null || visible.contains(f.getKey())) waiting += f.getValue().pending;
		// the facets list every value of every product; their labels are read for those values only
		final Map<String, String> domainValues = new LinkedHashMap<String, String>();
		final java.util.Set<String> domainCodes = this.exact(index.facets).values("domain", visible).keySet();
		for (final Adaptation d : this.domains(domainCodes).values()) domainValues.put(FormHtml.str(d, CatalogPaths.Domain.CODE), FormHtml.text(d, CatalogPaths.Domain.LABEL));
		if (domainCodes.contains("none")) domainValues.put("none", this.message("explorer.noDomain"));
		final Map<String, String> ownerValues = new TreeMap<String, String>();
		for (final String owner : this.exact(index.facets).values("owner", visible).keySet()) ownerValues.put(owner, FormHtml.fallback(cards.people.name(owner), owner));
		final java.util.Set<String> shownChannels = this.exact(index.facets).values("channel", visible).keySet();
		final java.util.Set<String> targets = new java.util.HashSet<String>();
		for (final Map.Entry<String, String[]> c : index.channels.entrySet()) if (shownChannels.contains(c.getKey()) && c.getValue()[1] != null) targets.add(c.getValue()[1]);
		final Map<String, Adaptation> targetSources = ExplorerReads.byKey(this.dataset.getTable(CatalogPaths.SOURCE), Source.ID, targets, this.session);
		final Map<String, String> channelValues = new TreeMap<String, String>();
		for (final Map.Entry<String, String[]> c : index.channels.entrySet())
		{
			if (!shownChannels.contains(c.getKey())) continue;
			final Adaptation target = c.getValue()[1] == null ? null : targetSources.get(c.getValue()[1]);
			channelValues.put(c.getKey(), "NATIVE".equals(c.getValue()[0]) ? this.message("explorer.channel.native")
				: target != null ? FormHtml.fallback(FormHtml.text(target, Source.LABEL), FormHtml.str(target, Source.ID)) : this.enumLabel(CatalogPaths.OUTPUT_PORT, CatalogPaths.OutputPort.KIND, c.getValue()[0]));
		}
		pWriter.add("<div class=\"ftmk ftcx ftcx-products\"").add(FacetedPage.serverAttributes(pWriter.getURLForAjaxRequest(this.queryRequest), FacetedPage.serverInit(result, first.size(), selection))).add(">");
		this.writeProductTools(pWriter, all.rows.size(), CatalogExplorerUserService.count(statuses, "PUBLISHED"), CatalogExplorerUserService.count(statuses, "DRAFT"), CatalogExplorerUserService.count(flags, "attention"),
			CatalogExplorerUserService.count(flags, "portLate"), waiting, domainValues, CatalogExplorerUserService.byName(ownerValues), channelValues, all.rows.isEmpty());
		this.page.windowInputs(pWriter, this.win.query, "", this.win.window);
		this.page.serverNotice(pWriter, this.message("explorer.productsWord"), this.win.window, this.win.max);
		if (cards.membersCut)
		{
			pWriter.add("<div class=\"ftmk-notice ftw-notice\" role=\"status\">").add(CatalogExplorerUserService.esc(this.message("window.columnsCut", ListWindow.count(CatalogExplorerUserService.MAX_COLUMNS)))).add("</div>");
		}
		this.writeProductGroups(pWriter, products, cards);
		this.page.closeMain(pWriter);
		pWriter.add("</div>");
		this.productScripts(pWriter);
	}

	static int count(final Map<String, Integer> pCounts, final String pKey)
	{
		final Integer n = pCounts == null ? null : pCounts.get(pKey);
		return n == null ? 0 : n.intValue();
	}

	/** A key figure: its count, its label, and the filter it selects on click ({@code pFilter} empty: clears them all). */
	void kpi(final UIBodyWriter pWriter, final String pFilter, final String pValue, final long pCount, final String pLabelKey, final String pClass)
	{
		pWriter.add("<button type=\"button\" class=\"ftpx-kpi").add(pClass).add("\" data-kpi=\"").add(pFilter).add("\" data-kpi-value=\"").add(pValue).add("\"><b>").add(String.valueOf(pCount))
			.add("</b><span>").add(CatalogExplorerUserService.esc(this.message(pLabelKey))).add("</span></button>");
	}

	/** A live channel (ACTIVE, not NATIVE) that is late or has never run: what docks the trust score of its product. */
	static boolean late(final Adaptation pPort, final Date pNow)
	{
		if (!"ACTIVE".equals(FormHtml.str(pPort, CatalogPaths.OutputPort.STATUS)) || "NATIVE".equals(FormHtml.str(pPort, CatalogPaths.OutputPort.KIND))) return false;
		// rule of 2026-10-14: lateness reads the last publication and the lag; hidden from the reader, the port is never "late"
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		if (access != null && (access.hidden(pPort, CatalogPaths.OutputPort.LAST_PUBLISHED_AT) || access.hidden(pPort, CatalogPaths.OutputPort.MAX_LAG_MINUTES))) return false;
		final String freshness = com.on.ebx.catalog.ebx.OutputPorts.freshness(pPort, pNow);
		return "LATE".equals(freshness) || "NEVER_RUN".equals(freshness);
	}

	/** The channel facet value of a port: EBX for a NATIVE one, else its target platform (or its kind without one). */
	String channel(final Adaptation pPort)
	{
		if ("NATIVE".equals(FormHtml.str(pPort, CatalogPaths.OutputPort.KIND))) return "NATIVE";
		final String target = FormHtml.str(pPort, CatalogPaths.OutputPort.TARGET_SOURCE);
		return CatalogExplorerUserService.token(target == null || target.isEmpty() ? "KIND_" + FormHtml.text(pPort, CatalogPaths.OutputPort.KIND) : target);
	}

	String channelLabel(final Adaptation pPort, final Map<String, Adaptation> pSources)
	{
		if ("NATIVE".equals(FormHtml.str(pPort, CatalogPaths.OutputPort.KIND))) return this.message("explorer.channel.native");
		final Adaptation target = pSources.get(FormHtml.str(pPort, CatalogPaths.OutputPort.TARGET_SOURCE));
		return target == null ? this.enumLabel(pPort, CatalogPaths.OutputPort.KIND) : FormHtml.fallback(FormHtml.text(target, Source.LABEL), FormHtml.str(target, Source.ID));
	}

	void productCard(final UIBodyWriter pWriter, final Adaptation pProduct, final Map<String, Adaptation> pDomains, final Map<String, Adaptation> pAssets, final Map<String, String> pTagLabels,
		final Map<String, String> pTagFamilies, final Map<String, Adaptation> pSources, final List<Adaptation> pPorts, final int pPending, final int pTrust, final String pFlags,
		final com.on.ebx.catalog.ebx.People.Cache pPeople, final Date pNow)
	{
		final String key = pProduct.getOccurrencePrimaryKey().format();
		final String code = FormHtml.text(pProduct, CatalogPaths.DataProduct.CODE);
		final String name = FormHtml.fallback(FormHtml.text(pProduct, CatalogPaths.DataProduct.NAME), code);
		final String description = FormHtml.text(pProduct, CatalogPaths.DataProduct.DESCRIPTION);
		final com.on.ebx.catalog.ebx.FieldAccess access = this.access();
		final boolean trustShown = !access.hidden(pProduct, CatalogPaths.DataProduct.TRUST_SCORE);
		final String status = FormHtml.fallback(FormHtml.text(pProduct, CatalogPaths.DataProduct.STATUS), access.hidden(pProduct, CatalogPaths.DataProduct.STATUS) ? "" : "DRAFT");
		final String domain = FormHtml.text(pProduct, CatalogPaths.DataProduct.DOMAIN);
		final Adaptation d = pDomains.get(domain);
		final String ownerCode = FormHtml.text(pProduct, CatalogPaths.DataProduct.OWNER);
		final String owner = ownerCode.isEmpty() ? "" : FormHtml.fallback(pPeople.name(ownerCode), ownerCode);
		final String expertCode = FormHtml.text(pProduct, CatalogPaths.DataProduct.TECHNICAL_EXPERT);
		final String expert = expertCode.isEmpty() ? "" : FormHtml.fallback(pPeople.name(expertCode), expertCode);
		final List<Adaptation> ports = pPorts == null ? new ArrayList<Adaptation>() : pPorts;
		final Object members = FormHtml.value(pProduct, CatalogPaths.DataProduct.ASSETS);
		final List<Adaptation> memberRows = new ArrayList<Adaptation>();
		if (members instanceof List) for (final Object id : (List<?>) members)
		{
			final Adaptation a = pAssets.get(String.valueOf(id));
			if (a != null) memberRows.add(a);
		}
		final StringBuilder channels = new StringBuilder();
		int latePorts = 0;
		for (final Adaptation port : ports)
		{
			if (channels.indexOf(" " + this.channel(port) + " ") < 0) channels.append(' ').append(this.channel(port)).append(' ');
			if (CatalogExplorerUserService.late(port, pNow)) latePorts++;
		}
		final List<Object> tags = new ArrayList<Object>();
		final Object own = FormHtml.value(pProduct, CatalogPaths.DataProduct.TAGS);
		if (own instanceof List) tags.addAll((List<?>) own);
		final StringBuilder words = new StringBuilder();
		for (final Object t : tags) words.append(' ').append(FormHtml.fallback(pTagLabels.get(String.valueOf(t)), String.valueOf(t)));
		for (final Adaptation a : memberRows) words.append(' ').append(FormHtml.text(a, Asset.QUALIFIED_NAME)).append(' ').append(FormHtml.text(a, Asset.BUSINESS_NAME));
		for (final Adaptation port : ports) words.append(' ').append(FormHtml.text(port, CatalogPaths.OutputPort.CODE)).append(' ').append(this.channelLabel(port, pSources));
		final String search = (name + " " + code + " " + description + " " + owner + " " + expert + " " + (d == null ? "" : FormHtml.text(d, CatalogPaths.Domain.LABEL)) + " " + this.enumLabel(pProduct, CatalogPaths.DataProduct.STATUS) + words)
			.toLowerCase(Locale.ENGLISH);
		final String recordURI = FormHtml.recordURI(pProduct);
		pWriter.add("<article class=\"ftmk-card ftcx-card ftpx-card ftpx-st-").add(status.toLowerCase(Locale.ENGLISH)).add("\" data-origin=\"").add(CatalogExplorerUserService.esc(CatalogExplorerUserService.origin(pProduct)))
			.add("\" data-fav=\"").add(this.favoriteFlag(pProduct)).add("\" data-status=\"").add(CatalogExplorerUserService.esc(status)).add("\" data-domain=\"").add(CatalogExplorerUserService.esc(d == null ? "none" : domain))
			.add("\" data-owner=\"").add(CatalogExplorerUserService.esc(ownerCode)).add("\" data-channel=\"").add(CatalogExplorerUserService.esc(channels.toString().trim().replaceAll("\\s+", " "))).add("\" data-flags=\"").add(CatalogExplorerUserService.esc(pFlags))
			.add("\" data-search=\"").add(CatalogExplorerUserService.esc(search)).add("\" data-name=\"").add(CatalogExplorerUserService.esc(name.toLowerCase(Locale.ENGLISH))).add("\" data-trust=\"").add(String.valueOf(trustShown ? pTrust : 0))
			.add("\" data-assets=\"").add(String.valueOf(memberRows.size())).add("\" data-ports=\"").add(String.valueOf(ports.size())).add("\" data-recent=\"").add(MarketplaceUserService.epoch(FormHtml.value(pProduct, CatalogPaths.DataProduct.LAST_REFRESHED_AT))).add("\">");
		pWriter.add("<div class=\"ftmk-top\">");
		if (!status.isEmpty()) pWriter.add("<span class=\"ftmk-chip ftpx-status ftpx-status-").add(status.toLowerCase(Locale.ENGLISH)).add("\">").add(CatalogExplorerUserService.esc(this.enumLabel(pProduct, CatalogPaths.DataProduct.STATUS))).add("</span>");
		if (!memberRows.isEmpty() && trustShown) pWriter.add("<span class=\"ftmk-trust ftmk-trust-").add(pTrust >= 75 ? "high" : pTrust >= 50 ? "mid" : "low").add("\" title=\"").add(CatalogExplorerUserService.esc(this.message("card.trust"))).add("\"><i></i>").add(String.valueOf(pTrust)).add("</span>");
		pWriter.add("</div><a class=\"ftmk-title\" href=\"").add(CatalogExplorerUserService.esc(recordURI)).add("\" target=\"_top\"><h3>").add(CatalogExplorerUserService.esc(name)).add("</h3></a>");
		if (!name.equals(code)) pWriter.add("<code class=\"ftmk-qn\">").add(CatalogExplorerUserService.esc(code)).add("</code>");
		pWriter.add("<p class=\"ftmk-desc\">").add(CatalogExplorerUserService.esc(FormHtml.fallback(description, this.message("marketplace.noDescription")))).add("</p>");
		pWriter.add("<div class=\"ftcx-numbers\"><div class=\"").add(memberRows.isEmpty() ? "ftcx-bad" : "").add("\"><b>").add(String.valueOf(memberRows.size())).add("</b><span>").add(CatalogExplorerUserService.esc(this.message("explorer.stat.assets"))).add("</span></div>")
			.add("<div><b>").add(String.valueOf(ports.size())).add("</b><span>").add(CatalogExplorerUserService.esc(this.message("explorer.stat.channels"))).add("</span></div>")
			;
		// rule of 2026-10-14: the late and waiting figures read fields of the ports and requests; hidden, they are not drawn
		final java.util.Set<String> hiddenFigures = ExplorerRights.hidden(access, this.dataset, ExplorerRights.PRODUCT_FLAGS, null);
		if (!hiddenFigures.contains("portLate")) pWriter.add("<div class=\"").add(latePorts > 0 ? "ftcx-bad" : "").add("\"><b>").add(String.valueOf(latePorts)).add("</b><span>").add(CatalogExplorerUserService.esc(this.message("explorer.stat.late"))).add("</span></div>");
		if (!hiddenFigures.contains("requests")) pWriter.add("<div class=\"").add(pPending > 0 ? "ftpx-warn" : "").add("\"><b>").add(String.valueOf(pPending)).add("</b><span>").add(CatalogExplorerUserService.esc(this.message("explorer.stat.requests"))).add("</span></div>");
		pWriter.add("</div>");
		pWriter.add("<dl class=\"ftmk-facts\">");
		this.fact(pWriter, "fact.owner", FormHtml.fallback(owner, access.hidden(pProduct, CatalogPaths.DataProduct.OWNER) ? "" : this.message("explorer.flag.noOwner")));
		this.fact(pWriter, "explorer.fact.expert", expert);
		this.fact(pWriter, "fact.domain", d == null ? "" : FormHtml.text(d, CatalogPaths.Domain.LABEL));
		final String frequency = FormHtml.text(pProduct, CatalogPaths.DataProduct.REFRESH_FREQUENCY);
		final String sla = FormHtml.text(pProduct, CatalogPaths.DataProduct.SLA_DESCRIPTION);
		this.fact(pWriter, "fact.refresh", ((frequency.isEmpty() || "UNKNOWN".equals(frequency) ? "" : this.enumLabel(pProduct, CatalogPaths.DataProduct.REFRESH_FREQUENCY)) + (sla.isEmpty() ? "" : " · " + sla)).replaceFirst("^ · ", ""));
		this.fact(pWriter, "fact.lastRefreshed", this.dateLabel(FormHtml.value(pProduct, CatalogPaths.DataProduct.LAST_REFRESHED_AT)));
		pWriter.add("</dl>");
		// the channels, each with its freshness and, when it can be published, Simulate / Publish in place
		pWriter.add("<ul class=\"ftpx-ports\">");
		if (ports.isEmpty()) pWriter.add("<li class=\"ftpx-noport\">").add(CatalogExplorerUserService.esc(this.message("explorer.ports.none"))).add("</li>");
		for (final Adaptation port : ports)
		{
			final String id = port.getOccurrencePrimaryKey().format();
			final String portStatus = FormHtml.text(port, CatalogPaths.OutputPort.STATUS);
			// rule of 2026-10-14: the freshness reads the port's kind, status, last publication and lag; hidden: not computed
			final boolean freshnessShown = !access.hidden(port, CatalogPaths.OutputPort.KIND) && !access.hidden(port, CatalogPaths.OutputPort.STATUS)
				&& !access.hidden(port, CatalogPaths.OutputPort.LAST_PUBLISHED_AT) && !access.hidden(port, CatalogPaths.OutputPort.MAX_LAG_MINUTES);
			final String freshness = freshnessShown ? com.on.ebx.catalog.ebx.OutputPorts.freshness(port, pNow) : "NOT_APPLICABLE";
			final Object lastPublished = FormHtml.value(port, CatalogPaths.OutputPort.LAST_PUBLISHED_AT);
			final String portCode = FormHtml.fallback(FormHtml.text(port, CatalogPaths.OutputPort.CODE), id);
			pWriter.add("<li data-port-row=\"").add(CatalogExplorerUserService.esc(id)).add("\"><div class=\"ftpx-port-h\"><a target=\"_top\" href=\"").add(CatalogExplorerUserService.esc(FormHtml.recordURI(port))).add("\" title=\"").add(CatalogExplorerUserService.esc(portCode)).add("\">")
				.add(CatalogExplorerUserService.esc(this.channelLabel(port, pSources))).add("</a>");
			if (!"ACTIVE".equals(portStatus)) pWriter.add("<span class=\"ftmk-chip\">").add(CatalogExplorerUserService.esc(this.enumLabel(port, CatalogPaths.OutputPort.STATUS))).add("</span>");
			if (!"NOT_APPLICABLE".equals(freshness)) pWriter.add("<span class=\"ftmk-chip ftpx-fresh-").add(freshness.toLowerCase(Locale.ENGLISH)).add("\" title=\"").add(CatalogExplorerUserService.esc(this.dateLabel(lastPublished))).add("\">")
				.add(CatalogExplorerUserService.esc(Messages.get(OutputPortsPane.class, this.locale, "outputPorts.freshness." + freshness))).add("</span>");
			final boolean problemShown = !access.hidden(port, CatalogPaths.OutputPort.KIND) && !access.hidden(port, CatalogPaths.OutputPort.CONNECTORS_MAPPINGS) && !access.hidden(port, CatalogPaths.OutputPort.TARGET_SCHEMA);
			final String problem = problemShown ? com.on.ebx.catalog.ebx.OutputPorts.problem(port) : null;
			// Publish / Simulate launch the publication workflow: shown only to whom EBX lets edit the port AND launch that workflow
			if (problemShown && problem == null && !"RETIRED".equals(portStatus) && this.mayPublish(port))
			{
				pWriter.add("<span class=\"ftpx-port-btns\"><button type=\"button\" class=\"ftpx-mini\" data-port-publish=\"").add(CatalogExplorerUserService.esc(id)).add("\" data-dry=\"true\">")
					.add(CatalogExplorerUserService.esc(Messages.get(OutputPortsPane.class, this.locale, "outputPorts.simulate"))).add("</button><button type=\"button\" class=\"ftpx-mini ftpx-mini-primary\" data-port-publish=\"")
					.add(CatalogExplorerUserService.esc(id)).add("\" data-dry=\"false\">").add(CatalogExplorerUserService.esc(Messages.get(OutputPortsPane.class, this.locale, "outputPorts.publish"))).add("</button></span>");
			}
			else if (problem != null && !"RETIRED".equals(portStatus) && !"NATIVE".equals(FormHtml.str(port, CatalogPaths.OutputPort.KIND)) && this.mayPublish(port))
			{
				// why the buttons are missing, e.g. a member table no mapping of the port publishes (PortCoverage)
				pWriter.add("<span class=\"ftmk-chip ftpx-port-blocked\" title=\"").add(CatalogExplorerUserService.esc(problem)).add("\">")
					.add(CatalogExplorerUserService.esc(Messages.get(OutputPortsPane.class, this.locale, "outputPorts.blocked"))).add("</span>");
			}
			pWriter.add("</div><div class=\"ftpx-port-notice\" data-port-notice=\"").add(CatalogExplorerUserService.esc(id)).add("\"></div></li>");
		}
		pWriter.add("</ul><div class=\"ftmk-chips\">");
		int shown = 0;
		for (final Object t : tags)
		{
			if (shown++ >= 3)
			{
				pWriter.add("<span class=\"ftmk-chip\">+").add(String.valueOf(tags.size() - 3)).add("</span>");
				break;
			}
			final String tagCode = String.valueOf(t);
			pWriter.add("<span class=\"ftmk-chip ftmk-tag-").add(CatalogExplorerUserService.esc(FormHtml.fallback(pTagFamilies.get(tagCode), "OTHER").toLowerCase(Locale.ENGLISH))).add("\">").add(CatalogExplorerUserService.esc(FormHtml.fallback(pTagLabels.get(tagCode), tagCode))).add("</span>");
		}
		pWriter.add("</div><div class=\"ftmk-actions\"><a class=\"ftmk-btn ftmk-btn-primary\" href=\"").add(CatalogExplorerUserService.esc(recordURI)).add("\" target=\"_top\">").add(CatalogExplorerUserService.esc(this.message("card.open"))).add("</a>");
		if (!memberRows.isEmpty() && this.mayBrowseAssets()) pWriter.add("<button type=\"button\" class=\"ftmk-btn\" data-browse-product=\"").add(CatalogExplorerUserService.esc(CatalogExplorerUserService.token(key))).add("\" data-href=\"").add(CatalogExplorerUserService.esc(this.assetExplorerURI)).add("\">")
			.add(CatalogExplorerUserService.esc(this.message("explorer.card.browseAssets", Integer.valueOf(memberRows.size())))).add("</button>");
		if (pPending > 0 && !access.tableHidden(this.dataset, CatalogPaths.ACCESS_REQUEST))
		{
			final String requests = MarketplaceUserService.appendQuery(FormHtml.tableURI(this.dataset, CatalogPaths.ACCESS_REQUEST),
				"predicate=" + MarketplaceUserService.queryValue("./dataProduct=" + FormHtml.quote(key) + " and ./status='PENDING'"));
			pWriter.add("<a class=\"ftmk-btn ftpx-btn-warn\" target=\"_top\" href=\"").add(CatalogExplorerUserService.esc(requests)).add("\">").add(CatalogExplorerUserService.esc(this.message("explorer.card.requests", Integer.valueOf(pPending)))).add("</a>");
		}
		pWriter.add(this.star(pProduct)).add("</div></article>");
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}

	@Override
	public void validate(final UserServiceValidateContext<TableViewEntitySelection> pContext)
	{
		// read-only page
	}
}
