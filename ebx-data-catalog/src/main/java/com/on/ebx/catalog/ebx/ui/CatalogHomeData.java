package com.on.ebx.catalog.ebx.ui;

import java.util.*;
import com.onwbp.adaptation.*;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.Favorites;
import com.orchestranetworks.service.*;

/** Per-request, read-only Home snapshot. Raw repository requests are never assumed permission-filtered. */
public final class CatalogHomeData {
    public static final int MAX_ROWS = 500;
    private static final Object HIDDEN = new Object();
    public static final class Metric {
        public final String key,label,state,scope;
        public final Long count;
        public final Path table;
        Metric(String k,String l,Long c,String s,String p) {this(k,l,c,s,p,Locale.ENGLISH);}
        Metric(String k,String l,Long c,String s,String p,Locale locale) {
            key=k;label=l;count=c;state=s;table=Path.parse(p);
            scope=text(locale,"scope."+("BOUNDED".equals(s)||"COUNTED".equals(s)||"UNAVAILABLE".equals(s)?s:"AVAILABLE"));
        }
    }
    public static final class Item {
        public final Adaptation record;
        public final String label,detail;
        public final Integer trust;
        public final Date time;
        Item(Adaptation r,String l,String d,Integer t,Date at) {record=r;label=l;detail=d;trust=t;time=at==null?null:new Date(at.getTime());}
    }
    public static final class Snapshot {
        public final List<Metric> metrics=new ArrayList<Metric>(),sourceHealth=new ArrayList<Metric>(),attention=new ArrayList<Metric>();
        public final List<Item> favorites=new ArrayList<Item>();
        public final List<Item> trustedAssets=new ArrayList<Item>(),recentAssets=new ArrayList<Item>(),recentScans=new ArrayList<Item>();
        public final String scope;
        public Snapshot() {this(Locale.ENGLISH);}
        Snapshot(Locale locale) {scope=text(locale,"scope.lists");}
        /** Localised, visible notes about what a large catalog changes on this page (audit D-06): never silent. */
        public final List<String> notes=new ArrayList<String>();
    }
    private static final class Rows {
        final List<Adaptation> values=new ArrayList<Adaptation>();
        String state="UNAVAILABLE";
        /** Rows the engine counts in the table, -1 when unknown. */
        long total=-1;
        AdaptationTable table;
    }
    private CatalogHomeData() { }
    public static Snapshot load(Adaptation dataset,Session session) {
        java.util.Locale locale=session==null?java.util.Locale.ENGLISH:session.getLocale();
        Snapshot s=new Snapshot(locale);
        SessionPermissions permissions=null;
        try {if(session!=null)permissions=session.getPermissions();}catch(RuntimeException ignored) { }
        String[] names={"Asset","DataProduct","GlossaryTerm","Source"};
        for(int i=0;i<names.length;i++) {
            Rows rows=rows(dataset,session,permissions,names[i]);
            s.metrics.add(metric(names[i],text(locale,"metric."+names[i]),rows,"COUNTED".equals(rows.state)?rows.total:rows.values.size(),locale));
            if("Asset".equals(names[i])) assets(s,rows,permissions,dataset,session,locale);
            if("Source".equals(names[i])) sources(s,rows,permissions,session,locale);
        }
        s.favorites.addAll(favorites(dataset,session,8));
        attention(s,dataset,session,permissions,"Alert",new HashSet<String>(Arrays.asList("NEW","DISPATCHED","SENT")),locale);
        attention(s,dataset,session,permissions,"TagSuggestion",new HashSet<String>(Arrays.asList("PENDING")),locale);
        for(Metric m:s.metrics)if("COUNTED".equals(m.state)){s.notes.add(0,Messages.get(CatalogHomeData.class,locale,"home.note.counted",String.valueOf(MAX_ROWS)));break;}
        return s;
    }
    /**
     * The current user's favorites, newest first, each resolved with the user's own rights: a target that is gone or
     * that the user may no longer read is skipped (a favorite gives no access). {@code limit <= 0} means all.
     */
    public static List<Item> favorites(Adaptation dataset,Session session,int limit) {
        List<Item> out=new ArrayList<Item>();
        String login=Favorites.login(session);
        if(dataset==null||login==null)return out;
        Locale locale=session.getLocale();
        SessionPermissions permissions=null;
        try {permissions=session.getPermissions();}catch(RuntimeException ignored) {return out;}
        try {
            for(Adaptation favorite:Favorites.rows(dataset,login,null)) {
                if(limit>0&&out.size()>=limit)break;
                String type=text(FormHtml.value(favorite, CatalogPaths.Favorite.TARGET_TYPE)),key=text(FormHtml.value(favorite, CatalogPaths.Favorite.TARGET_KEY));
                boolean source=Favorites.SOURCE.equals(type),product=Favorites.DATA_PRODUCT.equals(type);
                Adaptation target=dataset.getTable(source?CatalogPaths.SOURCE:product?CatalogPaths.DATA_PRODUCT:CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(key));
                if(target==null)continue;
                Object label=value(permissions,target,source?"label":product?"name":"businessName");
                if(label==HIDDEN)continue;
                Object qualified=source||product?"":value(permissions,target,"qualifiedName");
                String name=text(label).trim().isEmpty()?key:text(label);
                String kind=text(locale,source?"item.source":product?"item.product":"item.asset");
                out.add(new Item(target,name,qualified==HIDDEN||text(qualified).isEmpty()||text(qualified).equals(name)?kind:kind+" · "+text(qualified),null,null));
            }
        } catch(RuntimeException failed) {out.clear();}
        return out;
    }
    private static Metric metric(String name,String label,Rows r,long value,Locale locale) {
        return new Metric(name,label,"UNAVAILABLE".equals(r.state)?null:Long.valueOf(value),r.state,"/root/"+name,locale);
    }
    /** Audit D-23: a text of the home page, in the session's locale. */
    static String text(Locale locale,String key,Object... args) {return Messages.get(CatalogHomeData.class,locale,"home."+key,args);}
    static boolean readable(AccessPermission permission) {return permission!=null&&!permission.isHidden();}
    @SafeVarargs static boolean authorized(java.util.function.Supplier<AccessPermission>... checks) {
        try {for(java.util.function.Supplier<AccessPermission> check:checks)if(!readable(check.get()))return false;return true;}
        catch(RuntimeException deniedOrFailed) {return false;}
    }
    private static Rows rows(Adaptation dataset,Session session,SessionPermissions permissions,String name) {
        Rows out=new Rows();
        if(dataset==null||session==null||permissions==null)return out;
        try {
            if(!authorized(()->permissions.getHomeAccessPermission(dataset.getHome()),()->permissions.getAdaptationAccessPermission(dataset)))return out;
            AdaptationTable table=dataset.getTable(Path.parse("/root/"+name));
            if(table==null||!authorized(()->permissions.getNodeAccessPermission(table.getTableNode(),dataset)))return out;
            out.table=table;
            out.total=ExplorerReads.size(table,null,session);
            if(out.total>MAX_ROWS) {out.state="COUNTED";return out;}
            Request request=table.createRequest(); request.setSession(session); request.setOrderByPrimaryKey(); request.setFetchSize(MAX_ROWS+1);
            RequestResult result=request.execute();
            try {
                int examined=0;
                Adaptation row;
                out.state="AVAILABLE";
                while((row=result.nextAdaptation())!=null) {
                    if(examined++>=MAX_ROWS) {out.state="BOUNDED";break;}
                    if(rowReadable(permissions,row)) out.values.add(row);
                }
            } finally {result.close();}
        } catch(RuntimeException deniedOrFailed) {out.values.clear();out.state="UNAVAILABLE";}
        return out;
    }
    static boolean rowReadable(SessionPermissions permissions,Adaptation row) {
        try {return permissions!=null&&row!=null&&authorized(()->permissions.getNodeAccessPermission(row.getSchemaNode(),row));}
        catch(RuntimeException deniedOrFailed) {return false;}
    }
    static Object value(SessionPermissions permissions,Adaptation row,String field) {
        try {
            if(!rowReadable(permissions,row))return HIDDEN;
            Path path=Path.parse("./"+field); SchemaNode node=row.getSchemaNode().getNode(path);
            if(node==null||!authorized(()->permissions.getNodeAccessPermission(node,row)))return HIDDEN;
            return row.get(path);
        } catch(RuntimeException deniedOrFailed) {return HIDDEN;}
    }
    private static String text(Object value) {return value==null?"":String.valueOf(value);}
    /** The rows of a table in a given order, the first {@code limit} readable by the session (record-level rules applied). */
    private static List<Adaptation> top(AdaptationTable table,Session session,SessionPermissions permissions,Path sort,boolean ascending,int limit) {
        List<Adaptation> out=new ArrayList<Adaptation>();
        try {
            RequestSortCriteria criteria=new RequestSortCriteria();criteria.add(sort,ascending);
            for(Adaptation row:ExplorerReads.page(table,null,criteria,limit,session).rows)if(rowReadable(permissions,row))out.add(row);
        } catch(RuntimeException failed) {out.clear();}
        return out;
    }
    private static boolean fieldReadable(SessionPermissions permissions,Adaptation row,String field) {
        try {
            SchemaNode node=row.getSchemaNode().getNode(Path.parse("./"+field));
            return rowReadable(permissions,row)&&node!=null&&authorized(()->permissions.getNodeAccessPermission(node,row));
        } catch(RuntimeException deniedOrFailed) {return false;}
    }
    private static void assets(Snapshot out,Rows rows,SessionPermissions permissions,Adaptation dataset,Session session,java.util.Locale locale) {
        List<Adaptation> recent=rows.values,popular=rows.values;
        int window=ListWindow.window();
        if("COUNTED".equals(rows.state)&&rows.table!=null) {
            // a large catalog: the newest assets are read in the engine's order, the trusted ones are ranked among the most read
            recent=top(rows.table,session,permissions,Path.parse("./firstSeen"),false,60);
            popular=top(rows.table,session,permissions,Path.parse("./queryCount30d"),false,window);
            out.notes.add(Messages.get(CatalogHomeData.class,locale,"home.note.trusted",String.valueOf(window),ListWindow.count(rows.total)));
        }
        for(Adaptation row:recent) {
            Object name=value(permissions,row,"businessName");
            if(name==HIDDEN)continue;
            String label=assetLabel(permissions,row,name,locale);
            Object first=value(permissions,row,"firstSeen");
            if(first instanceof Date)out.recentAssets.add(new Item(row,label,text(locale,"item.firstSeen"),null,(Date)first));
        }
        // the trust score of an asset comes from its columns, read for the whole list in a few requests: reading the function field would run one column request per asset
        List<String> ids=new ArrayList<String>();
        for(Adaptation row:popular)ids.add(row.getOccurrencePrimaryKey().format());
        Map<String,List<Adaptation>> columns=new HashMap<String,List<Adaptation>>();
        try {
            if(rows.table!=null&&dataset!=null)
                for(Adaptation c:ExplorerReads.whereIn(dataset.getTable(CatalogPaths.COLUMN),CatalogPaths.Column.ASSET,false,ids,null,CatalogExplorerUserService.MAX_COLUMNS,null,session)) {
                    String asset=FormHtml.str(c, CatalogPaths.Column.ASSET);
                    if(!columns.containsKey(asset))columns.put(asset,new ArrayList<Adaptation>());
                    columns.get(asset).add(c);
                }
        } catch(RuntimeException failed) {columns.clear();}
        for(Adaptation row:popular) {
            Object name=value(permissions,row,"businessName");
            if(name==HIDDEN||!fieldReadable(permissions,row,"trustScore"))continue;
            String label=assetLabel(permissions,row,name,locale);
            out.trustedAssets.add(new Item(row,label,text(locale,"item.trustScore"),Integer.valueOf(com.on.ebx.catalog.ebx.TrustScoreFunction.score(row,columns.get(row.getOccurrencePrimaryKey().format()))),null));
        }
        Collections.sort(out.trustedAssets,(a,b)->Integer.compare(b.trust,a.trust));
        Collections.sort(out.recentAssets,(a,b)->b.time.compareTo(a.time));
        trim(out.trustedAssets);trim(out.recentAssets);
    }
    private static void sources(Snapshot out,Rows rows,SessionPermissions permissions,Session session,Locale locale) {
        String[] keys={"OK","PARTIAL","ERROR","NEVER","INACTIVE","UNKNOWN"};
        String[] labels=new String[keys.length];
        for(int i=0;i<keys.length;i++)labels[i]=text(locale,"scan."+keys[i]);
        long[] counts=new long[keys.length]; boolean fieldsAvailable=true;
        List<Adaptation> recent=rows.values;
        if("COUNTED".equals(rows.state)&&rows.table!=null&&com.on.ebx.catalog.ebx.FieldAccess.of(session).anyHidden(rows.table.getContainerAdaptation(),rows.table.getTablePath(),Path.parse("./active"),Path.parse("./lastScanStatus"))) {
            // rule of 2026-10-14: the counts by state read fields hidden from the reader: they are not given
            fieldsAvailable=false;
            recent=top(rows.table,session,permissions,Path.parse("./lastScanAt"),false,60);
        } else if("COUNTED".equals(rows.state)&&rows.table!=null) {
            // a large catalog: each state is counted by the engine, the latest scans are read in the engine's order
            String live="not(./active=false)";
            long sum=0;
            for(int i=0;i<4;i++) {counts[i]=Math.max(0,ExplorerReads.size(rows.table,live+" and ./lastScanStatus='"+keys[i]+"'",session));sum+=counts[i];}
            counts[4]=Math.max(0,ExplorerReads.size(rows.table,"./active=false",session));sum+=counts[4];
            counts[5]=Math.max(0,rows.total-sum);
            recent=top(rows.table,session,permissions,Path.parse("./lastScanAt"),false,60);
        } else {
            for(Adaptation row:rows.values) {
                Object status=value(permissions,row,"lastScanStatus"),active=value(permissions,row,"active");
                if(status==HIDDEN||active==HIDDEN) {fieldsAvailable=false;continue;}
                String key=Boolean.FALSE.equals(active)?"INACTIVE":text(status);
                int index=Arrays.asList(keys).indexOf(key);counts[index<0?5:index]++;
            }
        }
        for(Adaptation row:recent) {
            Object status=value(permissions,row,"lastScanStatus"),active=value(permissions,row,"active");
            if(status==HIDDEN||active==HIDDEN)continue;
            String key=Boolean.FALSE.equals(active)?"INACTIVE":text(status);
            int index=Arrays.asList(keys).indexOf(key);
            Object label=value(permissions,row,"label"),date=value(permissions,row,"lastScanAt");
            if(label!=HIDDEN&&date instanceof Date)out.recentScans.add(new Item(row,text(label),text(locale,"scan.latest",labels[index<0?5:index]),null,(Date)date));
        }
        for(int i=0;i<keys.length;i++)out.sourceHealth.add(new Metric(keys[i],labels[i],fieldsAvailable&&!"UNAVAILABLE".equals(rows.state)?counts[i]:null,
            fieldsAvailable?("COUNTED".equals(rows.state)?"COUNTED":rows.state):"UNAVAILABLE","/root/Source",locale));
        Collections.sort(out.recentScans,(a,b)->b.time.compareTo(a.time));trim(out.recentScans);
    }
    private static void attention(Snapshot out,Adaptation dataset,Session session,SessionPermissions permissions,String table,Set<String> statuses,Locale locale) {
        Rows rows=rows(dataset,session,permissions,table);long count=0;String label=text(locale,"metric."+table);
        if("COUNTED".equals(rows.state)&&rows.table!=null&&com.on.ebx.catalog.ebx.FieldAccess.of(session).hidden(rows.table.getContainerAdaptation(),rows.table.getTablePath(),Path.parse("./status"))) {
            // rule of 2026-10-14: the status is hidden from the reader: the figure is not given
            rows.state="UNAVAILABLE";
            out.attention.add(metric(table,label,rows,0,locale));
            return;
        }
        if("COUNTED".equals(rows.state)&&rows.table!=null) {
            // a large table: each status is counted by the engine, not read
            for(String status:statuses)count+=Math.max(0,ExplorerReads.size(rows.table,"./status="+ListWindow.quote(status),session));
            out.attention.add(metric(table,label,rows,count,locale));
            return;
        }
        for(Adaptation row:rows.values) {
            Object status=value(permissions,row,"status");
            if(status==HIDDEN){rows.state="UNAVAILABLE";break;}
            if(statuses.contains(text(status)))count++;
        }
        out.attention.add(metric(table,label,rows,count,locale));
    }
    /** UX-007: an asset without business name is shown by its qualified name, then its key - never by the word "Asset". */
    static String assetLabel(SessionPermissions permissions,Adaptation row,Object businessName,Locale locale) {
        String label=text(businessName);
        if(!label.trim().isEmpty())return label;
        Object qualified=value(permissions,row,"qualifiedName");
        if(qualified!=HIDDEN&&!text(qualified).trim().isEmpty())return text(qualified);
        try {return row.getOccurrencePrimaryKey().format();} catch(RuntimeException noKey) {return text(locale,"item.asset");}
    }
    private static void trim(List<Item> items) {if(items.size()>6)items.subList(6,items.size()).clear();}
}
