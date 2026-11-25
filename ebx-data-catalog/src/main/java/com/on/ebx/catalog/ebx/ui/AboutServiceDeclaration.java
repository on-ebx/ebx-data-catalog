package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.ActivationContextOnTableView;
import com.orchestranetworks.userservice.declaration.UserServiceDeclaration;
import com.orchestranetworks.userservice.declaration.UserServicePropertiesDefinitionContext;
import com.orchestranetworks.userservice.declaration.WebComponentDeclarationContext;

/** "About": the version of the module and the way to its documentation. Registered on the Asset table like the Home, also a perspective action. */
public final class AboutServiceDeclaration implements UserServiceDeclaration.OnTableView
{
	public static final String SERVICE_NAME = "About";
	public static final ServiceKey SERVICE_KEY = ServiceKey.forName(SERVICE_NAME);

	@Override
	public UserService<TableViewEntitySelection> createUserService()
	{
		return new AboutUserService();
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
		// audit D-09: everyone who may use the catalog (CONSUME) sees it, nobody else
		pContext.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule(SERVICE_NAME));
		pContext.includeSchemaNodesMatching(CatalogPaths.ASSET);
	}

	@Override
	public void defineProperties(final UserServicePropertiesDefinitionContext pContext)
	{
		pContext.setGroup(com.on.ebx.catalog.ebx.CatalogModuleRegistration.SERVICE_GROUP);
		pContext.setLabel(Messages.getInfo(AboutServiceDeclaration.class, "about.label"));
		pContext.setDescription(Messages.getInfo(AboutServiceDeclaration.class, "about.description"));
	}

	@Override
	public ServiceKey getServiceKey()
	{
		return SERVICE_KEY;
	}
}
