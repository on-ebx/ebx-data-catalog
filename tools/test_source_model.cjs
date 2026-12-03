// The model diagram of a source (source-model.js, embedded by SourceModelPane): the part that computes, without a page. Which
// columns a card shows, where the tables go (no card over another, a schema in one block), how a relation line runs.
// Usage: node test_source_model.cjs <path to source-model.js>
const fs=require('fs'),vm=require('vm'),assert=require('assert');
const source=fs.readFileSync(process.argv[2],'utf8');
assert(!/innerHTML|insertAdjacentHTML|document\.write|outerHTML/.test(source),'names and descriptions only ever enter the page as text');
assert(!/localStorage|sessionStorage|indexedDB/.test(source),'the diagram keeps nothing in the browser');
const m=/\/\/ -- pure[^\n]*\n([\s\S]*?)\/\/ -- end pure/.exec(source);assert(m,'the pure part is marked');
const api={};vm.runInNewContext(m[1]+'\nout.visibleColumns=visibleColumns;out.cardHeight=cardHeight;out.anchorY=anchorY;out.layout=layout;out.groupBoxes=groupBoxes;out.route=route;'
 +'out.K={CARD_W:CARD_W,HEAD_H:HEAD_H,ROW_H:ROW_H,ROWS_MAX:ROWS_MAX};',{out:api,Math});
const K=api.K;

// which columns a card shows
const wide={key:'T',columns:[]};for(let i=0;i<20;i++)wide.columns.push({name:'C'+i,pk:i===15});
const linked={'T\nC18':1};
let v=api.visibleColumns(wide,linked,false,false);
assert.equal(v.rows.length,K.ROWS_MAX);assert(v.rows.includes(15)&&v.rows.includes(18),'the key and the linked column are kept: '+v.rows);
assert.deepEqual(v.rows.slice().sort((a,b)=>a-b),v.rows,'in their order');assert.equal(v.more,8);assert(!v.less);
v=api.visibleColumns(wide,linked,true,false);assert.deepEqual(v.rows,[15,18]);assert.equal(v.more,18);
v=api.visibleColumns(wide,linked,true,true);assert.equal(v.rows.length,20);assert.equal(v.more,0);assert(v.less,'a card opened in full can be folded back');
v=api.visibleColumns({key:'S',columns:[{name:'a'},{name:'b'}],moreColumns:5},{},false,false);assert.equal(v.rows.length,2);assert.equal(v.more,5,'columns the server did not list are counted');
assert.equal(api.cardHeight({rows:[1,2,3],more:0,less:false}),K.HEAD_H+3*K.ROW_H+6);
assert.equal(api.cardHeight({rows:[1,2,3],more:4,less:true}),K.HEAD_H+5*K.ROW_H+6);
const small={key:'S',columns:[{name:'id',pk:true},{name:'x'},{name:'y'}]},sv=api.visibleColumns(small,{},false,false);
assert.equal(api.anchorY(small,sv,'x'),K.HEAD_H+K.ROW_H+K.ROW_H/2);assert.equal(api.anchorY(small,sv,null),K.HEAD_H/2);
assert.equal(api.anchorY(wide,api.visibleColumns(wide,{},false,false),'C19'),K.HEAD_H+K.ROWS_MAX*K.ROW_H+K.ROW_H/2,'a column the card does not show: its "more" row');

// where the tables go
const tables=[];for(const [schema,n] of [['SALES',7],['HR',3],['',1],['REF',14]])for(let i=0;i<n;i++)tables.push({key:schema+'.'+i,schema,columns:new Array(3+((i*7)%11)).fill(0).map((x,j)=>({name:'c'+j}))});
const relations=[{from:'SALES.0',to:'SALES.3'},{from:'SALES.3',to:'SALES.6'},{from:'HR.1',to:'SALES.0'},{from:'REF.2',to:'REF.2'}];
const heightOf=t=>api.cardHeight(api.visibleColumns(t,{},false,false));
const pos=api.layout(tables,relations,heightOf).pos;
assert.equal(Object.keys(pos).length,tables.length,'every table is placed');
const rect=t=>({x:pos[t.key].x,y:pos[t.key].y,w:K.CARD_W,h:heightOf(t)});
const over=(a,b)=>a.x<b.x+b.w&&b.x<a.x+a.w&&a.y<b.y+b.h&&b.y<a.y+a.h;
for(let i=0;i<tables.length;i++)for(let j=i+1;j<tables.length;j++)assert(!over(rect(tables[i]),rect(tables[j])),'no card over another: '+tables[i].key+' / '+tables[j].key);
for(const t of tables)assert(pos[t.key].x>=0&&pos[t.key].y>=0);
const boxes=api.groupBoxes(tables,pos,heightOf);assert.equal(boxes.length,4);
for(let i=0;i<boxes.length;i++)for(let j=i+1;j<boxes.length;j++)assert(!over(boxes[i],boxes[j]),'the block of a schema does not run into another: '+boxes[i].name+' / '+boxes[j].name);
assert.equal(boxes.find(b=>b.name==='REF').count,14);
assert.deepEqual(api.layout([],[],heightOf).pos,{});
// one schema of forty tables: a block of about the shape of the place it is drawn in, not a tall strip
const many=[];for(let i=0;i<40;i++)many.push({key:'M'+i,schema:'BIG',columns:new Array(8).fill(0).map((x,j)=>({name:'c'+j}))});
for(const aspect of [1.5,2.4]){const mp=api.layout(many,[],heightOf,aspect).pos,box=api.groupBoxes(many,mp,heightOf)[0];
 assert(box.w/box.h>aspect*0.55&&box.w/box.h<aspect*1.8,'aspect '+aspect+': '+box.w+' x '+box.h);
 for(let i=0;i<many.length;i++)for(let j=i+1;j<many.length;j++)assert(!over({x:mp[many[i].key].x,y:mp[many[i].key].y,w:K.CARD_W,h:heightOf(many[i])},{x:mp[many[j].key].x,y:mp[many[j].key].y,w:K.CARD_W,h:heightOf(many[j])}));}

// how a relation runs
let line=api.route({x:0,y:0},40,{x:600,y:300},315,1);
assert(line.d.startsWith('M'+K.CARD_W+' 40')&&line.d.endsWith('H600')&&line.dir===1&&line.ax===600&&line.ay===315,'left to right: '+line.d);
line=api.route({x:600,y:0},40,{x:0,y:300},315,1);
assert(line.d.startsWith('M600 40')&&line.d.endsWith('H'+K.CARD_W)&&line.dir===-1,'right to left: '+line.d);
line=api.route({x:100,y:0},40,{x:100,y:300},315,2);
assert(line.d.startsWith('M'+(100+K.CARD_W)+' 40')&&line.d.endsWith('H'+(100+K.CARD_W))&&line.dir===-1,'one above the other: round the right side: '+line.d);
assert(/Q/.test(line.d),'with rounded corners');
line=api.route({x:0,y:0},40,{x:600,y:0},40,1);assert.equal(line.d,'M'+K.CARD_W+' 40 H600','level: a straight line');
assert(!/NaN|undefined/.test(api.route({x:10,y:10},41,{x:10,y:10},15,7).d),'a table that points to itself');
console.log('PASS source model: visible columns, card height and anchors, layout without overlap, schema blocks, relation lines');
