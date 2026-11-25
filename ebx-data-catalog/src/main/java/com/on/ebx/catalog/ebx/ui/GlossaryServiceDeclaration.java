package com.on.ebx.catalog.ebx.ui;
import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.*;
public final class GlossaryServiceDeclaration implements UserServiceDeclaration.OnTableView {
 public static final String SERVICE_NAME="BusinessGlossary";
 public ServiceKey getServiceKey(){return ServiceKey.forName(SERVICE_NAME);}
 public UserService<TableViewEntitySelection> createUserService(){return new GlossaryUserService();}
 public void declareWebComponent(WebComponentDeclarationContext c){c.setAvailableAsToolbarAction(true);c.setAvailableAsPerspectiveAction(true);}
 public void defineActivation(ActivationContextOnTableView c){c.includeSchemaNodesMatching(CatalogPaths.GLOSSARY_TERM);c.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule(SERVICE_NAME));}
 public void defineProperties(UserServicePropertiesDefinitionContext c){c.setGroup(com.on.ebx.catalog.ebx.CatalogModuleRegistration.SERVICE_GROUP);c.setLabel(Messages.getInfo(GlossaryServiceDeclaration.class,"glossary.service.label"));}
}
