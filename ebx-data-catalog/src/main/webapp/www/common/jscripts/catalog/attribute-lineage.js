/*
 * Script of attribute-lineage.html. It lives in its own file because the page's Content-Security-Policy
 * forbids inline script: a value of the catalog that slipped through the escaping could then not run.
 */
/* Audit D-23: the page's texts come from the message bundle, in the user's locale: the journey pane puts them on this
   page's iframe (data-messages). Elements of the page name theirs: data-i18n (text), data-i18n-title (title),
   data-i18n-placeholder (placeholder). */
const L=(function(){try{const f=window.frameElement;return JSON.parse((f&&f.getAttribute('data-messages'))||'{}');}catch(e){return {};}})();
function tr(k){const s=L[k],a=arguments;if(s==null)return k;if(!/\{\d+\}/.test(s))return s;return s.replace(/''/g,"'").replace(/\{(\d+)\}/g,(m,i)=>a[+i+1]===undefined?m:String(a[+i+1]));}
document.querySelectorAll('[data-i18n]').forEach(e=>{e.textContent=tr(e.getAttribute('data-i18n'));});
document.querySelectorAll('[data-i18n-title]').forEach(e=>{e.setAttribute('title',tr(e.getAttribute('data-i18n-title')));});
document.querySelectorAll('[data-i18n-placeholder]').forEach(e=>{e.setAttribute('placeholder',tr(e.getAttribute('data-i18n-placeholder')));});
if(L.lang&&document.documentElement)document.documentElement.lang=L.lang;
const REST='/ebx-data-catalog/rest/v1',LOGOS='/ebx-connectors/www/common/images/connect/logos/',ID=new URLSearchParams(location.search).get('id')||'';
const TOP=12,ROWS=150,OC={D:'#b873bc',O:'#8a7bd3',P:'#c99a4a'},OL={D:tr('origin.D'),O:tr('origin.O'),P:tr('origin.P')};
const KNOWN=['Salesforce','Snowflake','Databricks','Kafka','JDEdwards','GLEIF','Wikidata','Sirene','Melissa','VIES','OpenSanctions','PostgreSQL','MySQL','SQLServer','BigQuery','PowerBI','SharePoint','OneDrive','GoogleDrive','MongoDB','Collibra','OracleDatabase','RechercheEntreprises','Nominatim','Loqate','INPI','Slack','Teradata','Elasticsearch','Dynamics365','HubSpot','ServiceNow','Workday','NetSuite','Creditsafe','OpenCorporates','CompaniesHouse','SAP','DnB','EBX','H2','BAN','S3'];
const ALIAS={'jde-ais':'JDEdwards','jde':'JDEdwards','sap-odata':'SAP','dnb':'DnB','ebx':'EBX','h2':'H2'};
let ATTR=[],SYS={L:{},R:{}},PAIR={L:{},R:{}},TOUCH={L:{},R:{}},TOTAL={L:0,R:0},NODE=null,NOTE='';
const DETAIL={col:{},sys:{}};
const st={sel:null,hov:null,show:{L:TOP,R:TOP},rows:ROWS,q:'',f:'lineage'};
let vis=[],rowEl={},cardEl={};
const $=id=>document.getElementById(id);
/* Everything the REST API returns is catalog data: text goes through esc() or textContent, counts through num(),
   a link through link() (a path of this server only), and no value is written into an inline handler. */
const esc=s=>String(s==null?'':s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const num=v=>{const n=Number(v);return isFinite(n)?n:0;};
const link=u=>/^\/(?!\/)/.test(String(u||''))?String(u):'';
const pl=(n,w)=>tr('count.'+w,n);
const oc=o=>o==='DECLARED'?'D':(o==='PLATFORM'||o==='INFERRED')?'P':'O';
let perspective=null;try{perspective=/\/ui\/custom\/([^/]+)\//.exec(window.top.location.pathname);}catch(e){}
const url=u=>{u=link(u);return perspective&&u?u.replace('/ui/advanced/data/','/ui/custom/'+perspective[1]+'/data/'):u;};
function logo(n){
 const p=String(n.platform||'').toLowerCase().replace(/_/g,''),s=String(n.source||'').toLowerCase(),scheme=s.split('://')[0];
 const hit=KNOWN.find(k=>k.toLowerCase()===p)||ALIAS[p]||ALIAS[scheme]||KNOWN.find(k=>k.toLowerCase()===scheme)||KNOWN.find(k=>k.length>3&&s.indexOf(k.toLowerCase())>=0);
 return hit?LOGOS+hit+'.svg':(link(n.logo)||LOGOS+'default.svg');
}
async function getJson(path){const r=await fetch(REST+path,{credentials:'same-origin',headers:{'Accept':'application/json'}});if(!r.ok){let m=null;try{const b=await r.json();m=b&&b.error;}catch(e){}throw new Error(m||'HTTP '+r.status);}return r.json();}
const lk=(a,side)=>PAIR[side][a.id]||[];
// side:key of a card; an asset key (source:qualifiedName) holds colons of its own, so only the first one separates
const cardKey=v=>{const i=String(v).indexOf(':');return [String(v).slice(0,i),String(v).slice(i+1)];};
function rowOn(a,h){if(!h)return false;if(h.t==='a')return h.id===a.id;return !!(TOUCH[h.side][h.k]&&TOUCH[h.side][h.k][a.id]);}
function cardOn(side,k,h){if(!h)return false;if(h.t==='a')return lk(h.a,side).some(l=>l.k===k);if(h.side===side)return h.k===k;return vis.some(a=>rowOn(a,h)&&lk(a,side).some(l=>l.k===k));}
function chip(col,tf,pre){return '<div class="sat-f mono">'+(pre||'')+esc(col)+(tf?'<small>'+esc(tf)+'</small>':'')+'</div>';}
function matches(a){
 const q=st.q.toLowerCase();if(q&&a.name.toLowerCase().indexOf(q)<0)return false;
 const n=a.in,o=a.out;
 return st.f==='all'||(st.f==='lineage'&&(n||o))||(st.f==='both'&&n&&o)||(st.f==='in'&&n&&!o)||(st.f==='out'&&o&&!n)||(st.f==='none'&&!n&&!o);
}
function col(side){
 const m={};vis.forEach((a,p)=>lk(a,side).forEach(l=>{const x=m[l.k]||(m[l.k]={n:0,s:0});x.n+=l.n;x.s+=p;}));
 const h=st.sel,keys=Object.keys(m).sort((a,b)=>m[b].n-m[a].n);
 const show=keys.filter((k,j)=>j<st.show[side]||(h&&cardOn(side,k,h)&&(h.t==='a'||h.side===side)));
 show.sort((a,b)=>m[a].s/m[a].n-m[b].s/m[b].n);
 let s='';
 show.forEach(k=>{const n=SYS[side][k],on=cardOn(side,k,h);let d='';
  if(h&&h.t==='a'&&on){const det=DETAIL.col[h.id];if(det&&det[side][k])det[side][k].forEach(x=>{d+=chip(x.c,x.tf);});}
  s+='<div class="sat'+(on?' hi':h?' dim':'')+'" data-c="'+esc(side+':'+k)+'"><div class="sat-ttl"><img src="'+esc(logo(n))+'" alt=""><span>'+esc(n.name)+'</span>'+(url(n.url)?'<a class="fa-open" target="_top" href="'+esc(url(n.url))+'" title="'+esc(tr('openAsset'))+'">&#8599;</a>':'')+'</div><div class="sat-url mono">'+esc(n.source||tr('unknownSource'))+'</div>'+d+'<div class="sat-foot"><span class="bdg '+(side==='L'?'up':'down')+'">'+esc(tr(side==='L'?'source':'target'))+'</span><span>'+esc(pl(m[k].n,'mapping'))+'</span><span class="origin-badge o-'+oc(n.origin)+'">'+esc(OL[oc(n.origin)])+'</span></div></div>';});
 const rest=keys.length-show.length;
 if(rest>0)s+='<div class="more" data-c="'+side+':+" data-more="'+side+'"'+(side==='R'?' style="align-self:flex-end"':'')+'>'+esc(tr(side==='L'?'moreSources':'moreTargets',rest))+'</div>';
 if(!keys.length)s='<div class="fa-empty">'+esc(tr(side==='L'?'noSource':'noConsumer'))+'</div>';
 $(side==='L'?'cl':'cr').innerHTML=s;
}
function describe(){
 const h=st.sel,el=$('dt');let t;
 if(!NODE){return;}
 if(!h)t=tr('help');
 else if(h.t==='a'){const a=h.a,det=DETAIL.col[a.id];
  t=tr('attrDetail',a.name||tr('wholeTable'),pl(a.in,'column'),pl(lk(a,'L').length,'system'),pl(a.out,'column'),pl(lk(a,'R').length,'system'))+' '+(a.id===''?tr('tableLevel'):det?(det.error?tr('detailFailed',det.error):tr('highlighted')+(det.truncated?' '+tr('detailCut',det.count):'')):tr('loadingDetail'));}
 else{const n=SYS[h.side][h.k],rows=ATTR.filter(a=>rowOn(a,h)),det=DETAIL.sys[h.side+':'+h.k];
  t=tr(h.side==='L'?'sysFeeds':'sysConsumes',n.name,n.source||tr('unknownSource'),pl(rows.length,'attribute'),NODE.name,pl(n.links,'columnMapping'))+' '+tr(h.side==='L'?'lighterRight':'lighterLeft')+(det?(det.error?' '+tr('detailFailed',det.error):det.truncated?' '+tr('detailCut',det.count):''):' '+tr('loadingDetail'));}
 el.textContent=t+(NOTE?' '+NOTE:'');
}
function render(){
 const all=ATTR.filter(matches);
 if(st.sel&&st.sel.t==='a'&&all.indexOf(st.sel.a)<0)st.sel=null;
 vis=all.slice(0,st.rows);
 if(st.sel&&st.sel.t==='a'&&vis.indexOf(st.sel.a)<0)vis.push(st.sel.a);
 const h=st.sel;let c='',g=null;
 vis.forEach((a,p)=>{if(a.group!==g){g=a.group;if(g)c+='<div class="gh">'+esc(g)+'</div>';}
  const on=rowOn(a,h);let d='';
  if(h&&h.t==='s'&&on){const det=DETAIL.sys[h.side+':'+h.k];if(det&&det.by[a.id])det.by[a.id].forEach(x=>{d+=chip(x.c,x.tf,h.side==='L'?'\u2190 ':'\u2192 ');});}
  c+='<div class="ar'+(on?' hi':h?' dim':'')+'" data-p="'+p+'"><span class="bdg up cnt">'+(a.in||'')+'</span><span class="an">'+esc(a.leaf||tr('wholeTable'))+(a.type?'<span class="ty mono">'+esc(a.type)+'</span>':'')+'</span><span class="bdg down cnt">'+(a.out||'')+'</span>'+d+'</div>';});
 if(all.length>vis.length)c+='<div class="fa-note" data-rows="1">'+esc(tr('nextRows',Math.min(ROWS,all.length-vis.length),all.length-vis.length))+'</div>';
 $('cc').innerHTML=c||'<div class="fa-empty" style="border:none">'+esc(tr('noMatch'))+'</div>';
 col('L');col('R');
 rowEl={};document.querySelectorAll('#cc .ar').forEach(e=>{rowEl[e.dataset.p]=e;});
 cardEl={};document.querySelectorAll('#stg [data-c]').forEach(e=>{cardEl[e.dataset.c]=e;});
 $('rst').style.visibility=st.sel?'visible':'hidden';
 describe();
 requestAnimationFrame(draw);
}
function draw(){
 const stg=$('stg'),svg=$('rib'),r0=stg.getBoundingClientRect(),h=st.hov||st.sel;
 svg.setAttribute('width',Math.round(r0.width));svg.setAttribute('height',Math.round(r0.height));
 const rowRect=vis.map((a,p)=>rowEl[p]?rowEl[p].getBoundingClientRect():null);
 let out='',top='';
 ['L','R'].forEach(side=>{
  const by={};
  vis.forEach((a,p)=>{const seen={};lk(a,side).forEach(l=>{const ck=cardEl[side+':'+l.k]?l.k:'+';if(seen[ck])return;seen[ck]=1;(by[ck]||(by[ck]=[])).push({p:p,a:a,o:l.o,k:l.k});});});
  Object.keys(by).forEach(ck=>{const ce=cardEl[side+':'+ck];if(!ce)return;const cr=ce.getBoundingClientRect(),segs=by[ck];
   segs.forEach((sg,j)=>{const rr=rowRect[sg.p];if(!rr)return;const cy=cr.top-r0.top+(j+1)/(segs.length+1)*cr.height,ry=rr.top-r0.top+14;
    const x1=side==='L'?cr.right-r0.left+2:rr.right-r0.left+2,x2=side==='L'?rr.left-r0.left-2:cr.left-r0.left-2,y1=side==='L'?cy:ry,y2=side==='L'?ry:cy,mx=(x1+x2)/2;
    let op=.4,w=1.2,hit=false;
    if(h){hit=h.t==='a'?sg.a.id===h.id:(h.side===side?(sg.k===h.k&&ck!=='+'):rowOn(sg.a,h));op=hit?((h.t==='s'&&h.side!==side)?.5:.95):.07;w=hit?2.2:1.2;}
    const p='<path d="M'+x1.toFixed(1)+' '+y1.toFixed(1)+' C'+mx.toFixed(1)+' '+y1.toFixed(1)+' '+mx.toFixed(1)+' '+y2.toFixed(1)+' '+x2.toFixed(1)+' '+y2.toFixed(1)+'" fill="none" stroke="'+OC[sg.o]+'" stroke-width="'+w+'" stroke-opacity="'+op+'"'+(sg.o==='D'?' stroke-dasharray="7 4"':sg.o==='P'?' stroke-dasharray="2 4"':'')+'/><circle cx="'+x2.toFixed(1)+'" cy="'+y2.toFixed(1)+'" r="'+(hit?3:2)+'" fill="'+OC[sg.o]+'" fill-opacity="'+op+'"/>';
    if(hit)top+=p;else out+=p;});});});
 svg.innerHTML=out+top;
}
/* Columns and transformations of the selection, fetched once per attribute or system. */
function nameOf(r,asset,column){const c=((r.columns||{})[asset]||[]).find(x=>x.id===column);return c?c.name:tr('table');}
async function loadDetail(h){
 if(h.t==='a'){if(h.id===''||DETAIL.col[h.id])return;const d={L:{},R:{},count:0,truncated:false};
  try{const r=await getJson('/lineage/links?asset='+encodeURIComponent(ID)+'&column='+encodeURIComponent(h.id)+'&limit=300');
   r.edges.forEach(e=>{const inbound=e.to===ID,side=inbound?'L':'R',k=inbound?e.from:e.to;(d[side][k]||(d[side][k]=[])).push({c:nameOf(r,k,inbound?e.fromColumn:e.toColumn),tf:e.transformation});});
   d.count=r.edges.length;d.truncated=r.truncated;}catch(err){d.error=err.message;}
  DETAIL.col[h.id]=d;}
 else{const key=h.side+':'+h.k;if(DETAIL.sys[key])return;const d={by:{},count:0,truncated:false};
  try{const r=await getJson('/lineage/links?asset='+encodeURIComponent(ID)+'&other='+encodeURIComponent(h.k)+'&limit=300');
   r.edges.forEach(e=>{const inbound=e.to===ID;if(inbound!==(h.side==='L'))return;const own=(inbound?e.toColumn:e.fromColumn)||'';(d.by[own]||(d.by[own]=[])).push({c:nameOf(r,h.k,inbound?e.fromColumn:e.toColumn),tf:e.transformation});});
   d.count=r.edges.length;d.truncated=r.truncated;}catch(err){d.error=err.message;}
  DETAIL.sys[key]=d;}
 if(st.sel===h)render();
}
function select(h){st.sel=h;st.hov=null;render();if(h)loadDetail(h);}
const stg=$('stg');
/* A logo that does not exist falls back to the generic one, once. */
stg.addEventListener('error',e=>{const t=e.target;if(t&&t.tagName==='IMG'&&!t.dataset.fb){t.dataset.fb='1';t.src=LOGOS+'default.svg';}},true);
stg.addEventListener('mouseover',e=>{const a=e.target.closest('.ar'),c=e.target.closest('.sat');let hv=null;
 if(a){const x=vis[+a.dataset.p];hv={t:'a',id:x.id,a:x};}else if(c){const p=cardKey(c.dataset.c);hv={t:'s',side:p[0],k:p[1]};}
 const same=(hv&&st.hov&&hv.t===st.hov.t&&hv.id===st.hov.id&&hv.k===st.hov.k&&hv.side===st.hov.side)||(!hv&&!st.hov);
 if(!same){st.hov=hv;draw();}});
stg.addEventListener('mouseleave',()=>{st.hov=null;draw();});
stg.addEventListener('click',e=>{if(e.target.closest('a'))return;
 const mo=e.target.closest('[data-more]'),rw=e.target.closest('[data-rows]'),a=e.target.closest('.ar'),c=e.target.closest('.sat'),s=st.sel;
 if(mo){st.show[mo.dataset.more]+=TOP;render();}
 else if(rw){st.rows+=ROWS;render();}
 else if(a){const x=vis[+a.dataset.p];select(s&&s.t==='a'&&s.id===x.id?null:{t:'a',id:x.id,a:x});}
 else if(c){const p=cardKey(c.dataset.c);select(s&&s.t==='s'&&s.side===p[0]&&s.k===p[1]?null:{t:'s',side:p[0],k:p[1]});}});
$('q').addEventListener('input',e=>{st.q=e.target.value.trim();st.rows=ROWS;render();});
$('f').addEventListener('change',e=>{st.f=e.target.value;st.rows=ROWS;render();});
$('rst').addEventListener('click',()=>select(null));
$('xp').addEventListener('click',()=>{try{if(window.parent&&window.parent.ftToggleExpandContainer)window.parent.ftToggleExpandContainer(ID);}catch(e){}});
window.addEventListener('resize',draw);
async function load(){
 if(!ID){$('hub-head-t').textContent=tr('noAsset');$('dt').textContent=tr('openFromAsset');return;}
 let r;try{r=await getJson('/lineage/attributes?asset='+encodeURIComponent(ID));}
 catch(err){$('hub-head-t').textContent=tr('unavailable');$('dt').textContent=tr('loadFailed',err.message);return;}
 NODE=r.node;
 [['L','up'],['R','down']].forEach(x=>{const side=x[0];TOTAL[side]=num(r[x[1]].total);
  r[x[1]].systems.forEach(n=>{SYS[side][n.id]=n;});
  r.pairs[x[1]].forEach(p=>{if(!SYS[side][p[0]])return;(PAIR[side][p[1]]||(PAIR[side][p[1]]=[])).push({k:p[0],o:oc(p[2]),n:num(p[3])});(TOUCH[side][p[0]]||(TOUCH[side][p[0]]={}))[p[1]]=true;});});
 const order={};
 ATTR=r.attributes.map(a=>{a.name=String(a.name==null?'':a.name);a.in=num(a.in);a.out=num(a.out);a.position=num(a.position);const i=a.name.lastIndexOf('/');a.group=i>0?a.name.slice(0,i).replace(/\//g,' / '):'';a.leaf=i>0?a.name.slice(i+1):a.name;if(order[a.group]===undefined)order[a.group]=Math.min(a.position,1e9)+Object.keys(order).length/1e3;return a;});
 ATTR.sort((a,b)=>a.id===''?-1:b.id===''?1:(order[a.group]-order[b.group])||(a.position-b.position)||a.leaf.localeCompare(b.leaf));
 const mapped=ATTR.filter(a=>a.id!==''&&(a.in||a.out)).length,links=ATTR.reduce((t,a)=>t+a.in+a.out,0);
 $('s-attr').textContent=mapped+' / '+num(r.columnsTotal);$('s-up').textContent=TOTAL.L;$('s-down').textContent=TOTAL.R;$('s-links').textContent=links;
 $('hub-img').src=logo(NODE);$('hub-img').onerror=function(){this.onerror=null;this.src=LOGOS+'default.svg';};
 $('hub-head-t').textContent=NODE.name;$('hub-head-s').textContent=[NODE.kind,NODE.source,NODE.qualifiedName].filter(Boolean).join(' · ');
 if(url(NODE.url)){$('hub-open').href=url(NODE.url);$('hub-open').style.display='';}
 $('hub-cap-t').textContent=tr('hubCaption',links);
 const none=num(r.columnsTotal)-mapped;$('hub-cap-s').textContent=none>0?tr('withoutLineage',pl(none,'attribute')):tr('allLineage');
 const hidden=(TOTAL.L-Object.keys(SYS.L).length)+(TOTAL.R-Object.keys(SYS.R).length);
 NOTE=(hidden>0?tr('notDrawn',pl(hidden,'lessLinked'),Object.keys(SYS.L).length,Object.keys(SYS.R).length):'')+(r.truncated&&hidden<=0?' '+tr('truncated'):'');
 if(!mapped&&!links){st.f='all';$('f').value='all';}
 render();
}
load();
