package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogFlows;
import com.on.ebx.catalog.ebx.ProductWizard;
import com.on.ebx.catalog.ebx.SourceWizard;
import com.onwbp.adaptation.Adaptation;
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
 * The guided creation of a source (2026-12-01), opened by "New source" in the source explorer or in the perspective menu:
 * the connection (cards of the Connectors module's connections), the description, what to inventory, the review. The
 * steps run in the browser ({@code source-wizard.js}); "Create" posts the form once, {@link SourceWizard} checks it again
 * and writes the source with the user's rights; its trigger creates the flows. The page that follows lists the flows
 * really created and offers the first scan.
 * <p>
 * The instance lives as long as the page: what was posted and what was refused are kept from the event to the next
 * rendering, since EBX rebuilds the display on every request.
 */
public final class SourceWizardUserService implements UserService<TableViewEntitySelection>
{
	static final String SUBMIT_ID = "ftswSubmit";
	static final String RELOAD_ID = "ftswReloadSubmit";
	static final String CLOSE_ID = "ftswClose";

	Adaptation dataset;
	com.orchestranetworks.service.Session session;
	Locale locale = Locale.ENGLISH;
	String explorerURI = "";
	SourceWizard.Draft draft = new SourceWizard.Draft();
	List<SourceWizard.Problem> problems = new ArrayList<SourceWizard.Problem>();
	String failure;
	Adaptation created;
	int forcedStep;

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
		this.explorerURI = CatalogExplorerUserService.actionURI(this.dataset, pContext.getCurrentPerspective(), SourceExplorerServiceDeclaration.SERVICE_NAME, CatalogPaths.SOURCE);
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pConfigurator)
	{
		this.locale = pContext.getSession().getLocale();
		this.session = pContext.getSession();
		pConfigurator.setTitle(Messages.get(SourceWizardUserService.class, this.locale, "source.wizard.title"));
		// the page has its own Create button (last step): it clicks this one, which posts the form
		final UIButtonSpecSubmit create = pConfigurator.newSubmitButton(Messages.get(SourceWizardUserService.class, this.locale, "source.wizard.create"), new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				SourceWizardUserService.this.create(pEventContext);
				return null;
			}
		});
		create.setId(SourceWizardUserService.SUBMIT_ID);
		// "Refresh the list" once a connection was created in the Connectors module: what was typed is kept, back on step 1
		final UIButtonSpecSubmit reload = pConfigurator.newSubmitButton("Reload", new UserServiceEvent()
		{
			@Override
			public UserServiceEventOutcome processEvent(final UserServiceEventContext pEventContext)
			{
				SourceWizardUserService.this.draft = SourceWizardUserService.read(pEventContext);
				SourceWizardUserService.this.problems = new ArrayList<SourceWizard.Problem>();
				SourceWizardUserService.this.failure = null;
				SourceWizardUserService.this.forcedStep = SourceWizard.STEP_CONNECTION;
				return null;
			}
		});
		reload.setId(SourceWizardUserService.RELOAD_ID);
		final UIButtonSpecNavigation close = pConfigurator.newCloseButton();
		close.setAskBeforeLeavingModifiedForm(false);
		close.setId(SourceWizardUserService.CLOSE_ID);
		if (this.created == null) pConfigurator.setLeftButtons(create, reload);
		pConfigurator.setRightButtons(close);
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext)); // the colours of the perspective that displays the screen
				try (com.on.ebx.catalog.ebx.FieldAccess.Scope scope = com.on.ebx.catalog.ebx.FieldAccess.open(pPaneContext.getSession()))
				{
					SourceWizardUserService.this.write(pWriter);
				}
			}
		});
	}

	// ------------------------------------------------------------------ the posted form

	static SourceWizard.Draft read(final UserServiceEventContext pContext)
	{
		final SourceWizard.Draft d = new SourceWizard.Draft();
		d.olFile = "1".equals(MarketplaceUserService.param(pContext, "ftswOlFile"));
		d.noConnection = d.olFile || "1".equals(MarketplaceUserService.param(pContext, "ftswNoConnection"));
		d.connector = d.noConnection ? "" : MarketplaceUserService.param(pContext, "ftswConnector");
		d.id = MarketplaceUserService.param(pContext, "ftswId").toUpperCase(Locale.ENGLISH);
		d.label = MarketplaceUserService.param(pContext, "ftswLabel");
		d.description = MarketplaceUserService.param(pContext, "ftswDescription");
		d.platform = MarketplaceUserService.param(pContext, "ftswPlatform");
		final String environment = MarketplaceUserService.param(pContext, "ftswEnvironment");
		d.environment = environment.isEmpty() ? "PROD" : environment;
		d.owner = MarketplaceUserService.param(pContext, "ftswOwner");
		d.schemaFilter = MarketplaceUserService.param(pContext, "ftswSchemaFilter");
		d.lineageNamespace = MarketplaceUserService.param(pContext, "ftswNamespace");
		d.grantSql = MarketplaceUserService.param(pContext, "ftswGrant");
		d.revokeSql = MarketplaceUserService.param(pContext, "ftswRevoke");
		return d;
	}

	void create(final UserServiceEventContext pContext)
	{
		this.draft = SourceWizardUserService.read(pContext);
		this.failure = null;
		this.forcedStep = 0;
		this.problems = SourceWizard.problems(this.draft, this.reference());
		if (!this.problems.isEmpty()) return;
		final SourceWizard.Result result = SourceWizard.create(this.dataset, pContext.getSession(), this.draft);
		if (result.source == null)
		{
			this.failure = result.error;
			return;
		}
		this.created = result.source;
	}

	SourceWizard.Reference reference()
	{
		final SourceWizard.Reference ref = new SourceWizard.Reference();
		// an id is unique in the whole table, hidden rows included
		ref.sourceIds = ProductWizard.keys(this.dataset, CatalogPaths.SOURCE);
		ref.people = ProductWizard.keys(this.dataset, CatalogPaths.PERSON, this.session);
		for (final SourceWizard.Connection c : SourceWizard.connections(this.dataset, this.session)) ref.connectors.add(c.id);
		return ref;
	}

	// ------------------------------------------------------------------ the page

	void write(final UserServicePaneWriter pWriter)
	{
		FacetedPage.stylesheets(pWriter);
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/product-wizard.css")).add("?v=2\"/>");
		pWriter.add("<link rel=\"stylesheet\" href=\"").add(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/source-wizard.css")).add("?v=3\"/>");
		if (this.created != null)
		{
			pWriter.add(SourceWizardPage.created(this.done()));
		}
		else
		{
			pWriter.add(SourceWizardPage.render(this.model()));
		}
		// the storage helper first: the link rewriting uses it (ftdcStore), and a page script that fails stops the ones after it
		pWriter.addJS_cr(BrowserStorage.open(this.session));
		pWriter.addJS_cr(FormHtml.perspectiveLinks(BrowserStorage.userId(this.session)));
		pWriter.addJS_cr(SourceWizardUserService.wizardScript());
	}

	/** The wizard itself, on the Source table of this dataset (what "Add another source" opens). */
	String wizardURI()
	{
		return MarketplaceUserService.appendQuery(FormHtml.tableURI(this.dataset, CatalogPaths.SOURCE), "service=" + SourceWizardServiceDeclaration.SERVICE_NAME + "&serviceMode=TABLE_VIEW");
	}

	SourceWizardPage.Model model()
	{
		final SourceWizardPage.Model model = new SourceWizardPage.Model();
		model.locale = this.locale;
		model.user = BrowserStorage.userId(this.session);
		model.step = this.forcedStep;
		model.draft = this.draft;
		model.problems = this.problems;
		model.failure = this.failure;
		model.explorerURI = this.explorerURI;
		// EBX's own "+" of the table view; the page script moves it into the current perspective
		model.standardURI = MarketplaceUserService.appendQuery(FormHtml.tableURI(this.dataset, CatalogPaths.SOURCE), "service=@creation");
		model.sourceIds.addAll(ProductWizard.keys(this.dataset, CatalogPaths.SOURCE));
		final Adaptation connectors = CatalogFlows.connectorsDataset(this.dataset.getHome().getRepository());
		model.connectorsAvailable = connectors != null;
		model.connections = SourceWizard.connections(this.dataset, this.session);
		java.util.Collections.sort(model.connections, new java.util.Comparator<SourceWizard.Connection>()
		{
			@Override
			public int compare(final SourceWizard.Connection a, final SourceWizard.Connection b)
			{
				// the connections that can be scanned and are not catalogued yet first, then by name
				final int ra = (SourceWizard.scannable(a.type) ? 0 : 2) + (a.sources.isEmpty() ? 0 : 1);
				final int rb = (SourceWizard.scannable(b.type) ? 0 : 2) + (b.sources.isEmpty() ? 0 : 1);
				if (ra != rb) return ra - rb;
				return (a.label.isEmpty() ? a.id : a.label).compareToIgnoreCase(b.label.isEmpty() ? b.id : b.label);
			}
		});
		if (connectors != null)
		{
			// the Connectors module's own catalog of connections, where a missing one is created (it opens in another tab)
			model.connectionCatalogURI = MarketplaceUserService.appendQuery(FormHtml.tableURI(connectors, com.on.ebx.catalog.ebx.ConnectorsContract.Connector.TABLE),
				"service=ConnectorCatalog&serviceMode=TABLE_VIEW");
		}
		for (final Adaptation p : FormHtml.rows(ExplorerReads.of(this.dataset.getTable(CatalogPaths.PERSON), this.session)))
		{
			if (Boolean.FALSE.equals(FormHtml.value(p, CatalogPaths.Person.ACTIVE))) continue;
			model.people.add(new ProductWizardPage.Option(p.getOccurrencePrimaryKey().format(), FormHtml.text(p, CatalogPaths.Person.DISPLAY_NAME), ""));
		}
		ProductWizardUserService.sort(model.people);
		return model;
	}

	SourceWizardPage.Done done()
	{
		final SourceWizardPage.Done done = new SourceWizardPage.Done();
		done.locale = this.locale;
		done.user = BrowserStorage.userId(this.session);
		done.id = FormHtml.text(this.created, CatalogPaths.Source.ID);
		done.label = FormHtml.text(this.created, CatalogPaths.Source.LABEL);
		done.noConnection = this.draft.noConnection;
		done.olFile = this.draft.olFile;
		done.namespace = FormHtml.text(this.created, CatalogPaths.Source.LINEAGE_NAMESPACE);
		done.importURI = com.on.ebx.catalog.core.ContextPaths.catalog() + "rest/v1/openlineage";
		done.recordURI = FormHtml.recordURI(this.created);
		done.explorerURI = this.explorerURI;
		done.againURI = this.wizardURI();
		// the flows as the source trigger left them, read under the user's session
		final List<Adaptation> flows = SourcePanes.flows(this.dataset.getHome().getRepository(), this.created, this.session);
		for (final Adaptation flow : flows) done.flows.add(FormHtml.text(flow, SourcePanes.M_LABEL));
		SourceWizardUserService.order(done.flows);
		done.flowProblem = CatalogFlows.problem(done.id, this.locale);
		final Adaptation scan = SourcePanes.scanFlow(flows, done.id);
		if (scan != null && !SourcePanes.runURI(scan).isEmpty()
			&& SourcePanes.mayRun(com.on.ebx.catalog.ebx.FieldAccess.of(this.session), this.dataset.getHome().getRepository(), scan))
		{
			done.scanURI = SourcePanes.runURI(scan);
		}
		return done;
	}

	/** The flows in the order they are run: scan, profile, sample, then the others ("Catalog scan: ID" and so on), by name within a kind. */
	static void order(final List<String> pLabels)
	{
		final String[] kinds = { "Catalog scan", "Catalog profile", "Catalog sample", "Catalog usage", "Catalog lineage", "Catalog jobs", "Catalog access grant", "Catalog access revoke" };
		java.util.Collections.sort(pLabels, new java.util.Comparator<String>()
		{
			int rank(final String pLabel)
			{
				for (int i = 0; i < kinds.length; i++) if (pLabel.startsWith(kinds[i] + ":") || pLabel.startsWith(kinds[i] + " ")) return i;
				return kinds.length;
			}

			@Override
			public int compare(final String a, final String b)
			{
				final int ra = this.rank(a), rb = this.rank(b);
				return ra != rb ? ra - rb : a.compareTo(b);
			}
		});
	}

	/** The wizard's script, after the storage helper it uses ({@code ftdcStore}, keyed by the page's {@code data-user}). */
	static String script()
	{
		return BrowserStorage.script() + "\n" + SourceWizardUserService.wizardScript();
	}

	private static String wizardScript()
	{
		try (java.io.InputStream in = SourceWizardUserService.class.getResourceAsStream("source-wizard.js"))
		{
			if (in == null) throw new IllegalStateException("Missing source wizard script");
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
		// SourceWizard.problems checks the posted form
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}
}
