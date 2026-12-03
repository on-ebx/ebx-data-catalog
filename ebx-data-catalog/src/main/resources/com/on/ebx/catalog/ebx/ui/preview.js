// Embedded by DataPreviewPane, which sets: root (the tab's section), cfg ({plan, local, remote, canRemote}) and L (the texts of
// the bundle, in the user's locale). Nothing of the data is in the page until the reader asks: the plan (which columns, shown or
// masked and why) is fetched when the tab is first displayed, the rows on the button. Values only ever enter the page through
// textContent.
function tr(k){var s=L[k],a=arguments;if(s==null)return k;if(!/\{\d+\}/.test(s))return s;return s.replace(/''/g,"'").replace(/\{(\d+)\}/g,function(m,i){var v=a[+i+1];return v==null?'':v;});}
var summary=root.querySelector('[data-pv-summary]'),body=root.querySelector('[data-pv-body]'),
 loadBtn=root.querySelector('[data-pv-load]'),clearBtn=root.querySelector('[data-pv-clear]'),privacy=root.querySelector('[data-pv-privacy]'),
 plan=null,sample=null,generation=0,view='table',showMasked=false,recordAt=0,hideValues=false;

function h(tag,cls,text){var e=document.createElement(tag);if(cls)e.className=cls;if(text!=null)e.textContent=text;return e;}
function add(parent){for(var i=1;i<arguments.length;i++)if(arguments[i])parent.appendChild(arguments[i]);return parent;}
function clear(e){e.textContent='';}
function ask(url,post){return fetch(url,{method:post?'POST':'GET',credentials:'same-origin',cache:'no-store',headers:{'Accept':'application/json','X-Requested-With':'XMLHttpRequest'}});}

// ---------------------------------------------------------------- what the answers mean

/** The reasons of the masked columns, most frequent first: [{reason, names[]}]. */
function maskedGroups(p){var by={},out=[];(p.columns||[]).forEach(function(c){if(c.shown)return;if(!by[c.reason]){by[c.reason]={reason:c.reason,names:[]};out.push(by[c.reason]);}by[c.reason].names.push(c.label||c.name);});
 out.sort(function(a,b){return b.names.length-a.names.length;});return out;}

/** Why the rows cannot be asked for; null when they can. */
function blocker(p){if(!p)return 'loadingPlan';if(p.problem)return 'problem.'+p.problem;if(!p.columns||!p.columns.length)return 'problem.NO_COLUMNS';
 if(!p.columns.some(function(c){return c.shown;}))return 'noneShown';if(!p.local&&!cfg.canRemote)return 'remoteReserved';return null;}

/**
 * One cell: {state:'value'|'empty'|'masked'|'hidden'|'absent', text}. A table of this repository answers arrays aligned with the
 * plan; ebx-connectors answers objects keyed by column name, a masked value written [MASKED]. A column the plan masks is masked
 * here whatever the answer holds.
 */
function cell(column,index,row){
 if(!column.shown)return {state:'masked'};
 var v=Array.isArray(row)?row[index]:row==null?undefined:row[column.name];
 if(v===undefined)return {state:'absent'};
 if(v===null||v==='')return {state:'empty'};
 if(typeof v==='object')return {state:v.hidden?'hidden':'masked'};
 if(v==='[MASKED]')return {state:'masked'};
 return {state:'value',text:String(v)};
}
function cells(p,rows){return (rows||[]).map(function(row){return p.columns.map(function(c,i){return cell(c,i,row);});});}
function numeric(c){return c.type==='INTEGER'||c.type==='DECIMAL';}

// ---------------------------------------------------------------- drawing

function chip(cls,label,value){var c=h('span','ftpv-chip '+cls);add(c,h('b',null,String(value)),h('span',null,' '+label));return c;}

function drawSummary(){
 clear(summary);if(!plan)return;
 var n=plan.counts||{};
 add(summary,chip('',tr('count.columns'),n.columns||0),chip('ftpv-ok',tr('count.shown'),n.shown||0),chip('ftpv-lock',tr('count.masked'),n.masked||0));
 if(n.hidden)add(summary,chip('ftpv-off',tr('count.hidden'),n.hidden));
 add(summary,h('span','ftpv-origin',tr(plan.local?'origin.local':'origin.remote')));
}

function drawButtons(){
 var why=blocker(plan);
 loadBtn.disabled=!!why;loadBtn.textContent=tr(sample?'refresh':'load');
 clearBtn.hidden=!sample;
}

/** Before any row is read: what the preview will show, and what stands in the way. */
function drawPlan(){
 clear(body);
 var why=blocker(plan);
 if(why){add(body,add(h('div','ftpv-note ftpv-warn'),h('strong',null,tr('cannot')),h('span',null,' '+tr(why))));}
 if(!plan||!plan.columns||!plan.columns.length)return;
 var box=h('div','ftpv-plan');
 var shown=plan.columns.filter(function(c){return c.shown;});
 var a=add(h('div','ftpv-plan-part'),h('h4',null,tr('plan.shown',shown.length)));
 if(shown.length){var list=h('div','ftpv-names');shown.forEach(function(c){add(list,nameTag(c));});add(a,list);}
 else add(a,h('p','ftpv-muted',tr('plan.noneShown')));
 add(box,a);
 var groups=maskedGroups(plan);
 if(groups.length){
  var b=add(h('div','ftpv-plan-part'),h('h4',null,tr('plan.masked',plan.columns.length-shown.length)));
  groups.forEach(function(g){
   var line=h('details','ftpv-reason');
   add(line,add(h('summary'),h('span','ftpv-lockdot'),h('b',null,String(g.names.length)),h('span',null,' '+tr('reason.'+g.reason))));
   add(line,h('p','ftpv-todo',tr('todo.'+g.reason)));
   add(line,h('p','ftpv-muted',g.names.slice(0,40).join(', ')+(g.names.length>40?', …':'')));
   add(b,line);
  });
  add(box,b);
 }
 add(body,box);
 if(plan.truncatedColumns)add(body,h('p','ftpv-muted',tr('columnsTruncated',plan.columns.length)));
}
function nameTag(c){var t=h('span','ftpv-name',c.label||c.name);t.title=c.name+(c.nativeType?' · '+c.nativeType:c.type?' · '+c.type:'');return t;}

function valueNode(c,column){
 if(c.state==='value'){var v=h('span','ftpv-v',hideValues?'••••':c.text);if(!hideValues)v.title=c.text;return v;}
 if(c.state==='empty')return h('span','ftpv-empty',tr('cell.empty'));
 if(c.state==='hidden'){var x=h('span','ftpv-mask',tr('cell.hidden'));x.title=tr('cell.hiddenWhy');return x;}
 if(c.state==='absent'){var y=h('span','ftpv-empty','—');y.title=tr('cell.absent');return y;}
 // a column the plan shows and the source's connection masked all the same: its own rule
 var m=h('span','ftpv-mask',tr('cell.masked')),why=column.shown?'reason.SOURCE':'reason.'+column.reason;m.title=tr(why);return m;
}

function drawRows(){
 var p=sample.plan,grid=sample.cells,total=p.columns.length,shownCount=p.columns.filter(function(c){return c.shown;}).length,maskedCount=total-shownCount;
 // nothing shown after all (the classification changed since the plan): the plan says why, no table of masks
 if(!shownCount){sample=null;drawButtons();drawPlan();return;}
 clear(body);
 var bar=h('div','ftpv-bar');
 add(bar,h('span','ftpv-rows',grid.length?tr(sample.truncated?'rows.first':'rows.all',grid.length):tr('noRows')));
 var views=h('span','ftpv-seg');
 ['table','record'].forEach(function(v){var b=h('button',view===v?'on':'',tr('view.'+v));b.type='button';b.setAttribute('aria-pressed',view===v?'true':'false');b.onclick=function(){view=v;drawRows();};add(views,b);});
 add(bar,views);
 if(maskedCount){var t=h('button','ftpv-link',tr(showMasked?'masked.hide':'masked.show',maskedCount));t.type='button';t.onclick=function(){showMasked=!showMasked;drawRows();};add(bar,t);}
 add(body,bar);
 if(hideValues)add(body,h('p','ftpv-note',tr('allMasked')));
 if(sample.unreadable)add(body,h('p','ftpv-note ftpv-warn',tr('unreadable')));
 if(!grid.length)return;
 var cols=[];p.columns.forEach(function(c,i){if(c.shown||showMasked)cols.push(i);});
 if(view==='record')drawRecord(p,grid,cols);else drawTable(p,grid,cols);
 if(maskedCount&&!showMasked){
  var groups=maskedGroups(p).map(function(g){return g.names.length+' '+tr('reason.'+g.reason).toLowerCase();});
  add(body,h('p','ftpv-muted',tr('masked.left',maskedCount)+' '+groups.join(' · ')));
 }
}

function drawTable(p,grid,cols){
 var wrap=h('div','ftpv-scroll'),table=h('table','ftpv-table'),head=h('tr');
 add(head,h('th','ftpv-num','#'));
 cols.forEach(function(i){var c=p.columns[i],th=h('th',c.shown?(numeric(c)?'ftpv-right':''):'ftpv-th-mask');
  add(th,add(h('div','ftpv-th-name'),c.key?h('span','ftpv-key','PK'):null,h('span',null,c.label||c.name)));
  add(th,h('div','ftpv-th-meta',(c.label?c.name+' · ':'')+(c.type||'')+(c.shown?'':' · '+tr('reason.'+c.reason))));
  th.title=c.name+(c.nativeType?' · '+c.nativeType:'');add(head,th);});
 add(table,add(h('thead'),head));
 var tb=h('tbody');
 grid.forEach(function(row,r){var line=h('tr');add(line,h('td','ftpv-num',String(r+1)));
  cols.forEach(function(i){var td=h('td',numeric(p.columns[i])&&row[i].state==='value'?'ftpv-right':'');add(td,valueNode(row[i],p.columns[i]));add(line,td);});
  add(tb,line);});
 add(body,add(wrap,add(table,tb)));
}

function drawRecord(p,grid,cols){
 if(recordAt>=grid.length)recordAt=0;
 var nav=h('div','ftpv-recnav'),prev=h('button',null,'‹'),next=h('button',null,'›');
 prev.type=next.type='button';prev.title=tr('record.prev');next.title=tr('record.next');prev.setAttribute('aria-label',tr('record.prev'));next.setAttribute('aria-label',tr('record.next'));
 prev.disabled=recordAt===0;next.disabled=recordAt>=grid.length-1;
 prev.onclick=function(){recordAt--;drawRows();};next.onclick=function(){recordAt++;drawRows();};
 add(nav,prev,h('span',null,tr('record.of',recordAt+1,grid.length)),next);add(body,nav);
 var list=h('dl','ftpv-record');
 cols.forEach(function(i){var c=p.columns[i],dt=h('dt');
  add(dt,c.key?h('span','ftpv-key','PK'):null,h('span',null,c.label||c.name),h('small',null,(c.label?c.name+' · ':'')+(c.type||'')));
  add(list,dt,add(h('dd'),valueNode(grid[recordAt][i],c)));});
 add(body,list);
}

// ---------------------------------------------------------------- loading

function fail(response){var k=response.status===403?'denied':response.status===401?'expired':'unavailable';throw new Error(tr(k));}

function loadPlan(){
 var token=++generation;clear(body);add(body,h('p','ftpv-muted',tr('loadingPlan')));
 ask(cfg.plan,false).then(function(r){if(!r.ok)fail(r);return r.json();}).then(function(p){if(token!==generation)return;plan=p;drawSummary();drawButtons();drawPlan();})
  .catch(function(e){if(token!==generation)return;clear(body);add(body,h('p','ftpv-note ftpv-warn',e.message));});
}

function loadRows(){
 if(blocker(plan))return;
 var token=++generation,p=plan;sample=null;loadBtn.disabled=true;clear(body);add(body,h('p','ftpv-muted',tr('loading')));
 ask(p.local?cfg.local:cfg.remote,true).then(function(r){if(!r.ok)fail(r);return r.json();}).then(function(data){
  if(token!==generation)return;
  // the table of this repository answers with its own plan, decided at the moment of the read: that one is drawn
  var used=data.columns?data:p;if(data.columns){plan=data;drawSummary();}
  var grid=cells(used,data.rows);
  sample={plan:used,cells:grid,truncated:!!data.truncated,
   unreadable:grid.length>0&&grid.every(function(row){return row.every(function(c){return c.state==='absent'||c.state==='masked';});})&&used.columns.some(function(c){return c.shown;})};
  recordAt=0;drawRows();
 }).catch(function(e){if(token!==generation)return;clear(body);add(body,h('p','ftpv-note ftpv-warn',e.message));})
  .then(function(){if(token===generation)drawButtons();});
}

loadBtn.onclick=loadRows;
clearBtn.onclick=function(){generation++;sample=null;drawButtons();drawPlan();};
if(privacy)privacy.onchange=function(){hideValues=!!privacy.checked;if(sample)drawRows();};
drawButtons();
// EBX writes every tab of a form when the record opens and keeps the unopened ones hidden: the plan is asked for when this
// tab is first shown, not before.
(function wait(){if(root.offsetParent!==null&&(typeof getComputedStyle!=='function'||getComputedStyle(root).visibility!=='hidden')){loadPlan();}else{setTimeout(wait,300);}})();
root.ftPreview={cell:cell,cells:cells,maskedGroups:maskedGroups,blocker:blocker,reload:loadPlan};
