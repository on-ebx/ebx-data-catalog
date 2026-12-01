package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.*;

/** dq9: the catalog search page (query language, saved searches) and the personal dashboard, two services of one class. */
public final class CatalogFindServiceDeclaration implements UserServiceDeclaration.OnTableView
{
	public static final String SEARCH = "CatalogSearch";
	public static final String DASHBOARD = "CatalogDashboard";
	private final boolean dashboard;

	public CatalogFindServiceDeclaration(final boolean pDashboard)
	{
		this.dashboard = pDashboard;
	}

	@Override
	public ServiceKey getServiceKey()
	{
		return ServiceKey.forName(this.dashboard ? DASHBOARD : SEARCH);
	}

	@Override
	public UserService<TableViewEntitySelection> createUserService()
	{
		return new CatalogFindUserService(this.dashboard);
	}

	@Override
	public void declareWebComponent(final WebComponentDeclarationContext pContext)
	{
		pContext.setAvailableAsPerspectiveAction(true);
		pContext.setAvailableAsToolbarAction(true);
	}

	@Override
	public void defineActivation(final ActivationContextOnTableView pContext)
	{
		pContext.includeSchemaNodesMatching(CatalogPaths.ASSET);
		pContext.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule(this.dashboard ? DASHBOARD : SEARCH));
	}

	@Override
	public void defineProperties(final UserServicePropertiesDefinitionContext pContext)
	{
		// 2026-12-01: the names of the two services come from the bundles, like the pages themselves
		pContext.setLabel(Messages.getInfo(CatalogFindServiceDeclaration.class, this.dashboard ? "service.dashboard.label" : "service.search.label"));
		pContext.setDescription(Messages.getInfo(CatalogFindServiceDeclaration.class, this.dashboard ? "service.dashboard.description" : "service.search.description"));
	}
}
