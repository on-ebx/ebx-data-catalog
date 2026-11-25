package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.*;

/** Read-only landing page, distinct from the marketplace. */
public final class CatalogHomeServiceDeclaration implements UserServiceDeclaration.OnTableView {
 public static final String SERVICE_NAME="CatalogHome";
 public static final ServiceKey SERVICE_KEY=ServiceKey.forName(SERVICE_NAME);
 public ServiceKey getServiceKey(){return SERVICE_KEY;}
 public UserService<TableViewEntitySelection> createUserService(){return new CatalogHomeUserService();}
 public void declareWebComponent(WebComponentDeclarationContext c){c.setAvailableAsPerspectiveAction(true);c.setAvailableAsToolbarAction(true);}
 public void defineActivation(ActivationContextOnTableView c){c.includeSchemaNodesMatching(CatalogPaths.ASSET);c.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule(SERVICE_NAME));}
 public void defineProperties(UserServicePropertiesDefinitionContext c){c.setGroup(com.on.ebx.catalog.ebx.CatalogModuleRegistration.SERVICE_GROUP);c.setLabel(Messages.getInfo(CatalogHomeServiceDeclaration.class,"home.label"));c.setDescription(Messages.getInfo(CatalogHomeServiceDeclaration.class,"home.description"));}
}
