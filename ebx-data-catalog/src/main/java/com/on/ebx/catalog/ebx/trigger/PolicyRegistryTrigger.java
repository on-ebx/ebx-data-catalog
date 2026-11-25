package com.on.ebx.catalog.ebx.trigger;
import com.on.ebx.catalog.ebx.BulkGovernance;
import com.orchestranetworks.schema.trigger.*;
import com.orchestranetworks.service.*;
/** Native UI/API writes are restricted as well as bulk binding operations. No configurable bypass. */
public final class PolicyRegistryTrigger extends TableTrigger {
 public void setup(TriggerSetupContext c){}
 public String getEnabled(){return "true";}public void setEnabled(String ignored){}
 private void admin(Session session)throws OperationException{try{BulkGovernance.requireAdmin(session);}catch(RuntimeException denied){throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.policy.admin"));}}
 public void handleBeforeCreate(BeforeCreateOccurrenceContext c)throws OperationException{admin(c.getSession());}
 public void handleBeforeModify(BeforeModifyOccurrenceContext c)throws OperationException{admin(c.getSession());}
 public void handleBeforeDelete(BeforeDeleteOccurrenceContext c)throws OperationException{admin(c.getSession());}
}
