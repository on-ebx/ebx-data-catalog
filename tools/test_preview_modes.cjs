const fs=require('fs'),vm=require('vm'),assert=require('assert');
const source=fs.readFileSync(process.argv[2],'utf8');
const script=source.match(/w\.addJS\("(.*)"\);/)[1].replaceAll('"+previewBase+query+"','/ebx-connectors/rest/v1/catalog/preview?asset="+query+"').replaceAll('"+element+"','catalogPreview87').replaceAll('"+id+"','k87').replaceAll('"+query+"','SRC%3ASALES.ORDERS').replaceAll('"+com.on.ebx.catalog.core.ContextPaths.connectors()+"','/ebx-connectors/').replaceAll('"+messages+"',JSON.stringify(require('./bundle.cjs').dictionary('en','preview.js.')));
class Element {
 constructor(){this.children=[];this.style={};this.value='';}
 appendChild(child){this.children.push(child);return child;}
 set textContent(value){this.text=value;this.children=[];}
 get textContent(){return (this.text||'')+this.children.map(c=>c.textContent).join('|');}
}
const target=new Element(),load=new Element(),clear=new Element(),standard=new Element(),masked=new Element();standard.value='standard';masked.value='masked';
const document={getElementById:id=>id.endsWith('Load')?load:id.endsWith('Clear')?clear:target,querySelectorAll:()=>[standard,masked],createElement:()=>new Element(),createTextNode:text=>{const e=new Element();e.textContent=text;return e;}};
let calls=0,url='';
const context={document,fetch:u=>{calls++;url=u;return Promise.resolve({ok:true,json:()=>Promise.resolve({masking:'Server protection',rows:[{Name:'Public example',Secret:'[MASKED]'}]})});}};
vm.runInNewContext(script,context);
(async()=>{load.onclick();await new Promise(resolve=>setImmediate(resolve));assert(target.textContent.includes('Public example'));assert(target.textContent.includes('[MASKED]'));
masked.onchange();assert(!target.textContent.includes('Public example'));assert(target.textContent.includes('[MASKED]'));
standard.onchange();assert(target.textContent.includes('Public example'));assert(target.textContent.includes('[MASKED]'));assert.equal(calls,1);assert(url.endsWith('preview?asset=SRC%3ASALES.ORDERS'),'the asset key goes URL-encoded: '+url);
masked.onchange();assert(target.textContent.includes('All values masked for display'),'the note comes from the bundle: '+target.textContent);standard.onchange();
clear.onclick();assert.equal(target.textContent,'');masked.onchange();assert.equal(target.textContent,'');
load.onclick();clear.onclick();await new Promise(resolve=>setImmediate(resolve));assert.equal(target.textContent,'');
console.log('PASS preview default, mask-all, protected value preservation, local toggle, clear and stale response rejection');})().catch(e=>{console.error(e);process.exitCode=1;});
