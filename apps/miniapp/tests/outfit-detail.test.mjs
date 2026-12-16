import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import ts from 'typescript';

const event = (dataset, value) => ({currentTarget: {dataset}, detail: {value}});
const tick = () => new Promise(resolve => setImmediate(resolve));
const item = dressId => ({
  dressId, dressName: dressId, categoryId: 'tops', categoryName: '衣物', categoryCode: 'OTHER',
  imageFileIds: [`photo-${dressId}`], color: null, missing: false
});
const outfit = (changes = {}) => ({
  id: 'set', version: '1', revision: '0', name: '周五通勤', note: '袖口卷起', pinned: false,
  items: [item('shirt'), item('shoes')], scenes: ['通勤'], groups: [],
  sourceDesignId: 'design', sourceOutputFileId: 'source-image', ...changes
});
// Use the page lifecycle and the actual request/asset helpers. The transport is entirely local.
function openFixture(initialOutfit) {
  const state = {outfit: initialOutfit, confirmations: [], navigation: [], calls: [], previews: []};
  const storage = new Map();
  let page;
  function respond(options) {
    const url = new URL(options.url);
    const route = url.pathname.slice('/api'.length);
    const method = options.header['X-HTTP-Method-Override'] || options.method;
    state.calls.push({method, route, body: options.data, key: options.header["Idempotency-Key"]});
    if (route === '/auth/me') return {id: 'account', defaultPersonId: '1'};
    if (route === '/people/1/outfits/set' && method === 'GET') return structuredClone(state.outfit);
    if (route === '/people/1/profile') return {id:'1', version:'8'};
    if (route === '/designs/preview') return {
      previewToken:'signed', expiresAt:state.expiry || '2099-01-01T00:00:00Z', warnings:['测试提示'], participants:[{personId:'1', name:'小林',
        items: state.outfit.items, photos: options.data.output ? [{fileId:'10', angle:'PORTRAIT'}] : []}]
    };
    if (route === '/designs' || route.startsWith('/designs/by-request/')) return {groupId:'432', status:'QUEUED'};
    if (route.endsWith('/access')) {
      const fileId = route.split('/')[2];
      if (options.data.variant === 'DISPLAY' && state.unavailableImage === fileId) throw new Error('图片暂不可用');
      const signature = options.data.variant === 'THUMBNAIL' ? '?signature=' + state.calls.length : '';
      return {url: 'https://images.test/' + fileId + signature, expiresAt: '2099-01-01'};
    }
    if (route === '/people/1/dresses') {
      return {items: [{id: 'shirt', name: '衬衫', images: [{fileId: 'photo-shirt'}]}],
        page: 1, pageSize: 20, total: 1};
    }
    if (route === '/people/1/outfits' && method === 'POST') {
      state.outfit = outfit({name: options.data.name, items: options.data.dressIds.map(item), scenes: [],
        sourceDesignId: null, sourceOutputFileId: null});
      return state.outfit;
    }
    if (route === '/people/1/outfits/set' && method === 'PATCH') {
      assert.equal(options.data.version, state.outfit.version);
      const {dressIds, groupIds, ...fields} = options.data;
      state.outfit = {...state.outfit, ...fields, items: dressIds ? dressIds.map(item) : state.outfit.items,
        groups: groupIds ? groupIds.map(id => ({id})) : state.outfit.groups, revision: '1', version: '2'};
      return state.outfit;
    }
    if (route === '/people/1/outfits/set/scenes' && method === 'PUT') {
      assert.equal(options.data.version, state.outfit.version);
      if (state.sceneError) throw state.sceneError;
      state.outfit = {...state.outfit, scenes: options.data.scenes, version: '3'};
      return state.outfit;
    }
    throw new Error('Unexpected request ' + method + ' ' + route);
  }
  const wx = {
    getStorageSync: key => storage.get(key),
    setStorageSync: (key, value) => storage.set(key, value),
    removeStorageSync: key => storage.delete(key),
    request(options) {
      const data = respond(options);
      const call = state.calls.at(-1);
      if (state.override?.(call,options)) return;
      options.success({statusCode: 200, data: {data}});
    },
    navigateTo: ({url}) => state.navigation.push(url),
    reLaunch: ({url}) => state.navigation.push(url),
    downloadFile: options => options.success({statusCode: 200, tempFilePath: options.url.replace('https://images.test/', '/tmp/')}),
    getUserCryptoManager: () => ({getRandomValues: options => options.success({randomValues: new ArrayBuffer(16)})}),
    showModal(options) {
      state.confirmations.push(options.content);
      options.success({confirm:!state.cancel});
    }, showToast() {}, stopPullDownRefresh() {},
    previewImage: options => state.previews.push({current: options.current, urls: Array.from(options.urls)})
  };
  const cache = new Map();
  const context = vm.createContext({wx, Error, Date, console, setTimeout, clearTimeout, Page: definition => {
    page = {...definition, data: structuredClone(definition.data), setData(values) {Object.assign(this.data, values);}};
  }});
  function load(file) {
    if (cache.has(file)) return cache.get(file).exports;
    const mod = {exports: {}};
    cache.set(file, mod);
    const code = ts.transpileModule(fs.readFileSync(file, 'utf8'), {
      compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020}
    }).outputText;
    vm.runInContext(`(function(require,module,exports){${code}\n})`, context)(
      spec => load(path.resolve(path.dirname(file), spec + '.ts')), mod, mod.exports);
    return mod.exports;
  }
  load(path.resolve('src/lib/session.ts')).saveSession({account: {id: 'account', defaultPersonId: '1'}, token: 'test', expiresAt: '2099-01-01'});
  load(path.resolve('src/pages/outfit-detail/index.ts'));
  return {page, state, storage, request:load(path.resolve('src/lib/request.ts')), async open(query = {id: 'set'}) {
    page.onLoad(query);
    await page.onShow();
    await tick();
    assert.equal(page.data.error, '');
  }};
}

test('detail preserves scene tags without loading or restoring an old calendar plan', async () => {
  for (const oldPlan of [false, true]) {
    const {page, state, storage, open} = openFixture(outfit());
    if (oldPlan) storage.set('lookmate:mini:v1:account:plan-pending', {outfitId:'set', scene:'旅行'});
    await open();
    assert.equal(page.data.scenes, '通勤');
    assert.equal(page.calendar, undefined);
    assert.ok(!state.calls.some(call => call.route.startsWith('/outfit-plans')));
  }
});

test('incomplete and missing clothes can be evaluated without photos after preview confirmation', async () => {
  const {page, state, open} = openFixture(outfit({items:[{...item('coat'),missing:true}]}));
  await open();
  const evaluate = () => page.generate(event({kind:'OUTFIT_EVALUATION'}));
  state.cancel = true;
  await evaluate();
  assert.match(state.confirmations[0],/小林.*1 件/);
  assert.match(state.confirmations[0],/无需人物照片/);
  assert.equal(state.calls.at(-1).route, '/designs/preview');
  state.cancel = false;
  await Promise.all([evaluate(), evaluate()]);
  const submission = state.calls.at(-1);
  assert.equal(submission.route,'/designs');
  assert.equal(submission.body.input.kind,'OUTFIT_EVALUATION');
  assert.ok(!('output' in submission.body.input));
  assert.equal(submission.body.previewToken,'signed');
  assert.equal(state.calls.filter(call => call.route === '/designs').length,1);
  assert.ok(!state.calls.some(call=>call.route.endsWith('/photos')));
  assert.deepEqual(state.navigation,['/pages/design-detail/index?id=432']);
});

test('detail item labels use saved colors and categories even for missing garments', async () => {
  const pieces = [
    {...item('coat'), dressName: '双排扣风衣', categoryName: '外套', color: '卡其色', missing: true},
    {...item('skirt'), dressName: '连衣裙', categoryName: '连衣裙', color: null, imageFileIds: []}
  ];
  const {page, state, open} = openFixture(outfit({items: pieces}));
  await open();
  const [coat, skirt] = page.data.selectedItems;
  assert.equal(coat.metaLabel, '卡其色 · 外套');
  assert.equal(coat.missing, true);
  assert.equal(skirt.metaLabel, '');
  assert.equal(skirt.cover, '');
  page.itemCoverFailed(event({id: coat.id, src: coat.cover}));
  assert.equal(page.data.selectedItems[0].cover, '');
  assert.equal(page.data.selectedItems[0].metaLabel, coat.metaLabel);
  await page.startEdit();
  page.toggleDress(event({id: coat.id}));
  await page.cancelEdit();
  assert.equal(page.data.selectedItems[0].metaLabel, coat.metaLabel);
  assert.equal(state.calls.some(call => call.route.startsWith('/people/1/dresses')), false);
});

test('an edited outfit returns to its new collage and retains the original design image in history', async () => {
  const {page, state, open} = openFixture(outfit());
  await open();
  assert.match(page.data.heroImage, /source-image$/);

  await page.startEdit();
  page.field(event({field: 'name'}, '草稿'));
  page.onHide();
  await page.onShow();
  await tick();
  assert.equal(page.data.name, '草稿');
  await page.cancelEdit();
  assert.equal(page.data.editing, false);
  assert.equal(page.data.name, '周五通勤');
  assert.equal(state.calls.some(call => call.method === 'PATCH'), false);

  await page.startEdit();
  page.toggleDress(event({id: 'shoes'}));
  await page.save();
  assert.equal(page.data.error, '');
  assert.equal(page.data.editing, false);
  assert.equal(page.data.heroImage, '');
  assert.deepEqual(Array.from(page.data.collageItems, i => i.id), ['shirt']);
  const update = state.calls.find(call => call.method === 'PATCH');
  assert.deepEqual(Array.from(update.body.dressIds), ['shirt']);
  await page.previewSource();
  assert.match(state.previews.at(-1).urls[0], /source-image$/);

  await page.refresh();
  assert.equal(page.data.heroImage, '');
});

test('a new outfit stays editable after validation or a scene write failure, then retries without creating a duplicate', async () => {
  const {page, state, open} = openFixture(null);
  await open({});
  assert.equal(page.data.editing, true);
  page.field(event({field: 'name'}, '新搭配'));
  await page.save();
  assert.equal(page.data.editing, true);
  assert.equal(page.data.name, '新搭配');
  assert.ok(page.data.error);
  assert.equal(state.calls.some(call => call.route.startsWith('/people/1/outfits')), false);

  await page.chooseDresses();
  page.toggleDress(event({id: 'shirt'}));
  page.field(event({field: 'scenes'}, '周末'));
  state.sceneError = new Error('场景保存失败');
  await page.save();
  assert.equal(page.data.editing, true);
  assert.equal(page.data.scenes, '周末');
  assert.equal(page.data.error, '场景保存失败');
  state.sceneError = undefined;
  await page.save();
  assert.equal(page.data.error, '');
  assert.equal(page.data.editing, false);
  assert.equal(page.data.name, '新搭配');
  assert.equal(page.data.scenes, '周末');
  assert.equal(state.calls.filter(call => call.route === '/people/1/outfits' && call.method === 'POST').length, 1);
});

test('try-on uses the selected person, fixed outfit revision, auto photos and one shot', async () => {
  const {page, state, storage, open} = openFixture(outfit({items:[{...item('dress'),categoryCode:'DRESS'}]}));
  await open();
  state.override = call => {
    if (call.route === '/designs') assert.equal(storage.get('lookmate:mini:v1:account:1:studio-outfit:set'),call.key);
  };
  await page.generate(event({kind:'OUTFIT_TRY_ON'}));
  assert.equal(page.data.error,'');
  const [profile, preview, submission] = state.calls.slice(-3);
  assert.equal(profile.route,'/people/1/profile');
  assert.equal(preview.route,'/designs/preview');
  assert.deepEqual(structuredClone(preview.body), {
    kind:'OUTFIT_TRY_ON', origin:'FREE', participants:[{personId:'1', version:'8',roleKey:'p1',
      photos:{mode:'AUTO'},hair:{mode:'KEEP'},clothing:{mode:'FIXED',outfitId:'set',revision:'0'},beauty:{mode:'REAL'}}],
    references:[], frame:{composition:'FULL_BODY',ratio:'3:4'}, output:{count:1}
  });
  assert.equal(submission.body.input,preview.body);
  assert.match(submission.key,/^[a-f0-9]{8}-.{4}-4.{3}-[89ab].{3}-.{12}$/);
  assert.match(state.confirmations[0],/自动选择 1 张人物照片/);
  assert.match(state.confirmations[0],/测试提示/);
  assert.equal(page.data.pending,false);
  assert.equal(storage.has('lookmate:mini:v1:account:1:studio-outfit:set'),false);
});

test('an expired preview cannot create an outfit submission', async () => {
  const {page,state,storage,open}=openFixture(outfit());
  await open();
  state.expiry='2000-01-01T00:00:00Z';
  await page.generate(event({kind:'OUTFIT_EVALUATION'}));
  assert.match(page.data.error,/预览已过期/);
  assert.equal(storage.has('lookmate:mini:v1:account:1:studio-outfit:set'),false);
  assert.ok(!state.calls.some(c=>c.route==='/designs'));
});

for (const reason of ['hidden', 'generic 404']) {
  test('a ' + reason + ' lookup cannot allow discarding a submission', async () => {
    const {page,state,storage,open}=openFixture(outfit());
    await open();
    const slot = 'lookmate:mini:v1:account:1:studio-outfit:set';
    storage.set(slot,'key');
    page.setData({pending:true});
    state.override = (call, options) => {
      if (call.route !== '/designs/by-request/key') return;
      if (reason === 'hidden') page.onHide();
      options.success({statusCode:404, data:{code:reason === 'hidden' ? 'DESIGN_NOT_FOUND' : 'OTHER', message:'稍后再试'}});
      return true;
    };
    await page.recover();
    assert.equal(page.data.notFound,false);
    assert.equal(storage.get(slot),'key');
    assert.ok(!state.calls.some(c=>c.route==='/designs'));
  });
}

for (const failure of ['network','session','rejected','capacity']) {
  test('studio submission handles ' + failure + ' without creating another group', async () => {
    const {page, state, storage, open, request} = openFixture(outfit());
    await open();
    const slot = 'lookmate:mini:v1:account:1:studio-outfit:set';
    request.installRecovery(async () => {});
    state.override = (call, options) => {
      if (failure === 'network' && call.route.startsWith('/designs/by-request/')) {
        options.fail();
        return true;
      }
      if (call.route !== '/designs') return;
      if (failure === 'network') options.fail();
      else if (failure === 'capacity') options.success({statusCode:503,data:{code:'TASK_CAPACITY_EXCEEDED',message:'队列已满'}});
      else options.success({statusCode:failure === 'session' ? 401 : 409, data:{code:'PREVIEW_STALE',message:'请重新预览'}});
      return true;
    };
    await page.generate(event({kind:'OUTFIT_EVALUATION'}));
    const post = state.calls.find(call => call.route === '/designs');
    if (failure === 'network') {
      assert.equal(page.data.pending,true);
      assert.equal(storage.get(slot),post.key);
      state.override = null;
      page.onHide();
      page.onShow();
      await tick();
    }
    if (failure === 'rejected' || failure === 'capacity') {
      assert.equal(page.data.error, failure === 'capacity' ? '队列已满' : '请重新预览');
      assert.equal(state.navigation.length,0);
    } else {
      assert.ok(state.calls.some(c=>c.method==='GET' && c.route === '/designs/by-request/'+post.key));
      assert.deepEqual(state.navigation,['/pages/design-detail/index?id=432']);
    }
    assert.equal(storage.has(slot),false);
    assert.equal(page.data.pending,false);
    assert.equal(state.calls.filter(c=>c.route==='/designs').length,1);
  });
}

test('a late receipt after a person switch cannot open detail or clear another person’s key', async () => {
  const {page,state,storage,open}=openFixture(outfit());
  await open();
  const slot = 'lookmate:mini:v1:account:2:studio-outfit:set';
  storage.set(slot,'another');
  state.override = call => {
    if (call.route === '/designs') storage.set('lookmate:mini:v1:account:current-person','2');
  };
  await page.generate(event({kind:'OUTFIT_EVALUATION'}));
  assert.deepEqual(state.navigation,['/pages/wardrobe/index']);
  assert.equal(storage.get(slot),'another');
  assert.equal(storage.get('lookmate:mini:v1:account:1:studio-outfit:set'),state.calls.at(-1).key);
});

test('item previews start with the tapped piece and include available images beyond the four-piece collage', async () => {
  const pieces = ['shirt', 'skirt', 'belt', 'coat', 'shoes', 'hat'].map(item);
  pieces[1].imageFileIds = [];
  pieces[3].missing = true; // Its outfit snapshot still has an image.
  const {page, state, open} = openFixture(outfit({items: pieces, sourceOutputFileId: null}));
  await open();
  assert.equal(state.calls.filter(call => call.body?.variant === 'DISPLAY').length, 0);
  state.unavailableImage = 'photo-belt';
  await page.previewItem(event({id: 'skirt'}));
  assert.equal(state.previews.length, 0);
  await page.previewItem(event({id: 'shoes'}));
  const image = name => 'https://images.test/photo-' + name;
  assert.deepEqual(state.previews, [{
    current: image('shoes'), urls: ['shirt', 'coat', 'shoes', 'hat'].map(image)
  }]);
  await page.previewItem(event({id: 'belt'}));
  assert.equal(state.previews.length, 1);
});


test('returning from full-screen outfit previews keeps rendered thumbnails and checks current results', async () => {
  const {page, state, open} = openFixture(outfit());
  await open();
  const covers = page.data.selectedItems;
  const collage = page.data.collageItems;
  const thumbnailRequests = () => state.calls.filter(call => call.body?.variant === 'THUMBNAIL').length;
  assert.equal(thumbnailRequests(), 2);

  await page.previewItem(event({id: 'shoes'}));
  assert.match(state.previews.at(-1).current, /photo-shoes$/);
  page.onHide();
  page.onShow();
  await tick();
  assert.equal(thumbnailRequests(), 2);
  assert.equal(page.data.selectedItems, covers);
  assert.equal(page.data.collageItems, collage);
  assert.match(page.data.heroImage, /source-image$/);

  page.previewHero();
  page.onHide();
  page.onShow();
  await tick();
  assert.equal(page.data.selectedItems, covers);
  assert.equal(thumbnailRequests(), 2);

  state.outfit.items[0].imageFileIds = ['replacement'];
  await page.refresh();
  assert.equal(thumbnailRequests(), 3);
  assert.match(page.data.selectedItems[0].cover, /replacement/);
  assert.equal(page.data.selectedItems[1].cover, covers[1].cover);
});

test('an invalid local thumbnail can be refreshed without replacing its neighbors', async () => {
  const {page, state, open} = openFixture(outfit());
  await open();
  const [shirt, shoes] = page.data.selectedItems;
  const failure = event({id: shirt.id, src: shirt.cover});
  page.itemCoverFailed(failure);
  assert.equal(page.data.selectedItems[0].cover, '');
  assert.equal(page.data.collageItems[0].cover, '');

  await page.refresh();
  const repaired = page.data.selectedItems[0].cover;
  assert.ok(repaired);
  assert.notEqual(repaired, shirt.cover);
  assert.equal(page.data.collageItems[0].cover, repaired);
  assert.equal(page.data.selectedItems[1].cover, shoes.cover);
  assert.equal(state.calls.filter(call => call.body?.variant === 'THUMBNAIL').length, 3);
  page.itemCoverFailed(failure);
  assert.equal(page.data.selectedItems[0].cover, repaired);
});

test('renaming a saved outfit omits relations while explicit group clearing and scene-only edits keep their own writes', async () => {
  const {page, state, open} = openFixture(outfit({groups:[{id:'group',name:'周末'}]}));
  await open();
  page.setData({name:'新名称'});
  await page.save();
  const writes = () => state.calls.filter(call => call.method === 'PATCH' || call.method === 'PUT');
  assert.deepEqual(structuredClone(writes()[0].body), {name:'新名称',version:'1'});
  page.setData({groupIds:[]});
  await page.save();
  assert.deepEqual(structuredClone(writes()[1].body), {groupIds:[],version:'2'});
  page.setData({scenes:''});
  await page.save();
  assert.deepEqual(writes().map(call=>call.method), ['PATCH','PATCH','PUT']);
  assert.deepEqual(structuredClone(writes()[2].body.scenes), []);
});

test('person outfits open and save without querying or posting any legacy AI job', async () => {
  const {page, state, open, storage} = openFixture(outfit({sourceOutputFileId:null}));
  storage.set('lookmate:mini:v1:account:outfit-job:set',{key:'old'});
  await open();
  assert.equal(page.data.pending, false);
  page.startEdit();
  page.field(event({field:'name'},'周末'));
  await page.save();
  await page.generate(event({kind:'OUTFIT_EVALUATION'}));
  assert.equal(page.data.error,'');
  assert.equal(page.data.outfit.name,'周末');
  assert.ok(state.calls.some(call=>call.route==='/people/1/outfits/set' && call.method==='PATCH'));
  assert.ok(!state.calls.some(call=>/ai-jobs|photos/.test(call.route)));
});

test('an outfit draft keeps its original version until a confirmed reload', async () => {
  const {page, state, open} = openFixture(outfit());
  await open();
  page.startEdit();
  page.field(event({field:'note'}, '本机草稿'));
  state.outfit = outfit({version:'2',name:'另一台设备的名称',items:[item('shirt')]});
  await page.refresh();
  assert.equal(page.data.outfit.version,'1');
  assert.equal(page.data.note,'本机草稿');
  assert.equal(page.data.dressIds.length,2);
  await page.reloadEditor();
  assert.equal(page.data.outfit.version,'2');
  assert.equal(page.data.name,'另一台设备的名称');
  assert.equal(page.data.dressIds.length,1);
});
