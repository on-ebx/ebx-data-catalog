package com.on.ebx.catalog.ebx.trigger;
import com.on.ebx.catalog.ebx.*;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.*;
import com.orchestranetworks.service.*;
public final class CustomAttributeValueTrigger extends TableTrigger {
 private static final Path ATTRIBUTES=Path.parse("./customAttributes");
 public void setup(TriggerSetupContext c){}public String getEnabled(){return "true";}public void setEnabled(String ignored){}
 private static void validate(TableTriggerExecutionContext c,Object before,Object after)throws OperationException{
  try{BulkGovernance.requireAdmin(c.getSession());CustomAttributeRegistry.validateNative(c.getTable().getContainerAdaptation(),c.getTable().getTablePath().getLastStep().format(),before,after);}
  catch(Exception invalid){throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.customAttribute.value"));}
 }
 public static void beforeCreate(BeforeCreateOccurrenceContext c)throws OperationException{Object v=c.getOccurrenceContextForUpdate().getValue(ATTRIBUTES);if(v!=null&&!v.toString().trim().isEmpty())validate(c,null,v);}
 public static void beforeModify(BeforeModifyOccurrenceContext c)throws OperationException{ValueChange change=c.getChanges().getChange(ATTRIBUTES);if(change!=null)validate(c,change.getValueBefore(),change.getValueAfter());}
 // audit D-07: an Asset or a LineageEdge created without its natural key gets it here
 public void handleBeforeCreate(BeforeCreateOccurrenceContext c)throws OperationException{KeyDefaults.fill(c);beforeCreate(c);}
 public void handleBeforeModify(BeforeModifyOccurrenceContext c)throws OperationException{beforeModify(c);}
 // audit D2-03: an edit of a field of an asset the trust score reads recomputes the stored score (the table is shared with LineageEdge: Asset only)
 public void handleAfterModify(AfterModifyOccurrenceContext c)throws OperationException{
  if(!com.on.ebx.catalog.core.CatalogPaths.ASSET.equals(c.getTable().getTablePath()))return;
  final com.onwbp.adaptation.Adaptation asset=c.getAdaptationOccurrence();
  final java.util.List<Path> changed=TrustScoreStore.changedAssetFields(c.getChanges());
  if(changed.isEmpty())return;
  ModuleWrites.privileged(c.getProcedureContext(),()->TrustScoreStore.assetChanged(c.getProcedureContext(),asset.getContainer(),asset,changed));
 }
 // audit D-09 (tables): a steward modifies some fields of an asset, only ADMINISTER deletes one (same answer for a lineage edge)
 public void handleBeforeDelete(BeforeDeleteOccurrenceContext c)throws OperationException{CatalogTableRights.refuseDelete(c.getSession(),c.getTable().getTablePath());}
}
