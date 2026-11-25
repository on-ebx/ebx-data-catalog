const fs=require('fs'),vm=require('vm'),assert=require('assert');
class E {
 constructor(tag){this.tag=tag;this.attrs={};this.children=[];this.style={};this.listeners={};this.checked=false;this.value='100';this.clientWidth=1200;this.hidden=false;}
 setAttribute(k,v){this.attrs[k]=String(v)} getAttribute(k){return this.attrs[k]}
 appendChild(e){this.children.push(e);return e} addEventListener(k,v){this.listeners[k]=v}
 set textContent(v){this.text=v;this.children=[]} get textContent(){return this.text||''}
 querySelectorAll(s){let a=[];for(const e of this.children){if(s==='a'?e.tag==='a':s.startsWith('path[')?e.tag==='path'&&e.attrs['data-edge']===s.match(/"(.*?)"/)[1]:s.startsWith('[')?s.slice(1,-1) in e.attrs:false)a.push(e);a.push(...e.querySelectorAll(s));}return a}
 querySelector(s){if(s==='.fj-toolbar')return this.children.find(e=>e.attrs['data-toolbar']!==undefined);return this.querySelectorAll(s)[0]||null}
 insertRow(){return this.appendChild(new E('tr'))}insertCell(){return this.appendChild(new E('td'))}
}
const root=new E('section'),document=new E('document');document.createElement=t=>new E(t);document.createElementNS=(ns,t)=>new E(t);
const controls={};for(const key of ['canvas','detail','zoom','columns','direction','table','transformations','expand','collapse','separate','clear','fit','view','toolbar']){const e=new E('div');e.setAttribute('data-'+key,'');root.appendChild(e);controls[key]=e;}
controls.direction.value='both';controls.transformations.checked=true;const link=new E('a');link.textContent='Lineage';document.appendChild(link);
// b's IDENTITY edge (x2->y2) carries no transformation text by design; its TRANSFORMATION edge (x3->y3) carries none either, but for the opposite reason (never reported).
const data={focus:'b',nodes:[{id:'a',name:'Source',source:'Test',kind:'Table',url:'/ui/advanced/data/a',columns:[{id:'x',name:'Name'},{id:'x2',name:'Age'},{id:'x3',name:'Email'}]},{id:'b',name:'Target',source:'Test',kind:'Table',url:'/ui/advanced/data/b',columns:[{id:'y',name:'Name'},{id:'y2',name:'Age'},{id:'y3',name:'Email'}]}],edges:[{from:'a',to:'b',fromColumn:'x',toColumn:'y',transformation:'trim',origin:'DECLARED'},{from:'a',to:'b',fromColumn:'x2',toColumn:'y2',transformationType:'IDENTITY',origin:'PLATFORM'},{from:'a',to:'b',fromColumn:'x3',toColumn:'y3',origin:'OPENLINEAGE'}]};
const L=Object.assign(require('./bundle.cjs').dictionary('en','journey.js.'),{lineageTab:'Lineage'});
const context={root,data,L,document,window:{top:{location:{pathname:'/ui/custom/test/data/'}}},console};vm.createContext(context);vm.runInContext(fs.readFileSync(process.argv[2],'utf8'),context);
assert.equal(context.positions.a.open,false);assert.equal(link.hidden,true);
controls.expand.onclick();assert(context.positions.a.open&&context.positions.b.open);assert(context.svg.children.some(e=>e.attrs['aria-label']==='Transformation: trim'));
// IDENTITY edge (index 1): no transformation card at all, just the plain link, and the plain link is not hidden.
assert(!context.svg.children.some(e=>e.tag==='g'&&e.attrs['data-edge']==='1'));
const identityPath=context.svg.children.find(e=>e.tag==='path'&&e.attrs['data-edge']==='1');
assert(identityPath);assert.notEqual(identityPath.style.display,'none');
identityPath.listeners.click();assert(controls.detail.textContent.indexOf('Transformation: Identity (copied as is)')>=0);
// TRANSFORMATION edge with no text (index 2): still gets a card, and it still reads "Not reported" -- exactly once, not shared with the identity edge.
assert.equal(context.svg.children.filter(e=>e.tag==='g'&&e.attrs['aria-label']==='Transformation: Not reported').length,1);
const untypedCard=context.svg.children.find(e=>e.tag==='g'&&e.attrs['data-edge']==='2');
assert(untypedCard);untypedCard.listeners.click();assert(controls.detail.textContent.indexOf('Transformation: Not reported')>=0);
controls.columns.checked=false;controls.columns.onchange();assert(!context.positions.a.open);assert(!context.svg.children.some(e=>e.attrs['aria-label']==='Transformation: trim'));
controls.columns.checked=true;controls.columns.onchange();assert(context.positions.a.open);
controls.transformations.checked=false;controls.transformations.onchange();assert(!context.svg.children.some(e=>e.attrs['aria-label']==='Transformation: trim'));
controls.separate.checked=true;controls.separate.onchange();assert.equal(link.hidden,false);
controls.collapse.onclick();assert(!context.positions.a.open);
// audit D-26: keyboard. One card in the tab order, arrows move it, Enter opens, Space selects; links name their origin.
const nodes=()=>context.svg.children.filter(e=>e.tag==='g'&&e.attrs['data-node']!==undefined);
assert.equal(nodes().filter(g=>g.attrs.tabindex==='0').length,1);
const current=nodes().find(g=>g.attrs.tabindex==='0');assert.equal(current.attrs['data-node'],'b');assert.equal(current.attrs.role,'group');
assert(current.attrs['aria-label'].indexOf('Target · Test · Table')===0&&current.attrs['aria-label'].indexOf('Enter')>0,current.attrs['aria-label']);
let prevented=0;const key=(g,k)=>g.listeners.keydown({key:k,target:g,preventDefault(){prevented++;}});
key(current,'ArrowLeft');assert.equal(prevented,1);assert.equal(nodes().find(g=>g.attrs['data-node']==='a').attrs.tabindex,'0');assert.equal(current.attrs.tabindex,'-1');
const source=nodes().find(g=>g.attrs['data-node']==='a');key(source,'ArrowLeft');assert.equal(prevented,1,'nothing further left: the key is left to the page');
key(source,' ');assert(controls.detail.textContent.indexOf('Source · Test · Table')===0,controls.detail.textContent);
key(source,'Enter');assert.equal(context.window.top.location.href,'/ui/custom/test/data/a');
key(source,'Home');assert.equal(nodes().find(g=>g.attrs['data-node']==='b').attrs.tabindex,'0');
const declared=context.svg.children.find(e=>e.tag==='path'&&e.attrs['data-edge']==='0');assert(declared&&/declared$/.test(declared.attrs['aria-label']),declared&&declared.attrs['aria-label']);
assert.equal(data.edges.length,3);assert.equal(data.edges[0].transformation,'trim');console.log('PASS collapsed default, expansion, field visibility restore, transformation toggle, separate tab restore, metadata preserved, IDENTITY edge renders as a plain link with no transformation node, and a textless TRANSFORMATION edge still reads Not reported; keyboard: roving tab stop, arrows, Enter, Space, Home, origin named on each link');
