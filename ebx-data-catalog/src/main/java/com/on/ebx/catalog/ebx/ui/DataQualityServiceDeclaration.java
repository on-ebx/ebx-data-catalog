package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.ActivationContextOnTableView;
import com.orchestranetworks.userservice.declaration.UserServiceDeclaration;
import com.orchestranetworks.userservice.declaration.UserServicePropertiesDefinitionContext;
import com.orchestranetworks.userservice.declaration.WebComponentDeclarationContext;

/** Data quality (2026-11-25): Actions → Data quality on assets, columns, rule templates and rules. */
public final class DataQualityServiceDeclaration implements UserServiceDeclaration.OnTableView
{
	@Override
	public ServiceKey getServiceKey()
	{
		return ServiceKey.forName("DataQuality");
	}

	@Override
	public UserService<TableViewEntitySelection> createUserService()
	{
		return new DataQualityUserService();
	}

	@Override
	public void declareWebComponent(final WebComponentDeclarationContext pContext)
	{
		pContext.setAvailableAsToolbarAction(true);
	}

	@Override
	public void defineActivation(final ActivationContextOnTableView pContext)
	{
		pContext.includeSchemaNodesMatching(CatalogPaths.ASSET, CatalogPaths.COLUMN, CatalogPaths.DQ_RULE_TEMPLATE, CatalogPaths.DQ_RULE_OCCURRENCE, CatalogPaths.DQ_SCORECARD, CatalogPaths.ALERT);
		pContext.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule("DataQuality"));
	}

	@Override
	public void defineProperties(final UserServicePropertiesDefinitionContext pContext)
	{
		pContext.setLabel(Messages.getInfo(DataQualityServiceDeclaration.class, "service.dataQuality.label"));
		pContext.setDescription(Messages.getInfo(DataQualityServiceDeclaration.class, "service.dataQuality.description"));
	}
}
