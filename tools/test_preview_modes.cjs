// The data preview tab (preview.js, embedded by DataPreviewPane): nothing of the data before the reader asks, what is masked stays
// masked whatever an answer holds, the "hide values" box changes the display only, a stale answer is dropped.
// Usage: node test_preview_modes.cjs <path to preview.js>
const fs=require('fs'),vm=require('vm'),assert=require('assert'),bundle=require('./bundle.cjs');
const source=fs.readFileSync(process.argv[2],'utf8');
assert(!/innerHTML|insertAdjacentHTML|document\.write|outerHTML/.test(source),'values and names only ever enter the page as text');
const en=bundle.load('en'),L={};Object.keys(en).filter(k=>k.startsWith('preview.js.')).forEach(k=>{L[k.slice(11)]=en[k];});
class E{
 constructor(tag){this.tag=tag;this.children=[];this.attrs={};this.className='';this.hidden=false;this.disabled=false;this.offsetParent={};this.own='';}
 appendChild(c){this.children.push(c);return c;}
 setAttribute(k,v){this.attrs[k]=String(v);}
 set textContent(v){this.own=v==null?'':String(v);this.children=[];}
 get textContent(){return this.own+this.children.map(c=>c.textContent).join('|');}
 find(test,out=[]){for(const c of this.children){if(test(c))out.push(c);c.find(test,out);}return out;}
 querySelector(s){const a=s.slice(1,-1);return this.parts[a]||null;}
}
function page(cfg){
 const root=new E('section');root.parts={};
 for(const p of ['data-pv-summary','data-pv-body','data-pv-load','data-pv-clear','data-pv-privacy']){root.parts[p]=root.appendChild(new E(p==='data-pv-privacy'?'input':'div'));}
 const calls=[],answers=[];
 const context={root,cfg,L,document:{createElement:t=>new E(t)},setTimeout:(f)=>f(),
  fetch:(url,o)=>{calls.push({url,method:o.method,headers:o.headers,credentials:o.credentials,cache:o.cache});const a=answers.shift();
   return Promise.resolve({ok:a.status===undefined||a.status===200,status:a.status||200,json:()=>Promise.resolve(a.body)});}};
 return {root,calls,answers,run:()=>vm.runInNewContext(source,context),body:root.parts['data-pv-body'],summary:root.parts['data-pv-summary'],
  load:root.parts['data-pv-load'],clear:root.parts['data-pv-clear'],privacy:root.parts['data-pv-privacy']};
}
const tick=()=>new Promise(r=>setImmediate(r));
const settle=async()=>{for(let i=0;i<6;i++)await tick();};
const col=(name,shown,reason,extra)=>Object.assign({name,shown,reason:reason||(shown?'SHOWN':'UNCLASSIFIED')},extra||{});
const plan=(local,columns,extra)=>Object.assign({local,limit:20,columns,counts:{columns:columns.length,shown:columns.filter(c=>c.shown).length,masked:columns.filter(c=>!c.shown).length,hidden:1}},extra||{});
const CFG={plan:'/c/rest/v1/preview/plan?asset=A',local:'/c/rest/v1/preview?asset=A',remote:'/x/rest/v1/catalog/preview?asset=A',canRemote:false};

(async()=>{
 // 1. a table of this repository: the plan first (no value), the rows on the button
 let p=page(CFG);const columns=[col('NAME',true,null,{label:'Customer name',type:'STRING'}),col('IBAN',false,'CONFIDENTIAL'),col('AMOUNT',true,null,{type:'DECIMAL',key:true}),col('NOTE',false,'UNCLASSIFIED')];
 p.answers.push({body:plan(true,columns)});p.run();await settle();
 assert.equal(p.calls.length,1);assert.equal(p.calls[0].url,CFG.plan);assert.equal(p.calls[0].method,'GET');
 assert.equal(p.calls[0].headers['X-Requested-With'],'XMLHttpRequest','the calls carry the header a page of another site cannot add');
 assert.equal(p.calls[0].credentials,'same-origin');assert.equal(p.calls[0].cache,'no-store');
 assert(!p.load.disabled,'rows can be asked for');assert(p.clear.hidden,'nothing to clear yet');
 assert(p.summary.textContent.includes('4')&&p.summary.textContent.includes('masked')&&p.summary.textContent.includes('hidden by your EBX permissions'),p.summary.textContent);
 assert(p.body.textContent.includes('Customer name')&&p.body.textContent.includes('Classified Confidential')&&p.body.textContent.includes('Not classified yet'),'the plan names what is shown and why the rest is masked: '+p.body.textContent);
 p.answers.push({body:Object.assign(plan(true,columns),{truncated:true,rows:[['Ada Lovelace',null,'12.50',null],['',null,{hidden:true},null]]})});
 p.load.onclick();await settle();
 assert.equal(p.calls[1].url,CFG.local);assert.equal(p.calls[1].method,'POST');
 let text=p.body.textContent;
 assert(text.includes('Ada Lovelace')&&text.includes('12.50')&&text.includes('First 2 rows'),text);
 assert(text.includes('empty')&&text.includes('hidden'),'an empty value and a field hidden on one record are said: '+text);
 assert(!text.includes('IBAN'),'masked columns are folded away by default');
 assert(text.includes('Show the 2 masked columns'),text);
 assert(!p.clear.hidden&&p.load.textContent==='Read again','after a read: clear and read again');
 // the masked columns on demand: named, never valued
 const toggle=p.body.find(e=>e.tag==='button'&&e.textContent.startsWith('Show the 2'))[0];toggle.onclick();
 text=p.body.textContent;assert(text.includes('IBAN')&&text.includes('masked')&&text.includes('Hide the masked columns'),text);
 // one record at a time
 p.body.find(e=>e.tag==='button'&&e.textContent==='One record at a time')[0].onclick();
 assert(p.body.textContent.includes('Record 1 of 2')&&p.body.textContent.includes('Ada Lovelace'),p.body.textContent);
 p.body.find(e=>e.tag==='button'&&e.attrs['aria-label']==='Next record')[0].onclick();
 assert(p.body.textContent.includes('Record 2 of 2')&&!p.body.textContent.includes('Ada Lovelace'));
 p.body.find(e=>e.tag==='button'&&e.textContent==='Table')[0].onclick();
 // "hide values": display only, no new call, masked stays masked
 p.privacy.checked=true;p.privacy.onchange();
 assert(!p.body.textContent.includes('Ada Lovelace')&&p.body.textContent.includes('••••')&&p.body.textContent.includes('Values are hidden on this screen'),p.body.textContent);
 p.privacy.checked=false;p.privacy.onchange();assert(p.body.textContent.includes('Ada Lovelace'));assert.equal(p.calls.length,2,'no call for a display change');
 // clear: back to the plan
 p.clear.onclick();assert(!p.body.textContent.includes('Ada Lovelace')&&p.body.textContent.includes('Classified Confidential')&&p.clear.hidden);
 // a stale answer (cleared while it was on its way) is dropped
 p.answers.push({body:Object.assign(plan(true,columns),{rows:[['Too late',null,'1',null]]})});p.load.onclick();p.clear.onclick();await settle();
 assert(!p.body.textContent.includes('Too late'),'a stale answer is not drawn');

 // 2. what an answer holds never beats the plan
 const api=p.root.ftPreview;
 assert.equal(api.cell(col('S',false),0,{S:'secret'}).state,'masked','a column the plan masks is masked whatever the answer holds');
 assert.equal(api.cell(col('S',false),0,['secret']).state,'masked');
 assert.equal(api.cell(col('S',true),0,{S:'[MASKED]'}).state,'masked','the source rule masked it');
 assert.equal(api.cell(col('S',true),0,{S:{a:1}}).state,'masked','a nested value is never printed');
 assert.equal(api.cell(col('S',true),0,{}).state,'absent');assert.equal(api.cell(col('S',true),0,{S:null}).state,'empty');
 assert.deepEqual(api.cell(col('S',true),0,{S:0}),{state:'value',text:'0'});

 // 3. nothing cleared for display: no read at all
 p=page(CFG);p.answers.push({body:plan(true,[col('A',false),col('B',false,'PERSONAL_DATA')])});p.run();await settle();
 assert(p.load.disabled&&p.body.textContent.includes('no column is cleared for display yet'),p.body.textContent);
 p.load.onclick();await settle();assert.equal(p.calls.length,1,'a disabled preview reads nothing');

 // 4. a table read at its source: reserved, and said so; an administrator reads it through ebx-connectors
 p=page(CFG);p.answers.push({body:plan(false,[col('A',true),col('B',false,'TABLE_PROTECTED')])});p.run();await settle();
 assert(p.load.disabled&&p.body.textContent.includes('reserved to catalog administrators'),p.body.textContent);
 p=page(Object.assign({},CFG,{canRemote:true}));p.answers.push({body:plan(false,[col('A',true),col('B',true),col('C',false,'CONFIDENTIAL')])});p.run();await settle();
 assert(!p.load.disabled);p.answers.push({body:{truncated:false,rows:[{A:'x1',B:'[MASKED]',C:'never'}]}});p.load.onclick();await settle();
 assert.equal(p.calls[1].url,CFG.remote);
 assert(p.body.textContent.includes('x1')&&!p.body.textContent.includes('never')&&p.body.textContent.includes('1 rows: the whole table'),p.body.textContent);
 // rows the page cannot display (grouped fields dropped by the source rule)
 p=page(Object.assign({},CFG,{canRemote:true}));p.answers.push({body:plan(false,[col('g/a',true),col('g/b',true)])});p.run();await settle();
 p.answers.push({body:{rows:[{},{}]}});p.load.onclick();await settle();assert(p.body.textContent.includes('cannot display'),p.body.textContent);

 // 5. problems and refusals
 p=page(CFG);p.answers.push({body:plan(false,[],{problem:'NO_CONNECTION'})});p.run();await settle();
 assert(p.load.disabled&&p.body.textContent.includes('this source has no connection'),p.body.textContent);
 p=page(CFG);p.answers.push({status:403,body:{}});p.run();await settle();assert(p.body.textContent.includes('The preview was refused'),p.body.textContent);
 p=page(Object.assign({},CFG,{canRemote:true}));p.answers.push({body:plan(false,[col('A',true)])});p.run();await settle();
 p.answers.push({status:400,body:{}});p.load.onclick();await settle();assert(p.body.textContent.includes('The source did not answer the preview'),p.body.textContent);
 assert(!p.load.disabled,'the reader can retry');
 console.log('PASS preview: plan before rows, masked stays masked, folded masked columns, record view, hide values, clear, stale answer, reserved source reads, problems');
})().catch(e=>{console.error(e);process.exitCode=1;});
