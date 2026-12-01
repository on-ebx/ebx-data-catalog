const fs=require('fs'),vm=require('vm'),assert=require('assert'),path=require('path'),bundle=require('./bundle.cjs');
// the page script keys its browser storage by the EBX user: the storage helper the server inlines before it
const helper=fs.readFileSync(path.join(path.dirname(process.argv[2]),'user-storage.js'),'utf8');
class Storage{
 constructor(){this.map={};}
 get length(){return Object.keys(this.map).length;} key(i){return Object.keys(this.map)[i]===undefined?null:Object.keys(this.map)[i];}
 getItem(k){return k in this.map?this.map[k]:null;} setItem(k,v){this.map[k]=String(v);} removeItem(k){delete this.map[k];}
}
class Element {
 constructor(tag){this.tag=tag;this.children=[];this.dataset={};this.value='';this.attrs={};this.style={};this.classList={toggle:()=>{}};}
 addEventListener(event,fn){this['on'+event]=fn;}
 appendChild(n){this.children.push(n);return n;} replaceChildren(){this.children=[];}
 setAttribute(k,v){this.attrs[k]=v;} querySelectorAll(tag){return this.children.filter(n=>n.tag===(tag==='tr[data-key]'?'tr':tag));}
 scrollIntoView(){this.scrolled=true;}
}
function searchValue(ids){return ids['ftg-search'].value;}
async function run(failed=false,lang='en',tableMode=false){
 const ids={};for(const id of ['search','status','index','terms','more','message','sentinel'])ids['ftg-'+id]=new Element('div');
 if(tableMode)for(const id of ['tbl-body','card-view','table-view','view-card','view-table'])ids['ftg-'+id]=new Element('div');
 const root=new Element('main');root.dataset.user='alice';root.dataset.table='/ebx-ui/ui/custom/example/data/BDataCatalog/DataCatalog/root/GlossaryTerm';root.dataset.messages=JSON.stringify(bundle.dictionary(lang,'glossary.js.'));
 ids['ftg-endpoint']=new Element('span');ids['ftg-endpoint'].dataset.url='/ebx-ui/callback?service=glossary';
 const session=new Storage(),local=new Storage(),saved=session.map;
 if(failed)saved['ftg:alice:/ebx-ui/ui/custom/example/action/1']=JSON.stringify({key:'missing',count:60});
 // what another user, or an older version without the rule, left in the tab
 saved['ftg:bob:/ebx-ui/ui/custom/example/action/1']=JSON.stringify({q:'bob secret',status:'',letter:'B',count:3,key:'X'});
 saved['ftg:/ebx-ui/ui/custom/example/action/1']=JSON.stringify({q:'legacy secret',status:'',letter:'L',count:3,key:'X'});
 saved['ftdcOrigin']=JSON.stringify({id:'x',url:'/ebx-ui/old'});saved['ftdcOrigin:bob']=JSON.stringify({id:'x',url:'/ebx-ui/bob'});
 saved['unrelated']='kept';local.map['ftcxView:bob']='"list"';
 let calls=0;const queries=[];
 const context={URL,URLSearchParams,setTimeout,clearTimeout,console,
 document:{querySelector:()=>root,getElementById:id=>ids[id],createElement:t=>new Element(t)},
 sessionStorage:session,localStorage:local,top:{location:{href:'http://localhost:8080/ebx-ui/ui/custom/example/action/1',pathname:'/ebx-ui/ui/custom/example/action/1'}},
 EBX_AJAXResponseHandler:function(){this.sendRequest=u=>{calls++;queries.push(u);if(failed)this.handleAjaxResponseFailed();else this.handleAjaxResponseSuccess(JSON.stringify({terms:[{key:'COUNTRY',predicate:"./code='COUNTRY'",label:'Country',definition:'A geographic territory',status:'APPROVED'}],next:''}));};}};
context.window=context; // as in a browser: the global object is the window
 vm.runInNewContext(helper+'\n'+fs.readFileSync(process.argv[2],'utf8'),context);
 await new Promise(r=>setImmediate(r));
 assert.equal(calls,1);
 assert.deepEqual(Object.keys(saved).filter(k=>/bob|legacy/.test(k)||k==='ftdcOrigin'),[],'the other users keys and the old user-less names are gone at opening');
 assert.equal(saved.unrelated,'kept','keys of other applications are left alone');
 assert.equal(local.length,0,'the other users localStorage keys are gone too');
 assert.equal(searchValue(ids),'','another user\'s search is never restored');
 if(tableMode){
  ids['ftg-view-table'].onclick();
  assert.equal(ids['ftg-card-view'].hidden,true);
  assert.equal(ids['ftg-table-view'].hidden,false);
  assert.equal(ids['ftg-tbl-body'].children.length,1);
  assert(ids['ftg-tbl-body'].children[0].innerHTML.includes('Country'));
  assert.equal(ids['ftg-more'].style.display,'');
  ids['ftg-view-card'].onclick();assert.equal(ids['ftg-card-view'].hidden,false);
  return;
 }
 assert.equal(ids['ftg-index'].children.length,28);
 if(failed){assert.equal(ids['ftg-more'].textContent,lang==='fr'?'Réessayer le chargement':'Retry loading');return;}
 if(lang==='fr'){assert.equal(ids['ftg-index'].children[0].textContent,'Tout');assert(ids['ftg-message'].textContent.indexOf('1 termes chargés')===0,ids['ftg-message'].textContent);return;}
 assert.equal(ids['ftg-index'].children[0].textContent,'All');assert.equal(ids['ftg-message'].textContent,'1 terms loaded · End of results.');
 const link=ids['ftg-terms'].children[0].children[0].children[0];
 assert.equal(new URL(link.href).searchParams.get('workspaceDisplay'),"record:./code='COUNTRY'");
 link.onclick();assert.equal(JSON.parse(saved['ftdcOrigin:alice']).id,'/root/GlossaryTerm|COUNTRY');assert(!('ftdcOrigin' in saved),'no user-less key written');
 assert(Object.keys(saved).every(k=>k==='unrelated'||/^(ftg|ftdcOrigin):alice(:|$)/.test(k)),'every key written carries the user: '+Object.keys(saved));
 ids['ftg-index'].children[3].onclick();await new Promise(r=>setImmediate(r));
 assert(queries[1].includes('letter=C'));assert.equal(ids['ftg-terms'].children.length,1);
 assert.equal(ids['ftg-more'].hidden,true);
}
(async()=>{await run();await run(true);await run(false,'fr');await run(true,'fr');await run(false,'en',true);console.log('PASS: glossary alphabet, safe record URL, return context, filtering, end-of-results and bounded retry, bilingual texts, card/table toggle and shared paging');})().catch(e=>{console.error(e);process.exitCode=1;});
