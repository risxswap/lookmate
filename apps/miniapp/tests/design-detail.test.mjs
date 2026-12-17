import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import ts from 'typescript';

const tick = () => new Promise(resolve => setImmediate(resolve));
const groupId = '9007199254740993';
const shotId = '9007199254740995';
const tap = (id = shotId, path) => ({currentTarget: {dataset: {id, path}}});
const group = (changes = {}) => ({
  groupId, kind: 'STUDIO', status: 'SUCCEEDED', total: 1, succeeded: 1, unknown: 0, failed: 0,
  participants: [{personId: '1', roleKey: 'p1', name: '小雨'}], summary: '卷起袖口，露出手腕',
  shots: [{shotId, position: 1, status: 'SUCCEEDED', outputFileId: '77'}], actions: ['SAVE'], ...changes
});
const ok = data => ({statusCode: 200, data: {data}});
const active = (status = 'RUNNING') => group({status, succeeded: 0, shots: [], actions: []});
const session = id => ({account: {id, defaultPersonId: '1'}, token: 'token-' + id, expiresAt: '2099-01-01'});
const compiled = new Map();

function fixture(result = group()) {
  const modules = new Map();
  const state = {
    result, calls: [], downloads: [], saved: [], previews: [], redirects: [], timers: new Set(),
    respond: () => ok(state.result)
  };
  const disk = new Map();
  const wx = {
    getStorageSync:key=>disk.get(key), setStorageSync:(key,v)=>disk.set(key,v), removeStorageSync:key=>disk.delete(key),
    getUserCryptoManager:()=>({getRandomValues:o=>o.success({randomValues:new Uint8Array(16).fill(4).buffer})}),
    showModal:o=>{ state.modal=o; o.success({confirm:!state.cancel}); },
    getSetting:o=>o.success({authSetting:{'scope.writePhotosAlbum':!state.denied}}),
    openSetting:()=>{ state.settings=true; },
    navigateTo:({url})=>state.redirects.push(url),
    navigateBack:()=>{ state.back=true; },
    redirectTo:({url})=>state.redirects.push(url),
    request(options) {
      const route = new URL(options.url).pathname.slice('/api'.length);
      state.calls.push([options.method, route]);
      if (route === '/auth/me') return options.success(ok(session('A').account));
      if (route.startsWith('/files/')) {
        assert.equal(options.data.variant, 'DISPLAY');
        if (route === '/files/78/access' && state.failAccess)
          return options.success({statusCode:503,data:{code:'OFFLINE',message:'稍后重试'}});
        return options.success(ok({url: 'https://private.invalid/file'}));
      }
      if (route.includes('by-request/') || options.method!=='GET' || route.startsWith('/design-series/')) {
        state.action(options, route);
        return;
      }
      assert.equal(route, '/designs/' + groupId);
      Promise.resolve(state.respond()).then(options.success);
    },
    downloadFile(options) {
      state.downloads.push(options);
      assert.equal(Object.keys(options.header).length, 0);
      if (!state.holdDownload) options.success({statusCode: 200, tempFilePath: '/tmp/image-' + state.downloads.length});
    },
    previewImage({current}) { state.previews.push(current); },
    saveImageToPhotosAlbum(options) { state.saved.push(options.filePath); if (state.denied) options.fail(); else options.success(); },
    reLaunch({url}) { state.redirects.push(url); },
    stopPullDownRefresh() { state.refreshed = true; },
    showToast() {}
  };
  function load(file) {
    if (modules.has(file)) return modules.get(file);
    const exports = {};
    modules.set(file, exports);
    if (!compiled.has(file)) compiled.set(file, ts.transpileModule(fs.readFileSync(file + '.ts', 'utf8'), {
      compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020}
    }).outputText);
    vm.runInNewContext(compiled.get(file), {
      require: spec => load(path.join(path.dirname(file), spec)), exports, wx, Error,
      Page: page => { state.page = page; },
      setTimeout: fn => { state.timers.add(fn); return fn; }, clearTimeout: fn => state.timers.delete(fn)
    });
    return exports;
  }
  state.login = id => load('src/lib/session').saveSession(session(id));
  state.login('A');
  load('src/pages/design-detail/index');
  const {page} = state;
  page.setData = values => Object.assign(page.data, values);
  page.onLoad({id: groupId});
  state.poll = async () => {
    assert.equal(state.timers.size, 1);
    [...state.timers][0]();
    await tick();
  };
  return state;
}

test('detail reads only its group and successful private file, previews locally, and respects SAVE changes', async () => {
  const state = fixture(group({kind: 'OUTFIT_TRY_ON'}));
  const {page} = state;
  await page.onShow();
  await tick();
  assert.deepEqual(state.calls, [['GET','/auth/me'], ['GET','/designs/' + groupId], ['POST','/files/77/access']]);
  assert.equal(page.data.result.names, '小雨');
  assert.equal(page.data.result.typeText, '搭配上身图');
  assert.equal(page.data.result.progress, '已出图 1/1');
  assert.equal(page.data.result.text, state.result.summary);
  page.preview(tap());
  const saving = page.save(tap());
  assert.equal(page.data.saveTarget, shotId);
  await Promise.all([saving, page.save(tap())]);
  assert.equal(page.data.saveTarget, '');
  assert.deepEqual(state.previews, ['/tmp/image-1']);
  assert.deepEqual(state.saved, ['/tmp/image-1']);
  state.result = group({actions: []});
  await page.onPullDownRefresh();
  assert.equal(state.refreshed, true);
  await page.save(tap());
  assert.equal(state.saved.length, 1);
  assert.equal(state.downloads.length, 1);
  assert.equal(state.timers.size, 0);
});

test('image failures preserve the plan, retry only the file, and ignore stale image errors', async () => {
  const state = fixture();
  state.holdDownload = true;
  const {page} = state;
  await page.onShow();
  await tick();
  state.downloads[0].fail();
  await tick();
  assert.ok(page.data.result.photos[0].failed);
  assert.equal(page.data.result.text, state.result.summary);
  assert.equal(page.data.error, '');
  state.holdDownload = false;
  await page.retryPhoto(tap());
  page.imageError(tap(shotId, '/tmp/image-1'));
  assert.equal(page.data.result.photos[0].path, '/tmp/image-2');
  page.imageError(tap(shotId, '/tmp/image-2'));
  await page.retryPhoto(tap());
  assert.equal(page.data.result.photos[0].path, '/tmp/image-3');
  assert.equal(state.calls.filter(([method]) => method === 'GET').length, 2);
});

test('evaluation shows its text without requesting any picture or exposing a save operation', async () => {
  const state = fixture(group({kind: 'OUTFIT_EVALUATION', shots: [], total: 0, actions: []}));
  const {page} = state;
  await page.onShow();
  assert.equal(page.data.result.typeText, '搭配评价');
  assert.equal(page.data.result.progress, '');
  assert.equal(page.data.result.text, state.result.summary);
  assert.equal(page.data.result.photos.length, 0);
  await page.save(tap());
  assert.equal(state.calls.length, 2);
  assert.equal(state.saved.length, 0);
});

test('active groups poll serially, survive a read failure and stop at an unknown or failed result', async () => {
  const state = fixture(active('QUEUED'));
  const {page} = state;
  await page.onShow();
  assert.equal(page.data.result.statusText, '等待处理');
  state.result = active('PLANNING');
  await state.poll();
  assert.equal(page.data.result.statusText, '正在规划');
  let release;
  state.respond = () => new Promise(resolve => { release = resolve; });
  await state.poll();
  assert.equal(state.timers.size, 0);
  await page.load();
  assert.equal(state.calls.length, 4);
  release({statusCode: 503, data: {message: '稍后重试'}});
  await tick();
  assert.equal(page.data.error, '稍后重试');
  assert.equal(page.data.result.statusText, '正在规划');
  state.respond = () => ok(state.result);
  state.result = active();
  await state.poll();
  assert.equal(page.data.error, '');
  assert.equal(page.data.result.statusText, '正在生成');
  state.result = group({status: 'UNKNOWN', shots: [], actions: []});
  await state.poll();
  assert.equal(state.timers.size, 0);
  assert.match(page.data.result.failure, /确认结果/);
  state.result = group({status: 'FAILED', code:'IMAGE_FAILED', shots:[{shotId, status:'FAILED', outputFileId:'77'}], actions:[]});
  await page.load();
  assert.equal(page.data.result.failure, '效果图生成失败');
  assert.equal(state.timers.size, 0);
  assert.ok(state.calls.every(([method]) => method === 'GET'));
});

test('hidden and superseded reads cannot replace a newer result or restart background polling', async () => {
  const state = fixture(active());
  const {page} = state;
  await page.onShow();
  page.onHide();
  assert.equal(state.timers.size, 0);
  let release;
  state.respond = () => new Promise(resolve => { release = resolve; });
  const pending = page.onShow();
  await tick();
  page.onHide();
  state.respond = () => ok(group());
  await page.onShow();
  release(ok(active()));
  await pending;
  assert.equal(page.data.result.statusText, '已完成');
  assert.equal(state.timers.size, 0);
});

test('late images and actions cannot cross an unload or account change', async () => {
  for (const changed of [false, true]) {
    const state = fixture();
    const {page} = state;
    state.holdDownload = true;
    await page.onShow();
    await tick();
    if (changed) state.login('B');
    else page.onUnload();
    state.downloads[0].success({statusCode:200, tempFilePath:'/tmp/old'});
    await tick();
    assert.equal(page.data.result.photos[0].path, '');
    assert.equal(page.data.result.photos[0].failed, false);
    if (changed) {
      await page.load();
      assert.equal(page.data.result, null);
      assert.deepEqual(state.redirects, ['/pages/home/index']);
    }
    assert.equal(state.calls.length, 3);
  }
  const state = fixture();
  await state.page.onShow();
  await tick();
  state.login('B');
  state.page.preview(tap());
  await state.page.save(tap());
  assert.equal(state.previews.length + state.saved.length, 0);
});

test('a missing group stops polling and discards stale private content before manual retry', async () => {
  const state = fixture(active());
  await state.page.onShow();
  state.respond = () => ({statusCode: 404, data: {code: 'DESIGN_NOT_FOUND', message: '设计不存在'}});
  await state.poll();
  assert.equal(state.page.data.result, null);
  assert.equal(state.page.data.error, '设计不存在');
  assert.equal(state.timers.size, 0);
  state.respond = () => ok(group());
  await state.page.load();
  assert.equal(state.page.data.error, '');
  assert.equal(state.page.data.result.statusText, '已完成');
});

test('detail separates selected wardrobe items, loans and virtual pieces for each participant', async () => {
  const state = fixture(group({participants: [
    {personId: '1', name: '小雨', roleKey: 'p1', realItems: [
      {dressId: '11', ownerPersonId: '1', name: '牛仔裤'}, {dressId: '12', ownerPersonId: '2', name: '风衣'}
    ], virtualClothing: ['白衬衣']},
    {personId: '2', name: '小星', roleKey: 'p2', realItems: [], virtualClothing: ['针织衫', '半身裙']}
  ]}));
  await state.page.onShow();
  assert.deepEqual(structuredClone(state.page.data.result.clothing), [
    {personId:'1', name:'小雨', real:'牛仔裤、风衣（借用）', virtual:'白衬衣'},
    {personId:'2', name:'小星', real:'', virtual:'针织衫、半身裙'}
  ]);
});

test('matching names keep distinct outfits labelled in display order even if role keys are reversed', async () => {
  const state = fixture(group({participants: [
    {personId:'2',name:'小雨',roleKey:'p2',virtualClothing:['蓝裙']},
    {personId:'1',name:'小雨',roleKey:'p1',realItems:[{dressId:'11',ownerPersonId:'1',name:'外套'}]}
  ]}));
  await state.page.onShow();
  assert.equal(state.page.data.result.names,'1 · 小雨、2 · 小雨');
  assert.deepEqual(structuredClone(state.page.data.result.clothing), [
    {personId:'2',name:'1 · 小雨',real:'',virtual:'蓝裙'},
    {personId:'1',name:'2 · 小雨',real:'外套',virtual:''}
  ]);
});

const partial = () => group({status:'PARTIAL',total:3,failed:2,actions:['RETRY_FAILED','SAVE'],shots:[
  ...group().shots,
  {shotId:'21',position:2,status:'FAILED',actions:['RETRY']},
  {shotId:'22',position:3,status:'FAILED',actions:['RETRY']}
]});
test('partial progress shows completed shots immediately, then only allows selected explicit failures',async()=>{
  const state=fixture({...partial(),status:'RUNNING',actions:['SAVE']});
  const {page}=state;
  await page.onShow();
  await tick();
  assert.ok(page.data.result.photos[0].path);
  page.toggleShot(tap('21'));
  assert.equal(page.data.result.selectedCount,0);
  state.result=partial();
  await state.poll();
  assert.equal(state.downloads.length,1);
  for (const id of [shotId,'unknown','21','22','21']) page.toggleShot(tap(id));
  assert.equal(page.data.result.selectedCount,1);
  let writes=0;
  state.action=(o,route)=>{
    writes++;
    assert.equal(route,'/designs/'+groupId+'/retry');
    assert.deepEqual(structuredClone(o.data),{mode:'FAILED_SHOTS',shotIds:['22']});
    assert.ok(o.header['Idempotency-Key']);
    o.success(ok({groupId:'108',status:'RUNNING'}));
  };
  state.cancel=true;
  await page.retryFailed();
  assert.equal(writes,0);
  state.cancel=false;
  await Promise.all([page.retryFailed(),page.retryFailed()]);
  assert.equal(writes,1);
  assert.deepEqual(state.redirects,['/pages/design-detail/index?id=108']);
});
test('unknown shots are never resent even with stale actions',async()=>{
  const state=fixture({...partial(),status:'UNKNOWN',unknown:1,actions:['RETRY_FAILED','RESUME','RETRY_FULL']});
  const {page}=state;
  await page.onShow();
  page.toggleShot(tap('22'));
  await page.resume(); await page.retryFailed(); await page.retryFull();
  assert.ok(!state.calls.some(([method,path])=>method==='POST' && path.startsWith('/designs')));
});
test('interrupted full retry persists its key and reopening only reads the receipt',async()=>{
  const state=fixture(group({status:'FAILED',succeeded:0,shots:[],actions:['RETRY_FULL']}));
  const {page}=state;
  await page.onShow();
  let key;
  state.action=(o,route)=>{
    if (o.method==='POST') {
      key=o.header['Idempotency-Key'];
      assert.deepEqual(structuredClone(o.data),{mode:'FULL'});
      o.fail();
    } else {
      assert.equal(route,'/designs/by-request/'+key);
      o.success({statusCode:404,data:{code:'DESIGN_NOT_FOUND',message:'未查到'}});
    }
  };
  await page.retryFull();
  assert.equal(page.data.pending,true);
  page.onHide();
  state.action=(o,route)=>{
    assert.equal(route,'/designs/by-request/'+key);
    o.success(ok({groupId:'118',status:'QUEUED'}));
  };
  await page.onShow();
  assert.equal(state.calls.filter(([m])=>m==='POST').length,1);
  assert.deepEqual(state.redirects,['/pages/design-detail/index?id=118']);
});
test('resume stays on the original group and quota denial does not discard the plan',async()=>{
  const state=fixture(group({status:'AWAITING_RESUME',succeeded:0,shots:[],actions:['RESUME']}));
  const {page}=state;
  await page.onShow();
  state.action=(o,route)=>{
    assert.equal(route,'/designs/'+groupId+'/resume');
    assert.equal(o.data,undefined);
    o.success({statusCode:409,data:{code:'TASK_CAPACITY_EXCEEDED',message:'请稍后重试'}});
  };
  await page.resume();
  assert.equal(page.data.result.text,state.result.summary);
  assert.equal(page.data.pending,false);
  assert.match(page.data.error,/稍后/);
  state.action=o=>{
    state.result=active();
    o.success(ok({groupId,status:'RUNNING'}));
  };
  await page.resume();
  assert.equal(state.redirects.length,0);
  assert.equal(state.timers.size,1);
});

test('a confirmed repeat of a missing supplement receipt keeps the exact request key and shot ids',async()=>{
  const state=fixture(partial());
  const {page}=state;
  const writes=[];
  state.action=o=>{
    if (o.method==='POST') {
      writes.push([o.header['Idempotency-Key'],structuredClone(o.data)]);
      if (writes.length===1) o.fail();
      else o.success(ok({groupId:'121',status:'RUNNING'}));
    } else o.success({statusCode:404,data:{code:'DESIGN_NOT_FOUND',message:'未查到'}});
  };
  await page.onShow();
  page.toggleShot(tap('21'));
  await page.retryFailed();
  assert.ok(page.data.notFound);
  page.toggleShot(tap('22'));
  await page.retryFailed();
  assert.equal(writes.length,1);
  await page.repeatAction();
  assert.equal(writes.length,2);
  assert.deepEqual(writes[0],writes[1]);
  assert.deepEqual(writes[1][1].shotIds,['21']);
  assert.equal(page.data.acceptedId,'121');
  assert.equal(page.data.pending,false);
});

const finished = () => group({
  actions:['SAVE','FAVORITE','DELETE'], total:2,succeeded:2,seriesId:'31',
  participants:[{personId:'1',name:'甲',roleKey:'r',realItems:[{ownerPersonId:'2',dressId:'7',name:'夹克'}]}],
  shots:[shotId,'45'].map((id,i)=>({
    shotId:id,position:i+1,status:'SUCCEEDED',outputFileId:String(77+i),actions:['SAVE','FAVORITE','CONTINUE','DELETE']
  }))
});

test('continue, save borrowed outfit and favorite independently by shot and group', async () => {
  const state = fixture(finished()), {page} = state;
  await page.onShow();
  await tick();
  page.continueShot(tap('45'));
  assert.match(state.redirects[0],new RegExp('sourceGroupId='+groupId+'&sourceShotId=45$'));
  const writes=[];
  state.action=(options,route)=>{
    writes.push([options.method,route,JSON.stringify(options.data)]);
    options.success(ok({favorited:options.method==='PUT'}));
  };
  await page.favorite(tap(''));
  await page.favorite(tap('45'));
  await page.favorite(tap('45'));
  assert.equal(page.data.result.favorited,true);
  assert.equal(page.data.result.photos[1].favorited,false);
  await page.saveOutfit({currentTarget:{dataset:{id:'45',person:'1'}}});
  assert.deepEqual(writes, [
    ['PUT','/designs/'+groupId+'/favorite',undefined],
    ['PUT','/designs/'+groupId+'/shots/45/favorite',undefined],
    ['DELETE','/designs/'+groupId+'/shots/45/favorite',undefined],
    ['POST','/people/1/outfits/from-design/'+groupId,'{"shotId":"45"}']
  ]);
});

test('save successful shots, retry missing downloads alone, and stop prompting on permission denial',async()=>{
  const state=fixture(finished()), {page}=state;
  state.failAccess=true;
  await page.onShow();
  await tick();
  await page.saveAll();
  assert.deepEqual(state.saved,['/tmp/image-1']);
  assert.deepEqual([...page.data.unsaved],['45']);
  state.failAccess=false;
  await page.saveAll(tap('retry'));
  assert.deepEqual(state.saved,['/tmp/image-1','/tmp/image-2']);
  assert.equal(page.data.unsaved.length,0);
  state.denied=true;
  await page.saveAll();
  assert.equal(state.saved.length,3);
  assert.equal(page.data.unsaved.length,2);
  assert.equal(state.settings,true);
  assert.match(page.data.saveMessage,/权限/);
});

test('series uses paged slides from different groups and refreshes the cover after a conflict',async()=>{
  const state=fixture(finished()), {page}=state;
  await page.onShow();
  await tick();
  const shots=Array.from({length:21},(_,i)=>({
    groupId:i ? '91':groupId,shotId:String(i+1),outputFileId:i?'78':'77',position:i+1
  }));
  const pages=[];
  let version='9007199254740997',coverShotId='1';
  state.action=(o,route)=>{
    if (route==='/design-series/31/cover') {
      assert.equal(o.data.version,version);
      if (o.data.shotId==='2') {
        coverShotId='3';
        return o.success({statusCode:409,data:{code:'CONFLICT',message:'已变化'}});
      }
      version='9007199254740998';
      coverShotId=o.data.shotId;
      return o.success(ok({version,coverShotId}));
    }
    assert.equal(route,'/design-series/31/shots');
    const page=Number(new URL(o.url).searchParams.get('page'));
    pages.push(page);
    o.success(ok({version,coverShotId,page,pageSize:20,total:21,items:shots.slice((page-1)*20,page*20),
      ...(page===1 && {coverShot:shots.find(s=>s.shotId===coverShotId)})}));
  };
  await page.showSeries();
  assert.deepEqual(pages,[1]);
  await page.swipeSeries({detail:{current:19}});
  assert.deepEqual(pages,[1,2]);
  assert.equal(page.data.album.slides.length,21);
  page.openSlide();
  assert.equal(state.redirects[0],'/pages/design-detail/index?id=91&shotId=20');
  await page.setCover();
  assert.equal(page.data.album.coverShotId,'20');
  await page.swipeSeries({detail:{current:1}});
  await page.setCover();
  assert.deepEqual(pages,[1,2,1]);
  assert.equal(page.data.album.coverShotId,'3');
  assert.equal(page.data.album.current.shotId,'3');
  assert.equal(page.data.album.index,2);
  assert.equal(page.data.album.slides.length,20);
});

test('lifecycle confirms before removal, refreshes remaining works and only hides empty unknown groups',async()=>{
  const state=fixture(finished()), {page}=state;
  await page.onShow();
  await tick();
  state.cancel=true;
  await page.remove(tap('45'));
  assert.equal(state.calls.some(([method])=>method==='DELETE'),false);
  state.cancel=false;
  const writes=[];
  state.action=(o,route)=>{
    writes.push([o.method,route]);
    state.result=group();
    o.success(ok(state.result));
  };
  await page.remove(tap('45'));
  assert.equal(page.data.result.photos.length,1);
  assert.deepEqual(writes,[['DELETE','/designs/'+groupId+'/shots/45']]);
  state.result=group({status:'UNKNOWN',actions:['HIDE']});
  await page.load();
  await page.remove(tap(''));
  assert.equal(writes.length,1);
  state.result=group({status:'UNKNOWN',actions:['HIDE'],succeeded:0,shots:[]});
  await page.load();
  await page.remove(tap(''));
  assert.deepEqual(writes.at(-1),['POST','/designs/'+groupId+'/hide']);
  assert.equal(state.back,true);
});

test('running groups disallow removal, terminal group or final shot deletion exits detail',async()=>{
  for (const target of ['',shotId]) {
    const state=fixture(active()), {page}=state;
    await page.onShow();
    await page.remove(tap(target));
    assert.equal(state.modal,undefined);
    state.result=finished();
    state.action=o=>o.success(ok(target ? {groupDeleted:true} : null));
    await page.load();
    await tick();
    await page.remove(tap(target));
    assert.equal(state.back,true);
    assert.equal(page.data.result,null);
  }
});

test('a cover from page two opens immediately and keeps its image as the next page loads',async()=>{
  const state=fixture(finished()), {page}=state;
  await page.onShow();
  await tick();
  const shots=Array.from({length:21},(_,i)=>({
    groupId:String(i+10),shotId:String(i+1),outputFileId:String(i+100),position:1
  }));
  const pages=[];
  let coverShot=shots[0];
  state.action=(o,route)=>{
    if (route==='/design-series/31/cover') {
      coverShot=shots.find(item=>item.shotId===o.data.shotId);
      return o.success(ok({version:'2',coverShotId:coverShot.shotId}));
    }
    assert.equal(route,'/design-series/31/shots');
    const params=new URL(o.url).searchParams;
    const page=Number(params.get('page'));
    assert.equal(params.get('pageSize'),'20');
    pages.push(page);
    o.success(ok({version:coverShot===shots[0]?'1':'2',coverShotId:coverShot.shotId,
      page,pageSize:20,total:21,items:shots.slice((page-1)*20,page*20),...(page===1 && {coverShot})}));
  };
  await page.showSeries();
  await page.swipeSeries({detail:{current:19}});
  await page.swipeSeries({detail:{current:20}});
  await page.setCover();
  assert.equal(coverShot.shotId,'21');
  page.closeSeries();
  await page.showSeries();
  assert.deepEqual(pages,[1,2,1]);
  const opened=page.data.album;
  assert.equal(opened.current.shotId,'21');
  assert.ok(opened.current.path);
  assert.equal(opened.total,21);
  assert.equal(opened.hasMore,true);
  assert.deepEqual(Array.from(opened.slides,slide=>slide.shotId),['21',...shots.slice(0,20).map(s=>s.shotId)]);
  await page.swipeSeries({detail:{current:20}});
  const loaded=page.data.album;
  assert.deepEqual(pages,[1,2,1,2]);
  assert.equal(loaded.hasMore,false);
  assert.equal(loaded.current.shotId,'20');
  assert.equal(loaded.total,21);
  assert.equal(loaded.slides.length,21);
  assert.equal(new Set(loaded.slides.map(item=>item.shotId)).size,21);
  assert.equal(loaded.slides[0].path,opened.current.path);
  assert.equal(state.calls.filter(([,route])=>route==='/files/120/access').length,1);
});
