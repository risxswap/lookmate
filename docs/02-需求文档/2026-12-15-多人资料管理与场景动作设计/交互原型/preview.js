(()=>{
const $=s=>document.querySelector(s), main=$('main'), sheet=$('#sheet'), veil=$('#veil')
const paths={home:'M3 10 12 3 21 10V21H15V14H9V21H3Z',design:'M4 20 5 15 17 3 21 7 9 19Z M14 6 18 10',wardrobe:'M12 8V7a2.5 2.5 0 1 0-2.5-2.5M12 8 2 16Q1 18 4 18H20Q23 18 22 16Z',me:'M5 21V19a7 6 0 0 1 14 0V21M16 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0',next:'M9 6 15 12 9 18',down:'M6 9 12 15 18 9',back:'M15 5 8 12 15 19',arrow:'M5 19 19 5M6 5H19V18',close:'M6 6 18 18M6 18 18 6',check:'M4 12 10 18 20 6',plus:'M12 4V20M4 12H20',history:'M3 12a9 9 0 1 0 2-6L3 8M3 3V8H8M12 7V12L15 14',photo:'M3 4H21V20H3ZM3 16 9 10 13 14 16 11 21 16M17 8a1 1 0 1 1-2 0 1 1 0 1 1 2 0',group:'M3 21V18a6 5 0 0 1 12 0V21M12.5 7a3.5 3.5 0 1 1-7 0 3.5 3.5 0 1 1 7 0M16 4Q22 7 16 10M18 14Q22 15 21 21',shirt:'M8 3Q12 9 16 3L22 6 20 12 17 11 17 21H7V11L4 12 2 6Z',hair:'M7 9 20 20M20 4 7 15M9 7a3 3 0 1 0-6 0 3 3 0 1 0 6 0M9 17a3 3 0 1 0-6 0 3 3 0 1 0 6 0',gallery:'M4 3H11V12H4ZM15 3H21V8H15ZM4 16H11V21H4ZM15 12H21V21H15Z',spark:'M10 4Q10 13 2 13Q10 13 10 22Q10 13 18 13Q10 13 10 4ZM19 2V8M16 5H22'}
const icon=k=>`<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${paths[k]}"/></svg>`
const img=(n,c='')=>`<img alt="" class="${c}" src="素材/${n}.jpg">`, btn=(a,t,c='')=>`<button data-a="${a}" class="${c}">${t}</button>`, row=(a,t,v='')=>btn(a,`<span>${t}</span><span>${v}${icon('next')}</span>`,'row'), block=(t,body)=>`<h3>${t}</h3><div class="card">${body}</div>`, bar=(t,a,l='全部')=>`<div class="bar"><h3>${t}</h3>${btn(a,l+icon('next'),'more')}</div>`, tile=(a,n,t,s='')=>btn(a,img(n)+`<b>${t}</b><small>${s}</small>`,'tile'), grid=(content,c='')=>`<div class="grid ${c}">${content}</div>`, chips=(values,selected,action)=>`<div class="chips">${values.map((t,i)=>btn(action+':'+i,t,i===selected?'on':'')).join('')}</div>`
const tabs=['首页','设计','衣橱','我的'], names=['我','林舟'], faces=[25,28], face=i=>img(faces[i],'face')
const collections=['写真','发型','穿搭','场景','动作'], presets=[[[40,'午后光影'],[16,'柔光白裙'],[7,'都市肖像'],[33,'侧颜特写']],[[24,'轻盈短发'],[30,'低马尾'],[27,'层次短发'],[33,'自然长卷'],[31,'利落短发'],[37,'复古卷发']],[[1,'日常针织'],[7,'深色西装'],[5,'清爽通勤'],[2,'城市休闲']],[[40,'暖色庭院'],[10,'灰调影棚']],[[40,'双人并肩'],[30,'侧身回眸'],[4,'自然站立'],[12,'双手插袋']]]
const options={发型:['保留原样','自然长卷','轻盈短发','利落短发','AI 自由设计'],穿搭:['保留原样','AI 自由设计','衣橱搭配','指定搭配','参考穿搭'],美化:['真实还原','自然美化','写真精修','自定义'],表情:['自然','微笑','大笑','沉静'],视线:['自然','看镜头','看远方','看向对方'],场景:['保留原背景','暖色庭院','灰调影棚','日落海滩','AI 自由设计'],动作:['自然站立','双人并肩','牵手散步','并坐看日落','AI 自由设计'],构图:['自动','全身','半身','特写'],比例:['3:4','1:1','9:16','4:3'],方式:['相同方案','不同动作','自由组图'],还原:['尽量还原','参考创作']}
const refFields=['动作','场景','构图','光线','穿搭','发型','表情']
const refKeys=['人物动作','场景背景','镜头构图','光线氛围','人物穿搭','人物发型','人物表情']
const drafts=names.map(()=>new Map())
let nextDraftId=0, draftId
let current=0, tab=0, category=0, closet=0, page='tab', stack=[], draft, focus=0, choice=0, ref=new Set(), sceneMode=0, work, records=[], pending, priorFocus
const switcher=()=>btn('switch',face(current)+names[current]+icon('down'),'switch')
const top=(other)=>`<div class="line">${switcher()}${other}</div>`
const initial=[{title:'午后光影',pics:[40],ids:[0,1]},{title:'柔光肖像',pics:[33],ids:[0]},{title:'日常通勤',pics:[5],ids:[0]},{title:'简约西装',pics:[7],ids:[1]},{title:'周末街拍',pics:[2],ids:[1]}]
const works=()=>[...records,...initial].filter(r=>r.ids.includes(current))
const tiles=(limit)=>works().slice(0,limit).map((r,i)=>tile('work:'+i,r.pics[0],r.title,`${r.ids.length} 人 · ${r.pics.length} 张`)).join('')
function saveDraft(){
 const list=drafts[current]
 list.delete(draftId)
 list.set(draftId,structuredClone(draft))
}
function resume(){
 const count=drafts[current].size
 if(!count)return ''
 return btn('resume',icon('design')+(count===1?'继续上次的设计':'选择草稿 · '+count+' 份')+icon('next'),'banner')
}
function openDraft(id){
 const list=drafts[current]
 if(!id&&list.size>1){
  const rows=[...list].reverse().map(([key,d])=>row('resume:'+key,
   `草稿 ${key} · ${d.source}`,d.ids.map(i=>names[i]).join('、')+` · ${d.n} 张`))
  return popup('选择草稿',rows.join(''))
 }
 draftId=id||list.keys().next().value
 draft=structuredClone(list.get(draftId))
 focus=draft.ids[0]
 return go('studio')
}
function home(){return top(btn('history',icon('history')+'设计记录','more'))+resume()+btn('hero',img(40)+`<div class="caption"><div><b>午后光影</b><span>双人写真 · 使用模板</span></div><div class="circle">${icon('arrow')}</div></div>`,'hero')+`<div class="start">${btn('free',icon('spark')+'自由设计','primary')}${btn('ref',icon('photo')+'参考图创作','primary soft')}</div><div class="tools">${['发型设计','穿搭设计','多人合影','写真模板'].map((t,i)=>btn(['lib:1','lib:2','pair','lib:0'][i],icon(['hair','shirt','group','gallery'][i])+t)).join('')}</div>`+bar('最近作品','history')+grid(tiles(3),'three')+bar('常用搭配','closet:1')+outfits()}
function library(){return top(btn('free',icon('plus')+'自由设计','more'))+resume()+`<h2>设计灵感</h2>`+chips(collections,category,'lib')+grid(presets[category].map(([n,t],i)=>tile('item:'+i,n,t,n===40?'双人':category===0?'单人':'')).join(''))}
function outfits(){return grid((current?[[7,'黑色西装'],[2,'休闲外套']]:[[1,'浅色针织'],[5,'条纹衬衫']]).map(([n,t])=>tile('use:'+n,n,t)).join(''))}
function wardrobe(){return top(btn('people',icon('group')+'管理人物','more'))+`<h2>${current?'林舟的衣橱':'我的衣橱'}</h2>`+chips(['衣物','常用搭配'],closet,'closet')+(closet?outfits():grid((current?[[12,'格纹夹克'],[0,'蓝色衬衫'],[21,'深灰卫衣']]:[[4,'淡紫开衫'],[13,'牛仔外套'],[10,'灰色西装']]).map(([n,t])=>tile('use:'+n,n,t,'示例穿搭')).join('')))}
function me(){return `<h2>我的</h2><p class="note">示例账号 · 微信已绑定</p>`+block('人物档案',row('switch',`<span class="inline">${face(current)}${names[current]}</span>`,'切换人物')+row('people','管理人物','2 位')+row('info','照片、尺寸与偏好',names[current]))+block('我的创作',row('history','设计记录')+row('saved','我的收藏'))+block('账号',row('account','账号设置'))}
function show(title,html,action=''){
 $('header').innerHTML=(page==='tab'?'':'<button data-a="back" aria-label="返回">'+icon('back')+'</button>')+title+'<i aria-hidden="true">•••<b></b>◉</i>'
 main.innerHTML=html
 $('#foot').innerHTML=page==='tab'?`<footer>${tabs.map((t,i)=>btn('tab:'+i,icon(['home','design','wardrobe','me'][i])+t,tab===i?'on':'')).join('')}</footer>`:action?`<div class="bottom">${action}</div>`:''
}
function newDraft(pair=false){const ids=pair?[current,1-current]:[current];return {ids,person:[{},{}],common:{},n:1,source:'',text:'',pic:null}}
function create(named='自由设计',pair=false,pic=null){draftId=++nextDraftId;draft=newDraft(pair);draft.source=named;draft.pic=pic;focus=current;return draft}
const personal=['发型','穿搭','美化','表情','视线']
const fields=k=>personal.includes(k)?draft.person[focus]:draft.common
const value=k=>fields(k)[k]||options[k][0]
const field=k=>row('edit:'+k,k==='方式'?'组图方式':k,value(k))
function referenceLabels(d){
 if(!d.refs)return []
 return d.refs.filter(j=>{
  const field=refFields[j]
  if(personal.includes(field))return d.ids.some(id=>d.person[id][field]==='参考图')
  return field==='场景'?options.还原.includes(d.common.场景):d.common[field]==='参考图'
 }).map(j=>refKeys[j])
}
function studio(resetGaze){let d=draft
 const notice=resetGaze?'<p class="banner" role="status">已改为单人出镜，视线恢复为自然。你可以重新选择视线。</p>':''
 const labels=referenceLabels(d)
 const people=d.ids.map(i=>btn('focus:'+i,face(i)+names[i],focus===i?'on':'')).join('')+(d.ids.length===1?btn('participants',icon('plus')+'添加人物','add'):'')
 const source=d.pic!==null?`<div class="banner">${img(d.pic)}<div>${d.source}${labels.length?`<br><small>${labels.join('、')}</small>`:''}</div></div>`:''
 show('设计工作室',notice+source+bar('本次出镜','participants','调整人物')+`<div class="people">${people}</div>`+block(`${names[focus]}的造型`,personal.map(field).join(''))+block('共同画面',['场景','动作','构图','比例'].map(field).join(''))+`<h3>生成张数</h3>`+chips([1,2,4,6].map(x=>x+' 张'),[1,2,4,6].indexOf(d.n),'count')+(d.n>1?`<div class="card">${field('方式')}</div>`:'')+`<h3>补充要求</h3><textarea placeholder="选填，例如保留眼镜，光线柔和一些" rows="3"></textarea><p class="note">人物照片自动选取。原型使用本地样图演示，不会真实生成。</p>`,btn('review',`预览设计 · ${d.n} 张`,'primary'))
 $('textarea').value=d.text;$('textarea').oninput=e=>d.text=e.target.value
}
function review(){let d=draft
 const labels=referenceLabels(d)
 show('确认设计',`<h2>${d.source}</h2><p class="note">${d.ids.length} 人 · ${d.n} 张${d.n>1?' · '+value('方式'):''}</p>`+d.ids.map(i=>block(names[i],`<div class="notice">${personal.map(k=>d.person[i][k]||options[k][0]).join(' · ')}</div>`)).join('')+block('共同画面',`<div class="notice">${['场景','动作','构图','比例'].map(value).join(' · ')}</div>`)+(labels.length?`<p>参考 ${labels.join('、')}</p>`:'')+`<p id="memo"></p><p class="note">这是交互演示。确认后直接展示本地样图，不会发出生成请求。</p>`,btn('back','调整','primary soft')+btn('submit','模拟生成','primary'))
 $('#memo').textContent=d.text
}
function render(scroll=0,resetGaze=false){
 if(page==='tab')show(tab===0?'Lookmate':tabs[tab],[home,library,wardrobe,me][tab]())
 if(page==='studio')studio(resetGaze)
 if(page==='review')review()
 if(page==='history')show('设计记录',top('<small>按参与人物查看</small>')+grid(tiles()))
 if(page==='ref')show('参考图创作',img(40,'cover')+'<p class="note">演示使用一张双人样图。出镜者由你选择的人物档案决定。</p><h3>想参考哪些内容？</h3><div class="chips wrap">'+refKeys.map((k,i)=>btn('toggle:'+i,(ref.has(i)?'✓ ':'')+k,ref.has(i)?'on':'')).join('')+'</div>'+(ref.has(1)?'<h3>场景用法</h3>'+chips(options.还原,sceneMode,'mode'):''),`<button data-a="applyRef" class="primary" ${ref.size?'':'disabled'}>带入工作室 · 已选 ${ref.size} 项</button>`)
 if(page==='result')show('作品详情',img(work.pics[choice],'cover result')+`<div class="bar"><h2>${work.title}</h2><small>${choice+1} / ${work.pics.length}</small></div>`+`<div class="chips">${work.pics.map((n,i)=>btn('pick:'+i,`第 ${i+1} 张`,i===choice?'on':'')).join('')}</div>`+`<p>${work.ids.map(i=>names[i]).join('、')} · ${work.pics.length} 张</p><p class="note">原型样图仅演示选图和继续创作，未实际生成。继续创作将另存一条记录。</p>`,btn('continue','用第 '+(choice+1)+' 张继续创作','primary'))
 main.scrollTop=scroll
}
function popup(title,content){if(veil.hidden)priorFocus=document.activeElement;veil.hidden=false;sheet.innerHTML=`<div class="line"><h3 id="sheetTitle">${title}</h3><button aria-label="关闭" data-a="close">${icon('close')}</button></div>`+content;sheet.scrollTop=0;sheet.querySelector('button').focus({preventScroll:true});main.inert=true;$('header').inert=true;$('#foot').inert=true}
function closeSheet(){if(veil.hidden)return;veil.hidden=true;main.inert=false;$('header').inert=false;$('#foot').inert=false;priorFocus?.focus({preventScroll:true})}
function go(target){stack.push([page,main.scrollTop]);page=target;render()}
function route(i){tab=i;stack=[];page='tab';render()}
function back(){if(page==='studio')saveDraft();const last=stack.pop()||['tab',0];page=last[0];render(last[1])}
function personList(action,selected){return names.map((n,i)=>btn(action+':'+i,`<span class="inline">${face(i)}${n}</span><span>${selected.includes(i)?icon('check'):''}</span>`,'row')).join('')}
function choosePeople(){popup('本次出镜人物','<p class="note">仅用于这次设计，不改变日常管理的人物。</p>'+personList('mark',pending)+`<button data-a="confirmPeople" class="primary" ${pending.length?'':'disabled'}>确定 · ${pending.length} 人</button>`)}
function template(n,t){create(t,n===40,n);draft.common={场景:n===40?'暖色庭院':'灰调影棚',动作:n===40?'双人并肩':'自然站立',构图:n===33?'特写':'半身'};draft.ids.forEach(i=>draft.person[i]={发型:'模板发型',穿搭:'模板穿搭'});popup(t,img(n,'cover')+`<p class="note">${draft.common.场景} · ${draft.common.动作} · 自然光</p>`+row('participants','出镜人物',draft.ids.map(i=>names[i]).join('、'))+btn('review','使用模板预览','primary')+btn('studio','调整设计','primary soft'))}
function run(command){
 const [action,key,sub]=command.split(':'), i=Number(key), scroll=main.scrollTop
 closeSheet()
 switch(action){
 case 'close':return
 case 'back':return back()
 case 'guide':if(page==='studio'||page==='review')saveDraft();route(0);if(key!=='home')run(key);return
 case 'tab':return route(i)
 case 'switch':return popup('切换当前人物','<p class="note">衣橱、最近作品和新设计的默认人物将一起切换。</p>'+personList('change',[current])+btn('people','管理人物','primary soft'))
 case 'change':current=i;return render()
 case 'people':return popup('管理人物',personList('profile',[])+`<p class="note">这里演示两份独立档案。新增和移除人物的流程待细化。</p>`)
 case 'profile':case 'info':{let j=action==='info'?current:i;return popup(names[j]+'的档案',grid([faces[j],j?7:5].map((n,k)=>`<div class="tile">${img(n)}<b>${k?'全身照':'头像照'}</b></div>`).join(''))+`<p class="note">人物资料、身体尺寸和偏好在此独立管理。原型只展示示例照片。</p>`+btn('change:'+j,'切换到'+names[j],'primary'))}
 case 'account':return popup('账号设置','<p class="note">示例账号 · 微信已绑定。切换人物不会改变账号头像、昵称或登录状态。</p>')
 case 'saved':return popup('我的收藏',grid(tile('work:0',works()[0].pics[0],works()[0].title,'示例收藏')))
 case 'history':return go('history')
 case 'work':work=works()[i];choice=0;return go('result')
 case 'pick':choice=i;return render(scroll)
 case 'continue':draftId=++nextDraftId;draft=work.data?structuredClone(work.data):newDraft();draft.ids=work.ids.slice();if(!work.data){draft.common={场景:'沿用原图',动作:'沿用原图',构图:'沿用原图'};draft.ids.forEach(id=>draft.person[id]={发型:'沿用原图',穿搭:'沿用原图'})}draft.source=`${work.title} · 第 ${choice+1} 张`;draft.pic=work.pics[choice];draft.n=1;focus=draft.ids[0];return go('studio')
 case 'resume':return openDraft(i)
 case 'lib':category=i;return route(1)
 case 'closet':closet=i;return route(2)
 case 'free':case 'pair':create(action==='pair'?'多人合影':'自由设计',action==='pair');if(action==='pair')draft.common.动作='双人并肩';return go('studio')
 case 'use':create('衣橱搭配',false,i);draft.person[focus].穿搭=closet?'指定搭配':'衣橱搭配';return go('studio')
 case 'hero':return template(40,'午后光影')
 case 'item':{let [n,t]=presets[category][i];if(!category)return template(n,t);create(t,n===40,n);let k=collections[category];fields(k)[k]=t;return go('studio')}
 case 'ref':ref=new Set([0,1,2,3]);sceneMode=0;return go('ref')
 case 'toggle':ref.has(i)?ref.delete(i):ref.add(i);return render(scroll)
 case 'mode':sceneMode=i;return render(scroll)
 case 'applyRef':create('参考图创作',ref.has(0),40);draft.refs=[...ref];refFields.forEach((k,j)=>{if(!ref.has(j))return;if(personal.includes(k))draft.ids.forEach(id=>draft.person[id][k]='参考图');else draft.common[k]=j===1?options.还原[sceneMode]:'参考图'});return go('studio')
 case 'studio':return go(action)
 case 'review':if(page!=='studio'){stack.push([page,main.scrollTop]);page='studio';main.scrollTop=0}return go(action)
 case 'focus':focus=i;return render(scroll)
 case 'participants':pending=draft.ids.slice();return choosePeople()
 case 'mark':pending=pending.includes(i)?pending.filter(n=>n!==i):[...pending,i];return choosePeople()
 case 'confirmPeople':{
  draft.ids=pending
  if(!pending.includes(focus))focus=pending[0]
  const solo=pending.length===1
  if(solo&&['双人并肩','牵手散步','并坐看日落'].includes(value('动作')))draft.common.动作='自然站立'
  const resetGaze=solo&&value('视线')==='看向对方'
  if(resetGaze)delete draft.person[focus].视线
  if(page!=='studio')go('studio')
  else render(resetGaze?0:scroll,resetGaze)
  return
 }
 case 'edit':return popup((personal.includes(key)?names[focus]+'的':'')+key,options[key].map((v,j)=>{if(draft.ids.length===1&&['双人并肩','牵手散步','并坐看日落','看向对方'].includes(v))return '';return btn('set:'+key+':'+j,`<span>${v}</span>${value(key)===v?icon('check'):''}`,'row')}).join('')+(key==='美化'?'<p class="note">选「自定义」后可在补充要求里说明。</p>':''))
 case 'set':fields(key)[key]=options[key][Number(sub)];return render(scroll)
 case 'count':draft.n=[1,2,4,6][i];return render(scroll)
 case 'submit':{const base=draft.pic??(draft.ids.length>1?40:focus?7:16);work={title:'示例作品 '+(records.length+1),ids:draft.ids.slice(),data:structuredClone(draft),pics:[base,5,7,33,12,16].slice(0,draft.n)};choice=0;records.unshift(work);drafts[current].delete(draftId);stack=[['tab',0]];tab=0;page='result';return render()}
 }
}
$('#guide').innerHTML=['home','switch','hero','pair','ref','history'].map((v,i)=>btn('guide:'+v,`<span>0${i+1}</span>${['首页与底部导航','切换当前人物','从写真模板开始','双人设计工作室','参考图创作','作品与继续创作'][i]}${icon('arrow')}`)).join('')
document.addEventListener('click',e=>{if(e.target===veil)closeSheet();const button=e.target.closest('[data-a]');if(button)run(button.dataset.a)})
document.addEventListener('keydown',e=>{if(e.key==='Escape'){if(!veil.hidden)closeSheet();else if(page!=='tab')back()}})
render()

})();
