// Read-only metadata. Use textContent throughout: source expressions are never HTML or code.
var content=root.querySelector('[data-content]'),search=root.querySelector('[data-search]'),page=0,size=30,expanded=true,details=false;
// audit D-23: L (the texts of the bundle, in the user's locale) is set by DirectLineageGraph
function tr(k){var s=L[k],a=arguments;if(s==null)return k;if(!/\{\d+\}/.test(s))return s;return s.replace(/''/g,"'").replace(/\{(\d+)\}/g,function(m,i){var v=a[+i+1];return v===undefined?m:String(v);});}
function node(tag,parent,text,cls){var e=document.createElement(tag);if(text!==undefined)e.textContent=text;if(cls)e.className=cls;parent.appendChild(e);return e;}
// audit D-26: a colour written 'var(--ebx-<token>,<fallback>)' is the perspective's (the screen's :root tokens), else the fallback;
// SVG attributes take no var(), so the drawing resolves it here.
function themed(v){var m=/^var\((--ebx-[a-z-]+),\s*([^)]+)\)$/.exec(v);if(!m)return v;try{var s=getComputedStyle(document.documentElement).getPropertyValue(m[1]).trim();return s||m[2];}catch(e){return m[2];}}
function draw(){
 content.textContent='';var term=search.value.toLowerCase(),filtered=rows.filter(function(r){return Object.keys(r).some(function(k){return String(r[k]||'').toLowerCase().indexOf(term)>=0;});});
 page=Math.min(page,Math.max(0,Math.ceil(filtered.length/size)-1));var start=page*size,end=Math.min(start+size,filtered.length);
 root.querySelector('[data-count]').textContent=filtered.length?tr('count',start+1,end,filtered.length):tr('none');
 root.querySelector('[data-prev]').disabled=page===0;root.querySelector('[data-next]').disabled=end>=filtered.length;
 var header=node('div',content,undefined,'dl-head');['input','transformation','output'].forEach(function(t){node('strong',header,tr(t));});
 filtered.slice(start,end).forEach(function(r){
  var row=node('div',content,undefined,'dl-row');
  function endpoint(asset,column){var card=node('details',row,undefined,'dl-endpoint');card.open=expanded;node('summary',card,asset||tr('asset'));node('div',card,column||tr('tableLevelRelationship'),'dl-column');}
  endpoint(r.from,r.input);
  var middle=node('div',row,undefined,'dl-transform');
  var svg=document.createElementNS('http://www.w3.org/2000/svg','svg');svg.setAttribute('viewBox','0 0 400 100');svg.setAttribute('preserveAspectRatio','none');svg.setAttribute('aria-hidden','true');middle.appendChild(svg);
  var path=document.createElementNS(svg.namespaceURI,'path');path.setAttribute('d','M0 50 C45 50 35 35 85 35 M315 35 C365 35 355 50 400 50');path.setAttribute('fill','none');path.setAttribute('stroke',themed('var(--ebx-main-ink,#8e79ba)'));path.setAttribute('stroke-width','2');if(r.origin==='DECLARED')path.setAttribute('stroke-dasharray','6 4');else if(r.origin==='INFERRED')path.setAttribute('stroke-dasharray','2 4');svg.appendChild(path);
  var button=node('button',middle,undefined,'dl-expression');button.type='button';node('strong',button,'⚙ '+tr('transformation'));node('code',button,r.expression||tr('notReported'));button.title=r.expression||tr('transformationNotReported');
  button.onclick=function(){content.querySelectorAll('.dl-selected').forEach(function(e){e.classList.remove('dl-selected');});row.classList.add('dl-selected');root.querySelector('[data-selection]').textContent=tr('selection',r.from||tr('asset'),r.input||tr('tableLevel'),r.to||tr('asset'),r.output||tr('tableLevel'),r.expression||tr('notReported'),r.job||tr('notReported'),r.origin||tr('unknown'),r.annotation||tr('none2'));};
  endpoint(r.to,r.output);
  if(details){var info=node('div',content,undefined,'dl-detail');node('span',info,tr('jobOrigin',r.job||tr('notReported'),r.origin||tr('unknown')));node('p',info,r.annotation||tr('noAnnotation'));}
 });
}
search.oninput=function(){page=0;draw();};root.querySelector('[data-expand]').onclick=function(){expanded=true;draw();};root.querySelector('[data-collapse]').onclick=function(){expanded=false;draw();};root.querySelector('[data-toggle]').onclick=function(){details=!details;draw();};root.querySelector('[data-prev]').onclick=function(){page--;draw();};root.querySelector('[data-next]').onclick=function(){page++;draw();};draw();
