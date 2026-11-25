package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.Favorites;
import com.on.ebx.catalog.ebx.AccessRequests;
import com.on.ebx.catalog.ebx.TrustScoreFunction;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.ui.UIBodyWriter;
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
import com.orchestranetworks.userservice.UserServiceAjaxContext;
import com.orchestranetworks.userservice.UserServiceAjaxRequest;
import com.orchestranetworks.userservice.UserServiceAjaxResponse;
import com.orchestranetworks.userservice.UserServiceProcessEventOutcomeContext;
import com.orchestranetworks.userservice.UserServiceSetupDisplayContext;
import com.orchestranetworks.userservice.UserServiceSetupObjectContext;
import com.orchestranetworks.userservice.UserServiceValidateContext;
import com.on.ebx.catalog.core.ContextPaths;
import com.onwbp.adaptation.RequestSortCriteria;

/**
 * The data marketplace. Same construction as the connector catalog of ebx-connectors: one HTML
 * page written by the service, client-side search / filters / sort over data attributes computed
 * server-side, laid out by {@link FacetedPage} (facets on the left, advanced filters under the
 * search line, groups capped to two rows), cards that open the native record in the same workspace, and a modal "Request
 * access" form posted back to this service (a hidden submit button) which creates the
 * {@code AccessRequest} — the approval workflow starts from its trigger.
 */
public final class MarketplaceUserService implements UserService<TableViewEntitySelection>
{
	static final String EBX_UI_BASE_URI = ContextPaths.ui();

	Adaptation dataset;
	Locale locale = Locale.ENGLISH;
	String notice;
	/** Audit D-26: the perspective's colours for the help link (URL-encoded), refreshed at every display. */
	String themeQuery = "";
	String noticeKind = "ok";
	/** What the user asked of the window on the tables (audit D-06): server search and limit. */
	final WindowState win = new WindowState();
	/** Cards drawn at once, first display and each "show more" (ListWindow#marketPage): the window's 300 cards made a 900 KB page. */
	final int page = ListWindow.marketPage();
	/** Target keys the current user pinned (assets and data products), loaded at each rendering. */
	java.util.Set<String> assetFavorites = new java.util.HashSet<String>();
	java.util.Set<String> productFavorites = new java.util.HashSet<String>();
	/** The last server search of the page in server mode: its words, the index it ran against, the keys it found. */
	String searchedQuery;
	Object searchedIndex;
	java.util.Set<String> searchedKeys;

	/** Server mode (audit D-06): the counts over the whole result and the cards from an offset ({@link #answer}). */
	final UserServiceAjaxRequest queryRequest = new UserServiceAjaxRequest()
	{
		@Override
		public void processRequest(final UserServiceAjaxContext pContext, final UserServiceAjaxResponse pResponse)
		{
			final MarketplaceUserService service = MarketplaceUserService.this;
			synchronized (service)
			{
				service.locale = pContext.getSession() == null ? Locale.ENGLISH : pContext.getSession().getLocale();
				// rule of 2026-10-14: every AJAX call re-reads the reader's rights (session taken from the EBX context only)
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pContext.getSession()))
				{
					service.answer(FacetedPage.Ask.of(pContext), pContext.getSession(), pResponse.getWriter());
				}
				catch (final RuntimeException failure)
				{
					pResponse.getWriter().add(FacetedPage.answerError(Messages.get(FacetedPage.class, service.locale, "window.serverFailed")));
				}
			}
		}
	};

	/** The star: toggles the favorite of one card (see {@link Favorites#toggle}) and answers its new state. */
	final UserServiceAjaxRequest favoriteRequest = new UserServiceAjaxRequest()
	{
		@Override
		public void processRequest(final UserServiceAjaxContext pContext, final UserServiceAjaxResponse pResponse)
		{
			final Favorites.Outcome outcome = Favorites.toggle(MarketplaceUserService.this.dataset, pContext.getSession(), pContext.getParameter("type"), pContext.getParameter("key"));
			final Locale userLocale = pContext.getSession() == null ? Locale.ENGLISH : pContext.getSession().getLocale();
			pResponse.getWriter().add(Favorites.json(outcome, outcome.error == null ? null : FavoriteStars.errorText(userLocale, outcome.error)));
		}
	};

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pConfigurator)
	{
		this.locale = pContext.getSession().getLocale();
		pConfigurator.setTitle(Messages.get(MarketplaceUserService.class, this.locale, "marketplace.label"));
		final UIButtonSpecSubmit send = pConfigurator.newSubmitButton(Messages.get(MarketplaceUserService.class, this.locale, "request.send"), new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pEventContext.getSession()))
				{
					MarketplaceUserService.this.createRequest(pEventContext);
				}
				return null;
			}
		});
		send.setId("ftmkSubmit");
		// the window's hidden submit button (audit D-06): the page's own buttons click it to post a server search or a wider limit
		final UIButtonSpecSubmit window = pConfigurator.newSubmitButton("Search", new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				MarketplaceUserService.this.win.read(pEventContext);
				MarketplaceUserService.this.notice = null;
				return null;
			}
		});
		window.setId(FacetedPage.WINDOW_SUBMIT_ID);
		final UIButtonSpecNavigation close = pConfigurator.newCloseButton();
		close.setAskBeforeLeavingModifiedForm(false);
		pConfigurator.setLeftButtons(send, window);
		pConfigurator.setRightButtons(close);
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext)); // audit D-26: the colours of the perspective that displays the screen
				MarketplaceUserService.this.themeQuery = ThemeTokens.queryValue(ThemeTokens.perspective(pPaneContext));
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPaneContext.getSession()))
				{
					MarketplaceUserService.this.write(pWriter, pPaneContext.getSession());
				}
			}
		});
	}

	// ------------------------------------------------------------------ the access request (form posted back)

	void createRequest(final UserServiceEventContext pContext)
	{
		final String assetId = MarketplaceUserService.param(pContext, "ftmkAsset");
		final String productId = MarketplaceUserService.param(pContext, "ftmkProduct");
		final String portCode = MarketplaceUserService.param(pContext, "ftmkPort");
		final String requester = MarketplaceUserService.param(pContext, "ftmkRequester");
		final String purpose = MarketplaceUserService.param(pContext, "ftmkPurpose");
		final String reason = MarketplaceUserService.param(pContext, "ftmkReason");
		final String days = MarketplaceUserService.param(pContext, "ftmkDays");
		this.notice = null;
		if (assetId.isEmpty() && productId.isEmpty())
		{
			this.noticeKind = "warn";
			this.notice = this.message("request.nothingSelected");
			return;
		}
		if (reason.isEmpty())
		{
			this.noticeKind = "warn";
			this.notice = this.message("request.reasonRequired");
			return;
		}
		final Session session = pContext.getSession();
		// rule of 2026-10-14: the ids come from the page; the target must be one the reader may see (admitted like a card), and
		// EBX must let them create a request and launch its approval workflow, else nothing is written and nothing is told
		final MarketplaceAuthorization authorization = new MarketplaceAuthorization(this.dataset, session);
		final Adaptation target = assetId.isEmpty() ? MarketplaceUserService.admitted(authorization, this.dataset, CatalogPaths.DATA_PRODUCT, productId, MarketplaceUserService.PRODUCT_FIELDS)
			: MarketplaceUserService.admitted(authorization, this.dataset, CatalogPaths.ASSET, assetId, MarketplaceUserService.ASSET_FIELDS);
		if (target == null || !assetId.isEmpty() && !productId.isEmpty())
		{
			this.noticeKind = "warn";
			this.notice = this.message("request.unknownTarget");
			return;
		}
		if (!this.mayRequest(target, session))
		{
			this.noticeKind = "warn";
			this.notice = this.message("request.notAllowed");
			return;
		}
		// The requester is who is signed in. Only a catalog administrator names someone else (AccessRequestTrigger then records who filed it).
		final String who = requester.isEmpty() || !com.on.ebx.catalog.ebx.CatalogRights.mayFileForOthers(session) ? session.getUserReference().getUserId() : requester;
		// audit D2-17: an administrator names a person the EBX directory knows (a typing slip would open an access for an orphan account)
		final boolean other = !who.equals(session.getUserReference().getUserId());
		final String requesterProblem = com.on.ebx.catalog.ebx.AccessRequests.requesterProblem(who, session.getUserReference().getUserId(), true,
			!other || com.on.ebx.catalog.ebx.AccessRequests.directoryKnows(who));
		if (requesterProblem != null)
		{
			this.noticeKind = "warn";
			this.notice = this.message(requesterProblem, session.getUserReference().getUserId(), who);
			return;
		}
		// audit D2-08: the duration the form asks for is bounded here, not only by the max of the input (a modified form posts anything)
		int duration = 90;
		if (!days.trim().isEmpty())
		{
			try
			{
				duration = Integer.parseInt(days.trim());
			}
			catch (final NumberFormatException ex)
			{
				duration = -1;
			}
		}
		final int maxDays = com.on.ebx.catalog.ebx.AccessRequests.maxDurationDays();
		final String durationProblem = com.on.ebx.catalog.ebx.AccessRequests.durationProblem(Long.valueOf(duration), maxDays);
		if (durationProblem != null)
		{
			this.noticeKind = "warn";
			this.notice = this.message(durationProblem, days.trim().isEmpty() ? "?" : days.trim(), Integer.valueOf(maxDays));
			return;
		}
		final int requestedDays = duration;
		final int[] created = new int[1];
		final ProcedureResult result = ProgrammaticService.createForSession(session, this.dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				final AdaptationTable table = MarketplaceUserService.this.dataset.getTable(CatalogPaths.ACCESS_REQUEST);
				final ValueContextForUpdate row = pProcedure.getContextForNewOccurrence(table);
				row.setValue(who, CatalogPaths.AccessRequest.REQUESTER);
				row.setValue(assetId.isEmpty() ? null : assetId, CatalogPaths.AccessRequest.ASSET);
				row.setValue(productId.isEmpty() ? null : productId, CatalogPaths.AccessRequest.DATA_PRODUCT);
				if (!portCode.isEmpty() && row.getNode(CatalogPaths.AccessRequest.OUTPUT_PORT) != null)
				{
					final Adaptation port = MarketplaceUserService.portByCode(MarketplaceUserService.this.dataset, portCode, session);
					row.setValue(port == null ? null : port.getOccurrencePrimaryKey().format(), CatalogPaths.AccessRequest.OUTPUT_PORT);
				}
				row.setValue(purpose.isEmpty() ? "ANALYTICS" : purpose, CatalogPaths.AccessRequest.PURPOSE);
				row.setValue(reason, CatalogPaths.AccessRequest.REASON);
				row.setValue(Integer.valueOf(requestedDays), CatalogPaths.AccessRequest.DURATION_DAYS);
				row.setValue(new Date(), CatalogPaths.AccessRequest.REQUESTED_AT);
				row.setValue("PENDING", CatalogPaths.AccessRequest.STATUS);
				final Adaptation request = pProcedure.doCreateOccurrence(row, table);
				created[0] = ((Integer) request.get(CatalogPaths.AccessRequest.ID)).intValue();
			}
		});
		if (result.hasFailed())
		{
			this.noticeKind = "warn";
			this.notice = this.message("request.failed", result.getExceptionFullMessage(this.locale));
			return;
		}
		// The request exists either way; "sent to the data owner" is only true when its approval workflow started.
		final Adaptation saved = this.dataset.getTable(CatalogPaths.ACCESS_REQUEST)
			.lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(String.valueOf(created[0])));
		if (saved != null && com.on.ebx.catalog.ebx.AccessRequests.NOT_ROUTED.equals(saved.getString(CatalogPaths.AccessRequest.STATUS)))
		{
			this.noticeKind = "warn";
			this.notice = this.message("request.notRouted", Integer.valueOf(created[0]));
			return;
		}
		this.noticeKind = "ok";
		this.notice = this.message("request.sent", Integer.valueOf(created[0]));
	}

	/** A record of the page posted back by key, only when the reader may read it and every field its card renders (as the card was admitted). */
	static Adaptation admitted(final MarketplaceAuthorization pAuthorization, final Adaptation pDataset, final com.orchestranetworks.schema.Path pTable, final String pKey, final String[] pFields)
	{
		if (pKey == null || pKey.isEmpty() || pKey.length() > 255) return null;
		try
		{
			final Adaptation row = pDataset.getTable(pTable).lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(pKey));
			return row != null && pAuthorization.readable(row, pFields) ? row : null;
		}
		catch (final RuntimeException unknown)
		{
			return null;
		}
	}

	/**
	 * Whether the reader may file an access request on a product or an asset (rule of 2026-10-14): EBX lets them create an
	 * AccessRequest record, and launch the approval workflow that request would start (the publication resolved like the
	 * trigger resolves it, from the item's domain and source). Memoised per (domain, source) within the request.
	 */
	boolean mayRequest(final Adaptation pTarget, final Session pSession)
	{
		final com.on.ebx.catalog.ebx.FieldAccess access = pSession == null ? com.on.ebx.catalog.ebx.FieldAccess.current() : com.on.ebx.catalog.ebx.FieldAccess.forSession(pSession);
		if (access == null || !access.active()) return true;
		if (this.dataset.getSchemaNode().getNode(CatalogPaths.ACCESS_REQUEST) == null || !access.mayCreate(this.dataset.getTable(CatalogPaths.ACCESS_REQUEST))) return false;
		final boolean asset = CatalogPaths.ASSET.equals(pTarget.getContainerTable().getTablePath());
		final String domain = MarketplaceUserService.blank(pTarget.get(asset ? CatalogPaths.Asset.DOMAIN : CatalogPaths.DataProduct.DOMAIN));
		final String source = asset ? MarketplaceUserService.blank(pTarget.get(CatalogPaths.Asset.SOURCE)) : null; // routing only (which workflow), never shown
		final String memo = domain + "|" + source;
		final Boolean known = this.requestRights.get(memo);
		if (known != null && pSession == null) return known.booleanValue();
		boolean may;
		try
		{
			final String publication = com.on.ebx.catalog.ebx.ProcessWorkflows.resolve(this.dataset, com.on.ebx.catalog.ebx.ProcessWorkflows.ACCESS_REQUEST, domain, source, null).publication;
			may = access.mayLaunch(this.dataset.getHome().getRepository(), publication);
		}
		catch (final RuntimeException unknown)
		{
			may = false;
		}
		this.requestRights.put(memo, Boolean.valueOf(may));
		return may;
	}

	/** Domain|source → may file a request, for one rendering (cleared at each rendering and AJAX call). */
	final Map<String, Boolean> requestRights = new HashMap<String, Boolean>();

	static String blank(final Object pValue)
	{
		return pValue == null || String.valueOf(pValue).trim().isEmpty() ? null : String.valueOf(pValue);
	}

	static String param(final UserServiceEventContext pContext, final String pName)
	{
		final String value = pContext.getParameter(pName);
		return value == null ? "" : value.trim();
	}

	/** The predicate of the server search on assets: the words in the text of an asset, or in the name of one of its columns. Null without words. */
	String assetSearch(final MarketplaceAuthorization pAuthorization, final List<String> words)
	{
		if (words.isEmpty()) return null;
		// rule of 2026-10-14: the words are searched in the fields the reader may see only (a hidden one would also make EBX refuse the request)
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		final List<com.orchestranetworks.schema.Path> assetFields = Arrays.asList(CatalogPaths.Asset.QUALIFIED_NAME, CatalogPaths.Asset.BUSINESS_NAME, CatalogPaths.Asset.DESCRIPTION);
		final List<com.orchestranetworks.schema.Path> columnFields = Arrays.asList(CatalogPaths.Column.NAME, CatalogPaths.Column.BUSINESS_NAME);
		final String text = ListWindow.contains(access == null ? assetFields : access.visible(this.dataset, CatalogPaths.ASSET, assetFields), words);
		final java.util.Set<String> owners = new java.util.LinkedHashSet<String>();
		final String columnFilter = ListWindow.contains(access == null ? columnFields : access.visible(this.dataset, CatalogPaths.COLUMN, columnFields), words);
		final MarketplaceAuthorization.Window columns = columnFilter == null ? new MarketplaceAuthorization.Window() : pAuthorization.page(CatalogPaths.COLUMN, columnFilter, null,
			CatalogExplorerUserService.MAX_IDS, "asset", "name", "businessName");
		if (text == null && columns.rows.isEmpty()) return "osd:is-null(" + CatalogPaths.Asset.ASSET_KEY.format() + ")";
		for (final Adaptation c : columns.rows) owners.add(FormHtml.str(c, CatalogPaths.Column.ASSET));
		return ListWindow.or(text, ListWindow.anyOf(CatalogPaths.Asset.ASSET_KEY, owners));
	}

	/** The fields a product card renders: a product is admitted only when all are readable (MarketplaceAuthorization). */
	static final String[] PRODUCT_FIELDS = { "code", "name", "description", "domain", "owner", "status", "assets", "tags", "lastRefreshedAt", "refreshFrequency", "slaDescription", "trustScore" };
	static final String[] ASSET_FIELDS = { "assetKey", "qualifiedName", "businessName", "description", "kind", "domain", "owner", "steward", "sensitivity", "queryCount30d", "source", "tags", "lastSeen", "lastRefreshedAt", "refreshFrequency", "slaDescription", "status", "trustScore" };
	static final String[] COLUMN_FIELDS = { "asset", "name", "tags", "glossaryTerm", "driftFlag", "description", "businessName", "sensitivity", "lastProfiledAt" };
	static final String[] DOMAIN_FIELDS = { "code", "label", "description", "displayOrder" };

	/** Perspective-aware links (same mechanism as the connector catalog: no Java API tells which perspective runs the service); idempotent. */
	static final String LINKS_JS = "(function(){var m=/\\/ui\\/custom\\/([^\\/]+)\\//.exec(window.top.location.pathname);if(!m)return;"
		+ "var o='/ui/advanced/data/',n='/ui/custom/'+m[1]+'/data/';"
		+ "document.querySelectorAll('a[href*=\"'+o+'\"]').forEach(function(a){a.setAttribute('href',a.getAttribute('href').split(o).join(n));});})();";

	/**
	 * What the cards of one page need besides its products and assets, read for those only (audit D-06), each table in one keyed
	 * read admitted like any row (MarketplaceAuthorization): never a whole vocabulary table, never a lookup per member.
	 */
	static final class MarketCards
	{
		final Map<String, Adaptation> domains = new LinkedHashMap<String, Adaptation>();
		final Map<String, String> tagLabels = new HashMap<String, String>();
		final Map<String, String> tagFamilies = new HashMap<String, String>();
		final Map<String, String> glossary = new HashMap<String, String>();
		final Map<String, Adaptation> sources = new HashMap<String, Adaptation>();
		final Map<String, List<Adaptation>> portsByProduct = new HashMap<String, List<Adaptation>>();
		final Map<String, Adaptation> assetsById = new HashMap<String, Adaptation>();
		final Map<String, List<Adaptation>> columnsByAsset = new HashMap<String, List<Adaptation>>();
		final Map<String, Integer> trustByAsset = new HashMap<String, Integer>();
		/** Server mode: the product trust scores of the index (the order and the bands the page shows); null: computed per card. */
		Map<String, Integer> productTrust;
		final Map<String, String> people = new HashMap<String, String>();
	}

	MarketCards cards(final MarketplaceAuthorization pAuthorization, final List<Adaptation> pProducts, final List<Adaptation> pAssets, final MarketIndex pIndex)
	{
		final MarketCards cards = new MarketCards();
		final java.util.Set<String> domainCodes = new java.util.HashSet<String>(), tagCodes = new java.util.HashSet<String>(), personCodes = new java.util.HashSet<String>(), sourceIds = new java.util.HashSet<String>();
		for (final Adaptation a : pAssets) cards.assetsById.put(a.getOccurrencePrimaryKey().format(), a);
		// the member assets of the products shown that the page does not hold: one keyed read, admitted like any asset
		final java.util.Set<String> missing = new java.util.LinkedHashSet<String>();
		for (final Adaptation p : pProducts)
		{
			domainCodes.add(MarketplaceUserService.text(p, CatalogPaths.DataProduct.DOMAIN));
			personCodes.add(MarketplaceUserService.text(p, CatalogPaths.DataProduct.OWNER));
			final Object tags = FormHtml.value(p, CatalogPaths.DataProduct.TAGS);
			if (tags instanceof List) for (final Object t : (List<?>) tags) tagCodes.add(String.valueOf(t));
			final Object members = FormHtml.value(p, CatalogPaths.DataProduct.ASSETS);
			if (members instanceof List) for (final Object id : (List<?>) members)
				if (!cards.assetsById.containsKey(String.valueOf(id)) && missing.size() < CatalogExplorerUserService.MAX_MEMBERS) missing.add(String.valueOf(id));
		}
		for (final Adaptation member : pAuthorization.whereIn(CatalogPaths.ASSET, CatalogPaths.Asset.ASSET_KEY, false, missing, CatalogExplorerUserService.MAX_MEMBERS, MarketplaceUserService.ASSET_FIELDS))
			if ("ACTIVE".equals(FormHtml.str(member, CatalogPaths.Asset.STATUS))) cards.assetsById.put(member.getOccurrencePrimaryKey().format(), member);
		for (final Adaptation a : cards.assetsById.values())
		{
			domainCodes.add(MarketplaceUserService.text(a, CatalogPaths.Asset.DOMAIN));
			personCodes.add(MarketplaceUserService.text(a, CatalogPaths.Asset.OWNER));
			personCodes.add(MarketplaceUserService.text(a, CatalogPaths.Asset.STEWARD));
			sourceIds.add(MarketplaceUserService.text(a, CatalogPaths.Asset.SOURCE));
			final Object tags = FormHtml.value(a, CatalogPaths.Asset.TAGS);
			if (tags instanceof List) for (final Object t : (List<?>) tags) tagCodes.add(String.valueOf(t));
		}
		// columns per asset (those drawn and those of the member assets): tags, glossary words, drift, count
		final java.util.Set<String> terms = new java.util.HashSet<String>();
		for (final Adaptation c : pAuthorization.whereIn(CatalogPaths.COLUMN, CatalogPaths.Column.ASSET, false, cards.assetsById.keySet(), CatalogExplorerUserService.MAX_COLUMNS, MarketplaceUserService.COLUMN_FIELDS))
		{
			final String asset = FormHtml.str(c, CatalogPaths.Column.ASSET);
			if (!cards.columnsByAsset.containsKey(asset)) cards.columnsByAsset.put(asset, new ArrayList<Adaptation>());
			cards.columnsByAsset.get(asset).add(c);
			final Object tags = FormHtml.value(c, CatalogPaths.Column.TAGS);
			if (tags instanceof List) for (final Object t : (List<?>) tags) tagCodes.add(String.valueOf(t));
			final String term = FormHtml.str(c, CatalogPaths.Column.GLOSSARY_TERM);
			if (term != null) terms.add(term);
		}
		// trust scores: those of the index (server mode), else computed once from the columns read above (Asset.trustScore runs a column request on every read)
		for (final Map.Entry<String, Adaptation> a : cards.assetsById.entrySet())
		{
			final Integer known = pIndex == null ? null : pIndex.assetTrust.get(a.getKey());
			cards.trustByAsset.put(a.getKey(), known != null ? known : Integer.valueOf(TrustScoreFunction.score(a.getValue(), cards.columnsByAsset.get(a.getKey()))));
		}
		if (pIndex != null) cards.productTrust = pIndex.productTrust;
		// lot 25: the ACTIVE output ports of the products shown, grouped by product code, for the chips and the request-access port select
		if (this.dataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) != null)
		{
			final List<String> codes = new ArrayList<String>();
			for (final Adaptation p : pProducts) codes.add(p.getOccurrencePrimaryKey().format());
			for (final Adaptation port : pAuthorization.whereIn(CatalogPaths.OUTPUT_PORT, CatalogPaths.OutputPort.DATA_PRODUCT, false, codes, CatalogExplorerUserService.MAX_COLUMNS, "code", "dataProduct", "kind", "status", "targetSource"))
			{
				if (!"ACTIVE".equals(FormHtml.str(port, CatalogPaths.OutputPort.STATUS))) continue;
				final String productId = FormHtml.str(port, CatalogPaths.OutputPort.DATA_PRODUCT);
				if (productId == null) continue;
				if (!cards.portsByProduct.containsKey(productId)) cards.portsByProduct.put(productId, new ArrayList<Adaptation>());
				cards.portsByProduct.get(productId).add(port);
				if (FormHtml.str(port, CatalogPaths.OutputPort.TARGET_SOURCE) != null) sourceIds.add(FormHtml.str(port, CatalogPaths.OutputPort.TARGET_SOURCE));
			}
		}
		final List<Adaptation> domainRows = pAuthorization.whereIn(CatalogPaths.DOMAIN, CatalogPaths.Domain.CODE, false, domainCodes, Integer.MAX_VALUE, MarketplaceUserService.DOMAIN_FIELDS);
		Collections.sort(domainRows, new Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation a, final Adaptation b)
			{
				return MarketplaceUserService.number(FormHtml.value(a, CatalogPaths.Domain.DISPLAY_ORDER)) - MarketplaceUserService.number(FormHtml.value(b, CatalogPaths.Domain.DISPLAY_ORDER));
			}
		});
		for (final Adaptation d : domainRows) cards.domains.put(FormHtml.str(d, CatalogPaths.Domain.CODE), d);
		for (final Adaptation t : pAuthorization.whereIn(CatalogPaths.TAG, CatalogPaths.Tag.CODE, false, tagCodes, Integer.MAX_VALUE, "code", "label", "family"))
		{
			cards.tagLabels.put(FormHtml.str(t, CatalogPaths.Tag.CODE), FormHtml.str(t, CatalogPaths.Tag.LABEL));
			cards.tagFamilies.put(FormHtml.str(t, CatalogPaths.Tag.CODE), FormHtml.str(t, CatalogPaths.Tag.FAMILY));
		}
		for (final Adaptation g : pAuthorization.whereIn(CatalogPaths.GLOSSARY_TERM, CatalogPaths.GlossaryTerm.CODE, false, terms, Integer.MAX_VALUE, "code", "label", "synonyms"))
		{
			final StringBuilder sb = new StringBuilder(MarketplaceUserService.text(g, CatalogPaths.GlossaryTerm.LABEL));
			final Object synonyms = FormHtml.value(g, CatalogPaths.GlossaryTerm.SYNONYMS);
			if (synonyms instanceof List) for (final Object s : (List<?>) synonyms) sb.append(' ').append(s);
			cards.glossary.put(FormHtml.str(g, CatalogPaths.GlossaryTerm.CODE), sb.toString());
		}
		for (final Adaptation s : pAuthorization.whereIn(CatalogPaths.SOURCE, CatalogPaths.Source.ID, false, sourceIds, Integer.MAX_VALUE, "id", "label", "platform")) cards.sources.put(FormHtml.str(s, CatalogPaths.Source.ID), s);
		for (final Adaptation person : pAuthorization.whereIn(CatalogPaths.PERSON, CatalogPaths.Person.CODE, false, personCodes, Integer.MAX_VALUE, "code", "displayName"))
			cards.people.put(FormHtml.str(person, CatalogPaths.Person.CODE), MarketplaceUserService.text(person, CatalogPaths.Person.DISPLAY_NAME));
		return cards;
	}

	/** The cards of a page: the products first (a pinned group), then the assets grouped by domain. */
	void writeGroups(final UIBodyWriter pWriter, final FacetedPage pPage, final List<Adaptation> pProducts, final List<Adaptation> pAssets, final MarketCards pCards, final Session pSession)
	{
		final String dataspace = this.dataset.getHome().getKey().format();
		final String datasetName = this.dataset.getAdaptationName().getStringName();
		final String assetView = MarketplaceUserService.EBX_UI_BASE_URI + "ui/advanced/data/" + MarketplaceUserService.pathSegment(dataspace) + "/"
			+ MarketplaceUserService.pathSegment(datasetName) + CatalogPaths.ASSET.format();
		final String productView = MarketplaceUserService.EBX_UI_BASE_URI + "ui/advanced/data/" + MarketplaceUserService.pathSegment(dataspace) + "/"
			+ MarketplaceUserService.pathSegment(datasetName) + CatalogPaths.DATA_PRODUCT.format();
		if (!pProducts.isEmpty())
		{
			pPage.openGroup(pWriter, "products", 0, true);
			pWriter.add(MarketplaceUserService.escape(this.message("marketplace.products")));
			pPage.closeGroupHeading(pWriter, this.message("marketplace.productsWord"), this.message("marketplace.productsHint"));
			for (final Adaptation p : pProducts) this.productCard(pWriter, p, pCards, productView);
			pPage.closeGroup(pWriter);
		}
		// assets by domain
		final List<String> domainOrder = new ArrayList<String>(pCards.domains.keySet());
		domainOrder.add("");
		int groupOrder = 1;
		for (final String domainCode : domainOrder)
		{
			boolean opened = false;
			for (final Adaptation a : pAssets)
			{
				final String assetDomain = MarketplaceUserService.text(a, CatalogPaths.Asset.DOMAIN);
				if (!domainCode.equals(assetDomain) && !(domainCode.isEmpty() && !pCards.domains.containsKey(assetDomain))) continue;
				if (!opened)
				{
					final Adaptation d = pCards.domains.get(domainCode);
					pPage.openGroup(pWriter, domainCode.isEmpty() ? "none" : domainCode, groupOrder++, false);
					pWriter.add(MarketplaceUserService.escape(d == null ? this.message("marketplace.noDomain") : MarketplaceUserService.text(d, CatalogPaths.Domain.LABEL)));
					pPage.closeGroupHeading(pWriter, this.message("explorer.assetsWord"), d == null ? "" : MarketplaceUserService.text(d, CatalogPaths.Domain.DESCRIPTION));
					opened = true;
				}
				this.assetCard(pWriter, a, pCards.domains, pCards.sources, pCards.tagLabels, pCards.tagFamilies, pCards.glossary, pCards.columnsByAsset, assetView, pCards.trustByAsset, pCards.people, pSession);
			}
			if (opened) pPage.closeGroup(pWriter);
		}
	}

	void productCard(final UIBodyWriter pWriter, final Adaptation p, final MarketCards pCards, final String productView)
	{
		final Map<String, Adaptation> domains = pCards.domains;
		final Map<String, String> people = pCards.people;
		final Map<String, Adaptation> assetsById = pCards.assetsById;
		final Map<String, String> tagLabels = pCards.tagLabels;
		final Map<String, String> tagFamilies = pCards.tagFamilies;
		final Map<String, List<Adaptation>> columnsByAsset = pCards.columnsByAsset;
		final Map<String, Integer> trustByAsset = pCards.trustByAsset;
		final Map<String, String> glossary = pCards.glossary;
		final Map<String, List<Adaptation>> portsByProduct = pCards.portsByProduct;
		final Map<String, Adaptation> sources = pCards.sources;
		final String code = FormHtml.str(p, CatalogPaths.DataProduct.CODE);
		final String name = MarketplaceUserService.fallback(MarketplaceUserService.text(p, CatalogPaths.DataProduct.NAME), code);
		final String description = MarketplaceUserService.text(p, CatalogPaths.DataProduct.DESCRIPTION);
		final String domain = domains.containsKey(MarketplaceUserService.text(p, CatalogPaths.DataProduct.DOMAIN)) ? MarketplaceUserService.text(p, CatalogPaths.DataProduct.DOMAIN) : "";
		final String owner = MarketplaceUserService.fallback(people.get(MarketplaceUserService.text(p, CatalogPaths.DataProduct.OWNER)), "");
		final String status = MarketplaceUserService.text(p, CatalogPaths.DataProduct.STATUS);
		final Object members = MarketplaceAuthorization.visibleReferences(FormHtml.value(p, CatalogPaths.DataProduct.ASSETS),assetsById);
		final int memberCount = members instanceof List ? ((List<?>) members).size() : 0;
		final StringBuilder tags = new StringBuilder();
		final Object productTags = MarketplaceAuthorization.visibleReferences(FormHtml.value(p, CatalogPaths.DataProduct.TAGS),tagLabels);
		if (productTags instanceof List) for (final Object t : (List<?>) productTags) tags.append(' ').append(MarketplaceUserService.fallback(tagLabels.get(String.valueOf(t)), String.valueOf(t)));
		// a product is found through its member assets too: their names and the glossary terms and synonyms of their columns
		final StringBuilder memberWords = new StringBuilder();
		if (members instanceof List)
		{
			for (final Object id : (List<?>) members)
			{
				final Adaptation member = assetsById.get(String.valueOf(id));
				if (member == null) continue;
				memberWords.append(' ').append(MarketplaceUserService.text(member, CatalogPaths.Asset.QUALIFIED_NAME)).append(' ').append(MarketplaceUserService.text(member, CatalogPaths.Asset.BUSINESS_NAME));
				final List<Adaptation> memberColumns = columnsByAsset.get(String.valueOf(id));
				if (memberColumns == null) continue;
				for (final Adaptation c : memberColumns)
				{
					final String term = FormHtml.str(c, CatalogPaths.Column.GLOSSARY_TERM);
					if (term != null && glossary.containsKey(term)) memberWords.append(' ').append(glossary.get(term));
				}
			}
		}
		final Integer indexed = pCards.productTrust == null ? null : pCards.productTrust.get(p.getOccurrencePrimaryKey().format());
		@SuppressWarnings("unchecked")
		final int trust = indexed != null ? indexed.intValue() : MarketplaceAuthorization.productScore((List<Object>)members,trustByAsset,description,owner);
		final String search = (name + " " + description + " " + owner + " " + MarketplaceUserService.domainLabel(domains, domain) + tags + memberWords).toLowerCase(Locale.ENGLISH);
		final String recordURI = MarketplaceUserService.appendQuery(productView, "workspaceDisplay=" + MarketplaceUserService.queryValue("record:./code='" + code.replace("'", "''") + "'"));
		pWriter.add("<article class=\"ftmk-card ftmk-product\" data-kind=\"PRODUCT\" data-fav=\"").add(this.productFavorites.contains(p.getOccurrencePrimaryKey().format()) ? "1" : "0").add("\" data-trustband=\"").add(MarketplaceUserService.trustBand(trust)).add("\" data-domain=\"").add(MarketplaceUserService.escape(domain)).add("\" data-search=\"").add(MarketplaceUserService.escape(search))
			.add("\" data-trust=\"").add(String.valueOf(trust)).add("\" data-popularity=\"").add(String.valueOf(memberCount)).add("\" data-name=\"").add(MarketplaceUserService.escape(name.toLowerCase(Locale.ENGLISH)))
			.add("\" data-recent=\"").add(MarketplaceUserService.epoch(FormHtml.value(p, CatalogPaths.DataProduct.LAST_REFRESHED_AT))).add("\">");
		pWriter.add("<div class=\"ftmk-top\"><span class=\"ftmk-kind ftmk-kind-product\">").add(MarketplaceUserService.escape(this.message("kind.PRODUCT"))).add("</span>")
			.add(this.trustBadge(trust)).add("</div>");
		pWriter.add(MarketplaceTileIcons.html(null, "PRODUCT"));
		pWriter.add("<a class=\"ftmk-title\" href=\"").add(MarketplaceUserService.escape(recordURI)).add("\" target=\"_top\"><h3>").add(MarketplaceUserService.escape(name)).add("</h3></a>");
		pWriter.add("<p class=\"ftmk-desc\">").add(MarketplaceUserService.escape(MarketplaceUserService.fallback(description, this.message("marketplace.noDescription")))).add("</p>");
		pWriter.add("<dl class=\"ftmk-facts\">");
		this.fact(pWriter, "fact.domain", MarketplaceUserService.domainLabel(domains, domain));
		this.fact(pWriter, "fact.owner", owner);
		this.fact(pWriter, "fact.refresh", this.refreshLabel(MarketplaceUserService.text(p, CatalogPaths.DataProduct.REFRESH_FREQUENCY), MarketplaceUserService.text(p, CatalogPaths.DataProduct.SLA_DESCRIPTION)));
		this.fact(pWriter, "fact.assets", memberCount == 0 ? "" : String.valueOf(memberCount));
		final Object refreshed = FormHtml.value(p, CatalogPaths.DataProduct.LAST_REFRESHED_AT);
		this.fact(pWriter, "fact.lastRefreshed", refreshed instanceof Date ? FormHtml.date((Date) refreshed, this.locale) : "");
		pWriter.add("</dl>");
		pWriter.add("<div class=\"ftmk-chips\">");
		if (!"PUBLISHED".equals(status)) pWriter.add("<span class=\"ftmk-chip ftmk-chip-status\">").add(MarketplaceUserService.escape(this.message("status." + status))).add("</span>");
		// lot 25: one chip per ACTIVE output port (EBX for the NATIVE one, else its target platform or kind)
		final List<Adaptation> ports = portsByProduct.get(code);
		if (ports != null) for (final Adaptation port : ports)
		{
			pWriter.add("<span class=\"ftmk-chip ftmk-chip-port\">").add(MarketplaceUserService.escape(this.portChipLabel(port, sources))).add("</span>");
		}
		this.tagChips(pWriter, productTags, tagLabels, tagFamilies);
		pWriter.add("</div>");
		pWriter.add("<div class=\"ftmk-actions\"><a class=\"ftmk-btn ftmk-btn-primary\" href=\"").add(MarketplaceUserService.escape(recordURI)).add("\" target=\"_top\">").add(MarketplaceUserService.escape(this.message("card.open")))
			.add("</a>");
		if (this.mayRequest(p, null)) pWriter.add("<button type=\"button\" class=\"ftmk-btn\" data-request-product=\"").add(MarketplaceUserService.escape(code)).add("\" data-request-label=\"").add(MarketplaceUserService.escape(name))
			.add("\" data-request-ports=\"").add(MarketplaceUserService.escape(MarketplaceUserService.portsJson(ports))).add("\">")
			.add(MarketplaceUserService.escape(this.message("card.requestAccess"))).add("</button>");
		pWriter
			.add(FavoriteStars.button(this.locale, Favorites.DATA_PRODUCT, p.getOccurrencePrimaryKey().format(), this.productFavorites.contains(p.getOccurrencePrimaryKey().format()))).add("</div></article>");
	}

	// ------------------------------------------------------------------ the page

	/** The facets of the marketplace index, in the order of {@link FacetIndex.Row#values}; product rows are keyed {@code p:}, asset rows {@code a:}. */
	static final List<String> FILTERS = Arrays.asList("kind", "domain", "source", "sensitivity", "trustband");
	static final List<String> SORTS = Arrays.asList("trust", "popularity", "recent");

	/** The facet index of the marketplace: every product and ACTIVE asset the reader may see, with the trust scores the cards show. */
	static final class MarketIndex
	{
		final FacetIndex facets;
		final Map<String, Integer> assetTrust;
		final Map<String, Integer> productTrust;

		MarketIndex(final FacetIndex pFacets, final Map<String, Integer> pAssetTrust, final Map<String, Integer> pProductTrust)
		{
			this.facets = pFacets;
			this.assetTrust = pAssetTrust;
			this.productTrust = pProductTrust;
		}
	}

	/**
	 * Built from one streaming read of DataProduct, of the ACTIVE assets, of Domain and of Person, each row admitted like the
	 * page admits it, and the cached asset facts (trust scores). Cached per reader until one of those tables changes.
	 */
	MarketIndex marketIndex(final MarketplaceAuthorization pAuthorization, final Session pSession)
	{
		final Adaptation ds = this.dataset;
		return IndexCache.get(IndexCache.key("marketIndex", ds, pSession, CatalogPaths.DATA_PRODUCT, CatalogPaths.ASSET, CatalogPaths.COLUMN, CatalogPaths.DOMAIN, CatalogPaths.PERSON), IndexCache.token(ds, CatalogPaths.DATA_PRODUCT, CatalogPaths.ASSET, CatalogPaths.COLUMN, CatalogPaths.DOMAIN, CatalogPaths.PERSON),
			new IndexCache.Builder<MarketIndex>()
		{
			@Override
			public MarketIndex build()
			{
				final CatalogFacts.Assets facts = CatalogFacts.assets(ds, pSession);
				final java.util.Set<String> domains = pAuthorization.keys(CatalogPaths.DOMAIN, null, MarketplaceUserService.DOMAIN_FIELDS);
				final java.util.Set<String> people = pAuthorization.keys(CatalogPaths.PERSON, null, "code", "displayName");
				final List<FacetIndex.Row> rows = new ArrayList<FacetIndex.Row>();
				final Map<String, Integer> assetTrust = new HashMap<String, Integer>();
				pAuthorization.each(CatalogPaths.ASSET, "./status='ACTIVE'", new CatalogFacts.RowAction()
				{
					@Override
					public void accept(final Adaptation a)
					{
						if (!"ACTIVE".equals(FormHtml.str(a, CatalogPaths.Asset.STATUS))) return;
						final String key = a.getOccurrencePrimaryKey().format();
						final CatalogFacts.AssetFact f = facts.byKey.get(key);
						final int trust = f == null ? TrustScoreFunction.score(a, (List<Adaptation>) null) : f.trust;
						assetTrust.put(key, Integer.valueOf(trust));
						final String domain = MarketplaceUserService.text(a, CatalogPaths.Asset.DOMAIN);
						final String kind = MarketplaceUserService.fallback(MarketplaceUserService.text(a, CatalogPaths.Asset.KIND), "OTHER");
						final String name = MarketplaceUserService.fallback(MarketplaceUserService.text(a, CatalogPaths.Asset.BUSINESS_NAME), MarketplaceUserService.text(a, CatalogPaths.Asset.QUALIFIED_NAME));
						final int popularity = MarketplaceUserService.number(FormHtml.value(a, CatalogPaths.Asset.QUERY_COUNT_30D));
						final String[][] values = { { kind }, FacetIndex.one(domains.contains(domain) ? domain : ""), FacetIndex.one(MarketplaceUserService.text(a, CatalogPaths.Asset.SOURCE)),
							FacetIndex.one(MarketplaceUserService.text(a, CatalogPaths.Asset.SENSITIVITY)), { MarketplaceUserService.trustBand(trust) } };
						rows.add(new FacetIndex.Row("a:" + key, domains.contains(domain) ? domain : "none", name.toLowerCase(Locale.ENGLISH), values,
							new long[] { trust, popularity == 999 ? 0 : popularity, Long.parseLong(MarketplaceUserService.epoch(FormHtml.value(a, CatalogPaths.Asset.LAST_SEEN))) }));
					}
				}, MarketplaceUserService.ASSET_FIELDS);
				final Map<String, Integer> productTrust = new HashMap<String, Integer>();
				pAuthorization.each(CatalogPaths.DATA_PRODUCT, null, new CatalogFacts.RowAction()
				{
					@Override
					public void accept(final Adaptation p)
					{
						final String key = p.getOccurrencePrimaryKey().format();
						final List<Object> members = MarketplaceAuthorization.visibleReferences(FormHtml.value(p, CatalogPaths.DataProduct.ASSETS), assetTrust);
						final String owner = MarketplaceUserService.text(p, CatalogPaths.DataProduct.OWNER);
						final int trust = MarketplaceAuthorization.productScore(members, assetTrust, MarketplaceUserService.text(p, CatalogPaths.DataProduct.DESCRIPTION), people.contains(owner) ? owner : "");
						productTrust.put(key, Integer.valueOf(trust));
						final String domain = MarketplaceUserService.text(p, CatalogPaths.DataProduct.DOMAIN);
						final String code = FormHtml.str(p, CatalogPaths.DataProduct.CODE);
						final String[][] values = { { "PRODUCT" }, FacetIndex.one(domains.contains(domain) ? domain : ""), {}, {}, { MarketplaceUserService.trustBand(trust) } };
						rows.add(new FacetIndex.Row("p:" + key, "products", MarketplaceUserService.fallback(MarketplaceUserService.text(p, CatalogPaths.DataProduct.NAME), code).toLowerCase(Locale.ENGLISH), values,
							new long[] { trust, members.size(), Long.parseLong(MarketplaceUserService.epoch(FormHtml.value(p, CatalogPaths.DataProduct.LAST_REFRESHED_AT))) }));
					}
				}, MarketplaceUserService.PRODUCT_FIELDS);
				return new MarketIndex(new FacetIndex(MarketplaceUserService.FILTERS, MarketplaceUserService.SORTS, rows), assetTrust, productTrust);
			}
		});
	}

	/** The keys the server search finds among products and ACTIVE assets (null without words), kept while the same search runs against the same index. */
	java.util.Set<String> searchKeys(final MarketplaceAuthorization pAuthorization, final String pQuery, final Object pIndex)
	{
		final List<String> words = ListWindow.words(pQuery);
		if (words.isEmpty()) return null;
		final String normalised = ListWindow.normalise(pQuery);
		if (normalised.equals(this.searchedQuery) && pIndex == this.searchedIndex && this.searchedKeys != null) return this.searchedKeys;
		final java.util.Set<String> keys = new java.util.HashSet<String>();
		for (final String k : pAuthorization.keys(CatalogPaths.DATA_PRODUCT, this.productSearch(words), MarketplaceUserService.PRODUCT_FIELDS)) keys.add("p:" + k);
		// 1.4.5: the words are searched in the glossary too, as the cards of a short list always did: an asset is found through
		// the term (label, synonyms) one of its columns carries, and a product through a member asset found that way
		final java.util.Set<String> termAssets = this.termAssets(pAuthorization, words);
		final java.util.Set<String> assetKeys = pAuthorization.keys(CatalogPaths.ASSET,
			ListWindow.and("./status='ACTIVE'", ListWindow.or(this.assetSearch(pAuthorization, words), ListWindow.anyOf(CatalogPaths.Asset.ASSET_KEY, termAssets))), MarketplaceUserService.ASSET_FIELDS);
		for (final String k : assetKeys) keys.add("a:" + k);
		termAssets.retainAll(assetKeys);
		if (!termAssets.isEmpty())
		{
			pAuthorization.each(CatalogPaths.DATA_PRODUCT, null, new CatalogFacts.RowAction()
			{
				@Override
				public void accept(final Adaptation p)
				{
					if (GlossaryWords.anyOf(FormHtml.value(p, CatalogPaths.DataProduct.ASSETS), termAssets)) keys.add("p:" + p.getOccurrencePrimaryKey().format());
				}
			}, MarketplaceUserService.PRODUCT_FIELDS);
		}
		this.searchedQuery = normalised;
		this.searchedIndex = pIndex;
		this.searchedKeys = keys;
		return keys;
	}

	/**
	 * The assets the glossary leads to (1.4.5): those with a column linked to a term whose label and synonyms hold every word.
	 * Empty without words, without a term the reader may read, or when the link of a column to its term is hidden from the reader
	 * (a hidden field in a predicate would also make ON EBX refuse the request). At most {@link CatalogExplorerUserService#MAX_IDS}
	 * terms and as many columns are followed.
	 */
	java.util.Set<String> termAssets(final MarketplaceAuthorization pAuthorization, final List<String> pWords)
	{
		final java.util.Set<String> out = new java.util.LinkedHashSet<String>();
		if (pWords.isEmpty()) return out;
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		final List<com.orchestranetworks.schema.Path> link = Arrays.asList(CatalogPaths.Column.GLOSSARY_TERM, CatalogPaths.Column.ASSET);
		if (access != null && access.visible(this.dataset, CatalogPaths.COLUMN, link).size() < link.size()) return out;
		final Map<String, String> textByCode = new LinkedHashMap<String, String>();
		pAuthorization.each(CatalogPaths.GLOSSARY_TERM, null, new CatalogFacts.RowAction()
		{
			@Override
			public void accept(final Adaptation g)
			{
				textByCode.put(FormHtml.str(g, CatalogPaths.GlossaryTerm.CODE), GlossaryWords.text(MarketplaceUserService.text(g, CatalogPaths.GlossaryTerm.LABEL), FormHtml.value(g, CatalogPaths.GlossaryTerm.SYNONYMS)));
			}
		}, "code", "label", "synonyms");
		final java.util.Set<String> codes = GlossaryWords.codes(textByCode, pWords, CatalogExplorerUserService.MAX_IDS);
		if (codes.isEmpty()) return out;
		for (final Adaptation c : pAuthorization.page(CatalogPaths.COLUMN, ListWindow.anyOf(CatalogPaths.Column.GLOSSARY_TERM, codes), null, CatalogExplorerUserService.MAX_IDS, "asset", "glossaryTerm").rows)
		{
			final String asset = FormHtml.str(c, CatalogPaths.Column.ASSET);
			if (asset != null && !asset.isEmpty()) out.add(asset);
		}
		return out;
	}

	/** The predicate of a product search over the fields the reader may see (null without words; no field left: nothing matches). */
	String productSearch(final List<String> pWords)
	{
		if (pWords.isEmpty()) return null;
		final List<com.orchestranetworks.schema.Path> fields = Arrays.asList(CatalogPaths.DataProduct.NAME, CatalogPaths.DataProduct.CODE, CatalogPaths.DataProduct.DESCRIPTION);
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		final String filter = ListWindow.contains(access == null ? fields : access.visible(this.dataset, CatalogPaths.DATA_PRODUCT, fields), pWords);
		return filter == null ? "osd:is-null(" + CatalogPaths.DataProduct.CODE.format() + ")" : filter;
	}

	/**
	 * The index keys the reader may read NOW ({@code p:} products, {@code a:} assets), from the keys-only reads kept 60 s
	 * ({@link IndexCache#visibleKeys}): every count, search and page of the cached index is restricted to them.
	 */
	java.util.Set<String> marketVisible(final Session pSession)
	{
		final java.util.Set<String> products = IndexCache.visibleKeys(this.dataset, CatalogPaths.DATA_PRODUCT, pSession), assets = IndexCache.visibleKeys(this.dataset, CatalogPaths.ASSET, pSession);
		if (products == null && assets == null) return null;
		final java.util.Set<String> out = new java.util.HashSet<String>();
		if (products != null) for (final String k : products) out.add("p:" + k);
		if (assets != null) for (final String k : assets) out.add("a:" + k);
		return out;
	}

	/** Favorites of both kinds, as keys of the index ({@code p:} / {@code a:}). */
	java.util.Set<String> indexFavorites()
	{
		final java.util.Set<String> out = new java.util.HashSet<String>();
		for (final String k : this.productFavorites) out.add("p:" + k);
		for (final String k : this.assetFavorites) out.add("a:" + k);
		return out;
	}

	/** The rows of a page split into the product and asset records, each read in one keyed request, in the page's order. */
	void pageRecords(final MarketplaceAuthorization pAuthorization, final List<FacetIndex.Row> pRows, final List<Adaptation> pProducts, final List<Adaptation> pAssets)
	{
		final List<String> productKeys = new ArrayList<String>(), assetKeys = new ArrayList<String>();
		for (final FacetIndex.Row r : pRows) (r.key.startsWith("p:") ? productKeys : assetKeys).add(r.key.substring(2));
		final Map<String, Adaptation> products = new HashMap<String, Adaptation>(), assets = new HashMap<String, Adaptation>();
		for (final Adaptation p : pAuthorization.whereIn(CatalogPaths.DATA_PRODUCT, CatalogPaths.DataProduct.CODE, false, productKeys, Integer.MAX_VALUE, MarketplaceUserService.PRODUCT_FIELDS)) products.put(p.getOccurrencePrimaryKey().format(), p);
		for (final Adaptation a : pAuthorization.whereIn(CatalogPaths.ASSET, CatalogPaths.Asset.ASSET_KEY, false, assetKeys, Integer.MAX_VALUE, MarketplaceUserService.ASSET_FIELDS)) assets.put(a.getOccurrencePrimaryKey().format(), a);
		for (final String k : productKeys) if (products.containsKey(k)) pProducts.add(products.get(k));
		for (final String k : assetKeys) if (assets.containsKey(k)) pAssets.add(assets.get(k));
	}

	/** The AJAX query of the page in server mode: counts over the whole result, then the cards from the offset. */
	void answer(final FacetedPage.Ask pAsk, final Session pSession, final UIBodyWriter pWriter)
	{
		this.requestRights.clear();
		final MarketplaceAuthorization authorization = new MarketplaceAuthorization(this.dataset, pSession);
		final String login = Favorites.login(pSession);
		this.assetFavorites = Favorites.keys(this.dataset, pSession, Favorites.ASSET);
		this.productFavorites = Favorites.keys(this.dataset, pSession, Favorites.DATA_PRODUCT);
		final MarketIndex index = this.marketIndex(authorization, pSession);
		final FacetIndex.Result result = index.facets.query(index.facets.parse(pAsk.selection), IndexCache.restrict(this.searchKeys(authorization, pAsk.query, index), this.marketVisible(pSession)), this.indexFavorites(), pAsk.sort, pAsk.dir);
		final int limit = pAsk.countsOnly ? 0 : Math.max(0, Math.min(this.page, this.win.max - pAsk.offset));
		final List<FacetIndex.Row> page = result.page(pAsk.offset, limit);
		pWriter.add(FacetedPage.answerHead(result, pAsk.offset, page.size()));
		if (page.isEmpty()) return;
		final List<Adaptation> products = new ArrayList<Adaptation>(), assets = new ArrayList<Adaptation>();
		this.pageRecords(authorization, page, products, assets);
		this.writeGroups(pWriter, new FacetedPage(this.locale, BrowserStorage.userId(pSession)), products, assets, this.cards(authorization, products, assets, index), pSession);
	}

	void write(final UserServicePaneWriter pWriter, final Session pSession)
	{
		this.requestRights.clear();
		final MarketplaceAuthorization authorization = new MarketplaceAuthorization(this.dataset,pSession);
		final String login = Favorites.login(pSession);
		this.assetFavorites = Favorites.keys(this.dataset, pSession, Favorites.ASSET);
		this.productFavorites = Favorites.keys(this.dataset, pSession, Favorites.DATA_PRODUCT);
		// audit D-06: a window of the products and of the assets (server-side search, limit), each page counted by the engine
		final RequestSortCriteria byProductName = new RequestSortCriteria();
		byProductName.add(CatalogPaths.DataProduct.NAME, true);
		final MarketplaceAuthorization.Window productPage = authorization.page(CatalogPaths.DATA_PRODUCT, this.productSearch(this.win.words()),
			byProductName, Math.min(this.win.limit, this.page), MarketplaceUserService.PRODUCT_FIELDS);
		List<Adaptation> products = productPage.rows;
		final RequestSortCriteria byPopularity = new RequestSortCriteria();
		byPopularity.add(CatalogPaths.Asset.QUERY_COUNT_30D, false);
		byPopularity.add(CatalogPaths.Asset.QUALIFIED_NAME, true);
		final MarketplaceAuthorization.Window assetPage = authorization.page(CatalogPaths.ASSET, ListWindow.and("./status='ACTIVE'", this.assetSearch(authorization, this.win.words())), byPopularity, Math.min(this.win.limit, this.page), MarketplaceUserService.ASSET_FIELDS);
		List<Adaptation> assets = assetPage.rows;
		assets.removeIf(a -> !"ACTIVE".equals(FormHtml.str(a, CatalogPaths.Asset.STATUS)));
		final ListWindow.View productWindow = this.win.view(products.size(), productPage.total), assetWindow = this.win.view(assets.size(), assetPage.total);
		// more than the page holds: facets, counts, search and paging on the server, over every product and asset (audit D-06)
		boolean server = productWindow.cut() || assetWindow.cut();
		MarketIndex index = null;
		FacetIndex.Result result = null;
		int loaded = 0;
		if (server)
		{
			try
			{
				index = this.marketIndex(authorization, pSession);
			}
			catch (final RuntimeException failure)
			{
				// a table the reader may not read whole: the page stays a window, counted on the page (and says so)
				server = false;
			}
		}
		if (server)
		{
			result = index.facets.query(null, IndexCache.restrict(this.searchKeys(authorization, this.win.query, index), this.marketVisible(pSession)), this.indexFavorites(), "trust", 0);
			final List<FacetIndex.Row> first = result.page(0, this.page);
			loaded = first.size();
			products = new ArrayList<Adaptation>();
			assets = new ArrayList<Adaptation>();
			this.pageRecords(authorization, first, products, assets);
		}
		final MarketCards cards = this.cards(authorization, products, assets, index);
		final Map<String, Integer> trustByAsset = cards.trustByAsset;
		if (!server) Collections.sort(assets, new Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation a, final Adaptation b)
			{
				return trustByAsset.get(b.getOccurrencePrimaryKey().format()).intValue() - trustByAsset.get(a.getOccurrencePrimaryKey().format()).intValue();
			}
		});
		final String dataspace = this.dataset.getHome().getKey().format();
		final String datasetName = this.dataset.getAdaptationName().getStringName();
		final String requestsView = MarketplaceUserService.EBX_UI_BASE_URI + "ui/advanced/data/" + MarketplaceUserService.pathSegment(dataspace) + "/"
			+ MarketplaceUserService.pathSegment(datasetName) + CatalogPaths.ACCESS_REQUEST.format();

		final FacetedPage page = new FacetedPage(this.locale, BrowserStorage.userId(pSession));
		// filter vocabularies: present on the page (client mode) or in the whole index (server mode, labels read for those values only)
		final Map<String, String> kindValues = new LinkedHashMap<String, String>();
		final Map<String, String> domainValues = new LinkedHashMap<String, String>();
		final Map<String, String> sourceValues = new java.util.TreeMap<String, String>();
		final Map<String, String> sensitivityValues = new LinkedHashMap<String, String>();
		final Map<String, String> trustValues = new LinkedHashMap<String, String>();
		final java.util.Set<String> usedDomains = new java.util.HashSet<String>();
		final Map<String, String> assetKinds = new java.util.TreeMap<String, String>();
		Map<String, Adaptation> facetDomains = cards.domains;
		if (server)
		{
			final java.util.Set<String> visible = this.marketVisible(pSession);
			final java.util.Set<String> kinds = index.facets.values("kind", visible).keySet();
			if (kinds.contains("PRODUCT")) kindValues.put("PRODUCT", this.message("kind.PRODUCT"));
			for (final String kind : kinds) if (!"PRODUCT".equals(kind)) assetKinds.put(this.message("kind." + kind), kind);
			usedDomains.addAll(index.facets.values("domain", visible).keySet());
			final List<Adaptation> domainRows = authorization.whereIn(CatalogPaths.DOMAIN, CatalogPaths.Domain.CODE, false, usedDomains, Integer.MAX_VALUE, MarketplaceUserService.DOMAIN_FIELDS);
			Collections.sort(domainRows, new Comparator<Adaptation>()
			{
				@Override
				public int compare(final Adaptation a, final Adaptation b)
				{
					return MarketplaceUserService.number(FormHtml.value(a, CatalogPaths.Domain.DISPLAY_ORDER)) - MarketplaceUserService.number(FormHtml.value(b, CatalogPaths.Domain.DISPLAY_ORDER));
				}
			});
			facetDomains = new LinkedHashMap<String, Adaptation>();
			for (final Adaptation d : domainRows) facetDomains.put(FormHtml.str(d, CatalogPaths.Domain.CODE), d);
			for (final Adaptation s : authorization.whereIn(CatalogPaths.SOURCE, CatalogPaths.Source.ID, false, index.facets.values("source", visible).keySet(), Integer.MAX_VALUE, "id", "label", "platform"))
				sourceValues.put(FormHtml.str(s, CatalogPaths.Source.ID), MarketplaceUserService.text(s, CatalogPaths.Source.LABEL));
		}
		else
		{
			if (!products.isEmpty()) kindValues.put("PRODUCT", this.message("kind.PRODUCT"));
			for (final Adaptation p : products) usedDomains.add(MarketplaceUserService.text(p, CatalogPaths.DataProduct.DOMAIN));
			for (final Adaptation a : assets)
			{
				final String kind = MarketplaceUserService.fallback(MarketplaceUserService.text(a, CatalogPaths.Asset.KIND), "OTHER");
				assetKinds.put(this.message("kind." + kind), kind);
				usedDomains.add(MarketplaceUserService.text(a, CatalogPaths.Asset.DOMAIN));
				final Adaptation source = cards.sources.get(FormHtml.str(a, CatalogPaths.Asset.SOURCE));
				if (source != null) sourceValues.put(FormHtml.str(a, CatalogPaths.Asset.SOURCE), MarketplaceUserService.text(source, CatalogPaths.Source.LABEL));
			}
		}
		for (final Map.Entry<String, String> k : assetKinds.entrySet()) kindValues.put(k.getValue(), k.getKey());
		for (final Adaptation d : facetDomains.values()) if (usedDomains.contains(FormHtml.str(d, CatalogPaths.Domain.CODE))) domainValues.put(FormHtml.str(d, CatalogPaths.Domain.CODE), MarketplaceUserService.text(d, CatalogPaths.Domain.LABEL));
		// rule of 2026-10-14: a pill row that filters on a field hidden from the reader is not drawn
		final com.on.ebx.catalog.ebx.FieldAccess fields = com.on.ebx.catalog.ebx.FieldAccess.forSession(pSession);
		if (!fields.hidden(this.dataset, CatalogPaths.ASSET, CatalogPaths.Asset.SENSITIVITY))
			for (final String level : new String[] { "PUBLIC", "INTERNAL", "CONFIDENTIAL", "RESTRICTED" }) sensitivityValues.put(level, this.message("sensitivity." + level));
		for (final String band : new String[] { "high", "mid", "low" }) trustValues.put(band, this.message("marketplace.trust." + band));

		FacetedPage.stylesheets(pWriter);
		pWriter.add("<span id=\"ftcxFavEndpoint\" hidden data-url=\"").add(MarketplaceUserService.escape(pWriter.getURLForAjaxRequest(this.favoriteRequest))).add("\"></span>");
		pWriter.add("<div class=\"ftmk ftcx ftcx-market\"").add(server ? FacetedPage.serverAttributes(pWriter.getURLForAjaxRequest(this.queryRequest), FacetedPage.serverInit(result, loaded, new LinkedHashMap<String, java.util.Set<String>>())) : "").add(">");
		pWriter.add("<p class=\"ftmk-notice\">").add(MarketplaceUserService.escape(this.message("marketplace.sessionNote"))).add("</p>");
		if (authorization.incomplete)
		{
			pWriter.add("<p class=\"ftmk-notice\">").add(MarketplaceUserService.escape(authorization.cutTables.isEmpty() ? this.message("marketplace.unavailable")
				: this.message("marketplace.vocabCut", authorization.cutTables.toString(), Integer.valueOf(MarketplaceAuthorization.LIMIT)))).add("</p>");
		}
		if (this.notice != null)
		{
			pWriter.add("<div class=\"ftmk-notice ftmk-notice-").add(this.noticeKind).add("\">").add(MarketplaceUserService.escape(this.notice))
				.add(" <a href=\"").add(MarketplaceUserService.escape(requestsView)).add("\" target=\"_top\">").add(MarketplaceUserService.escape(this.message("request.viewAll"))).add("</a></div>");
		}
		// tools: search, sort, advanced filters; facets on the left
		pWriter.add("<div class=\"ftmk-tools\"><div class=\"ftmk-search-row\">");
		page.railToggle(pWriter);
		pWriter.add("<label class=\"ftmk-search\"><span>&#128269;</span><input id=\"ftmkSearch\" type=\"search\" value=\"").add(MarketplaceUserService.escape(this.win.query)).add("\" placeholder=\"").add(MarketplaceUserService.escape(this.message("marketplace.search"))).add("\"/></label>");
		final Map<String, String> sorts = new LinkedHashMap<String, String>();
		sorts.put("trust", this.message("marketplace.sortTrust"));
		sorts.put("popularity", this.message("marketplace.sortPopularity"));
		sorts.put("name", this.message("marketplace.sortName"));
		sorts.put("recent", this.message("marketplace.sortRecent"));
		page.sortControl(pWriter, "ftmkSort", sorts);
		page.advancedToggle(pWriter);
		// audit D-25: the user guide, in the session's language
		pWriter.add(CatalogHomeUserService.helpLink(this.locale, "ftmk-help", this.themeQuery));
		pWriter.add("</div>");
		page.openAdvanced(pWriter);
		page.pillRow(pWriter, "trustband", this.message("marketplace.filter.trust"), trustValues);
		page.pillRow(pWriter, "sensitivity", this.message("explorer.filter.sensitivity"), sensitivityValues);
		page.openRail(pWriter, "");
		final Map<String, String> mine = new LinkedHashMap<String, String>();
		mine.put("1", this.message("favorite.mine"));
		page.facet(pWriter, "fav", this.message("favorite.filter"), mine, 1);
		page.facet(pWriter, "kind", this.message("marketplace.kind"), kindValues, 12);
		page.facet(pWriter, "domain", this.message("marketplace.domain"), domainValues, 6);
		page.facet(pWriter, "source", this.message("explorer.filter.source"), sourceValues, 6);
		page.openMain(pWriter, this.message("marketplace.empty"));
		page.windowInputs(pWriter, this.win.query, this.win.scope, this.win.limit);
		if (server) page.serverNotice(pWriter, this.message("marketplace.results"), this.page, this.win.max);
		else
		{
			page.windowNotice(pWriter, productWindow, this.message("marketplace.productsWord"));
			page.windowNotice(pWriter, assetWindow, this.message("explorer.assetsWord"));
		}
		this.writeGroups(pWriter, page, products, assets, cards, pSession);
		page.closeMain(pWriter);

		// the request modal (posted through the service's hidden submit button)
		pWriter.add("<div id=\"ftmkModal\" class=\"ftmk-modal\" hidden><div class=\"ftmk-modal-box\"><h3>").add(MarketplaceUserService.escape(this.message("request.title"))).add(" <span id=\"ftmkModalTarget\"></span></h3>")
			.add("<input type=\"hidden\" name=\"ftmkAsset\" id=\"ftmkAsset\"/><input type=\"hidden\" name=\"ftmkProduct\" id=\"ftmkProduct\"/>")
			.add("<label>").add(MarketplaceUserService.escape(this.message("request.requester"))).add("<input type=\"text\" name=\"ftmkRequester\" value=\"").add(MarketplaceUserService.escape(pSession.getUserReference().getUserId()))
				.add(com.on.ebx.catalog.ebx.CatalogRights.mayFileForOthers(pSession) ? "\"/></label>" : "\" readonly/></label>")
			// lot 25: which channel (output port) the access is requested on; populated for a product request, hidden otherwise
			.add("<label id=\"ftmkPortLabel\" hidden>").add(MarketplaceUserService.escape(this.message("request.port"))).add("<select name=\"ftmkPort\" id=\"ftmkPort\"></select></label>")
			.add("<label>").add(MarketplaceUserService.escape(this.message("request.purpose"))).add("<select name=\"ftmkPurpose\">");
		for (final String purpose : new String[] { "ANALYTICS", "REPORTING", "ML", "OPERATIONS", "AUDIT", "OTHER" })
		{
			pWriter.add("<option value=\"").add(purpose).add("\">").add(MarketplaceUserService.escape(this.message("purpose." + purpose))).add("</option>");
		}
		pWriter.add("</select></label><label>").add(MarketplaceUserService.escape(this.message("request.reason"))).add("<textarea name=\"ftmkReason\" rows=\"3\" placeholder=\"")
			.add(MarketplaceUserService.escape(this.message("request.reasonHint"))).add("\"></textarea></label>")
			.add("<label>").add(MarketplaceUserService.escape(this.message("request.duration"))).add("<input type=\"number\" name=\"ftmkDays\" value=\"90\" min=\"1\" max=\"").add(String.valueOf(com.on.ebx.catalog.ebx.AccessRequests.maxDurationDays())).add("\"/></label>")
			.add("<p class=\"ftmk-modal-hint\">").add(MarketplaceUserService.escape(this.message("request.hint"))).add("</p>")
			.add("<div class=\"ftmk-modal-actions\"><button type=\"button\" class=\"ftmk-btn\" id=\"ftmkCancel\">").add(MarketplaceUserService.escape(this.message("request.cancel")))
			.add("</button><button type=\"button\" class=\"ftmk-btn ftmk-btn-primary\" id=\"ftmkSend\">").add(MarketplaceUserService.escape(this.message("request.send"))).add("</button></div></div></div>");
		pWriter.add("</div>");

		// perspective-aware links (same mechanism as the connector catalog: no Java API tells which perspective runs the service)
		pWriter.addJS_cr(BrowserStorage.open(pSession));
		pWriter.addJS_cr(MarketplaceUserService.LINKS_JS);
		pWriter.addJS_cr(page.script(".ftcx-market", "ftmkSearch", "ftmkSort"));
		pWriter.addJS_cr(FacetedPage.windowScript(".ftcx-market", "ftmkSearch"));
		pWriter.addJS_cr("(function(){var root=document.querySelector('.ftcx-market'),F=root.ftFacets;F.onCards(function(root){" + FavoriteStars.JS + MarketplaceUserService.LINKS_JS + "});})();");
		pWriter.addJS_cr("(function(){var root=document.querySelector('.ftmk');"
			+ "root.ftFacets.onCards(function(scope){scope.querySelectorAll('[data-icon-fallback]').forEach(function(i){function fallback(){var f=i.getAttribute('data-icon-fallback');if(i.getAttribute('src')!==f)i.src=f;else i.hidden=true;}i.addEventListener('error',fallback);if(i.complete&&!i.naturalWidth)fallback();});});"
			+ "var modal=document.getElementById('ftmkModal'),portLabel=document.getElementById('ftmkPortLabel'),portSelect=document.getElementById('ftmkPort');"
			+ "function open(asset,product,label,portsJson){document.getElementById('ftmkAsset').value=asset||'';document.getElementById('ftmkProduct').value=product||'';document.getElementById('ftmkModalTarget').textContent=label||'';"
			+ "var ports=[];try{ports=portsJson?JSON.parse(portsJson):[];}catch(e){ports=[];}"
			+ "portSelect.textContent='';if(product&&ports.length){portLabel.hidden=false;ports.forEach(function(p){var o=document.createElement('option');o.value=p.code;o.textContent=p.code+(p.kind==='NATIVE'?' (EBX)':'');portSelect.appendChild(o);});"
			+ "var native=ports.filter(function(p){return p.kind==='NATIVE';})[0];portSelect.value=native?native.code:ports[0].code;}else{portLabel.hidden=true;portSelect.value='';}"
			+ "modal.hidden=false;modal.querySelector('textarea').focus();}"
			// delegated: the cards the server adds later (server mode) open the modal too
			+ "root.addEventListener('click',function(e){var b=e.target.closest?e.target.closest('[data-request-asset],[data-request-product]'):null;if(!b||!root.contains(b))return;if(b.dataset.requestAsset!==undefined)open(b.dataset.requestAsset,'',b.dataset.requestLabel,null);else open('',b.dataset.requestProduct,b.dataset.requestLabel,b.dataset.requestPorts);});"
			+ "document.getElementById('ftmkCancel').addEventListener('click',function(){modal.hidden=true;});"
			+ "document.getElementById('ftmkSend').addEventListener('click',function(){var s=document.getElementById('ftmkSubmit');if(s){s.click();}else{modal.hidden=true;}});"
			+ "var s=document.getElementById('ftmkSubmit');if(s){s.style.display='none';}})();");
	}

	/**
	 * Client-side search shared by the marketplace and the explorers: every word typed must appear, in any order, ignoring
	 * case, accents, spaces, punctuation and a final plural "s" — so "point of sale" finds both "Points of sale" and
	 * PointOfSale. Declares ftTerms(input) and ftMatch(card, terms) in the enclosing script.
	 */
	static final String SEARCH_JS = "function ftFold(s){return (s||'').normalize('NFD').replace(/\\p{M}/gu,'').toLowerCase();}"
		+ "function ftTerms(s){return ftFold(s).split(/[^\\p{L}\\p{N}]+/u).filter(function(w){return w;}).map(function(w){return w.length>3&&w.charAt(w.length-1)==='s'?w.slice(0,-1):w;});}"
		+ "function ftMatch(c,terms){var t=c.ftSearch;if(t===undefined)t=c.ftSearch=ftFold(c.dataset.search).replace(/[^\\p{L}\\p{N}]+/gu,'');for(var i=0;i<terms.length;i++){if(t.indexOf(terms[i])<0)return false;}return true;}";

	private void assetCard(final UIBodyWriter pWriter, final Adaptation pAsset, final Map<String, Adaptation> pDomains, final Map<String, Adaptation> pSources,
		final Map<String, String> pTagLabels, final Map<String, String> pTagFamilies, final Map<String, String> pGlossary, final Map<String, List<Adaptation>> pColumnsByAsset, final String pAssetView,
		final Map<String, Integer> pTrust, final Map<String,String> pPeople, final Session pSession)
	{
		final String id = pAsset.getOccurrencePrimaryKey().format();
		final String qualifiedName = MarketplaceUserService.text(pAsset, CatalogPaths.Asset.QUALIFIED_NAME);
		final String name = MarketplaceUserService.fallback(MarketplaceUserService.text(pAsset, CatalogPaths.Asset.BUSINESS_NAME), qualifiedName);
		final String description = MarketplaceUserService.text(pAsset, CatalogPaths.Asset.DESCRIPTION);
		final String kind = MarketplaceUserService.fallback(MarketplaceUserService.text(pAsset, CatalogPaths.Asset.KIND), "OTHER");
		final String domain = pDomains.containsKey(MarketplaceUserService.text(pAsset, CatalogPaths.Asset.DOMAIN)) ? MarketplaceUserService.text(pAsset, CatalogPaths.Asset.DOMAIN) : "";
		final String owner = MarketplaceUserService.fallback(pPeople.get(MarketplaceUserService.text(pAsset, CatalogPaths.Asset.OWNER)), "");
		final int trust = pTrust.get(id).intValue();
		final String sensitivity = MarketplaceUserService.text(pAsset, CatalogPaths.Asset.SENSITIVITY);
		final Object popularity = FormHtml.value(pAsset, CatalogPaths.Asset.QUERY_COUNT_30D);
		final Adaptation source = pSources.get(FormHtml.str(pAsset, CatalogPaths.Asset.SOURCE));
		final String sourceLabel = source == null ? "" : MarketplaceUserService.text(source, CatalogPaths.Source.LABEL);
		final List<Adaptation> columns = pColumnsByAsset.containsKey(id) ? pColumnsByAsset.get(id) : Collections.<Adaptation>emptyList();
		int drifted = 0;
		final List<String> columnTags = new ArrayList<String>();
		final StringBuilder glossaryWords = new StringBuilder();
		for (final Adaptation c : columns)
		{
			if (Boolean.TRUE.equals(FormHtml.value(c, CatalogPaths.Column.DRIFT_FLAG))) drifted++;
			final Object tags = FormHtml.value(c, CatalogPaths.Column.TAGS);
			if (tags instanceof List) for (final Object t : (List<?>) tags) if (!columnTags.contains(String.valueOf(t))) columnTags.add(String.valueOf(t));
			final String term = FormHtml.str(c, CatalogPaths.Column.GLOSSARY_TERM);
			if (term != null && pGlossary.containsKey(term)) glossaryWords.append(' ').append(pGlossary.get(term));
			glossaryWords.append(' ').append(MarketplaceUserService.text(c, CatalogPaths.Column.NAME));
		}
		final List<Object> assetTags = new ArrayList<Object>();
		final Object ownTags = FormHtml.value(pAsset, CatalogPaths.Asset.TAGS);
		assetTags.addAll(MarketplaceAuthorization.visibleReferences(ownTags,pTagLabels));
		for (final String t : columnTags) if (pTagLabels.containsKey(t) && !assetTags.contains(t)) assetTags.add(t);
		final StringBuilder tagWords = new StringBuilder();
		for (final Object t : assetTags) tagWords.append(' ').append(MarketplaceUserService.fallback(pTagLabels.get(String.valueOf(t)), String.valueOf(t)));
		final String search = (name + " " + qualifiedName + " " + description + " " + owner + " " + MarketplaceUserService.fallback(pPeople.get(MarketplaceUserService.text(pAsset, CatalogPaths.Asset.STEWARD)), "") + " " + sourceLabel + " "
			+ MarketplaceUserService.domainLabel(pDomains, domain) + " " + this.message("kind." + kind) + tagWords + glossaryWords).toLowerCase(Locale.ENGLISH);
		final String recordURI = MarketplaceUserService.appendQuery(pAssetView, "workspaceDisplay=" + MarketplaceUserService.queryValue("record:" + FormHtml.predicate(pAsset)));
		pWriter.add("<article class=\"ftmk-card\" data-kind=\"").add(MarketplaceUserService.escape(kind)).add("\" data-fav=\"").add(this.assetFavorites.contains(pAsset.getOccurrencePrimaryKey().format()) ? "1" : "0").add("\" data-source=\"").add(MarketplaceUserService.escape(FormHtml.str(pAsset, CatalogPaths.Asset.SOURCE)))
			.add("\" data-sensitivity=\"").add(MarketplaceUserService.escape(sensitivity)).add("\" data-trustband=\"").add(MarketplaceUserService.trustBand(trust)).add("\" data-domain=\"").add(MarketplaceUserService.escape(domain)).add("\" data-search=\"").add(MarketplaceUserService.escape(search))
			.add("\" data-trust=\"").add(String.valueOf(trust)).add("\" data-popularity=\"").add(String.valueOf(MarketplaceUserService.number(popularity) == 999 ? 0 : MarketplaceUserService.number(popularity)))
			.add("\" data-name=\"").add(MarketplaceUserService.escape(name.toLowerCase(Locale.ENGLISH))).add("\" data-recent=\"").add(MarketplaceUserService.epoch(FormHtml.value(pAsset, CatalogPaths.Asset.LAST_SEEN))).add("\">");
		pWriter.add("<div class=\"ftmk-top\"><span class=\"ftmk-kind ftmk-kind-").add(MarketplaceUserService.escape(kind.toLowerCase(Locale.ENGLISH))).add("\">").add(MarketplaceUserService.escape(this.message("kind." + kind))).add("</span>")
			.add(this.trustBadge(trust)).add("</div>");
		pWriter.add(MarketplaceTileIcons.html(MarketplaceTileIcons.permittedPlatform(source, pSession), kind));
		pWriter.add("<a class=\"ftmk-title\" href=\"").add(MarketplaceUserService.escape(recordURI)).add("\" target=\"_top\"><h3>").add(MarketplaceUserService.escape(name)).add("</h3></a>");
		if (!name.equals(qualifiedName)) pWriter.add("<code class=\"ftmk-qn\">").add(MarketplaceUserService.escape(qualifiedName)).add("</code>");
		pWriter.add("<p class=\"ftmk-desc\">").add(MarketplaceUserService.escape(MarketplaceUserService.fallback(description, this.message("marketplace.noDescription")))).add("</p>");
		pWriter.add("<dl class=\"ftmk-facts\">");
		final Object rows = FormHtml.value(pAsset, CatalogPaths.Asset.ROW_COUNT);
		final Object lastSeen = FormHtml.value(pAsset, CatalogPaths.Asset.LAST_SEEN);
		this.fact(pWriter, "fact.source", sourceLabel);
		this.fact(pWriter, "fact.columns", columns.isEmpty() ? "" : String.valueOf(columns.size()));
		this.fact(pWriter, "explorer.fact.rows", rows instanceof Number ? CatalogForm.big(rows) : "");
		this.fact(pWriter, "fact.owner", owner);
		this.fact(pWriter, "fact.refresh", this.refreshLabel(MarketplaceUserService.text(pAsset, CatalogPaths.Asset.REFRESH_FREQUENCY), MarketplaceUserService.text(pAsset, CatalogPaths.Asset.SLA_DESCRIPTION)));
		this.fact(pWriter, "explorer.fact.lastSeen", lastSeen instanceof Date ? FormHtml.date((Date) lastSeen, this.locale) : "");
		pWriter.add("</dl><div class=\"ftmk-chips\">");
		if (!sensitivity.isEmpty()) pWriter.add("<span class=\"ftmk-chip ftmk-sens-").add(MarketplaceUserService.escape(sensitivity.toLowerCase(Locale.ENGLISH))).add("\">").add(MarketplaceUserService.escape(this.message("sensitivity." + sensitivity))).add("</span>");
		if (drifted > 0) pWriter.add("<span class=\"ftmk-chip ftmk-chip-drift\">").add(MarketplaceUserService.escape(this.message("card.drift", Integer.valueOf(drifted)))).add("</span>");
		if (MarketplaceUserService.number(popularity) != 999 && MarketplaceUserService.number(popularity) > 0) pWriter.add("<span class=\"ftmk-chip ftmk-chip-pop\">").add(MarketplaceUserService.escape(this.message("card.reads", popularity))).add("</span>");
		this.tagChips(pWriter, assetTags, pTagLabels, pTagFamilies);
		pWriter.add("</div>");
		pWriter.add("<div class=\"ftmk-actions\"><a class=\"ftmk-btn ftmk-btn-primary\" href=\"").add(MarketplaceUserService.escape(recordURI)).add("\" target=\"_top\">").add(MarketplaceUserService.escape(this.message("card.open")))
			.add("</a>");
		if (this.mayRequest(pAsset, null)) pWriter.add("<button type=\"button\" class=\"ftmk-btn\" data-request-asset=\"").add(MarketplaceUserService.escape(id)).add("\" data-request-label=\"").add(MarketplaceUserService.escape(qualifiedName)).add("\">")
			.add(MarketplaceUserService.escape(this.message("card.requestAccess"))).add("</button>");
		pWriter
			.add(FavoriteStars.button(this.locale, Favorites.ASSET, pAsset.getOccurrencePrimaryKey().format(), this.assetFavorites.contains(pAsset.getOccurrencePrimaryKey().format()))).add("</div></article>");
	}

	private void tagChips(final UIBodyWriter pWriter, final Object pTags, final Map<String, String> pLabels, final Map<String, String> pFamilies)
	{
		if (!(pTags instanceof List)) return;
		int shown = 0;
		for (final Object t : (List<?>) pTags)
		{
			final String code = String.valueOf(t);
			if (shown++ >= 4)
			{
				pWriter.add("<span class=\"ftmk-chip\">+").add(String.valueOf(((List<?>) pTags).size() - 4)).add("</span>");
				break;
			}
			final String family = MarketplaceUserService.fallback(pFamilies.get(code), "OTHER").toLowerCase(Locale.ENGLISH);
			pWriter.add("<span class=\"ftmk-chip ftmk-tag-").add(MarketplaceUserService.escape(family)).add("\">").add(MarketplaceUserService.escape(MarketplaceUserService.fallback(pLabels.get(code), code))).add("</span>");
		}
	}

	static String trustBand(final int pScore)
	{
		return pScore >= 75 ? "high" : pScore >= 50 ? "mid" : "low";
	}

	private String trustBadge(final int pScore)
	{
		final String level = MarketplaceUserService.trustBand(pScore);
		return "<span class=\"ftmk-trust ftmk-trust-" + level + "\" title=\"" + MarketplaceUserService.escape(this.message("card.trust")) + "\"><i></i>" + pScore + "</span>";
	}

	private void fact(final UIBodyWriter pWriter, final String pKey, final String pValue)
	{
		if (pValue == null || pValue.isEmpty()) return;
		pWriter.add("<div><dt>").add(MarketplaceUserService.escape(this.message(pKey))).add("</dt><dd>").add(MarketplaceUserService.escape(pValue)).add("</dd></div>");
	}

	private String refreshLabel(final String pFrequency, final String pSla)
	{
		final String f = pFrequency == null || pFrequency.isEmpty() || "UNKNOWN".equals(pFrequency) ? "" : this.message("refresh." + pFrequency);
		return pSla == null || pSla.isEmpty() ? f : f.isEmpty() ? pSla : f + " — " + pSla;
	}

	String message(final String pKey, final Object... pArgs)
	{
		return Messages.get(MarketplaceUserService.class, this.locale, pKey, pArgs);
	}

	// ------------------------------------------------------------------ output ports (lot 25)

	private String portChipLabel(final Adaptation pPort, final Map<String, Adaptation> pSources)
	{
		final String kind = MarketplaceUserService.text(pPort, CatalogPaths.OutputPort.KIND);
		if ("NATIVE".equals(kind)) return "EBX";
		final String targetSourceId = MarketplaceUserService.text(pPort, CatalogPaths.OutputPort.TARGET_SOURCE);
		final Adaptation targetSource = targetSourceId.isEmpty() ? null : pSources.get(targetSourceId);
		final String platform = MarketplaceUserService.platformLabel(targetSource, this.locale);
		return platform.isEmpty() ? this.message("kind." + kind) : platform;
	}

	static String platformLabel(final Adaptation pSource, final Locale pLocale)
	{
		if (pSource == null) return "";
		final Object value = FormHtml.value(pSource, CatalogPaths.Source.PLATFORM);
		if (value == null) return "";
		try
		{
			return pSource.getSchemaNode().getNode(CatalogPaths.Source.PLATFORM).displayOccurrence(value, true, pSource.createValueContext(), pLocale);
		}
		catch (final RuntimeException ex)
		{
			return String.valueOf(value);
		}
	}

	/** {@code [{"code":"...","kind":"..."}]}, for the port {@code <select>} of the request-access modal. */
	static String portsJson(final List<Adaptation> pPorts)
	{
		final List<String[]> pairs = new ArrayList<String[]>();
		if (pPorts != null)
		{
			for (final Adaptation port : pPorts)
			{
				pairs.add(new String[] { MarketplaceUserService.text(port, CatalogPaths.OutputPort.CODE), MarketplaceUserService.text(port, CatalogPaths.OutputPort.KIND) });
			}
		}
		return MarketplaceUserService.portsJsonFromPairs(pairs);
	}

	/** Pure seam of {@link #portsJson(List)}, exercised directly by {@code MarketplacePortsTest} (no Adaptation fake needed). */
	static String portsJsonFromPairs(final List<String[]> pPairs)
	{
		final StringBuilder out = new StringBuilder("[");
		boolean first = true;
		for (final String[] pair : pPairs)
		{
			if (!first) out.append(',');
			first = false;
			out.append("{\"code\":\"").append(MarketplaceUserService.jsonEscape(pair[0])).append("\",\"kind\":\"").append(MarketplaceUserService.jsonEscape(pair[1])).append("\"}");
		}
		out.append(']');
		return out.toString();
	}

	static String jsonEscape(final String pText)
	{
		return pText == null ? "" : pText.replace("\\", "\\\\").replace("\"", "\\\"");
	}

	static Adaptation portByCode(final Adaptation pDataset, final String pCode, final Session pReader)
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) == null)
		{
			return null;
		}
		final Request request = ExplorerReads.of(pDataset.getTable(CatalogPaths.OUTPUT_PORT), pReader);
		request.setXPathFilter("./code=" + MarketplaceUserService.xpathQuote(pCode));
		final List<Adaptation> hits = MarketplaceUserService.rows(request);
		return hits.isEmpty() ? null : hits.get(0);
	}

	static String xpathQuote(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	static String domainLabel(final Map<String, Adaptation> pDomains, final String pCode)
	{
		final Adaptation d = pDomains.get(pCode);
		return d == null ? "" : MarketplaceUserService.text(d, CatalogPaths.Domain.LABEL);
	}

	static List<Adaptation> rows(final Request pRequest)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final RequestResult rows;
		try
		{
			rows = pRequest.execute();
		}
		catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
		{
			return out; // second pass of 2026-10-14: a filter or a sort on a field hidden from the reader finds nothing (fail closed)
		}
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

	static String text(final Adaptation pRow, final Path pPath)
	{
		final Object v = FormHtml.value(pRow, pPath); // second pass of 2026-10-14: a field hidden from the reader reads as empty
		return v == null ? "" : String.valueOf(v);
	}

	static int number(final Object pValue)
	{
		return pValue instanceof Number ? ((Number) pValue).intValue() : 999;
	}

	static String epoch(final Object pDate)
	{
		return pDate instanceof Date ? String.valueOf(((Date) pDate).getTime() / 1000) : "0";
	}

	static String fallback(final String pValue, final String pFallback)
	{
		return pValue == null || pValue.trim().isEmpty() ? pFallback : pValue;
	}

	static String escape(final String pText)
	{
		return pText == null ? "" : pText.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

	static String js(final String pText)
	{
		return pText == null ? "" : pText.replace("\\", "\\\\").replace("'", "\\'");
	}

	static String appendQuery(final String pURI, final String pQuery)
	{
		return pURI + (pURI.indexOf('?') >= 0 ? '&' : '?') + pQuery;
	}

	static String queryValue(final String pValue)
	{
		try
		{
			return java.net.URLEncoder.encode(pValue, "UTF-8").replace("+", "%20");
		}
		catch (final java.io.UnsupportedEncodingException ex)
		{
			return pValue;
		}
	}

	static String pathSegment(final String pValue)
	{
		return MarketplaceUserService.queryValue(pValue);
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
