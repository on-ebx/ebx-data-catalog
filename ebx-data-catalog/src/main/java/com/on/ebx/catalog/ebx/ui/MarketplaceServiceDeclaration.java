package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.ActivationContextOnTableView;
import com.orchestranetworks.userservice.declaration.UserServiceDeclaration;
import com.orchestranetworks.userservice.declaration.UserServicePropertiesDefinitionContext;
import com.orchestranetworks.userservice.declaration.WebComponentDeclarationContext;

/**
 * The data marketplace: a searchable, filterable storefront of data products and assets, with a
 * "Request access" action on every card. Registered by the data model
 * ({@link com.on.ebx.catalog.ebx.CatalogSchemaExtensions}) on the Asset and DataProduct tables,
 * also available as a perspective action.
 */
public final class MarketplaceServiceDeclaration implements UserServiceDeclaration.OnTableView
{
	public static final String SERVICE_NAME = "DataMarketplace";
	public static final ServiceKey SERVICE_KEY = ServiceKey.forName(SERVICE_NAME);

	@Override
	public UserService<TableViewEntitySelection> createUserService()
	{
		return new MarketplaceUserService();
	}

	@Override
	public void declareWebComponent(final WebComponentDeclarationContext pContext)
	{
		pContext.setAvailableAsToolbarAction(true);
		pContext.setAvailableAsPerspectiveAction(true);
	}

	@Override
	public void defineActivation(final ActivationContextOnTableView pContext)
	{
		// audit D-09: neither shown to nor runnable by a session without the right (CatalogRights)
		pContext.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule(SERVICE_NAME));
		pContext.includeSchemaNodesMatching(CatalogPaths.ASSET, CatalogPaths.DATA_PRODUCT);
	}

	@Override
	public void defineProperties(final UserServicePropertiesDefinitionContext pContext)
	{
		pContext.setGroup(com.on.ebx.catalog.ebx.CatalogModuleRegistration.SERVICE_GROUP);
		pContext.setLabel(Messages.getInfo(MarketplaceServiceDeclaration.class, "marketplace.label"));
		pContext.setDescription(Messages.getInfo(MarketplaceServiceDeclaration.class, "marketplace.description"));
	}

	@Override
	public ServiceKey getServiceKey()
	{
		return SERVICE_KEY;
	}
}
