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
 * The guided creation of a data product (five steps, see {@link ProductWizardUserService}): what "New data product"
 * opens in the product explorer. Registered on the DataProduct table, so it is also an action of its toolbar and can
 * be a perspective action; EBX's own creation form stays available, from the wizard and from the table view.
 */
public final class ProductWizardServiceDeclaration implements UserServiceDeclaration.OnTableView
{
	public static final String SERVICE_NAME = "ProductWizard";
	public static final ServiceKey SERVICE_KEY = ServiceKey.forName(SERVICE_NAME);

	@Override
	public UserService<TableViewEntitySelection> createUserService()
	{
		return new ProductWizardUserService();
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
		pContext.includeSchemaNodesMatching(CatalogPaths.DATA_PRODUCT);
	}

	@Override
	public void defineProperties(final UserServicePropertiesDefinitionContext pContext)
	{
		pContext.setGroup(com.on.ebx.catalog.ebx.CatalogModuleRegistration.SERVICE_GROUP);
		pContext.setLabel(Messages.getInfo(ProductWizardServiceDeclaration.class, "wizard.label"));
		pContext.setDescription(Messages.getInfo(ProductWizardServiceDeclaration.class, "wizard.description"));
	}

	@Override
	public ServiceKey getServiceKey()
	{
		return SERVICE_KEY;
	}
}
