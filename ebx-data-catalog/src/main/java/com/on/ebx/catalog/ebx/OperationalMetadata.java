package com.on.ebx.catalog.ebx;
import java.util.Date;
/** Event-time ordering: a late START must not erase a terminal load outcome. */
public final class OperationalMetadata {
 private OperationalMetadata(){}
 public static boolean replace(Date oldTime,String oldStatus,Date time,String status){
  if(time==null)return false;
  if(oldTime==null||time.after(oldTime))return true;
  if(time.before(oldTime))return false;
  boolean oldTerminal=terminal(oldStatus),newTerminal=terminal(status);
  return !oldTerminal||newTerminal&&status.equals(oldStatus);
 }
 public static boolean terminal(String status){return "COMPLETE".equals(status)||"FAIL".equals(status)||"ABORT".equals(status);}
}
