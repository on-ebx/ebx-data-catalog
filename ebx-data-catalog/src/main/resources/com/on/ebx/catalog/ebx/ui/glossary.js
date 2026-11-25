(function () {
 'use strict';
 const root=document.querySelector('.ft-glossary'); if(!root)return;
 // audit D-23: the texts come from the page (data-messages, the bundle in the user's locale), never from this file
 let L={};try{L=JSON.parse(root.dataset.messages||'{}');}catch(e){}
 function tr(k){const s=L[k],a=arguments;if(s==null)return k;if(!/\{\d+\}/.test(s))return s;return s.replace(/''/g,"'").replace(/\{(\d+)\}/g,(m,i)=>a[+i+1]===undefined?m:String(a[+i+1]));}
 const search=document.getElementById('ftg-search'), status=document.getElementById('ftg-status');
 const index=document.getElementById('ftg-index'), list=document.getElementById('ftg-terms');
 const more=document.getElementById('ftg-more'), message=document.getElementById('ftg-message');
 // the page's state belongs to the EBX user (data-user, written by the server), never to the browser tab: ftdcStore keys it by the user
 const store=ftdcStore(root.dataset.user||''),stateExtra=window.top.location.pathname;
 let letter='',cursor='',busy=false,done=false,generation=0,count=0,restore=null,timer;
 restore=store.get('session','ftg',stateExtra);
 if(restore){search.value=restore.q||'';status.value=restore.status||'';letter=restore.letter||'';}
 function el(tag,text,css){const n=document.createElement(tag);if(text)n.textContent=text;if(css)n.className=css;return n;}
 ['',...'ABCDEFGHIJKLMNOPQRSTUVWXYZ','#'].forEach(l=>{
  const button=el('button',l||tr('all'));button.type='button';button.dataset.letter=l;
  button.onclick=()=>{letter=button.dataset.letter;restore=null;reset();};
  index.appendChild(button);
 });
 function save(key){store.set('session','ftg',stateExtra,{q:search.value,status:status.value,letter:letter,count:count,key:key});}
 function render(t){
  const article=el('article',null,'ftg-term');article.dataset.key=t.key;
  const heading=el('h2'),link=el('a',t.label);
  const url=new URL(root.dataset.table,window.top.location.href);
  url.searchParams.set('workspaceDisplay','record:'+t.predicate);link.href=url.href;link.target='_top';
  const openRecord=()=>{save(t.key);store.set('session','ftdcOrigin','',{id:'/root/GlossaryTerm|'+t.key,url:window.top.location.href});};
  link.onclick=openRecord;
  heading.appendChild(link);article.appendChild(heading);
  if(t.synonyms&&t.synonyms.length)article.appendChild(el('p',tr('alsoKnownAs',t.synonyms.join(', ')),'ftg-synonyms'));
  article.appendChild(el('p',t.definition||tr('noDefinition'),'ftg-definition'));
  const footer=el('div',null,'ftg-term-footer');
  const badges=el('div',null,'ftg-badges');
  if(t.status)badges.appendChild(el('span',tr('lifecycle',L['status.'+t.status]==null?t.status.toLowerCase():tr('status.'+t.status)),'ftg-badge '+(t.status==='APPROVED'?'approved':'draft')));
  if(t.domain)badges.appendChild(el('span',t.domain,'ftg-badge'));
  footer.appendChild(badges);
  const edit=el('a',t.editMode==='DIRECT'?tr('edit'):tr('requestEdit'),'ftg-edit');
  if(t.editMode==='DIRECT') edit.href=url.href;
  else {
   const requestUrl=new URL(root.dataset.table,window.top.location.href);
   requestUrl.searchParams.set('predicate',t.predicate);requestUrl.searchParams.set('service','GlossaryEdit');requestUrl.searchParams.set('serviceMode','RECORD');
   edit.href=requestUrl.href;
  }
  edit.target='_top';
  edit.title=t.editMode==='DIRECT'?tr('editTitle'):tr('requestTitle');
  edit.setAttribute('aria-label',edit.title);edit.onclick=openRecord;footer.appendChild(edit);
  article.appendChild(footer);list.appendChild(article);
 }
 async function load(){
  if(busy||done)return;busy=true;more.disabled=true;message.textContent=tr('loading');
  const token=generation;
  try{
   const params=new URLSearchParams({q:search.value.trim(),letter:letter,status:status.value,after:cursor});
   const endpoint=new URL(document.getElementById('ftg-endpoint').dataset.url,window.top.location.href);
   params.forEach((value,key)=>endpoint.searchParams.set(key,value));
   const data=await new Promise((resolve,reject)=>{
    const handler=new EBX_AJAXResponseHandler();
    handler.handleAjaxResponseSuccess=text=>{try{resolve(JSON.parse(text));}catch(e){reject(new Error(tr('invalid')));}};
    handler.handleAjaxResponseFailed=()=>reject(new Error(tr('failed')));
    handler.sendRequest(endpoint.href);
   });if(token!==generation)return;
   if(data.error)throw new Error(data.error);
   data.terms.forEach(render);count+=data.terms.length;cursor=data.next||'';done=!cursor;
   message.textContent=count?tr(done?'loadedEnd':'loadedMore',count):tr('none');
   more.hidden=done;more.textContent=tr('more');
   if(restore){
    const target=Array.from(list.children).find(n=>n.dataset.key===restore.key);
    if(target){target.scrollIntoView({block:'center'});restore=null;}
    else if(done||count>=restore.count)restore=null;
   }
  }catch(e){if(token===generation){restore=null;message.textContent=e.message;more.hidden=false;more.textContent=tr('retry');}}
  finally{if(token===generation){busy=false;more.disabled=false;if(restore&&!done)load();}}
 }
 function reset(){
  generation++;busy=false;done=false;cursor='';count=0;list.replaceChildren();more.hidden=false;
  index.querySelectorAll('button').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.letter===letter)));
  load();
 }
 search.oninput=()=>{clearTimeout(timer);restore=null;timer=setTimeout(reset,250);};
 status.onchange=()=>{restore=null;reset();};more.onclick=load;
 if(window.IntersectionObserver)new IntersectionObserver(entries=>{if(entries.some(e=>e.isIntersecting))load();},{rootMargin:'160px'}).observe(document.getElementById('ftg-sentinel'));
 reset();
})();
