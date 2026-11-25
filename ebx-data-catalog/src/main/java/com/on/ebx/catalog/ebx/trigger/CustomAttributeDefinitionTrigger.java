package com.on.ebx.catalog.ebx.trigger;
import com.on.ebx.catalog.ebx.*;
import com.orchestranetworks.schema.trigger.*;
import com.orchestranetworks.service.*;
public final class CustomAttributeDefinitionTrigger extends TableTrigger {
 public void setup(TriggerSetupContext c){}public String getEnabled(){return "true";}public void setEnabled(String ignored){}
 private void check(Session session,com.orchestranetworks.instance.ValueContext values)throws OperationException{
  try{BulkGovernance.requireAdmin(session);CustomAttributeRegistry.definitionValues(values);}catch(Exception invalid){throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.customAttribute.definition"));}
 }
 public void handleBeforeCreate(BeforeCreateOccurrenceContext c)throws OperationException{check(c.getSession(),c.getOccurrenceContextForUpdate());}
 public void handleBeforeModify(BeforeModifyOccurrenceContext c)throws OperationException{check(c.getSession(),c.getOccurrenceContextForUpdate());}
 public void handleBeforeDelete(BeforeDeleteOccurrenceContext c)throws OperationException{try{BulkGovernance.requireAdmin(c.getSession());}catch(RuntimeException denied){throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.customAttribute.delete"));}}
}
