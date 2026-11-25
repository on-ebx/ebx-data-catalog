package com.on.ebx.catalog.ebx;

import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.*;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.*;

/**
 * Bounded catalog metadata changes for the catalog right ADMINISTER (audit D-09; an EBX administrator holds it). No source-system writes.
 * Preview is recomputed inside the apply transaction; any changed plan must be approved again.
 * Tags are additive and propagation is explicit, never an implicit bidirectional fixed point.
 */
public final class BulkGovernance {
    static final ObjectMapper JSON=new ObjectMapper();
    public static final int MAX_TARGETS=250, MAX_EDGES=5000;
    static final long PREVIEW_LIFETIME_MS=600000;
    private BulkGovernance(){}
    /** Audit D-09: bulk changes ask the catalog right ADMINISTER (an EBX administrator holds it). */
    public static void requireAdmin(Session session) {
        require(session,CatalogRights.Right.ADMINISTER,"Bulk governance");
    }
    /** Refuses a session without the catalog right {@code needed}; the message names the role that has it by default. */
    public static void require(Session session,CatalogRights.Right needed,String what) {
        if(!CatalogRights.has(session,needed)){
            CatalogRights.logDenied(session,what,needed);
            throw new IllegalArgumentException(CatalogRights.refusal(what,needed));
        }
    }
    public static JsonNode parse(String value)throws Exception {
        if(value==null||value.length()>100000)throw new IllegalArgumentException("Request is missing or exceeds 100 KB.");
        JsonNode n=JSON.readTree(value);
        if(n==null||!n.isObject())throw new IllegalArgumentException("Expected a JSON object.");
        return n;
    }
    static ObjectNode stored(Adaptation row,String field)throws Exception {
        String text=row.getString(Path.parse("./"+field));
        if(text==null||text.trim().isEmpty())return JSON.createObjectNode();
        JsonNode n=JSON.readTree(text);
        if(!n.isObject())throw new IllegalArgumentException(field+" must be a JSON object.");
        return (ObjectNode)n;
    }
    static List<String> tags(Adaptation row) {
        FieldAccess access=FieldAccess.current();
        Object value=access==null?row.get(Path.parse("./tags")):access.value(row,Path.parse("./tags"));
        List<String> out=new ArrayList<String>();
        if(value instanceof List) for(Object v:(List<?>)value)if(v!=null)out.add(v.toString());
        Collections.sort(out);return out;
    }
    static Adaptation row(Adaptation dataset,String table,String id) {
        if(!Arrays.asList("Asset","Column","LineageEdge","Tag").contains(table))throw new IllegalArgumentException("Unsupported table.");
        if(id==null||id.isEmpty())throw new IllegalArgumentException("Missing record ID.");
        Adaptation r=dataset.getTable(Path.parse("/root/"+table)).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(id));
        // second pass of 2026-10-14: a record the reader may not read answers exactly like a missing one
        FieldAccess access=FieldAccess.current();
        if(r==null||access!=null&&!access.readable(r))throw new IllegalArgumentException("Record does not exist: "+table+"/"+id);
        return r;
    }
    static SortedSet<String> strings(JsonNode n) {
        if(!n.isArray()||n.size()==0||n.size()>MAX_TARGETS)throw new IllegalArgumentException("Provide 1–250 explicit IDs/tags.");
        SortedSet<String> out=new TreeSet<String>();
        for(JsonNode v:n){if(!v.isTextual()||v.asText().trim().isEmpty())throw new IllegalArgumentException("IDs/tags must be non-empty strings.");out.add(v.asText());}
        return out;
    }
    static ArrayNode policies(Adaptation tag)throws Exception {
        String text=tag.getString(Path.parse("./policyBindings"));
        if(text==null||text.trim().isEmpty())return JSON.createArrayNode();
        JsonNode n=PolicyRegistry.parseBindings(text);validateStoredPolicies(n);return (ArrayNode)n;
    }
    static void validatePolicies(JsonNode n) {
        PolicyRegistry.validateReferences(n);
    }
    static void validateStoredPolicies(JsonNode n) {
        if(!n.isArray()||n.size()>50)throw new IllegalArgumentException("policyBindings must be an array of at most 50 policies.");
        for(JsonNode p:n) {
            if(!p.isObject()||p.toString().length()>4000)throw new IllegalArgumentException("Stored policy binding invalid or too large; explicit remediation required.");
        }
    }
    static void validateAttributes(JsonNode n) {
        if(!n.isObject()||n.size()>100)throw new IllegalArgumentException("customAttributes must be an object of at most 100 scalar attributes.");
        Iterator<Map.Entry<String,JsonNode>> it=n.fields();
        while(it.hasNext()){
            Map.Entry<String,JsonNode> e=it.next();
            if(!e.getKey().matches("[A-Za-z][A-Za-z0-9_.-]{0,99}")||e.getValue().isContainerNode()||e.getValue().isNull()||e.getValue().toString().length()>2000)
                throw new IllegalArgumentException("Custom attributes need valid names and non-null scalar values, up to 2000 characters.");
        }
    }
    /** Each edge is a directed source/target pair. Traversal is cycle-safe and fails closed on overflow. */
    public static SortedSet<String> reachable(Collection<String> seeds,List<String[]> edges,String direction,int depth,int max) {
        if(!Arrays.asList("UPSTREAM","DOWNSTREAM","BOTH").contains(direction)||depth<1||depth>10)throw new IllegalArgumentException("Choose UPSTREAM/DOWNSTREAM/BOTH and depth 1–10.");
        SortedSet<String> result=new TreeSet<String>();
        for(String way:("BOTH".equals(direction)?Arrays.asList("UPSTREAM","DOWNSTREAM"):Collections.singletonList(direction))){
            Map<String,List<String>> adjacency=new HashMap<String,List<String>>();
            for(String[] e:edges){String a="UPSTREAM".equals(way)?e[1]:e[0],b="UPSTREAM".equals(way)?e[0]:e[1];adjacency.computeIfAbsent(a,k->new ArrayList<String>()).add(b);}
            Set<String> seen=new HashSet<String>(seeds),frontier=new HashSet<String>(seeds);
            for(int d=0;d<depth&&!frontier.isEmpty();d++){
                Set<String> next=new HashSet<String>();
                for(String node:frontier)for(String target:adjacency.getOrDefault(node,Collections.<String>emptyList()))if(seen.add(target)){
                    next.add(target);result.add(target);
                    if(result.size()>max)throw new IllegalArgumentException("Propagation exceeds the target limit; narrow the selection or depth.");
                }
                frontier=next;
            }
        }
        result.removeAll(seeds);return result;
    }
    /** Only an explicit identity mapping without transformation text is safe by default. */
    static boolean transformationBarrier(JsonNode edge) {
        return !"IDENTITY".equals(edge.path("transformationType").asText())||!edge.path("transformation").asText("").trim().isEmpty();
    }
    static List<String[]> traversable(List<ObjectNode> evidence,SortedSet<String> reviewed) {
        List<String[]> out=new ArrayList<String[]>();Set<String> found=new HashSet<String>();
        for(ObjectNode edge:evidence){
            String id=edge.path("id").asText();boolean barrier=transformationBarrier(edge);
            if(reviewed.contains(id)){
                if(!barrier)throw new IllegalArgumentException("Explicit transformation edge is not a current barrier: "+id);
                found.add(id);
            }
            if(!barrier||reviewed.contains(id))out.add(new String[]{edge.path("from").asText(),edge.path("to").asText()});
        }
        if(!found.equals(reviewed))throw new IllegalArgumentException("A reviewed transformation edge is missing or outside the selected table scope. Preview again.");
        return out;
    }
    static List<ObjectNode> edges(Adaptation dataset,String table) {
        SortedMap<String,ObjectNode> out=new TreeMap<String,ObjectNode>();
        Request request=dataset.getTable(CatalogPaths.LINEAGE_EDGE).createRequest();request.setXPathFilter("./active=true");
        // second pass of 2026-10-14: the edges the reader may read, and an end hidden on an edge is no link
        FieldAccess access=FieldAccess.current();
        if(access!=null&&access.active())request.setSession(access.session());
        RequestResult rows=request.execute();int count=0;
        try{
            for(Adaptation r=rows.nextAdaptation();r!=null;r=rows.nextAdaptation()){
                if(++count>MAX_EDGES)throw new IllegalArgumentException("More than 5000 active lineage edges; use a narrower catalog scope.");
                Path fromPath=Path.parse("Column".equals(table)?"./fromColumn":"./fromAsset"),toPath=Path.parse("Column".equals(table)?"./toColumn":"./toAsset");
                if(access!=null&&(access.hidden(r,fromPath)||access.hidden(r,toPath)||access.hidden(r,Path.parse("./active"))))continue;
                String from=r.getString(fromPath);
                String to=r.getString(toPath);
                if(from!=null&&to!=null){
                    String id=r.getOccurrencePrimaryKey().format();ObjectNode evidence=JSON.createObjectNode();
                    evidence.put("id",id);evidence.put("from",from);evidence.put("to",to);
                    for(String field:Arrays.asList("transformationType","transformation","origin","job","run")){Object v=access==null?r.get(Path.parse("./"+field)):access.value(r,Path.parse("./"+field));evidence.put(field,v==null?null:String.valueOf(v));}
                    out.put(id,evidence);
                }
            }
        }finally{rows.close();}
        return new ArrayList<ObjectNode>(out.values());
    }
    /** Second pass of 2026-10-14: the preview reads what the administrator may read (records, tags, edges and their fields). */
    public static ObjectNode preview(Session session,Adaptation dataset,JsonNode request)throws Exception {
        try(FieldAccess.Scope scope=FieldAccess.open(session)){return previewAs(session,dataset,request);}
    }
    private static ObjectNode previewAs(Session session,Adaptation dataset,JsonNode request)throws Exception {
        requireAdmin(session);
        String mode=request.path("mode").asText(),table=request.path("table").asText();
        if(!Arrays.asList("tag","propagate","annotate","bindPolicies").contains(mode))throw new IllegalArgumentException("Unknown mode.");
        if("bindPolicies".equals(mode)&&!"Tag".equals(table))throw new IllegalArgumentException("Policy binding targets Tag.");
        if(("tag".equals(mode)||"propagate".equals(mode))&&!Arrays.asList("Asset","Column").contains(table))throw new IllegalArgumentException("Tagging targets Asset or Column.");
        if("annotate".equals(mode)&&!Arrays.asList("Asset","Column","LineageEdge").contains(table))throw new IllegalArgumentException("Annotation targets Asset, Column or LineageEdge.");
        SortedSet<String> ids=strings(request.path("ids"));
        for(String id:ids)row(dataset,table,id);
        SortedMap<String,SortedSet<String>> additions=new TreeMap<String,SortedSet<String>>();
        ObjectNode propagationEvidence=JSON.createObjectNode();
        if("tag".equals(mode)||"propagate".equals(mode)){
            SortedSet<String> selected=strings(request.path("tags"));
            for(String code:selected)if(!Boolean.TRUE.equals(row(dataset,"Tag",code).get(CatalogPaths.Tag.ACTIVE)))throw new IllegalArgumentException("Tag is inactive: "+code);
            if("propagate".equals(mode)){
                String direction=request.path("direction").asText();int depth=request.path("depth").asInt(1);
                SortedSet<String> reviewed=request.has("transformationEdgeIds")?strings(request.path("transformationEdgeIds")):new TreeSet<String>();
                List<ObjectNode> evidence=edges(dataset,table);
                List<String[]> graph=traversable(evidence,reviewed);
                propagationEvidence.set("graph",JSON.valueToTree(evidence));
                propagationEvidence.set("explicitlyReviewedTransformationEdgeIds",JSON.valueToTree(reviewed));
                ArrayNode blocked=propagationEvidence.putArray("blockedTransformationEdgeIds");
                for(ObjectNode edge:evidence)if(transformationBarrier(edge)&&!reviewed.contains(edge.path("id").asText()))blocked.add(edge.path("id").asText());
                ObjectNode seedState=propagationEvidence.putObject("seedTags");
                for(String id:ids)seedState.set(id,JSON.valueToTree(tags(row(dataset,table,id))));
                for(String tag:selected){
                    Set<String> seeds=new TreeSet<String>();
                    for(String id:ids)if(tags(row(dataset,table,id)).contains(tag))seeds.add(id);
                    if(seeds.isEmpty())throw new IllegalArgumentException("Selected seed records do not carry tag: "+tag);
                    for(String id:reachable(seeds,graph,direction,depth,MAX_TARGETS))
                        additions.computeIfAbsent(id,k->new TreeSet<String>()).add(tag);
                }
            }else for(String id:ids)additions.put(id,selected);
        }else for(String id:ids)additions.put(id,new TreeSet<String>());
        if(additions.size()>MAX_TARGETS)throw new IllegalArgumentException("Too many targets.");
        ObjectNode plan=JSON.createObjectNode();plan.set("request",request.deepCopy());plan.put("scope","CATALOG_ONLY");
        long createdAt=System.currentTimeMillis();plan.put("previewCreatedAt",createdAt);plan.put("previewExpiresAt",createdAt+PREVIEW_LIFETIME_MS);
        plan.put("reviewer",session.getUserReference().getUserId());
        plan.put("dataspace",dataset.getHome().getKey().format());plan.put("dataset",dataset.getAdaptationName().getStringName());
        if("propagate".equals(mode))plan.set("propagationEvidence",propagationEvidence);
        plan.put("propagationNote","Explicit depth only. BOTH means independent upstream and downstream traversal, not propagation to siblings. Unknown/non-identity transformations are barriers unless their IDs are explicitly listed in transformationEdgeIds and the resulting preview is approved. Review graph evidence and target changes; explicit inclusion does not assert that tags preserve their meaning. No automatic removal or source enforcement.");
        ArrayNode changes=plan.putArray("changes");
        for(Map.Entry<String,SortedSet<String>> entry:additions.entrySet()){
            Adaptation target=row(dataset,table,entry.getKey());
            ObjectNode change=changes.addObject();change.put("table",table);change.put("id",entry.getKey());
            ObjectNode before=change.putObject("before"),after=change.putObject("after");
            if("tag".equals(mode)||"propagate".equals(mode)){
                List<String> existing=tags(target);SortedSet<String> merged=new TreeSet<String>(existing);merged.addAll(entry.getValue());
                before.set("tags",JSON.valueToTree(existing));after.set("tags",JSON.valueToTree(merged));
                ObjectNode bindings=change.putObject("effectivePoliciesByTag");
                ArrayNode allResolved=JSON.createArrayNode();
                for(String tag:merged){Adaptation tagRow=row(dataset,"Tag",tag);ArrayNode resolved=PolicyRegistry.forTag(PolicyRegistry.resolve(dataset,policies(tagRow),false),Boolean.TRUE.equals(tagRow.get(CatalogPaths.Tag.ACTIVE)));bindings.set(tag,resolved);allResolved.addAll(resolved);}
                change.set("policyConflicts",PolicyRegistry.conflicts(allResolved));
            }else if("bindPolicies".equals(mode)){
                validatePolicies(request.path("policies"));ArrayNode existing=policies(target);
                PolicyRegistry.resolve(dataset,request.path("policies"),true);
                SortedMap<String,JsonNode> merged=new TreeMap<String,JsonNode>();
                int legacy=0;for(JsonNode p:existing)merged.put(PolicyRegistry.reference(p)?PolicyRegistry.key(p):"legacy:"+(legacy++),p);
                for(JsonNode p:request.path("policies"))merged.put(PolicyRegistry.key(p),p);
                ArrayNode values=JSON.createArrayNode();for(JsonNode p:merged.values())values.add(p);validateStoredPolicies(values);
                before.set("policyBindings",existing);after.set("policyBindings",values);
                ArrayNode resolved=PolicyRegistry.forTag(PolicyRegistry.resolve(dataset,values,false),Boolean.TRUE.equals(target.get(CatalogPaths.Tag.ACTIVE)));change.set("effectivePolicies",resolved);change.set("policyConflicts",PolicyRegistry.conflicts(resolved));
            }else {
                if(request.has("customAttributes")){
                    validateAttributes(request.get("customAttributes"));ObjectNode old=CustomAttributeRegistry.object(target.getString(Path.parse("./customAttributes"))),merged=old.deepCopy();
                    change.set("attributeDefinitions",CustomAttributeRegistry.validateRequested(dataset,table,request.get("customAttributes")));
                    merged.setAll((ObjectNode)request.get("customAttributes"));validateAttributes(merged);
                    before.set("customAttributes",old);after.set("customAttributes",merged);
                }
                if(request.has("annotation")){
                    if(!"LineageEdge".equals(table)||!request.get("annotation").isTextual()||request.get("annotation").asText().length()>4000)
                        throw new IllegalArgumentException("Annotation is a string up to 4000 characters on LineageEdge.");
                    before.put("annotation",target.getString(Path.parse("./annotation")));
                    after.set("annotation",request.get("annotation"));
                }
                if(after.size()==0)throw new IllegalArgumentException("No annotation or attributes supplied.");
            }
            if(!"Tag".equals(table)) change.put("historyBefore",target.getString(Path.parse("./governanceHistory")));
        }
        if(plan.toString().length()>1000000)throw new IllegalArgumentException("Preview evidence exceeds 1 MB; narrow catalog scope before approving.");
        return plan;
    }
    /** Compare the reviewed immutable state, while retaining server-side expiry enforcement. */
    static boolean sameReviewedPlan(JsonNode current,JsonNode approved,long now) {
        if(!approved.isObject()||!approved.path("previewCreatedAt").isIntegralNumber()||!approved.path("previewExpiresAt").isIntegralNumber())return false;
        long issued=approved.path("previewCreatedAt").asLong(),expires=approved.path("previewExpiresAt").asLong();
        if(issued<0||issued>now||expires<=issued||expires-issued>PREVIEW_LIFETIME_MS||now>=expires)return false;
        ObjectNode a=((ObjectNode)approved).deepCopy(),c=((ObjectNode)current).deepCopy();
        for(String field:Arrays.asList("previewCreatedAt","previewExpiresAt")){a.remove(field);c.remove(field);}
        return a.equals(c);
    }
    public static int apply(final Session session,final Adaptation dataset,final JsonNode approvedInput)throws Exception {
        requireAdmin(session);final int[] count={0};
        if(approvedInput==null||!approvedInput.isObject())throw new IllegalArgumentException("Create and approve a preview first.");
        final JsonNode approved=approvedInput.deepCopy();
        ProcedureResult result=ProgrammaticService.createForSession(session,dataset.getHome()).execute(new Procedure(){
            public void execute(ProcedureContext context)throws Exception{
                ObjectNode current=preview(session,dataset,approved.path("request"));
                if(!sameReviewedPlan(current,approved,System.currentTimeMillis()))throw new IllegalArgumentException("Preview expired, reviewer changed, or catalog state changed. Preview and approve again.");
                context.setExecutionInformation("Approved catalog bulk governance: "+approved.path("request").path("mode").asText());
                for(JsonNode change:current.path("changes")){
                    JsonNode before=change.path("before"),after=change.path("after");if(before.equals(after))continue;
                    Adaptation target=row(dataset,change.path("table").asText(),change.path("id").asText());
                    ValueContextForUpdate values=context.getContext(target.getAdaptationName());
                    Iterator<Map.Entry<String,JsonNode>> it=after.fields();
                    while(it.hasNext()){
                        Map.Entry<String,JsonNode> field=it.next();Object value;
                        if("tags".equals(field.getKey())){List<String> list=new ArrayList<String>();for(JsonNode v:field.getValue())list.add(v.asText());value=list;}
                        else value=field.getValue().isTextual()?field.getValue().asText():field.getValue().toString();
                        values.setValue(value,Path.parse("./"+field.getKey()));
                    }
                    if(!"Tag".equals(change.path("table").asText())){
                        ArrayNode history=JSON.createArrayNode();
                        String old=target.getString(Path.parse("./governanceHistory"));
                        if(old!=null&&!old.trim().isEmpty()){
                            JsonNode previous=JSON.readTree(old);
                            if(!previous.isArray())throw new IllegalArgumentException("Existing governance history is not a JSON array.");
                            for(JsonNode event:previous)history.add(event);
                        }
                        ObjectNode event=history.addObject();event.put("at",java.time.Instant.now().toString());event.put("by",session.getUserReference().getUserId());
                        event.set("request",approved.path("request"));event.set("before",before);event.set("after",after);
                        if(history.toString().length()>100000)throw new IllegalArgumentException("Governance history is full; archive it explicitly before making more changes.");
                        values.setValue(history.toString(),Path.parse("./governanceHistory"));
                    }
                    context.doModifyContent(target,values);count[0]++;
                }
            }
        });
        if(result.hasFailed())throw new IllegalArgumentException(result.getExceptionFullMessage(Locale.ENGLISH));
        return count[0];
    }
}
