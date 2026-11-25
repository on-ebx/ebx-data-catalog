package com.on.ebx.catalog.ebx.ui;
import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.*;
/** Explicit administrator bulk edits with mandatory preview and approval. */
public final class BulkGovernanceServiceDeclaration implements UserServiceDeclaration.OnTableView {
 public static final String SERVICE_NAME="BulkGovernance";
 public ServiceKey getServiceKey(){return ServiceKey.forName(SERVICE_NAME);}
 public UserService<TableViewEntitySelection> createUserService(){return new BulkGovernanceUserService();}
 public void declareWebComponent(WebComponentDeclarationContext c){c.setAvailableAsToolbarAction(true);}
 public void defineActivation(ActivationContextOnTableView c){
  c.includeSchemaNodesMatching(CatalogPaths.ASSET);c.includeSchemaNodesMatching(CatalogPaths.COLUMN);
  c.includeSchemaNodesMatching(CatalogPaths.LINEAGE_EDGE);c.includeSchemaNodesMatching(CatalogPaths.TAG);
  c.limitRecordSelection(250);
  c.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule(SERVICE_NAME));
 }
 public void defineProperties(UserServicePropertiesDefinitionContext c){
  c.setGroup(com.on.ebx.catalog.ebx.CatalogModuleRegistration.SERVICE_GROUP);
  // wave 10 (D-23 leftover): the label of the Actions menu in the user's language
  c.setLabel(Messages.getInfo(BulkGovernanceServiceDeclaration.class, "bulk.service.label"));
  c.setDescription(Messages.getInfo(BulkGovernanceServiceDeclaration.class, "bulk.service.description"));
 }
}
