package com.on.ebx.catalog.ebx;

import com.on.ebx.catalog.ebx.ui.AssetExplorerServiceDeclaration;
import com.on.ebx.catalog.ebx.ui.ProductExplorerServiceDeclaration;
import com.on.ebx.catalog.ebx.ui.MarketplaceServiceDeclaration;
import com.on.ebx.catalog.ebx.ui.SourceExplorerServiceDeclaration;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaExtensions;
import com.orchestranetworks.schema.SchemaExtensionsContext;
import com.orchestranetworks.service.AccessRule;

/**
 * Registered by DataCatalog.xsd ({@code osd:extensions}). Services on the catalog tables are
 * declared here rather than on the module so that an XSD change in development mode picks them up
 * without a Tomcat restart (the Java classes themselves still need one).
 */
public final class CatalogSchemaExtensions implements SchemaExtensions
{
	@Override
	public void defineExtensions(final SchemaExtensionsContext pContext)
	{
		pContext.registerUserService(new MarketplaceServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.CatalogFindServiceDeclaration(false));
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.CatalogFindServiceDeclaration(true));
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.CatalogHomeServiceDeclaration());
		pContext.registerUserService(new AssetExplorerServiceDeclaration());
		pContext.registerUserService(new SourceExplorerServiceDeclaration());
		pContext.registerUserService(new ProductExplorerServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.ProductWizardServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.SourceWizardServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.GlossaryServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.GlossaryEditServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.TagReviewServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.GlossaryReviewServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.BulkGovernanceServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.FavoritesServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.AboutServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.DataQualityServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.CatalogToolsServiceDeclaration());
		pContext.registerUserService(new com.on.ebx.catalog.ebx.ui.UsageAnalyticsServiceDeclaration());
		// audit D-09 (tables): every table of the dataset follows the rights of the catalog (CatalogTableRights): hidden without a
		// right, read only below the right the table asks, creation closed field by field, the scan fields of Asset, Column and
		// Alert written by ADMINISTER only. The rules the module already had on a table apply on top (EBX keeps one rule per table):
		final java.util.Map<Path, AccessRule> extras = new java.util.LinkedHashMap<Path, AccessRule>();
		// lot 24: the shipped process workflow rows are read-only; they are duplicated, not edited
		extras.put(com.on.ebx.catalog.core.CatalogPaths.PROCESS_WORKFLOW, new ProcessWorkflowAccessRule());
		// favorites: each user sees their own, nobody edits them by hand
		extras.put(com.on.ebx.catalog.core.CatalogPaths.FAVORITE, new FavoriteAccessRule());
		// audit D-11: an access alert describes a request, only its decider and the governance team read it
		extras.put(com.on.ebx.catalog.core.CatalogPaths.ALERT, new AlertAccessRule());
		// wave 10: a background task is its launcher's; nobody edits one by hand
		extras.put(com.on.ebx.catalog.core.CatalogPaths.BACKGROUND_TASK, new BackgroundTaskAccessRule());
		// 2026-12-01: saved searches, dashboard widgets and page views are their owner's (OwnRowsAccessRule): declared by the policy of
		// each table (CatalogTableRights.Policy.rows) and registered with it, so no entry here
		// audit D-09: who may use the catalog is decided by the EBX administrator alone, the settings by ADMINISTER: both are policies
		// of CatalogTableRights (AccessRight: EBX administrator only; TaggingSettings, GovernanceSettings, Policy,
		// CustomAttributeDefinition: ADMINISTER). The rules only restrict: EBX permissions still apply on top.
		CatalogTableRights.register(pContext, extras);
	}
}
