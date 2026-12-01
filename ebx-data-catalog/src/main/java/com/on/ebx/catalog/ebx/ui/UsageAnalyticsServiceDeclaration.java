package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.*;

/** 2026-11-26: usage analytics of the catalog, as a perspective action (read-only). */
public final class UsageAnalyticsServiceDeclaration implements UserServiceDeclaration.OnTableView {
 public static final String SERVICE_NAME="CatalogUsage";
 public static final ServiceKey SERVICE_KEY=ServiceKey.forName(SERVICE_NAME);
 public ServiceKey getServiceKey(){return SERVICE_KEY;}
 public UserService<TableViewEntitySelection> createUserService(){return new UsageAnalyticsUserService();}
 public void declareWebComponent(WebComponentDeclarationContext c){c.setAvailableAsPerspectiveAction(true);c.setAvailableAsToolbarAction(true);}
 public void defineActivation(ActivationContextOnTableView c){c.includeSchemaNodesMatching(CatalogPaths.ASSET);c.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule("CatalogUsage"));}
 public void defineProperties(UserServicePropertiesDefinitionContext c){c.setLabel(Messages.getInfo(UsageAnalyticsServiceDeclaration.class, "service.usage.label"));c.setDescription(Messages.getInfo(UsageAnalyticsServiceDeclaration.class, "service.usage.description"));}
}
