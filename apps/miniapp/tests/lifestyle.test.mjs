import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import ts from 'typescript';
const source=path.resolve('src');
function environment(handler){
 const store=new Map(),calls=[],modules=new Map();let page;
 const wx={getStorageSync:k=>store.get(k),setStorageSync:(k,v)=>store.set(k,v),removeStorageSync:k=>store.delete(k),reLaunch:()=>{},showToast:()=>{},showModal:o=>o.success({confirm:true}),getUserCryptoManager:()=>({getRandomValues:o=>o.success({randomValues:new Uint8Array(16).fill(7).buffer})}),request:o=>{calls.push(o);Promise.resolve().then(()=>handler(o)).then(o.success,()=>o.fail({}));}};
 function load(name){const file=path.resolve(source,name.endsWith('.ts')?name:name+'.ts');if(modules.has(file))return modules.get(file).exports;const module={exports:{}};modules.set(file,module);const js=ts.transpileModule(fs.readFileSync(file,'utf8'),{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText;vm.runInNewContext(`(function(require,module,exports){${js}\n})`,{wx,Date,Error,Uint8Array,console,setTimeout:()=>0,clearTimeout:()=>{},Page:definition=>{page=definition;page.setData=data=>Object.assign(page.data,data);}})(spec=>load(path.relative(source,path.resolve(path.dirname(file),spec))),module,module.exports);return module.exports;}
 load('lib/session').saveSession({token:'offline',expiresAt:'2099-01-01T00:00:00Z',account:{id:'A',defaultPersonId:'1',username:null,displayName:null,hasPassword:false,wechatBound:true,avatarFileId:null}});
 return {load,calls,store,get page(){return page;}};
}
const ok=data=>({statusCode:200,data:{data}});
const failure=(status=503)=>({statusCode:status,data:{code:'OFFLINE_TEST',message:'离线模拟失败'}});
test('calendar routes and controls are absent from the miniapp', () => {
 const app = JSON.parse(fs.readFileSync(path.join(source, 'app.json'), 'utf8'));
 assert.ok(!app.pages.includes('pages/calendar/index'));
 for (const name of ['home', 'me', 'outfit-detail']) {
  const template = fs.readFileSync(path.join(source, 'pages', name, 'index.wxml'), 'utf8');
  assert.doesNotMatch(template, /calendar|穿搭日历|安排到日历|daily-look|changeDate/);
 }
});

for (const oldPlan of [false, true]) {
 test('home and account ignore legacy plans, cached: ' + oldPlan, async () => {
  const env = environment(o => {
   if (o.url.endsWith('/auth/me')) return ok({id:'A', defaultPersonId:'1', wechatBound:true});
   if (o.url.endsWith('/workspace?personId=1')) return ok({currentPerson:{id:'1',name:'我',status:'ACTIVE'},defaultPersonId:'1',recentGroups:[],activeGroup:{groupId:'current',status:'PLANNING'}});
   if (o.url.includes('/outfits?')) return ok({items:[{id:'look',items:[],scenes:['通勤']}],page:1,pageSize:4,total:1});
   return failure();
  });
  if (oldPlan) env.load('lib/storage').writeStored('plan-pending', {scene:'旧安排',date:'2026-12-01'}, 'A');
  env.load('pages/home/index');
  await env.page.refresh();
  assert.equal(env.page.data.error, '');
  assert.equal(env.page.data.active.groupId, 'current');
  assert.equal(env.page.data.outfits[0].scenesText, '通勤');
  assert.ok(!('plans' in env.page.data));
  env.load('pages/me/index');
  await env.page.load();
  assert.equal(env.page.data.account.id, 'A');
  assert.ok(!env.calls.some(call => call.url.includes('/outfit-plans')));
 });
}

test('missing studio receipt stays scoped to the original account, person and outfit', async () => {
 const env=environment(()=>({statusCode:404,data:{code:'DESIGN_NOT_FOUND',message:'未找到'}}));
 env.load('pages/outfit-detail/index');
 const p=env.page;
 p.visible=true;
 p.account='A';
 Object.assign(p.data,{outfitId:'o1', pending:true});
 const storage=env.load('lib/storage');
 storage.writeStored('studio-outfit:o1','key','A:1');
 await p.recover();
 assert.equal(env.calls.length,1);
 assert.equal(env.calls[0].method,'GET');
 assert.ok(env.calls[0].url.endsWith('/designs/by-request/key'));
 assert.equal(p.data.notFound,true);
 assert.equal(storage.readStored('studio-outfit:o1','A:1'),'key');
 await p.discardPending();
 assert.equal(storage.readStored('studio-outfit:o1','A:1'),null);
 assert.ok(env.calls.every(call=>call.method==='GET'));
});

test('AI generation rejects unsaved outfit edits before submitting',async()=>{const env=environment(()=>ok(null));env.load('pages/outfit-detail/index');const p=env.page;p.account='A';Object.assign(p.data,{outfitId:'o1',name:'修改后',outfit:{id:'o1',revision:'2',name:'原搭配',note:null,pinned:false,items:[],groups:[],scenes:[]}});await p.generate({currentTarget:{dataset:{kind:'OUTFIT_EVALUATION'}}});assert.equal(env.calls.length,0);assert.match(p.data.error,/未保存的修改/);});

test('busy outfit filters preserve the current query until loading completes', () => {
 const env = environment(() => ok(null));
 const event = {detail:{value:'旅行'},currentTarget:{dataset:{id:'new-filter'}}};
 env.load('pages/outfits/index');
 const p = env.page;
 Object.assign(p.data, {busy:true,groupId:'original',scene:'通勤'});
 p.filter(event);
 p.scene(event);
 p.applyScene();
 assert.equal(p.data.groupId, 'original');
 assert.equal(p.data.scene, '通勤');
 assert.equal(env.calls.length, 0);
});
