package com.on.ebx.catalog.ebx;

import jakarta.servlet.annotation.WebListener;

import com.orchestranetworks.module.ModuleContextOnRepositoryStartup;
import com.orchestranetworks.module.ModuleRegistrationListener;
import com.orchestranetworks.module.ModuleServiceRegistrationContext;
import com.orchestranetworks.service.OperationException;

/**
 * Registration of the ebx-data-catalog module: the DataCatalog dataspace and dataset are created
 * and seeded at repository startup. Services that live on the catalog's own tables are registered
 * by the data model itself ({@link CatalogSchemaExtensions}) so that they reload with the model;
 * only services offered outside the catalog dataset belong here (none yet; the promotion provider is an MBean,
 * {@link PromotionProvider}, registered at startup and unregistered at the stop). The background threads the
 * startup creates are stopped when the repository shuts down and when the module is unregistered.
 */
@WebListener
public final class CatalogModuleRegistration extends ModuleRegistrationListener
{
	/** The Actions submenu that holds this module's services. */
	public static final com.orchestranetworks.service.ServiceGroupKey SERVICE_GROUP = com.orchestranetworks.service.ServiceGroupKey.forServiceGroupInModule("ebx-data-catalog", "Catalog");

	/**
	 * The REST API, through the documented registration of the EBX REST Toolkit (audit D3-16): it replaces the servlet of {@code web.xml}
	 * that named an internal class. The application maps itself on its {@code @ApplicationPath} ({@code /rest}), so the routes stay
	 * {@code /ebx-data-catalog/rest/v1/...} and {@code /ebx-data-catalog/rest/mcp}.
	 */
	@Override
	public void handleContextInitialized(final com.orchestranetworks.module.ModuleInitializedContext pContext)
	{
		super.handleContextInitialized(pContext);
		pContext.registerRESTApplication(com.on.ebx.catalog.rest.CatalogRestApplication.class);
	}

	@Override
	public void handleRepositoryStartup(final ModuleContextOnRepositoryStartup pContext) throws OperationException
	{
		super.handleRepositoryStartup(pContext);
		// Every start-up line goes to the kernel log, like the rest of the module. The category the startup context hands a module
		// (log.wbp.<module>.main) is set to FATAL by the standard ebx.properties: its lines, the warnings of a failed start-up pass
		// included, were written nowhere.
		final com.orchestranetworks.service.LoggingCategory log = com.orchestranetworks.service.LoggingCategory.getKernel();
		// the anonymous approval page and the waiting step of the access requests act with this session
		Stewardship.install(pContext.createSystemUserSession("data-catalog-approvals"));
		CatalogInstaller.install(pContext.getRepository(), pContext.createSystemUserSession("data-catalog"), pContext.getModuleName(),
			log);
		// the DataMarketplace perspective, from the definition packaged with the module, when no perspective of that key exists
		PerspectiveInstaller.install(pContext.getRepository(), pContext.createSystemUserSession("data-catalog-perspective"), log);
		// audit D-18: say once whether the installed ebx-connectors has every table and field the catalog uses
		ConnectorsContract.check(pContext.getRepository(), log);
		// audit D-18 (wave 11): say whether ebx-connectors offers a compatible contract (said again when that changes: it may start later)
		ConnectorsContractClient.observe(log);
		// the promotion between environments: ebx-connectors' export and import screens ask the catalog for its configuration
		// (MBean com.on.ebx.promotion:type=Provider,module=ebx-data-catalog; -Debx.catalog.promotion=false registers nothing)
		PromotionProvider.register(log);
		// audit D3-12: say when the cookie-only tolerance of POST /openlineage is open
		com.on.ebx.catalog.rest.CsrfGuard.logStartup(log);
		// audit D3-13: say whether env: / file: secret references are allowed
		SecretReferences.logStartup(log);
		// audit D-09: say once who may use the module (a fresh upgrade from v1.1.0 leaves non-administrators without access)
		CatalogRights.logStartup(pContext.getRepository(), log);
		// wave 10: the background tasks are recorded in the catalog; those the previous run left waiting or running read INTERRUPTED
		CatalogJobs.install(BackgroundTasks.of(pContext.getRepository(), pContext.createSystemUserSession("data-catalog-jobs")), log);
		LlmTagging.install(pContext.getRepository(), pContext.createSystemUserSession("data-catalog-llm-tagging"), log);
		// the review of the tag suggestions already pending, once the workflow engine is up (lot 14)
		TagReviews.install(pContext.getRepository(), pContext.createSystemUserSession("data-catalog-tag-reviews"));
		// the purge of old history, off unless an age is set by JVM property (Retention)
		Retention.install(pContext.getRepository(), pContext.createSystemUserSession("data-catalog-retention"));
	}

	@Override
	public void handleServiceRegistration(final ModuleServiceRegistrationContext pContext)
	{
		super.handleServiceRegistration(pContext);
		// one submenu per module in the Actions menus, registered before the services that use it
		final com.onwbp.base.text.UserMessageString groupLabel = new com.onwbp.base.text.UserMessageString();
		groupLabel.setString(java.util.Locale.FRENCH, "Catalogue de données");
		groupLabel.setStringForDefault("Data catalog");
		final com.onwbp.base.text.UserMessageString groupDescription = new com.onwbp.base.text.UserMessageString();
		groupDescription.setString(java.util.Locale.FRENCH, "Explorateurs, glossaire, data products et revues du catalogue.");
		groupDescription.setStringForDefault("Explorers, glossary, data products and catalog reviews.");
		pContext.registerServiceGroup(SERVICE_GROUP, groupLabel, groupDescription);
	}

	@Override
	public void handleRepositoryShutdown()
	{
		CatalogModuleRegistration.stopBackgroundWork();
		super.handleRepositoryShutdown();
	}

	@Override
	public void destroyBeforeUnregisterModule()
	{
		CatalogModuleRegistration.stopBackgroundWork();
		super.destroyBeforeUnregisterModule();
	}

	/** How long a stop waits for a running task: a language-model call does not react to the interruption and may outlast it. */
	static final long STOP_WAIT_MS = 5000L;

	/**
	 * Stops the module's threads and lets go of the sessions it kept, so that nothing of a stopped web
	 * application keeps running or holds its class loader. Safe to call twice (both hooks do).
	 */
	static void stopBackgroundWork()
	{
		// a registration left behind would pin this module's class loader once it is stopped
		PromotionProvider.unregister();
		try
		{
			// nothing recorded during the stop: a task still running reads INTERRUPTED at the next start
			CatalogJobs.shutdown();
		}
		catch (final LinkageError ex)
		{
			// never loaded in this run (the startup failed before it): nothing was recorded
		}
		final boolean reviews = TagReviews.shutdown(CatalogModuleRegistration.STOP_WAIT_MS);
		final boolean tagging = LlmTagging.shutdown(CatalogModuleRegistration.STOP_WAIT_MS);
		final boolean retention = Retention.shutdown(CatalogModuleRegistration.STOP_WAIT_MS);
		Stewardship.install(null);
		if (!reviews || !tagging || !retention)
		{
			try
			{
				com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] a background task was still running " + CatalogModuleRegistration.STOP_WAIT_MS
					+ " ms after the stop (" + (reviews ? "" : "tag reviews ") + (tagging ? "" : "language-model tagging ") + (retention ? "" : "retention") + "): its thread ends with the call in progress");
			}
			catch (final RuntimeException ignored)
			{
				// the log itself is shutting down
			}
		}
	}
}
