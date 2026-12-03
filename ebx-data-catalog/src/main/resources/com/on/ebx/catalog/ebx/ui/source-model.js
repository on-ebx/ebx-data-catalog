// Embedded by SourceModelPane, which sets: root (the tab's section), cfg ({model, assetBase}) and L (the texts of the bundle, in
// the user's locale). A read-only diagram of the source as the catalog knows it: one card per table with its columns, grouped by
// schema, and the relations between them (declared by the source, or deduced from column names and drawn differently). The data is
// asked for when the tab is first shown (GET /v1/sources/{id}/model); nothing is written anywhere.
function tr(k){var s=L[k],a=arguments;if(s==null)return k;if(!/\{\d+\}/.test(s))return s;return s.replace(/''/g,"'").replace(/\{(\d+)\}/g,function(m,i){var v=a[+i+1];return v==null?'':v;});}

// -- pure: geometry and layout, no DOM (tools/test_source_model.cjs runs this part alone)
var CARD_W=236,HEAD_H=30,ROW_H=22,ROWS_MAX=12,GAP_X=44,GAP_Y=30,PAD=22,PAD_TOP=36,GROUP_GAP=56,WRAP_W=1700,SCHEMAS_MAX=40;

/** The columns a card shows: all of them when the card is opened in full, the keys and linked columns only when asked, else the keys and the linked columns first, up to ROWS_MAX, in their order. */
function visibleColumns(table,linked,keysOnly,expanded){
 var cols=table.columns||[],keep=[],i;
 // 2026-12-03: a planned column is what the reader came to see: kept like a key, never cut by the row limit
 function isLinked(c){return !!(c.planned||linked&&linked[table.key+'\n'+c.name]);}
 if(expanded||(!keysOnly&&cols.length<=ROWS_MAX)){for(i=0;i<cols.length;i++)keep.push(i);}
 else if(keysOnly){for(i=0;i<cols.length;i++)if(cols[i].pk||isLinked(cols[i]))keep.push(i);}
 else{
  for(i=0;i<cols.length&&keep.length<ROWS_MAX;i++)if(cols[i].pk||isLinked(cols[i]))keep.push(i);
  for(i=0;i<cols.length&&keep.length<ROWS_MAX;i++)if(keep.indexOf(i)<0)keep.push(i);
  keep.sort(function(a,b){return a-b;});
 }
 // more: the columns the card leaves out; less: the card was opened in full and can be folded back
 return {rows:keep,more:cols.length-keep.length+(table.moreColumns||0),less:!!expanded&&(keysOnly||cols.length>ROWS_MAX)};
}
function cardHeight(vis){return HEAD_H+(vis.rows.length+(vis.more>0?1:0)+(vis.less?1:0))*ROW_H+6;}

/** The y of a column on its card (the middle of its row); the "more" row when it is not shown; the header when unknown. */
function anchorY(table,vis,column){
 if(column==null)return HEAD_H/2;
 var cols=table.columns||[];
 for(var r=0;r<vis.rows.length;r++)if(cols[vis.rows[r]].name===column)return HEAD_H+r*ROW_H+ROW_H/2;
 return vis.more>0?HEAD_H+vis.rows.length*ROW_H+ROW_H/2:HEAD_H/2;
}

/**
 * Where each table goes: tables of one schema together, the linked ones next to each other (a walk of the relations from the most
 * linked table), packed in columns of even height; the schemas side by side, wrapped so that the whole has about the shape of the
 * place it is drawn in (aspect = width / height; 1.5 when not given). Answers {pos:{key:{x,y}}}.
 */
function layout(tables,relations,heightOf,aspect){
 var groups={},order=[],pos={},blocks=[],area=0,widest=0;
 tables.forEach(function(t){var g=t.schema||'';if(!groups[g]){groups[g]=[];order.push(g);}groups[g].push(t);});
 var near={};
 (relations||[]).forEach(function(r){if(r.from===r.to)return;(near[r.from]=near[r.from]||[]).push(r.to);(near[r.to]=near[r.to]||[]).push(r.from);});
 order.forEach(function(g){
  var list=groups[g],inGroup={},seen={},walk=[];
  list.forEach(function(t){inGroup[t.key]=t;});
  var byDegree=list.slice().sort(function(a,b){return (near[b.key]||[]).length-(near[a.key]||[]).length;});
  byDegree.forEach(function(start){
   if(seen[start.key])return;var queue=[start];seen[start.key]=1;
   while(queue.length){var t=queue.shift();walk.push(t);(near[t.key]||[]).forEach(function(k){if(inGroup[k]&&!seen[k]){seen[k]=1;queue.push(inGroup[k]);}});}
  });
  // as many columns as give the block about the wanted shape: a schema of forty tables is drawn wide, not as a tall strip
  var sumH=0;walk.forEach(function(t){sumH+=heightOf(t)+GAP_Y;});
  var n=Math.max(1,Math.min(8,walk.length,Math.round(Math.sqrt((aspect>0?aspect:1.5)*sumH/(CARD_W+GAP_X))))),heights=[],c;
  for(c=0;c<n;c++)heights.push(0);
  var placed=[];
  walk.forEach(function(t){
   var best=0;for(c=1;c<n;c++)if(heights[c]<heights[best]-1)best=c;
   placed.push({t:t,c:best,y:heights[best]});heights[best]+=heightOf(t)+GAP_Y;
  });
  var w=PAD*2+n*CARD_W+(n-1)*GAP_X,h=PAD_TOP+PAD+Math.max.apply(null,heights)-GAP_Y;
  blocks.push({placed:placed,w:w,h:h});area+=(w+GROUP_GAP)*(h+GROUP_GAP);if(w>widest)widest=w;
 });
 var wrap=Math.max(widest,Math.min(WRAP_W*3,Math.sqrt(area*(aspect>0?aspect:1.5))*1.08)),x0=0,y0=0,rowH=0;
 blocks.forEach(function(b){
  if(x0>0&&x0+b.w>wrap){x0=0;y0+=rowH+GROUP_GAP;rowH=0;}
  b.placed.forEach(function(p){pos[p.t.key]={x:x0+PAD+p.c*(CARD_W+GAP_X),y:y0+PAD_TOP+p.y};});
  x0+=b.w+GROUP_GAP;if(b.h>rowH)rowH=b.h;
 });
 return {pos:pos};
}

/** The box around the tables of each schema: [{name,x,y,w,h,count}]. */
function groupBoxes(tables,pos,heightOf){
 var by={},out=[];
 tables.forEach(function(t){var p=pos[t.key];if(!p)return;var g=t.schema||'',b=by[g];
  if(!b){b=by[g]={name:g,x1:p.x,y1:p.y,x2:p.x+CARD_W,y2:p.y+heightOf(t),count:0};out.push(b);}
  b.count++;if(p.x<b.x1)b.x1=p.x;if(p.y<b.y1)b.y1=p.y;if(p.x+CARD_W>b.x2)b.x2=p.x+CARD_W;if(p.y+heightOf(t)>b.y2)b.y2=p.y+heightOf(t);});
 return out.map(function(b){return {name:b.name,count:b.count,x:b.x1-PAD,y:b.y1-PAD_TOP,w:b.x2-b.x1+PAD*2,h:b.y2-b.y1+PAD_TOP+PAD};});
}

/**
 * The line of one relation, with right angles: from the side of the column's row to the side of the target (its key row, or its
 * header). Answers {d, ax, ay, dir}: the SVG path and where its arrow head goes (dir 1: pointing right, -1: pointing left).
 */
function route(a,ay,b,by,lane){
 var off=10+(lane%5)*7,r=6,sx,tx,mx,dir;
 function elbow(x1,y1,xm,x2,y2){
  if(Math.abs(y2-y1)<2)return 'M'+x1+' '+y1+' H'+x2;
  var s1=xm>x1?1:-1,s2=x2>xm?1:-1,v=y2>y1?1:-1,rr=Math.min(r,Math.abs(y2-y1)/2,Math.abs(xm-x1),Math.abs(x2-xm));
  return 'M'+x1+' '+y1+' H'+(xm-s1*rr)+' Q'+xm+' '+y1+' '+xm+' '+(y1+v*rr)+' V'+(y2-v*rr)+' Q'+xm+' '+y2+' '+(xm+s2*rr)+' '+y2+' H'+x2;
 }
 if(a.x+CARD_W+24<=b.x){sx=a.x+CARD_W;tx=b.x;mx=Math.round((sx+tx)/2)+((lane%5)-2)*5;dir=1;}
 else if(b.x+CARD_W+24<=a.x){sx=a.x;tx=b.x+CARD_W;mx=Math.round((sx+tx)/2)+((lane%5)-2)*5;dir=-1;}
 else{sx=a.x+CARD_W;tx=b.x+CARD_W;mx=Math.max(sx,tx)+off+8;dir=-1;}
 return {d:elbow(sx,ay,mx,tx,by),ax:tx,ay:by,dir:dir};
}
// -- end pure

var NS='http://www.w3.org/2000/svg',shell=root.querySelector('[data-sm-shell]'),
 model=null,tables=[],byKey={},pos={},vis={},expanded={},linked={},relations=[],
 opt={keysOnly:false,deduced:true},sel={table:null,column:null},scale=1,tx=24,ty=24,generation=0,
 tree,stage,canvas,edges,mini,props,schemaBox,search,status;

function h(tag,cls,text){var e=document.createElement(tag);if(cls)e.className=cls;if(text!=null)e.textContent=text;return e;}
function add(parent){for(var i=1;i<arguments.length;i++)if(arguments[i])parent.appendChild(arguments[i]);return parent;}
function clear(e){e.textContent='';}
function svg(tag,attrs){var e=document.createElementNS(NS,tag);for(var k in attrs)e.setAttribute(k,attrs[k]);return e;}
function btn(cls,label,title,click){var b=h('button',cls,label);b.type='button';if(title){b.title=title;b.setAttribute('aria-label',title);}b.onclick=click;return b;}
function heightOf(t){return cardHeight(vis[t.key]);}
/** The type as a card writes it: the source's own, in its short spelling (character varying(80) reads varchar(80)). */
function typeText(c){var t=(c.nativeType||c.type||'').toLowerCase().replace(/^list<foreignkey -> .*/,'list<fk>').replace(/^foreignkey -> .*/,'foreign key')
  .replace('character varying','varchar').replace('character large object','clob').replace('binary large object','blob').replace('character','char')
  .replace('timestamp with time zone','timestamptz').replace('double precision','double').replace(/,\s*(computed|auto-increment)/g,'');
 return t.length>16?t.substring(0,15)+'…':t;}
function shownRelations(){return relations.filter(function(r){return opt.deduced||r.kind!=='NAMED';});}

function build(){
 clear(shell);
 var left=h('aside','ftsm-tree');
 search=h('input','ftsm-search');search.type='search';search.placeholder=tr('search');search.setAttribute('aria-label',tr('search'));search.oninput=function(){drawSchemas();drawTree();};
 schemaBox=h('div','ftsm-schemas');tree=h('div','ftsm-tables');
 add(left,search,schemaBox,tree);
 stage=h('div','ftsm-stage');
 var tools=h('div','ftsm-tools');
 add(tools,btn('',tr('tool.layout'),tr('tool.layout.title'),function(){arrange();fit();}),
  btn('',tr('tool.fit'),tr('tool.fit.title'),fit),
  btn('ftsm-ico','−',tr('tool.zoomOut'),function(){zoom(1/1.2);}),btn('ftsm-ico','+',tr('tool.zoomIn'),function(){zoom(1.2);}),
  toggle('keysOnly',tr('tool.keysOnly')),toggle('deduced',tr('tool.deduced')),
  btn('',tr('tool.full'),tr('tool.full.title'),function(){root.classList.toggle('ftsm-full');setTimeout(fit,30);}));
 canvas=h('div','ftsm-canvas');edges=svg('svg',{'class':'ftsm-edges'});
 mini=h('div','ftsm-mini');status=h('div','ftsm-status');
 add(stage,canvas,tools,mini,status);
 props=h('aside','ftsm-props');
 add(shell,left,stage,props);
 stage.addEventListener('pointerdown',panStart);
 stage.addEventListener('wheel',function(e){if(!(e.ctrlKey||e.metaKey)&&!root.classList.contains('ftsm-full'))return;e.preventDefault();
  if(e.ctrlKey||e.metaKey){var b=stage.getBoundingClientRect();zoom(e.deltaY<0?1.1:1/1.1,e.clientX-b.left,e.clientY-b.top);}else{tx-=e.deltaX;ty-=e.deltaY;place();}},{passive:false});
 document.addEventListener('keydown',function(e){if(e.key==='Escape'&&root.classList.contains('ftsm-full')){root.classList.remove('ftsm-full');setTimeout(fit,30);}});
}
function toggle(name,label){var l=h('label','ftsm-check'),c=h('input');c.type='checkbox';c.checked=opt[name];
 c.onchange=function(){opt[name]=c.checked;if(name==='keysOnly'){measure();arrange();}draw();if(name==='keysOnly')fit();};return add(l,c,h('span',null,' '+label));}

// ---------------------------------------------------------------- data

function load(schemas){
 var token=++generation,url=cfg.model;
 (schemas||[]).forEach(function(s,i){url+=(i||url.indexOf('?')>=0?'&':'?')+'schema='+encodeURIComponent(s);});
 if(status)status.textContent=tr('loading');
 fetch(url,{credentials:'same-origin',cache:'no-store',headers:{'Accept':'application/json','X-Requested-With':'XMLHttpRequest'}})
  .then(function(r){if(!r.ok)throw new Error(tr(r.status===403?'denied':r.status===401?'expired':'unavailable'));return r.json();})
  .then(function(data){if(token!==generation)return;model=data;tables=data.tables||[];relations=data.relations||[];byKey={};tables.forEach(function(t){byKey[t.key]=t;});
   sel={table:null,column:null};expanded={};measure();arrange();draw();fit();})
  .catch(function(e){if(token!==generation)return;clear(shell);add(shell,h('p','ftsm-error',e.message));});
}
function measure(){
 linked={};relations.forEach(function(r){linked[r.from+'\n'+r.fromColumn]=1;if(r.toColumn)linked[r.to+'\n'+r.toColumn]=1;});
 (model.outside||[]).forEach(function(r){linked[r.from+'\n'+r.fromColumn]=1;});
 vis={};tables.forEach(function(t){vis[t.key]=visibleColumns(t,linked,opt.keysOnly,expanded[t.key]);});
}
function arrange(){pos=layout(tables,relations,heightOf,(stage.clientWidth||900)/Math.max(300,(stage.clientHeight||560)-60)).pos;}

// ---------------------------------------------------------------- drawing

function draw(){drawSchemas();drawTree();drawCanvas();drawProps();}

function drawSchemas(){
 clear(schemaBox);
 var list=(model.schemas||[]).slice(),q=(search.value||'').trim().toLowerCase(),left=0;
 if(list.length<2)return;
 list.sort(function(a,b){return (b.shown?1:0)-(a.shown?1:0)||b.tables-a.tables||(a.name<b.name?-1:1);});
 add(schemaBox,h('div','ftsm-cap',tr('schemas')+' ('+list.length+')'));
 var box=h('div','ftsm-schema-list');
 list.forEach(function(s){
  if(q&&!s.shown&&(s.name||'').toLowerCase().indexOf(q)<0)return;
  if(box.childNodes.length>=SCHEMAS_MAX&&!s.shown){left++;return;}
  var l=h('label','ftsm-schema'),c=h('input');c.type='checkbox';c.checked=!!s.shown;
  c.onchange=function(){var want=[];(model.schemas||[]).forEach(function(x){if(x===s?c.checked:x.shown)want.push(x.name);});load(want.length?want:[s.name]);};
  add(l,c,h('span','ftsm-schema-name',s.name||tr('noSchema')),h('span','ftsm-count',String(s.tables)));l.title=s.name||tr('noSchema');add(box,l);});
 add(schemaBox,box);
 if(left)add(schemaBox,h('p','ftsm-muted',tr('schemasMore',left)));
}

function drawTree(){
 clear(tree);
 var q=(search.value||'').trim().toLowerCase(),last=null;
 tables.forEach(function(t){
  var hitTable=!q||t.name.toLowerCase().indexOf(q)>=0||(t.label||'').toLowerCase().indexOf(q)>=0,
   cols=(t.columns||[]).filter(function(c){return q&&(c.name.toLowerCase().indexOf(q)>=0||(c.label||'').toLowerCase().indexOf(q)>=0);});
  if(!hitTable&&!cols.length)return;
  if(t.schema!==last&&(model.schemas||[]).length>1){last=t.schema;add(tree,h('div','ftsm-cap',t.schema||tr('noSchema')));}
  var open=sel.table===t.key||!!(q&&cols.length),row=btn('ftsm-node'+(sel.table===t.key&&!sel.column?' on':''),null,null,function(){select(t.key,null,true);});
  add(row,h('span','ftsm-tico'),h('span','ftsm-node-name',t.name),h('span','ftsm-count',String((t.columns||[]).length)));add(tree,row);
  if(open){(q&&cols.length?cols:(t.columns||[])).forEach(function(c){
   var r=btn('ftsm-leaf'+(sel.table===t.key&&sel.column===c.name?' on':''),null,null,function(){select(t.key,c.name,true);});
   add(r,badge(t,c),h('span','ftsm-node-name',c.name),h('span','ftsm-type',typeText(c)));add(tree,r);});}
 });
 if(!tree.firstChild)add(tree,h('p','ftsm-muted',tr(tables.length?'noMatch':'noTables')));
}
function badge(t,c){if(c.pk)return h('span','ftsm-pk','PK');if(linked[t.key+'\n'+c.name]&&isSource(t,c))return h('span','ftsm-fk','FK');return h('span','ftsm-nokey');}
function isSource(t,c){for(var i=0;i<relations.length;i++)if(relations[i].from===t.key&&relations[i].fromColumn===c.name)return true;
 var o=model.outside||[];for(i=0;i<o.length;i++)if(o[i].from===t.key&&o[i].fromColumn===c.name)return true;return false;}

function drawCanvas(){
 clear(canvas);clear(edges);add(canvas,edges);
 groupBoxes(tables,pos,heightOf).forEach(function(g){
  if((model.schemas||[]).length<2&&!g.name)return;
  var box=h('div','ftsm-group');box.style.cssText='left:'+g.x+'px;top:'+g.y+'px;width:'+g.w+'px;height:'+g.h+'px';
  add(box,h('span','ftsm-group-name',(g.name||tr('noSchema'))+' · '+g.count));add(canvas,box);});
 tables.forEach(function(t){add(canvas,card(t));});
 drawEdges();place();drawMini();
 var rel=shownRelations(),declared=rel.filter(function(r){return r.kind==='DECLARED';}).length;
 // a planned relation is neither declared by the source nor deduced: counted apart
 var named=rel.filter(function(r){return r.kind==='NAMED';}).length,planned=rel.filter(function(r){return r.kind==='PLANNED';}).length;
 status.textContent=tr('status',tables.length,declared,named)+(planned?' '+tr('statusPlanned',planned):'')+(model.truncated?' '+tr('truncated',model.limit):'');
}

function card(t){
 var p=pos[t.key],v=vis[t.key],el=h('div','ftsm-card'+(t.planned?' planned':'')+(sel.table===t.key?' on':'')),head=h('div','ftsm-card-head');
 el.style.cssText='left:'+p.x+'px;top:'+p.y+'px;width:'+CARD_W+'px;height:'+heightOf(t)+'px';el.setAttribute('data-key',t.key);
 add(head,h('span','ftsm-tico'),h('span','ftsm-card-name',t.name));
 if(t.kind&&t.kind!=='TABLE')add(head,h('span','ftsm-kind',tr('kind.'+t.kind)));
 if(t.planned)add(head,h('span','ftsm-kind ftsm-plan',tr('planned',t.planned)));
 head.title=(t.label?t.label+' — ':'')+t.name;add(el,head);
 head.addEventListener('pointerdown',function(e){dragStart(e,t);});
 v.rows.forEach(function(i){var c=t.columns[i],row=h('div','ftsm-row'+(c.planned?' planned':'')+(sel.table===t.key&&sel.column===c.name?' on':''));
  add(row,h('span','ftsm-col'+(c.required||c.pk?' req':''),c.name.substring(c.name.lastIndexOf('/')+1)),badge(t,c),h('span','ftsm-type',typeText(c)));
  row.title=(c.planned?tr('plannedIn',c.planned)+' — ':'')+(c.label?c.label+' — ':'')+c.name+(c.nativeType?' · '+c.nativeType:'');
  row.onclick=function(e){e.stopPropagation();select(t.key,c.name,false);};add(el,row);});
 if(v.more>0){var cut=v.less||(t.columns||[]).length<=v.rows.length,more=h('div','ftsm-row ftsm-more'+(cut?' cut':''),tr(cut?'moreCut':'more',v.more));
  if(!cut)more.onclick=function(e){e.stopPropagation();expanded[t.key]=true;measure();drawCanvas();};add(el,more);}
 if(v.less){var less=h('div','ftsm-row ftsm-more',tr('less'));less.onclick=function(e){e.stopPropagation();expanded[t.key]=false;measure();drawCanvas();};add(el,less);}
 el.onclick=function(){select(t.key,null,false);};
 return el;
}

function drawEdges(){
 clear(edges);
 var rel=shownRelations(),lanes={};
 rel.forEach(function(r){
  var a=byKey[r.from],b=byKey[r.to];if(!a||!b||!pos[a.key]||!pos[b.key])return;
  var lane=lanes[r.to]=(lanes[r.to]||0)+1,pa=pos[a.key],pb=pos[b.key],
   line=route(pa,pa.y+anchorY(a,vis[a.key],r.fromColumn),pb,pb.y+anchorY(b,vis[b.key],r.toColumn||null),lane),
   hot=sel.table&&(r.from===sel.table||r.to===sel.table)&&(!sel.column||(r.from===sel.table&&r.fromColumn===sel.column)||(r.to===sel.table&&r.toColumn===sel.column)),
   g=svg('g',{'class':'ftsm-edge '+(r.kind==='NAMED'?'named':r.kind==='PLANNED'?'planned':'declared')+(hot?' hot':sel.table?' dim':'')}),path=svg('path',{d:line.d});
  var tip=svg('title',{});tip.textContent=a.name+'.'+r.fromColumn+' → '+b.name+(r.toColumn?'.'+r.toColumn:'')+' ('+tr('rel.'+r.kind)+')';
  add(g,tip,path,svg('path',{'class':'head',d:'M'+line.ax+' '+line.ay+' l'+(-7*line.dir)+' -4 v8 z'}));add(edges,g);});
}

function bounds(){var x2=0,y2=0;tables.forEach(function(t){var p=pos[t.key];if(!p)return;if(p.x+CARD_W>x2)x2=p.x+CARD_W;if(p.y+heightOf(t)>y2)y2=p.y+heightOf(t);});return {w:x2+PAD+60,h:y2+PAD+20};}
function place(){
 var b=bounds();canvas.style.width=b.w+'px';canvas.style.height=b.h+'px';edges.setAttribute('width',b.w);edges.setAttribute('height',b.h);
 canvas.style.transform='translate('+Math.round(tx)+'px,'+Math.round(ty)+'px) scale('+scale+')';drawMini();
}
function fit(){
 if(!tables.length){place();return;}
 var b=bounds(),w=stage.clientWidth||900,hh=stage.clientHeight||560;
 scale=Math.max(0.2,Math.min(1,Math.min((w-40)/b.w,(hh-70)/b.h)));tx=Math.max(16,(w-b.w*scale)/2);ty=52;place();
}
function zoom(f,cx,cy){var w=stage.clientWidth||900,hh=stage.clientHeight||560,x=cx==null?w/2:cx,y=cy==null?hh/2:cy,next=Math.max(0.2,Math.min(2,scale*f));
 tx=x-(x-tx)*next/scale;ty=y-(y-ty)*next/scale;scale=next;place();}
function center(key){var p=pos[key],t=byKey[key];if(!p)return;if(scale<0.6)scale=0.8;tx=(stage.clientWidth||900)/2-(p.x+CARD_W/2)*scale;ty=(stage.clientHeight||560)/2-(p.y+heightOf(t)/2)*scale;place();}

function drawMini(){
 clear(mini);if(!tables.length)return;
 var b=bounds(),k=Math.min(170/b.w,110/b.h);mini.style.width=Math.round(b.w*k)+'px';mini.style.height=Math.round(b.h*k)+'px';
 tables.forEach(function(t){var p=pos[t.key],d=h('i',sel.table===t.key?'on':'');d.style.cssText='left:'+p.x*k+'px;top:'+p.y*k+'px;width:'+CARD_W*k+'px;height:'+heightOf(t)*k+'px';add(mini,d);});
 var view=h('b');view.style.cssText='left:'+(-tx/scale*k)+'px;top:'+(-ty/scale*k)+'px;width:'+((stage.clientWidth||900)/scale*k)+'px;height:'+((stage.clientHeight||560)/scale*k)+'px';add(mini,view);
 mini.onclick=function(e){var r=mini.getBoundingClientRect();tx=(stage.clientWidth||900)/2-(e.clientX-r.left)/k*scale;ty=(stage.clientHeight||560)/2-(e.clientY-r.top)/k*scale;place();};
}

// ---------------------------------------------------------------- selection and properties

function select(key,column,move){sel={table:key,column:column};if(move)center(key);drawTree();drawCanvas();drawProps();}

function fact(list,label,value){if(value==null||value==='')return;add(list,h('dt',null,label),h('dd',null,String(value)));}
function assetLink(key,text){
 var a=h('a','ftsm-open',text),url=cfg.assetBase+encodeURIComponent("record:./assetKey='"+key.replace(/'/g,"''")+"'");
 try{var m=/\/ui\/custom\/([^\/]+)\//.exec(window.top.location.pathname);if(m)url=url.split('/ui/advanced/data/').join('/ui/custom/'+m[1]+'/data/');}catch(e){}
 a.href=url;a.target='_top';return a;
}
function relationLine(r,out){
 var other=byKey[out?r.to:r.from],line=h('li'),name=out?(other?other.name:r.toName):other.name;
 add(line,h('span','ftsm-rel-kind '+(r.kind==='NAMED'?'named':r.kind==='PLANNED'?'planned':'declared'),tr('rel.'+r.kind)),
  h('span',null,' '+(out?r.fromColumn+' → '+name+(r.toColumn?'.'+r.toColumn:''):name+'.'+r.fromColumn+' → '+(r.toColumn||tr('thisTable')))));
 if(other){line.className='ftsm-go';line.onclick=function(){select(other.key,null,true);};}
 else if(r.toSchema!=null){var show=btn('ftsm-linkbtn',tr('showSchema',r.toSchema||tr('noSchema')),null,function(){var want=[];(model.schemas||[]).forEach(function(s){if(s.shown||s.name===r.toSchema)want.push(s.name);});load(want);});add(line,show);}
 return line;
}
function drawProps(){
 clear(props);
 if(!model)return;
 var t=sel.table?byKey[sel.table]:null,list=h('dl','ftsm-facts'),rel=shownRelations();
 if(!t){
  add(props,h('h4',null,(model.source&&(model.source.label||model.source.id))||''));
  // the schemas count the scanned tables; a planned table is drawn too, so it counts in the total
  var all=0;(model.schemas||[]).forEach(function(s){all+=s.tables;});(model.tables||[]).forEach(function(t){if(t.planned)all++;});
  fact(list,tr('p.platform'),model.source&&model.source.platform);fact(list,tr('p.tables'),tables.length===all?all:tr('p.tablesOf',tables.length,all));
  fact(list,tr('p.declared'),rel.filter(function(r){return r.kind==='DECLARED';}).length);
  fact(list,tr('p.deduced'),opt.deduced?rel.filter(function(r){return r.kind==='NAMED';}).length:tr('p.off'));
  add(props,list,h('p','ftsm-muted',tr('hint.select')));
  var legend=h('div','ftsm-legend');
  add(legend,add(h('div'),h('span','ftsm-line declared'),h('span',null,' '+tr('legend.declared'))),add(h('div'),h('span','ftsm-line named'),h('span',null,' '+tr('legend.named'))),add(h('div'),h('span','ftsm-line planned'),h('span',null,' '+tr('legend.planned'))),
   add(h('div'),h('span','ftsm-pk','PK'),h('span',null,' '+tr('legend.pk'))),add(h('div'),h('span','ftsm-fk','FK'),h('span',null,' '+tr('legend.fk'))));
  add(props,legend);
  if(!rel.length&&tables.length)add(props,h('p','ftsm-note',tr('noRelations')));
  if(model.truncatedAssets)add(props,h('p','ftsm-note',tr('truncatedAssets')));
  return;
 }
 var c=null;if(sel.column)(t.columns||[]).forEach(function(x){if(x.name===sel.column)c=x;});
 if(c){
  add(props,h('div','ftsm-crumb',t.name),h('h4',null,c.name));
  if(c.label)add(props,h('p','ftsm-label',c.label));
  fact(list,tr('p.type'),c.nativeType||c.type);fact(list,tr('p.key'),c.pk?tr('yes'):null);fact(list,tr('p.required'),c.required?tr('yes'):null);
  fact(list,tr('p.sensitivity'),c.sensitivity?tr('sens.'+c.sensitivity):tr('sens.none'));fact(list,tr('p.term'),c.term);
  fact(list,tr('p.planned'),c.planned?tr(c.plannedChange==='TYPE'?'plannedType':'plannedIn',c.planned):null);
  add(props,list);if(c.description)add(props,h('p','ftsm-desc',c.description));
 }else{
  add(props,h('div','ftsm-crumb',t.schema||''),h('h4',null,t.name));
  if(t.label)add(props,h('p','ftsm-label',t.label));
  fact(list,tr('p.kind'),t.kind?tr('kind.'+t.kind):null);fact(list,tr('p.columns'),(t.columns||[]).length+(t.moreColumns||0));
  fact(list,tr('p.planned'),t.planned?tr('plannedIn',t.planned):null);
  fact(list,tr('p.rows'),t.rows==null?null:Number(t.rows).toLocaleString());fact(list,tr('p.sensitivity'),t.sensitivity?tr('sens.'+t.sensitivity):tr('sens.none'));
  add(props,list);if(t.description)add(props,h('p','ftsm-desc',t.description));
 }
 var out=rel.filter(function(r){return r.from===t.key&&(!c||r.fromColumn===c.name);}).concat((model.outside||[]).filter(function(r){return r.from===t.key&&(!c||r.fromColumn===c.name)&&(opt.deduced||r.kind!=='NAMED');})),
  into=rel.filter(function(r){return r.to===t.key&&r.from!==t.key&&(!c||r.toColumn===c.name);});
 if(out.length){var o=h('ul','ftsm-rels');out.forEach(function(r){add(o,relationLine(r,true));});add(props,h('h5',null,tr('p.pointsTo',out.length)),o);}
 if(into.length){var n=h('ul','ftsm-rels');into.forEach(function(r){add(n,relationLine(r,false));});add(props,h('h5',null,tr('p.pointedBy',into.length)),n);}
 if(!t.planned)add(props,assetLink(t.key,tr('openAsset')));
 add(props,btn('ftsm-linkbtn',tr('unselect'),null,function(){sel={table:null,column:null};draw();}));
}

// ---------------------------------------------------------------- moving things

function panStart(e){
 if(e.button!==0||(e.target.closest&&(e.target.closest('.ftsm-card')||e.target.closest('.ftsm-tools')||e.target.closest('.ftsm-mini'))))return;
 var x=e.clientX,y=e.clientY,ox=tx,oy=ty;stage.classList.add('grab');
 function move(ev){tx=ox+ev.clientX-x;ty=oy+ev.clientY-y;place();}
 function up(){document.removeEventListener('pointermove',move);document.removeEventListener('pointerup',up);stage.classList.remove('grab');}
 document.addEventListener('pointermove',move);document.addEventListener('pointerup',up);
}
function dragStart(e,t){
 if(e.button!==0)return;e.stopPropagation();
 var x=e.clientX,y=e.clientY,p=pos[t.key],ox=p.x,oy=p.y,el=e.currentTarget.parentNode,moved=false;
 function move(ev){var dx=(ev.clientX-x)/scale,dy=(ev.clientY-y)/scale;if(Math.abs(dx)+Math.abs(dy)<3&&!moved)return;moved=true;
  p.x=Math.max(0,Math.round(ox+dx));p.y=Math.max(0,Math.round(oy+dy));el.style.left=p.x+'px';el.style.top=p.y+'px';drawEdges();}
 function up(){document.removeEventListener('pointermove',move);document.removeEventListener('pointerup',up);if(moved)drawCanvas();}
 document.addEventListener('pointermove',move);document.addEventListener('pointerup',up);
}

build();
// EBX writes every tab of a form when the record opens and keeps the unopened ones hidden: the model is asked for when this tab is
// first shown, not before.
(function wait(){if(root.offsetParent!==null&&(typeof getComputedStyle!=='function'||getComputedStyle(root).visibility!=='hidden')){load(null);}else{setTimeout(wait,300);}})();
