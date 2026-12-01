package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.ProductWizard;
import com.on.ebx.catalog.ebx.TrustScores;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.RequestSortCriteria;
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
 * The guided creation of a data product, opened by "New data product" in the product explorer in place of EBX's
 * creation form: identity, member assets, ownership and service level, channels, review. The steps run in the browser
 * ({@code product-wizard.js}); "Create" posts the form once, {@link ProductWizard} checks it again and writes the
 * product and its ports in one transaction. The standard form stays one click away at any time: empty, or on the
 * draft created from what was already typed.
 * <p>
 * The instance lives as long as the page: what was posted ({@link #draft}) and what was refused ({@link #problems})
 * are kept from the event to the next rendering, since EBX rebuilds the display on every request.
 */
public final class ProductWizardUserService implements UserService<TableViewEntitySelection>
{
	static final String SUBMIT_ID = "ftpwSubmit";
	static final String CLOSE_ID = "ftpwClose";

	Adaptation dataset;
	/** Audit D-09: the pickers read under the session of the user who builds the product. */
	com.orchestranetworks.service.Session session;
	Locale locale = Locale.ENGLISH;
	String explorerURI = "";
	ProductWizard.Draft draft = new ProductWizard.Draft();
	List<ProductWizard.Problem> problems = new ArrayList<ProductWizard.Problem>();
	String failure;
	Adaptation created;
	int createdPorts;
	boolean openInStandardForm;
	/** What the user asked of the asset list (audit D-06): server search and limit; and the step to come back to after a search. */
	final WindowState win = new WindowState();
	int forcedStep;

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
		this.explorerURI = CatalogExplorerUserService.actionURI(this.dataset, pContext.getCurrentPerspective(), ProductExplorerServiceDeclaration.SERVICE_NAME, CatalogPaths.DATA_PRODUCT);
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pConfigurator)
	{
		this.locale = pContext.getSession().getLocale();
		this.session = pContext.getSession();
		pConfigurator.setTitle(Messages.get(ProductWizardUserService.class, this.locale, "wizard.title"));
		// the page has its own Create button (last step): it clicks this one, which posts the form
		final UIButtonSpecSubmit create = pConfigurator.newSubmitButton(Messages.get(ProductWizardUserService.class, this.locale, "wizard.create"), new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				ProductWizardUserService.this.create(pEventContext);
				return null;
			}
		});
		create.setId(ProductWizardUserService.SUBMIT_ID);
		// the asset list's hidden submit button (audit D-06): keeps what was typed, applies the server search, comes back to the assets step
		final UIButtonSpecSubmit window = pConfigurator.newSubmitButton("Search", new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				ProductWizardUserService.this.draft = ProductWizardUserService.read(pEventContext);
				ProductWizardUserService.this.problems = new ArrayList<ProductWizard.Problem>();
				ProductWizardUserService.this.failure = null;
				ProductWizardUserService.this.win.read(pEventContext);
				ProductWizardUserService.this.forcedStep = ProductWizard.STEP_ASSETS;
				return null;
			}
		});
		window.setId(FacetedPage.WINDOW_SUBMIT_ID);
		final UIButtonSpecNavigation close = pConfigurator.newCloseButton();
		close.setAskBeforeLeavingModifiedForm(false);
		close.setId(ProductWizardUserService.CLOSE_ID);
		// once the product exists there is nothing left to post
		if (this.created == null) pConfigurator.setLeftButtons(create, window);
		pConfigurator.setRightButtons(close);
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext)); // audit D-26: the colours of the perspective that displays the screen
				// rule of 2026-10-14: the asset list of the wizard reads through the reader's field layer
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPaneContext.getSession()))
				{
					ProductWizardUserService.this.write(pWriter);
				}
			}
		});
	}

	// ------------------------------------------------------------------ the posted form

	static ProductWizard.Draft read(final UserServiceEventContext pContext)
	{
		final ProductWizard.Draft d = new ProductWizard.Draft();
		d.name = MarketplaceUserService.param(pContext, "ftpwName");
		d.code = MarketplaceUserService.param(pContext, "ftpwCode");
		d.description = MarketplaceUserService.param(pContext, "ftpwDescription");
		d.domain = MarketplaceUserService.param(pContext, "ftpwDomain");
		d.url = MarketplaceUserService.param(pContext, "ftpwUrl");
		d.assets = ProductWizard.keyList(MarketplaceUserService.param(pContext, "ftpwAssets"));
		d.owner = MarketplaceUserService.param(pContext, "ftpwOwner");
		d.technicalExpert = MarketplaceUserService.param(pContext, "ftpwExpert");
		final String refresh = MarketplaceUserService.param(pContext, "ftpwRefresh");
		d.refreshFrequency = refresh.isEmpty() ? "UNKNOWN" : refresh;
		d.sla = MarketplaceUserService.param(pContext, "ftpwSla");
		d.tags = ProductWizard.list(MarketplaceUserService.param(pContext, "ftpwTags"));
		final String status = MarketplaceUserService.param(pContext, "ftpwStatus");
		d.status = status.isEmpty() ? "DRAFT" : status;
		d.port = "1".equals(MarketplaceUserService.param(pContext, "ftpwPort"));
		d.portSource = MarketplaceUserService.param(pContext, "ftpwPortSource");
		d.portSchema = MarketplaceUserService.param(pContext, "ftpwPortSchema");
		d.portLag = MarketplaceUserService.param(pContext, "ftpwPortLag");
		return d;
	}

	void create(final UserServiceEventContext pContext)
	{
		this.draft = ProductWizardUserService.read(pContext);
		this.openInStandardForm = "standard".equals(MarketplaceUserService.param(pContext, "ftpwAfter"));
		// continuing in the standard form: the product is saved as a draft, whatever the last step said
		if (this.openInStandardForm) this.draft.status = "DRAFT";
		this.failure = null;
		this.problems = ProductWizard.problems(this.draft, this.reference());
		if (!this.problems.isEmpty()) return;
		final ProductWizard.Result result = ProductWizard.create(this.dataset, pContext.getSession(), this.draft);
		if (result.product == null)
		{
			this.failure = result.error;
			return;
		}
		this.created = result.product;
		this.createdPorts = result.ports;
	}

	ProductWizard.Reference reference()
	{
		final ProductWizard.Reference ref = new ProductWizard.Reference();
		ref.productCodes = ProductWizard.keys(this.dataset, CatalogPaths.DATA_PRODUCT);
		// rule of 2026-10-14: the codes the form may name are those the user may read (a hidden one answers as unknown)
		ref.domains = ProductWizard.keys(this.dataset, CatalogPaths.DOMAIN, this.session);
		ref.people = ProductWizard.keys(this.dataset, CatalogPaths.PERSON, this.session);
		// only the assets the form names are looked up by key: the whole Asset table is not read to check them (audit D-06)
		ref.assets = new java.util.TreeSet<String>();
		for (final String id : this.draft.assets)
		{
			final Adaptation asset = this.dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(id));
			if (asset != null && com.on.ebx.catalog.ebx.FieldAccess.of(this.session).readable(asset)) ref.assets.add(id);
		}
		ref.tags = ProductWizard.keys(this.dataset, CatalogPaths.TAG, this.session);
		ref.sources = ProductWizard.keys(this.dataset, CatalogPaths.SOURCE, this.session);
		return ref;
	}

	// ------------------------------------------------------------------ the page

	void write(final UserServicePaneWriter pWriter)
	{
		FacetedPage.stylesheets(pWriter);
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/product-wizard.css")).add("?v=2\"/>");
		final String wizardURI = MarketplaceUserService.appendQuery(FormHtml.tableURI(this.dataset, CatalogPaths.DATA_PRODUCT), "service=" + ProductWizardServiceDeclaration.SERVICE_NAME + "&serviceMode=TABLE_VIEW");
		if (this.created != null)
		{
			pWriter.add(ProductWizardPage.created(this.locale, FormHtml.text(this.created, CatalogPaths.DataProduct.NAME), this.created.getOccurrencePrimaryKey().format(), this.createdPorts,
				FormHtml.recordURI(this.created), this.explorerURI, wizardURI, this.openInStandardForm, BrowserStorage.userId(this.session)));
		}
		else
		{
			pWriter.add(ProductWizardPage.render(this.model()));
		}
		// 2026-12-01: the storage helper first. Since 1.3.0 the link rewriting below calls ftdcStore, which script() defined only
		// after it: the page stopped on "ftdcStore is not defined" and the wizard showed no step (seen on 6.3.0-gp with 1.4.5)
		pWriter.addJS_cr(BrowserStorage.open(this.session));
		pWriter.addJS_cr(FormHtml.perspectiveLinks(BrowserStorage.userId(this.session)));
		pWriter.addJS_cr(ProductWizardUserService.script());
		pWriter.addJS_cr(FacetedPage.windowScript("#ftpw", "ftpwAssetSearch"));
	}

	ProductWizardPage.Model model()
	{
		final ProductWizardPage.Model model = new ProductWizardPage.Model();
		model.locale = this.locale;
		model.user = BrowserStorage.userId(this.session);
		model.step = this.forcedStep;
		model.draft = this.draft;
		model.problems = this.problems;
		model.failure = this.failure;
		model.explorerURI = this.explorerURI;
		// EBX's own "+" of the table view; the page script moves it into the current perspective
		model.standardURI = MarketplaceUserService.appendQuery(FormHtml.tableURI(this.dataset, CatalogPaths.DATA_PRODUCT), "service=@creation");
		model.portsAvailable = this.dataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) != null;
		model.productCodes.addAll(ProductWizard.keys(this.dataset, CatalogPaths.DATA_PRODUCT));

		final Map<String, String> peopleNames = new HashMap<String, String>();
		for (final Adaptation p : FormHtml.rows(ExplorerReads.of(this.dataset.getTable(CatalogPaths.PERSON), this.session)))
		{
			if (Boolean.FALSE.equals(FormHtml.value(p, CatalogPaths.Person.ACTIVE))) continue;
			final ProductWizardPage.Option person = new ProductWizardPage.Option(p.getOccurrencePrimaryKey().format(), FormHtml.text(p, CatalogPaths.Person.DISPLAY_NAME), "");
			peopleNames.put(person.key, person.label);
			model.people.add(person);
		}
		ProductWizardUserService.sort(model.people);

		final List<Adaptation> domains = FormHtml.rows(ExplorerReads.of(this.dataset.getTable(CatalogPaths.DOMAIN), this.session));
		Collections.sort(domains, new Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation a, final Adaptation b)
			{
				return FormHtml.number(FormHtml.value(a, CatalogPaths.Domain.DISPLAY_ORDER)) - FormHtml.number(FormHtml.value(b, CatalogPaths.Domain.DISPLAY_ORDER));
			}
		});
		// a domain carries its owner: the wizard proposes them as the product's data owner
		for (final Adaptation d : domains)
		{
			final String owner = FormHtml.text(d, CatalogPaths.Domain.OWNER);
			model.domains.add(new ProductWizardPage.Option(d.getOccurrencePrimaryKey().format(), FormHtml.text(d, CatalogPaths.Domain.LABEL), peopleNames.containsKey(owner) ? owner : ""));
		}

		for (final Adaptation t : FormHtml.rows(ExplorerReads.of(this.dataset.getTable(CatalogPaths.TAG), this.session)))
		{
			model.tags.add(new ProductWizardPage.Option(t.getOccurrencePrimaryKey().format(), FormHtml.text(t, CatalogPaths.Tag.LABEL), FormHtml.text(t, CatalogPaths.Tag.FAMILY)));
		}
		ProductWizardUserService.sort(model.tags);

		final Map<String, Adaptation> sources = new HashMap<String, Adaptation>();
		for (final Adaptation s : FormHtml.rows(ExplorerReads.of(this.dataset.getTable(CatalogPaths.SOURCE), this.session)))
		{
			sources.put(s.getOccurrencePrimaryKey().format(), s);
			final String platform = FormHtml.text(s, CatalogPaths.Source.PLATFORM);
			// EBX is the NATIVE port, never a target to copy the product to
			if (!"EBX".equals(platform)) model.platforms.add(new ProductWizardPage.Option(s.getOccurrencePrimaryKey().format(), FormHtml.text(s, CatalogPaths.Source.LABEL), platform));
		}
		ProductWizardUserService.sort(model.platforms);

		// audit D-06: a window of the active assets (server-side search, limit), counted by the engine, plus the assets already chosen, whatever the window
		final RequestSortCriteria byName = new RequestSortCriteria();
		byName.add(CatalogPaths.Asset.QUALIFIED_NAME, true);
		final ExplorerReads.Page assetPage = ExplorerReads.page(this.dataset.getTable(CatalogPaths.ASSET), ListWindow.and("./status='ACTIVE'", ExplorerReads.assetSearch(this.dataset, this.win.words(), CatalogExplorerUserService.MAX_IDS, this.session)), byName, this.win.limit, this.session);
		final List<Adaptation> assets = new ArrayList<Adaptation>(assetPage.rows);
		final java.util.Set<String> listed = new java.util.HashSet<String>();
		for (final Adaptation a : assets) listed.add(a.getOccurrencePrimaryKey().format());
		for (final String id : this.draft.assets)
		{
			if (listed.contains(id)) continue;
			final Adaptation chosen = this.dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(id));
			if (chosen != null && com.on.ebx.catalog.ebx.FieldAccess.of(this.session).readable(chosen) && "ACTIVE".equals(FormHtml.text(chosen, CatalogPaths.Asset.STATUS))) assets.add(chosen);
		}
		model.assetView = this.win.view(assetPage.rows.size(), assetPage.total);
		model.assetQuery = this.win.query;
		final Map<String, Integer> trust = TrustScores.assets(this.dataset, assets);
		for (final Adaptation a : assets)
		{
			final ProductWizardPage.AssetRow row = new ProductWizardPage.AssetRow();
			row.id = a.getOccurrencePrimaryKey().format();
			row.name = FormHtml.text(a, CatalogPaths.Asset.BUSINESS_NAME);
			row.qualifiedName = FormHtml.text(a, CatalogPaths.Asset.QUALIFIED_NAME);
			row.kind = FormHtml.text(a, CatalogPaths.Asset.KIND);
			row.domain = FormHtml.text(a, CatalogPaths.Asset.DOMAIN);
			row.source = FormHtml.text(a, CatalogPaths.Asset.SOURCE);
			final Adaptation source = sources.get(row.source);
			row.sourceLabel = source == null ? "" : FormHtml.text(source, CatalogPaths.Source.LABEL);
			row.platform = source == null ? "" : FormHtml.text(source, CatalogPaths.Source.PLATFORM);
			row.trust = trust.containsKey(row.id) ? trust.get(row.id).intValue() : 0;
			model.assets.add(row);
		}
		Collections.sort(model.assets, new Comparator<ProductWizardPage.AssetRow>()
		{
			@Override
			public int compare(final ProductWizardPage.AssetRow a, final ProductWizardPage.AssetRow b)
			{
				return (a.name.isEmpty() ? a.qualifiedName : a.name).compareToIgnoreCase(b.name.isEmpty() ? b.qualifiedName : b.name);
			}
		});
		return model;
	}

	static void sort(final List<ProductWizardPage.Option> pOptions)
	{
		Collections.sort(pOptions, new Comparator<ProductWizardPage.Option>()
		{
			@Override
			public int compare(final ProductWizardPage.Option a, final ProductWizardPage.Option b)
			{
				final int byDetail = a.detail.compareToIgnoreCase(b.detail);
				return byDetail != 0 ? byDetail : a.label.compareToIgnoreCase(b.label);
			}
		});
	}

	/** The wizard's script, after the storage helper it uses ({@code ftdcStore}, keyed by the page's {@code data-user}). */
	static String script()
	{
		return BrowserStorage.script() + "\n" + ProductWizardUserService.wizardScript();
	}

	private static String wizardScript()
	{
		try (java.io.InputStream in = ProductWizardUserService.class.getResourceAsStream("product-wizard.js"))
		{
			if (in == null) throw new IllegalStateException("Missing product wizard script");
			final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
			final byte[] buffer = new byte[4096];
			int n;
			while ((n = in.read(buffer)) != -1) bytes.write(buffer, 0, n);
			return new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
		}
		catch (final java.io.IOException ex)
		{
			throw new IllegalStateException(ex);
		}
	}

	@Override
	public void validate(final UserServiceValidateContext<TableViewEntitySelection> pContext)
	{
		// ProductWizard.problems checks the posted form
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}
}
