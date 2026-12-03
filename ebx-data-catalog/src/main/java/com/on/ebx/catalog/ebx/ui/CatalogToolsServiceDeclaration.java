package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.ActivationContextOnTableView;
import com.orchestranetworks.userservice.declaration.UserServiceDeclaration;
import com.orchestranetworks.userservice.declaration.UserServicePropertiesDefinitionContext;
import com.orchestranetworks.userservice.declaration.WebComponentDeclarationContext;

/** 2026-11-26: Actions → Catalog tools — inferred lineage on assets and lineage edges, policies as SQL on sources. */
public final class CatalogToolsServiceDeclaration implements UserServiceDeclaration.OnTableView
{
	@Override
	public ServiceKey getServiceKey()
	{
		return ServiceKey.forName("CatalogTools");
	}

	@Override
	public UserService<TableViewEntitySelection> createUserService()
	{
		return new CatalogToolsUserService();
	}

	@Override
	public void declareWebComponent(final WebComponentDeclarationContext pContext)
	{
		pContext.setAvailableAsToolbarAction(true);
	}

	@Override
	public void defineActivation(final ActivationContextOnTableView pContext)
	{
		pContext.includeSchemaNodesMatching(CatalogPaths.ASSET, CatalogPaths.LINEAGE_EDGE, CatalogPaths.SOURCE, CatalogPaths.METADATA_PUSH, CatalogPaths.STRUCTURE_CHANGE);
		pContext.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule("CatalogTools"));
	}

	@Override
	public void defineProperties(final UserServicePropertiesDefinitionContext pContext)
	{
		pContext.setLabel(Messages.getInfo(CatalogToolsServiceDeclaration.class, "service.tools.label"));
		pContext.setDescription(Messages.getInfo(CatalogToolsServiceDeclaration.class, "service.tools.description"));
	}
}
