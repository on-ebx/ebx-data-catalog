package com.on.ebx.catalog.ebx.ui;

import java.util.*;
import java.util.function.Supplier;
import com.onwbp.adaptation.*;
import com.orchestranetworks.schema.*;
import com.orchestranetworks.service.*;

/** Request-local, conservative admission of rows whose complete rendered projection is readable. */
final class MarketplaceAuthorization {
    static final int LIMIT=2000;
    private final Adaptation dataset;
    private final Session session;
    private final SessionPermissions permissions;
    boolean incomplete;
    /** Vocabulary tables read only in part (more than {@link #LIMIT} rows): the page names them (audit D-06), never silently. */
    final List<String> cutTables=new ArrayList<String>();
    MarketplaceAuthorization(Adaptation dataset,Session session) {
        this.dataset=dataset;this.session=session;
        SessionPermissions p=null;try{if(session!=null)p=session.getPermissions();}catch(RuntimeException ignored){}
        permissions=p;
    }
    @SafeVarargs static boolean allows(Supplier<AccessPermission>... checks) {
        try{for(Supplier<AccessPermission> c:checks){AccessPermission p=c.get();if(p==null||p.isHidden())return false;}return true;}
        catch(RuntimeException failure){return false;}
    }
    /** Parsed {@code ./field} paths: readable() runs for every row read, each field parsed once per JVM. */
    private static final Map<String,Path> FIELD_PATHS=new java.util.concurrent.ConcurrentHashMap<String,Path>();
    boolean readable(Adaptation row,String... fields) {
        if(row==null||permissions==null)return false;
        if(!allows(()->permissions.getNodeAccessPermission(row.getSchemaNode(),row)))return false;
        // the screen's field layer for this session, when installed: the same record-level answer, kept for the card's own reads
        com.on.ebx.catalog.ebx.FieldAccess access=com.on.ebx.catalog.ebx.FieldAccess.current();
        if(access!=null&&access.session()!=session)access=null;
        for(String field:fields) {
            SchemaNode node=row.getSchemaNode().getNode(FIELD_PATHS.computeIfAbsent(field,f->Path.parse("./"+f)));
            if(node==null)return false;
            if(access!=null){if(access.hiddenOnRecord(node,row))return false;}
            else if(!allows(()->permissions.getNodeAccessPermission(node,row)))return false;
        }
        return true;
    }
    List<Adaptation> rows(Path path,String... fields) {
        List<Adaptation> out=new ArrayList<Adaptation>();
        try {
            if(dataset==null||permissions==null||!allows(()->permissions.getHomeAccessPermission(dataset.getHome()),
                ()->permissions.getAdaptationAccessPermission(dataset))){incomplete=true;return out;}
            AdaptationTable table=dataset.getTable(path);
            if(table==null||!allows(()->permissions.getNodeAccessPermission(table.getTableNode(),dataset))){incomplete=true;return out;}
            Request request=table.createRequest();request.setSession(session);request.setOrderByPrimaryKey();request.setFetchSize(LIMIT+1);
            RequestResult result=request.execute();
            try{int n=0;Adaptation row;while((row=result.nextAdaptation())!=null){
                if(n++>=LIMIT){incomplete=true;cutTables.add(path.format());break;}
                if(readable(row,fields))out.add(row);
            }}finally{result.close();}
        }catch(RuntimeException failure){out.clear();incomplete=true;}
        return out;
    }
    /** A page of one table: the admitted rows, and the rows the engine counts for the same filter (-1 when it cannot say). */
    static final class Window {
        final List<Adaptation> rows=new ArrayList<Adaptation>();
        long total=-1;
    }
    /**
     * Audit D-06: the first {@code limit} rows of a table for a predicate, in a given order, admitted like {@link #rows}. The
     * engine counts the rows of the predicate; the page is never silently cut: the caller shows how many of how many.
     */
    Window page(Path path,String filter,RequestSortCriteria sort,int limit,String... fields) {
        Window out=new Window();
        try {
            if(dataset==null||permissions==null||!allows(()->permissions.getHomeAccessPermission(dataset.getHome()),
                ()->permissions.getAdaptationAccessPermission(dataset))){incomplete=true;return out;}
            AdaptationTable table=dataset.getTable(path);
            if(table==null||!allows(()->permissions.getNodeAccessPermission(table.getTableNode(),dataset))){incomplete=true;return out;}
            Request request=table.createRequest();request.setSession(session);
            if(filter!=null&&!filter.isEmpty())request.setXPathFilter(filter);
            if(sort!=null)request.setSortCriteria(sort);else request.setOrderByPrimaryKey();
            RequestResult result=request.execute();
            try{
                try{out.total=result.getSize();}catch(RuntimeException unknown){out.total=-1;}
                int n=0;Adaptation row;while(n<limit&&(row=result.nextAdaptation())!=null){n++;if(readable(row,fields))out.rows.add(row);}
            }finally{result.close();}
        }catch(RuntimeException failure){out.rows.clear();out.total=-1;incomplete=true;}
        return out;
    }
    /** The rows of {@code table} whose {@code field} is one of {@code values}, admitted like {@link #rows}; at most {@code maxRows} are read. */
    List<Adaptation> whereIn(Path path,Path field,boolean numeric,Collection<String> values,int maxRows,String... fields) {
        List<Adaptation> out=new ArrayList<Adaptation>();
        try {
            if(dataset==null||permissions==null||!allows(()->permissions.getHomeAccessPermission(dataset.getHome()),
                ()->permissions.getAdaptationAccessPermission(dataset))){incomplete=true;return out;}
            AdaptationTable table=dataset.getTable(path);
            if(table==null||!allows(()->permissions.getNodeAccessPermission(table.getTableNode(),dataset))){incomplete=true;return out;}
            boolean[] cut=new boolean[1];
            for(Adaptation row:ExplorerReads.whereIn(table,field,numeric,values,null,maxRows,cut,session))if(readable(row,fields))out.add(row);
            if(cut[0]){incomplete=true;cutTables.add(path.format());}
        }catch(RuntimeException failure){out.clear();incomplete=true;}
        return out;
    }
    /**
     * Audit D-06 at volume: every admitted row of a table for a predicate (null: all), streamed in primary-key order under the
     * reader's session, never kept nor capped: what the server-side index of the marketplace is built from.
     */
    void each(Path path,String filter,CatalogFacts.RowAction action,String... fields) {
        try {
            if(dataset==null||permissions==null||!allows(()->permissions.getHomeAccessPermission(dataset.getHome()),
                ()->permissions.getAdaptationAccessPermission(dataset))){incomplete=true;return;}
            if(dataset.getSchemaNode().getNode(path)==null)return;
            AdaptationTable table=dataset.getTable(path);
            if(table==null||!allows(()->permissions.getNodeAccessPermission(table.getTableNode(),dataset))){incomplete=true;return;}
            Request request=table.createRequest();request.setSession(session);request.setOrderByPrimaryKey();
            if(filter!=null&&!filter.isEmpty())request.setXPathFilter(filter);
            RequestResult result=request.execute();
            try{Adaptation row;while((row=result.nextAdaptation())!=null)if(readable(row,fields))action.accept(row);}finally{result.close();}
        }catch(RuntimeException failure){incomplete=true;throw failure;}
    }
    /** The primary keys of the admitted rows of a predicate (null: all), streamed. */
    Set<String> keys(Path path,String filter,String... fields) {
        final Set<String> out=new LinkedHashSet<String>();
        each(path,filter,row->out.add(row.getOccurrencePrimaryKey().format()),fields);
        return out;
    }
    static List<Object> visibleReferences(Object references,Map<String,?> visible) {
        List<Object> out=new ArrayList<Object>();
        if(references instanceof List)for(Object id:(List<?>)references)if(visible.containsKey(String.valueOf(id)))out.add(id);
        return out;
    }
    static int productScore(List<Object> members,Map<String,Integer> scores,String description,String owner) {
        int sum=0,n=0;for(Object id:members){Integer score=scores.get(String.valueOf(id));if(score!=null){sum+=score;n++;}}
        int result=n==0?0:sum/n;
        if(description==null||description.trim().isEmpty())result-=10;
        if(owner==null||owner.trim().isEmpty())result-=10;
        return Math.max(0,Math.min(100,result));
    }
}
