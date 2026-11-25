package com.on.ebx.catalog.ebx.trigger;
import com.on.ebx.catalog.ebx.BulkGovernance;
import com.on.ebx.catalog.ebx.PolicyRegistry;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.*;
import com.orchestranetworks.service.OperationException;
/** Restricts only policy-binding edits; ordinary tag creation/maintenance remains unchanged. */
public final class TagPolicyBindingTrigger extends TableTrigger {
 private static final Path BINDINGS=Path.parse("./policyBindings");
 public void setup(TriggerSetupContext c){}
 public String getEnabled(){return "true";}public void setEnabled(String ignored){}
 private void validate(TableTriggerExecutionContext c,Object before,Object after)throws OperationException{
  try{BulkGovernance.requireAdmin(c.getSession());PolicyRegistry.validateBindingChange(c.getTable().getContainerAdaptation(),before==null?null:before.toString(),after==null?null:after.toString());}
  catch(RuntimeException invalid){throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.policyBinding.change"));}
 }
 public void handleBeforeCreate(BeforeCreateOccurrenceContext c)throws OperationException{Object value=c.getOccurrenceContextForUpdate().getValue(BINDINGS);if(value!=null&&!value.toString().trim().isEmpty())validate(c,null,value);}
 public void handleBeforeModify(BeforeModifyOccurrenceContext c)throws OperationException{ValueChange change=c.getChanges().getChange(BINDINGS);if(change!=null)validate(c,change.getValueBefore(),change.getValueAfter());}
 public void handleBeforeDelete(BeforeDeleteOccurrenceContext c)throws OperationException{
  Object value=c.getOccurrenceContextForUpdate().getValue(BINDINGS);
  if(value!=null&&!value.toString().trim().isEmpty())try{BulkGovernance.requireAdmin(c.getSession());}catch(RuntimeException denied){throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.policyBinding.delete"));}
 }
}
