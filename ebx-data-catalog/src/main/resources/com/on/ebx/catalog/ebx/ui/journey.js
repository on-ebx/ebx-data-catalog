// Embedded by LineageJourneyPane: `data` is only the first page (the asset and its nearest neighbors, table level). Further neighbors and field links are fetched from the catalog REST API.
var host=root.querySelector('[data-canvas]'),detail=root.querySelector('[data-detail]'),
 zoom=root.querySelector('[data-zoom]'),columns=root.querySelector('[data-columns]'),
 direction=root.querySelector('[data-direction]'),table=root.querySelector('[data-table]'),
 ns='http://www.w3.org/2000/svg',expanded={},selected=null,level={},positions={},svg,width,height,
 transforms=root.querySelector('[data-transformations]'),fieldLimit={},fieldPageSize=20;
// audit D-23: L (the texts of the bundle, in the user's locale) is set by LineageJourneyPane
function tr(k){var s=L[k],a=arguments;if(s==null)return k;if(!/\{\d+\}/.test(s))return s;return s.replace(/''/g,"'").replace(/\{(\d+)\}/g,function(m,i){var v=a[+i+1];return v===undefined?m:String(v);});}
function el(tag,attrs,parent,text){var e=document.createElementNS(ns,tag);Object.keys(attrs||{}).forEach(function(k){e.setAttribute(k,attrs[k]);});if(text!==undefined)e.textContent=text;if(parent)parent.appendChild(e);return e;}
// audit D-26: a colour written 'var(--ebx-<token>,<fallback>)' is the perspective's (the screen's :root tokens), else the fallback;
// SVG attributes take no var(), so the drawing resolves it here.
function themed(v){var m=/^var\((--ebx-[a-z-]+),\s*([^)]+)\)$/.exec(v);if(!m)return v;try{var s=getComputedStyle(document.documentElement).getPropertyValue(m[1]).trim();return s||m[2];}catch(e){return m[2];}}
var level={},downstream={},upstream={},byId={},edgeIds={},cursor={},busy={},fieldPairs={},REST='/ebx-data-catalog/rest/v1',PAGE=25;
// Reapply perspective routing to every node, including those loaded later.
var perspectivePath=/\/ui\/custom\/([^/]+)\//.exec(window.top.location.pathname);
function fixUrl(n){if(perspectivePath&&n.url)n.url=n.url.replace('/ui/advanced/data/','/ui/custom/'+perspectivePath[1]+'/data/');}
function ingestNodes(list){(list||[]).forEach(function(n){var old=byId[n.id];if(old){['upCount','downCount'].forEach(function(k){if(n[k]!==undefined)old[k]=Math.max(old[k]||0,n[k]);});return;}n.columns=n.columns||[];fixUrl(n);byId[n.id]=n;data.nodes.push(n);});}
function ingestEdges(list){(list||[]).forEach(function(e){var key=e.id||[e.from,e.fromColumn,e.to,e.toColumn].join('|');if(edgeIds[key]||!byId[e.from]||!byId[e.to])return;edgeIds[key]=true;data.edges.push(e);});}
// Layers = dependency distance from the asset over the edges loaded so far; a node reached only through another (a source of a downstream asset) sits one layer beyond it.
function computeLevels(){level={};level[data.focus]=0;var out={},inn={},adj={};
 data.edges.forEach(function(e){(out[e.from]||(out[e.from]=[])).push(e.to);(inn[e.to]||(inn[e.to]=[])).push(e.from);(adj[e.from]||(adj[e.from]=[])).push({o:e.to,d:1});(adj[e.to]||(adj[e.to]=[])).push({o:e.from,d:-1});});
 function bfs(map,sign){var seen={},front=[data.focus];seen[data.focus]=true;for(var d=1;d<=40&&front.length;d++){var next=[];front.forEach(function(id){(map[id]||[]).forEach(function(b){if(!seen[b]){seen[b]=true;next.push(b);if(level[b]===undefined)level[b]=sign*d;}});});front=next;}}
 bfs(out,1);bfs(inn,-1);
 var queue=Object.keys(level);while(queue.length){var id=queue.shift();(adj[id]||[]).forEach(function(x){if(level[x.o]===undefined){level[x.o]=level[id]+x.d;queue.push(x.o);}});}
 upstream={};downstream={};data.nodes.forEach(function(n){var l=level[n.id]||0;if(l<=0)upstream[n.id]=true;if(l>=0)downstream[n.id]=true;});}
function neighborSets(){var up={},down={};data.edges.forEach(function(e){(up[e.to]||(up[e.to]={}))[e.from]=true;(down[e.from]||(down[e.from]={}))[e.to]=true;});return {up:up,down:down};}
function remaining(n,dir,sets){if(n['done_'+dir])return 0;var have=Object.keys((sets[dir]||{})[n.id]||{}).length;return Math.max(0,((dir==='up'?n.upCount:n.downCount)||0)-have);}
function visibleEdge(e){return !(e.id&&e.id.charAt(0)==='t'&&fieldPairs[e.from+'|'+e.to]);}
// audit D-23: a refusal shows the route's own message (in the user's locale), the status only when there is none
function request(path){return fetch(REST+path,{credentials:'same-origin',headers:{'Accept':'application/json'}}).then(function(r){if(!r.ok)return r.json().then(function(b){return b&&b.error;},function(){return null;}).then(function(m){throw new Error(m||'HTTP '+r.status);});return r.json();});}
function expand(id,dir){var key=id+':'+dir,n=byId[id];if(busy[key])return;busy[key]=true;var name=n.name||id;
 detail.textContent=tr(dir==='up'?'loadingUp':'loadingDown',name);draw();
 request('/lineage/neighbors?asset='+encodeURIComponent(id)+'&direction='+dir+'&offset='+(cursor[key]||0)+'&limit='+PAGE).then(function(r){
  var known=data.nodes.length;ingestNodes(r.nodes);ingestEdges(r.edges);var added=data.nodes.length-known;cursor[key]=r.next;if(r.next<0)n['done_'+dir]=true;
  detail.textContent=tr(dir==='up'?'loadedUp':'loadedDown',added,name)+(r.next<0?' '+tr('noMore'):'')+(r.truncated?' '+tr('truncated'):'');
 }).catch(function(err){detail.textContent=tr('loadFailed',err.message);}).then(function(){busy[key]=false;computeLevels();draw();});}
function loadFields(id){var n=byId[id];if(!n||n.fieldsLoaded||busy['f'+id]||typeof fetch!=='function')return Promise.resolve();busy['f'+id]=true;
 return request('/lineage/links?asset='+encodeURIComponent(id)+'&limit=300').then(function(r){
  Object.keys(r.columns||{}).forEach(function(a){var t=byId[a];if(!t)return;r.columns[a].forEach(function(c){if(!t.columns.some(function(x){return x.id===c.id;}))t.columns.push(c);});t.columns.sort(function(x,y){return x.name.localeCompare(y.name);});});
  var skipped=r.edges.filter(function(e){return !byId[e.from]||!byId[e.to];}).length;ingestEdges(r.edges);n.fieldsLoaded=true;
  if(skipped||r.truncated)detail.textContent=(skipped?tr('fieldsElsewhere',skipped,n.name||id)+' ':'')+(r.truncated?tr('fieldsCut',r.edges.length):'');
 }).catch(function(err){detail.textContent=tr('fieldsFailed',err.message);}).then(function(){busy['f'+id]=false;});}
var initial={nodes:data.nodes,edges:data.edges};data.nodes=[];data.edges=[];ingestNodes(initial.nodes);ingestEdges(initial.edges);
var firstPage=data.next||{up:-1,down:-1};cursor[data.focus+':up']=firstPage.up;cursor[data.focus+':down']=firstPage.down;if(firstPage.up<0)byId[data.focus].done_up=true;if(firstPage.down<0)byId[data.focus].done_down=true;
computeLevels();
function label(id,column){var n=byId[id];if(!n)return id;var c=n.columns.filter(function(c){return c.id===column;})[0];return n.name+(c?' · '+c.name:'');}
function transformationText(e){return e.transformationType==='IDENTITY'?tr('identity'):(e.transformation||tr('notReported'));}
function describe(e){if(e.links!==undefined){detail.textContent=tr('tableEdge',label(e.from),label(e.to),e.links,e.origin==='MIXED'?tr('several'):e.origin||tr('unknown'),e.job||tr('notReported'));return;}detail.textContent=tr('fieldEdge',label(e.from,e.fromColumn),label(e.to,e.toColumn),e.origin||tr('unknown'),e.job||tr('notReported'),transformationText(e),e.annotation||tr('none'));}
function interactive(e,callback){e.setAttribute('tabindex','0');e.setAttribute('role','button');e.addEventListener('click',callback);e.addEventListener('keydown',function(k){if(k.key==='Enter'||k.key===' '){k.preventDefault();callback();}});}
function highlight(){var hits={},front=[];if(selected){if(selected.edge!==undefined)hits[selected.edge]=true;else{
 front=[{id:selected.id,column:selected.column}];var seen={};while(front.length){var p=front.shift(),key=p.id+':'+(p.column||'*');if(seen[key])continue;seen[key]=true;data.edges.forEach(function(e,i){if((e.from===p.id&&(!p.column||e.fromColumn===p.column))||(e.to===p.id&&(!p.column||e.toColumn===p.column))){hits[i]=true;front.push({id:e.from,column:e.fromColumn},{id:e.to,column:e.toColumn});}});}}}
 host.querySelectorAll('[data-edge]').forEach(function(p){var active=!selected||hits[p.getAttribute('data-edge')];p.setAttribute('opacity',active?'1':'.12');p.setAttribute('stroke-width',selected&&active?'3':'1.5');});
 host.querySelectorAll('[data-node]').forEach(function(g){var id=g.getAttribute('data-node'),active=!selected||selected.id===id;Object.keys(hits).forEach(function(i){var e=data.edges[i];if(e.from===id||e.to===id)active=true;});g.setAttribute('opacity',active?'1':'.35');});
}
function scale(){if(svg){svg.setAttribute('width',width*zoom.value/100);svg.setAttribute('height',height*zoom.value/100);}}
// audit D-26: the graph works with the keyboard. One asset card at a time is in the tab order (roving tabindex);
// arrows move to the card above or below in the same layer, or to the nearest card of the next layer left or right;
// Enter opens the asset, Space selects it (highlights its paths), F shows or hides its fields. Origins are told by the
// line pattern and named in each link's label, never by colour alone.
var focusId=null,nodeEls={};
function originText(o){return o?(L['origin.'+o]!=null?tr('origin.'+o):o):tr('unknownOrigin');}
function layerText(l){return l===0?tr('layerFocus'):tr(l<0?'layerUp':'layerDown',Math.abs(l));}
function moveTo(id){var g=nodeEls[id];if(!g)return;Object.keys(nodeEls).forEach(function(k){nodeEls[k].setAttribute('tabindex',k===id?'0':'-1');});focusId=id;if(typeof g.focus==='function')g.focus();}
function neighbour(id,key){var p=positions[id];if(!p)return null;var best=null,score=Infinity;
 Object.keys(positions).forEach(function(k){if(k===id)return;var q=positions[k],dx=q.x-p.x,dy=q.y-p.y,d;
  if(key==='ArrowUp'||key==='ArrowDown'){if(dx!==0||(key==='ArrowUp'?dy>=0:dy<=0))return;d=Math.abs(dy);}
  else{if(key==='ArrowLeft'?dx>=0:dx<=0)return;d=Math.abs(dx)*10+Math.abs(dy);}
  if(d<score){score=d;best=k;}});return best;}
function draw(){var hadFocus=typeof host.contains==='function'&&typeof document.activeElement!=='undefined'&&document.activeElement&&host.contains(document.activeElement);host.textContent='';nodeEls={};positions={};fieldPairs={};data.edges.forEach(function(e){if(e.id&&e.id.charAt(0)==='e')fieldPairs[e.from+'|'+e.to]=true;});var sets=neighborSets(),buckets={},min=0,max=0;
 data.nodes.forEach(function(n){if(direction.value==='up'&&!upstream[n.id]||direction.value==='down'&&!downstream[n.id])return;var l=level[n.id]||0;min=Math.min(min,l);max=Math.max(max,l);(buckets[l]||(buckets[l]=[])).push(n);});
 var spacing=columns.checked&&transforms.checked?540:370;
 height=350;Object.keys(buckets).forEach(function(k){var y=60;buckets[k].sort(function(a,b){return (a.name||'').localeCompare(b.name||'');}).forEach(function(n){var open=columns.checked&&expanded[n.id]===true,visible=n.columns.slice(0,fieldLimit[n.id]||fieldPageSize),more=visible.length<n.columns.length,remUp=remaining(n,'up',sets),remDown=remaining(n,'down',sets),extra=remUp>0||remDown>0?24:0,h=82+extra+(open?visible.length*25+(more?28:0):0);positions[n.id]={x:35+(+k-min)*spacing,y:y,h:h,open:open,visible:visible,more:more,columns:{},extra:extra,remUp:remUp,remDown:remDown};visible.forEach(function(c,i){positions[n.id].columns[c.id]=y+94+extra+i*25;});y+=h+35;});height=Math.max(height,y+20);});
 width=(max-min+1)*spacing;svg=el('svg',{viewBox:'0 0 '+width+' '+height,'aria-label':tr('graph')},host);scale();
 Object.keys(buckets).forEach(function(k){el('text',{x:35+(+k-min)*spacing,y:28,class:'fj-layer'},svg,+k===0?tr('layerFocus'):tr(+k<0?'layerUp':'layerDown',Math.abs(+k)));});
 data.edges.forEach(function(e,i){var a=positions[e.from],b=positions[e.to];if(!a||!b||!visibleEdge(e))return;var x=a.x+265,y=a.open&&a.columns[e.fromColumn]!==undefined?a.columns[e.fromColumn]:a.y+40,xx=b.x,yy=b.open&&b.columns[e.toColumn]!==undefined?b.columns[e.toColumn]:b.y+40,bend=Math.max(55,Math.abs(xx-x)/2),color=e.origin==='DECLARED'?'#b873bc':e.origin==='INFERRED'?'#d39b3f':e.origin?'#8a7bd3':'#9aa5b4';
 var path=el('path',{d:'M '+x+' '+y+' C '+(x+bend)+' '+y+' '+(xx-bend)+' '+yy+' '+xx+' '+yy,fill:'none',stroke:color,'stroke-width':1.5,'stroke-dasharray':e.origin==='DECLARED'?'7 4':e.origin==='INFERRED'?'2 4':e.origin?'':'9 3 2 3','data-edge':i,'aria-label':tr('edgeTo',label(e.from,e.fromColumn),label(e.to,e.toColumn))+' · '+originText(e.origin)},svg);el('title',{},path,(e.job||tr('noJob'))+' · '+(e.transformationType==='IDENTITY'?tr('identity'):(e.transformation||tr('noTransformation')))+' · '+(e.origin||tr('unknownOrigin')));interactive(path,function(){selected={edge:i};describe(e);highlight();});el('circle',{cx:xx,cy:yy,r:3,fill:color},svg);
 });
 // Show transformation cards only for revealed field pairs; details retain the full expression. An IDENTITY edge stays a plain link (no card): it is not missing information, it was reported as copied as is.
 var cardSlots={};
 if(columns.checked&&transforms.checked)data.edges.forEach(function(e,i){var a=positions[e.from],b=positions[e.to];if(!a||!b||!visibleEdge(e)||!a.open||!b.open||a.columns[e.fromColumn]===undefined||b.columns[e.toColumn]===undefined||e.transformationType==='IDENTITY')return;
 var cx=(a.x+265+b.x)/2,cy=(a.columns[e.fromColumn]+b.columns[e.toColumn])/2,key=Math.round(cx),slots=cardSlots[key]||(cardSlots[key]=[]);while(slots.some(function(y){return Math.abs(y-cy)<48;}))cy+=48;slots.push(cy);height=Math.max(height,cy+55);
 var original=svg.querySelector('path[data-edge="'+i+'"]');if(original)original.style.display='none';
 var g=el('g',{'data-edge':i,'aria-label':tr('transformationLabel',e.transformation||tr('notReported'))},svg);
 el('path',{d:'M '+(a.x+265)+' '+a.columns[e.fromColumn]+' Q '+cx+' '+a.columns[e.fromColumn]+' '+cx+' '+cy+' T '+b.x+' '+b.columns[e.toColumn],fill:'none',stroke:themed('var(--ebx-main-ink,#a797bd)'),'stroke-dasharray':e.origin==='DECLARED'?'7 4':e.origin==='INFERRED'?'2 4':''},g);
 el('rect',{x:cx-100,y:cy-20,width:200,height:40,rx:6,fill:'white',stroke:themed('var(--ebx-main-ink,#b3a0d0)')},g);el('text',{x:cx-90,y:cy-5,class:'fj-column'},g,'⚙ '+tr('transformation'));el('text',{x:cx-90,y:cy+12,class:'fj-column'},g,(e.transformation||tr('notReported')).slice(0,28));el('title',{},g,e.transformation||tr('transformationNotReported'));interactive(g,function(){selected={edge:i};describe(e);highlight();});
 });
 svg.setAttribute('viewBox','0 0 '+width+' '+height);scale();
 if(focusId===null||!positions[focusId])focusId=positions[data.focus]?data.focus:Object.keys(positions)[0]||null;
 Object.keys(positions).forEach(function(id){var n=byId[id],p=positions[id],g=el('g',{'data-node':id,tabindex:id===focusId?'0':'-1',role:'group','aria-label':tr('nodeLabel',n.name||id,n.source||tr('unknownSource'),n.kind||'',layerText(level[id]||0))},svg),focus=id===data.focus;nodeEls[id]=g;
 g.addEventListener('focus',function(){focusId=id;});
 g.addEventListener('keydown',function(k){if(k.target!==g)return;var to=/^Arrow/.test(k.key)?neighbour(id,k.key):null;
  if(to){k.preventDefault();moveTo(to);}
  else if(k.key==='Enter'){k.preventDefault();openNode(id);}
  else if(k.key===' '){k.preventDefault();selected={id:id};detail.textContent=tr('nodeSelected',n.name||id,n.source,n.kind);highlight();}
  else if(k.key==='f'||k.key==='F'){k.preventDefault();columns.checked=true;var opening=!positions[id].open;expanded[id]=opening;draw();if(opening&&!n.fieldsLoaded)loadFields(id).then(draw);}
  else if(k.key==='Home'){k.preventDefault();moveTo(data.focus);}});
 el('rect',{x:p.x,y:p.y,width:265,height:p.h,rx:7,fill:focus?themed('var(--ebx-selection,#f0e9fc)'):'white',stroke:focus?themed('var(--ebx-main-ink,#9572cd)'):'#dfe3ef','stroke-width':focus?2:1,class:'fj-card'},g);
 var image=el('image',{x:p.x+12,y:p.y+15,width:25,height:25,href:n.logo},g);image.addEventListener('error',function(){image.remove();});
 var title=el('text',{x:p.x+47,y:p.y+26,class:'fj-name'},g,(n.name||id).slice(0,27));el('title',{},title,n.name||id);interactive(title,function(){selected={id:id};detail.textContent=tr('nodeSelected',n.name||id,n.source,n.kind);highlight();});
 el('text',{x:p.x+47,y:p.y+44,class:'fj-source'},g,(n.source||tr('unknownSource')).slice(0,34));
 var toggle=el('text',{x:p.x+12,y:p.y+68,class:'fj-toggle'},g,(p.open?'▾ ':'▸ ')+(n.fieldsLoaded?tr('mappedFields',n.columns.length):n.columns.length?tr('mappedFieldsMore',n.columns.length):tr('showFields')));interactive(toggle,function(){columns.checked=true;var opening=!p.open;expanded[id]=opening;draw();if(opening&&!n.fieldsLoaded)loadFields(id).then(draw);});
 if(p.remUp>0){var mu=el('text',{x:p.x+12,y:p.y+90,class:'fj-toggle'},g,'\u25c2 '+tr('moreUp',p.remUp));el('title',{},mu,tr('loadNextUp',n.name||id));interactive(mu,function(){expand(id,'up');});}
 if(p.remDown>0){var md=el('text',{x:p.x+253,y:p.y+90,class:'fj-toggle','text-anchor':'end'},g,tr('moreDown',p.remDown)+' \u25b8');el('title',{},md,tr('loadNextDown',n.name||id));interactive(md,function(){expand(id,'down');});}
 var link=el('g',{'aria-label':tr('openPreview',n.name||id)},g);el('text',{x:p.x+216,y:p.y+68,class:'fj-toggle'},link,tr('open')+' ↗');
 interactive(link,function(){openNode(id);});
 if(p.open)p.visible.forEach(function(c){var cy=p.columns[c.id],row=el('g',{},g);el('rect',{x:p.x+6,y:cy-12,width:253,height:24,rx:3,fill:selected&&selected.id===id&&selected.column===c.id?themed('var(--ebx-selection,#e1f4f7)'):'#fafbfe'},row);el('text',{x:p.x+14,y:cy+4,class:'fj-column'},row,'◇ '+c.name.slice(0,34));interactive(row,function(){selected={id:id,column:c.id};data.edges.forEach(function(e){var other=e.from===id&&e.fromColumn===c.id?e.to:e.to===id&&e.toColumn===c.id?e.from:null;if(other&&byId[other]){expanded[other]=true;var cid=other===e.to?e.toColumn:e.fromColumn,index=byId[other].columns.findIndex(function(v){return v.id===cid;});fieldLimit[other]=Math.max(fieldLimit[other]||fieldPageSize,index+1);}});detail.textContent=tr('tracing',label(id,c.id));draw();});});
 if(p.open&&p.more){var more=el('text',{x:p.x+14,y:p.y+p.h-10,class:'fj-toggle'},g,tr('nextFields',fieldPageSize));interactive(more,function(){fieldLimit[id]=(fieldLimit[id]||fieldPageSize)+fieldPageSize;draw();});}
 });if(!data.edges.length)detail.textContent=tr('noRelationships');highlight();renderTable();
 if(hadFocus&&focusId&&nodeEls[focusId]&&typeof nodeEls[focusId].focus==='function')nodeEls[focusId].focus();
}
function openNode(id){var n=byId[id];if(typeof previews!=='undefined'&&typeof previews[id]==='function'){previews[id]();}else if(n&&n.url&&/^\/(?!\/)/.test(n.url)){window.top.location.href=n.url;}else{detail.textContent=tr('previewUnavailable');}}
function renderTable(){table.textContent='';var t=document.createElement('table');table.appendChild(t);var header=t.insertRow();['from','to','origin','job','transformation','annotation'].forEach(function(v){var c=document.createElement('th');c.textContent=tr('col.'+v);header.appendChild(c);});data.edges.forEach(function(e){if(!positions[e.from]||!positions[e.to]||!visibleEdge(e))return;var row=t.insertRow();[label(e.from,e.fromColumn),label(e.to,e.toColumn),e.origin||tr('unknown'),e.job||'—',e.transformation||'—',e.annotation||'—'].forEach(function(v){row.insertCell().textContent=v;});});}
 columns.onchange=draw;transforms.onchange=draw;
 root.querySelector('[data-expand]').onclick=function(){columns.checked=true;data.nodes.forEach(function(n){expanded[n.id]=true;});draw();Promise.all(data.nodes.filter(function(n){return !n.fieldsLoaded;}).slice(0,12).map(function(n){return loadFields(n.id);})).then(draw);};
 root.querySelector('[data-collapse]').onclick=function(){expanded={};draw();};
 var separate=root.querySelector('[data-separate]'),separateLinks=Array.from(document.querySelectorAll('a')).filter(function(a){return a.textContent.trim()===(L.lineageTab||'');});
 function separateVisibility(){separateLinks.forEach(function(a){a.hidden=!separate.checked;a.style.display=separate.checked?'':'none';});}
 separate.onchange=separateVisibility;separateVisibility();
 zoom.oninput=scale;direction.onchange=function(){selected=null;detail.textContent=tr('showing',direction.options[direction.selectedIndex].text);draw();};
root.querySelector('[data-clear]').onclick=function(){selected=null;detail.textContent=tr('cleared');draw();};
root.querySelector('[data-fit]').onclick=function(){zoom.value=Math.max(20,Math.min(100,Math.floor(host.clientWidth/width*100)));scale();host.scrollLeft=0;host.scrollTop=0;};
root.querySelector('[data-view]').onclick=function(){table.hidden=!table.hidden;host.hidden=!table.hidden;};
// Move only the existing pane into a modal: never clone the graph or navigate the asset.
var expandPane=document.createElement('button'),paneDialog=null,paneMarker=null,paneStyles=[],paneScroll=null;
expandPane.type='button';expandPane.textContent='⛶ '+tr('expandPane');expandPane.setAttribute('aria-expanded','false');
expandPane.setAttribute('data-expand-pane','true');
root.querySelector('.fj-toolbar').appendChild(expandPane);
function saveStyle(element,style){paneStyles.push({element:element,style:element.getAttribute('style')});Object.keys(style).forEach(function(k){element.style.setProperty(k,style[k],'important');});}
function restorePane(){if(!paneDialog)return;var dialog=paneDialog;paneDialog=null;paneMarker.parentNode.insertBefore(root,paneMarker);paneMarker.remove();dialog.close();dialog.remove();paneStyles.reverse().forEach(function(s){if(s.style===null)s.element.removeAttribute('style');else s.element.setAttribute('style',s.style);});paneStyles=[];expandPane.textContent='⛶ '+tr('expandPane');expandPane.setAttribute('aria-expanded','false');host.scrollLeft=paneScroll.left;host.scrollTop=paneScroll.top;expandPane.focus();}
expandPane.onclick=function(){
 if(window.ftToggleExpandContainer){window.ftToggleExpandContainer(data.focus);return;}
 if(paneDialog){restorePane();return;}
 paneScroll={left:host.scrollLeft,top:host.scrollTop};paneMarker=document.createComment('lineage pane position');root.parentNode.insertBefore(paneMarker,root);
 paneDialog=document.createElement('dialog');paneDialog.setAttribute('aria-label',tr('expandedPane'));paneDialog.style.cssText='position:fixed;inset:0;margin:0;padding:0;border:0;width:100vw;height:100vh;max-width:none;max-height:none;background:white;overflow:auto;';
 document.body.appendChild(paneDialog);paneDialog.appendChild(root);
 try{var frame=window.frameElement;if(frame){for(var parent=frame.parentElement;parent;parent=parent.parentElement)saveStyle(parent,{'transform':'none','filter':'none','perspective':'none','contain':'none','overflow':'visible','z-index':'2147483646'});saveStyle(frame,{'position':'fixed','inset':'0','width':'100vw','height':'100vh','max-width':'none','max-height':'none','z-index':'2147483647','background':'white'});}}catch(ignore){}
 saveStyle(root,{'box-sizing':'border-box','min-height':'100vh','background':'white'});saveStyle(host,{'max-height':'none','height':'calc(100vh - 270px)','min-height':'300px'});
 paneDialog.addEventListener('cancel',function(e){e.preventDefault();restorePane();});paneDialog.showModal();expandPane.textContent='⛶ '+tr('restorePane');expandPane.setAttribute('aria-expanded','true');expandPane.focus();
};
var pan=null;host.addEventListener('pointerdown',function(e){if(e.target===host||e.target===svg){pan={x:e.clientX,y:e.clientY,left:host.scrollLeft,top:host.scrollTop};host.setPointerCapture(e.pointerId);}});host.addEventListener('pointermove',function(e){if(pan){host.scrollLeft=pan.left+pan.x-e.clientX;host.scrollTop=pan.top+pan.y-e.clientY;}});host.addEventListener('pointerup',function(){pan=null;});host.addEventListener('pointercancel',function(){pan=null;});
draw();
if(typeof window!=="undefined"&&window.addEventListener){window.addEventListener("resize",function(){try{draw();}catch(e){}});}
if(typeof IntersectionObserver!=="undefined"&&root){
 try{
  var obs=new IntersectionObserver(function(entries){entries.forEach(function(entry){if(entry.isIntersecting){try{draw();}catch(e){}}});},{threshold:0.05});
  obs.observe(root);
 }catch(e){}
}
root.ftRedraw=draw;
