import test from 'node:test';import assert from 'node:assert/strict';import fs from 'node:fs';import path from 'node:path';import vm from 'node:vm';import ts from 'typescript';
const source=path.resolve('src');
const tick = () => new Promise(resolve => setImmediate(resolve));
function applyData(data, values) {
 for (const [path, value] of Object.entries(values)) {
  const keys = path.replace(/\[(\d+)\]/g, '.$1').split('.');
  const key = keys.pop();
  keys.reduce((target, part) => target[part], data)[key] = value;
 }
}
function environment(handler=()=>({data:null,statusCode:200}),runtime={}){
 const stored=new Map(),calls=[],navigation=[];let logins=0;let pageDefinition;const modules=new Map();
 const wx={getStorageSync:k=>stored.get(k),setStorageSync:(k,v)=>stored.set(k,v),removeStorageSync:k=>stored.delete(k),reLaunch:r=>navigation.push(r.url),navigateTo:r=>navigation.push(r.url),login:o=>{logins++;queueMicrotask(()=>o.success({code:'wechat-code'}));},request:o=>{calls.push(o);Promise.resolve().then(()=>handler(o)).then(r=>o.success(r),()=>o.fail({}));}};
 function load(name){const file=path.resolve(source,name.endsWith('.ts')?name:name+'.ts');if(modules.has(file))return modules.get(file).exports;const module={exports:{}};modules.set(file,module);const js=ts.transpileModule(fs.readFileSync(file,'utf8'),{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText;vm.runInNewContext(`(function(require,module,exports){${js}\n})`,{wx,Page:value=>{pageDefinition=value;},getCurrentPages:()=>[{route:"pages/home/index"}],console,Error,Date,setTimeout,clearTimeout,setInterval,clearInterval,Uint8Array,...runtime})(spec=>load(path.relative(source,path.resolve(path.dirname(file),spec))),module,module.exports);return module.exports;}
 return {load,wx,stored,calls,navigation,get page(){return pageDefinition;},get logins(){return logins;}};
}
const account=id=>({id,defaultPersonId:'1',username:null,displayName:null,hasPassword:false,wechatBound:true,avatarFileId:null});
const authenticated=(id='A')=>({status:'AUTHENTICATED',token:'new',expiresAt:'2099-01-01T00:00:00Z',account:account(id)});
const expired={statusCode:401,data:{code:'UNAUTHENTICATED',message:'expired'}};
const response=data=>({statusCode:200,data:{data,requestId:'test'}});
function seed(env){env.load('lib/session').saveSession({token:'old',expiresAt:'2099-01-01T00:00:00Z',account:account('A')});}

test('page actions preserve form and error after failed write',async()=>{
 const env=environment();seed(env);const page={data:{busy:false,form:'unsaved'},setData(values){Object.assign(this.data,values);}};
 await env.load('features/page').action(page,async()=>{throw new Error('save failed');});assert.equal(page.data.form,'unsaved');assert.equal(page.data.error,'save failed');assert.equal(page.data.busy,false);
});
test('page actions reject another account before running old form write',async()=>{
 const env=environment();seed(env);const page={data:{busy:false},setData(values){Object.assign(this.data,values);}};const {action}=env.load('features/page');
 await action(page,async()=>{});env.load('lib/session').saveSession(authenticated('B'));let writes=0;await action(page,async()=>{writes++;});assert.equal(writes,0);assert.deepEqual(env.navigation,['/pages/home/index']);
});
test('late page data from old owner cannot apply after account changes',async()=>{
 const env=environment();seed(env);const page={data:{busy:false,profile:'A'},setData(values){Object.assign(this.data,values);}};const {action}=env.load('features/page');
 let release;const wait=new Promise(resolve=>release=resolve);const work=action(page,async()=>{await wait;page.setData({profile:'late A'});});env.load('lib/session').saveSession(authenticated('B'));release();await work;assert.equal(page.data.profile,'A');
});

test('busy list filters do not change selection underneath an in-flight response',async()=>{
 for(const [name,method,key,oldValue,newValue] of [['design','mode','mode','HAIRSTYLE','OUTFIT'],['wardrobe','chooseCategory','categoryId','old','new'],['records','filter','kind','STUDIO','OUTFIT_TRY_ON'],['favorites','filter','collectionId','old','new']]){
  const env=environment();seed(env);env.load(`pages/${name}/index`);const page=env.page;page.setData=values=>Object.assign(page.data,values);page.data.busy=true;page.data[key]=oldValue;
  await page[method]({currentTarget:{dataset:{id:newValue,key}},detail:{value:newValue}});assert.equal(page.data[key],oldValue,`${name} keeps in-flight filter`);assert.equal(env.calls.length,0);
 }
});

test('account-scoped list drops previous owner records before failed refresh or pagination',async()=>{
 const env=environment();seed(env);const {PagedList}=env.load('features/account-list');const list=new PagedList(1);
 await list.load(async()=>({items:[{id:'A-record'}],page:1,pageSize:1,total:2}));env.load('lib/session').saveSession(authenticated('B'));
 await assert.rejects(list.load(async()=>{throw new Error('offline');}));assert.equal(list.items.length,0);assert.equal(list.page,0);
 await list.load(async()=>({items:[{id:'B-record'}],page:1,pageSize:1,total:1}));assert.equal(list.items.length,1);assert.equal(list.items[0].id,'B-record');
});

test('personal photos load thumbnails and request the original only when previewing', async () => {
 const photo = {id: 'photo-1', fileId: 'file-1', angle: 'PORTRAIT', position: 1};
 const brokenThumbnail = {id: 'photo-2', fileId: 'file-2', angle: 'FULL_BODY', position: 1};
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.endsWith('/people/1/photos')) return response({version: '1', photos: [photo, brokenThumbnail], photoConsentAt: '2026-12-01'});
  if (options.url.endsWith('/file-2/access') && options.data.variant === 'THUMBNAIL') throw new Error('thumbnail unavailable');
  return response({url: `https://images.example/${options.data.variant}`, expiresAt: '2099-01-01'});
 });
 seed(env);
 let preview;
 env.wx.previewImage = options => { preview = options; };
 env.load('pages/photos/index');
 const page = env.page;
 page.setData = values => Object.assign(page.data, values);
 await page.load();
 assert.equal(page.data.rows[0].url, 'https://images.example/THUMBNAIL');
 assert.equal(page.data.rows[1].photo.id, 'photo-2');
 assert.equal(page.data.rows[1].url, '');
 assert.deepEqual(env.calls.filter(call => call.url.endsWith('/access')).map(call => call.data.variant), ['THUMBNAIL', 'THUMBNAIL']);
 assert.equal(preview, undefined);
 await page.preview({currentTarget: {dataset: {id: 'FULL_BODY'}}, detail: {}});
 assert.ok(env.calls.at(-1).url.endsWith('/file-2/access'));
 assert.equal(env.calls.at(-1).data.variant, 'DISPLAY');
 assert.deepEqual(Array.from(preview.urls), ['https://images.example/DISPLAY']);
});

test('personal photo menu writes only to the selected slot after explicit actions', async () => {
 const side = {id: 'side-photo', fileId: 'side-file', angle: 'LEFT_FACE', position: 1};
 const slots = {version: '7', photos: [side], photoConsentAt: '2026-12-01'};
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.endsWith('/people/1/photos')) {
   if (options.method === 'POST') slots.version = String(Number(slots.version) + 1);
   return response(slots);
  }
  if (options.url.endsWith('/side-file/access')) return response({url: 'https://images.example/side'});
  if (options.url.endsWith('/files/upload-authorizations')) return response({fileId: 'new-file', uploadUrl: 'https://uploads.example'});
  if (options.url.endsWith('/new-file/complete')) return response({status: 'TEMP'});
  if (options.url.endsWith('/people/1/photos/side-photo?version=9')) return response({...slots, version: '10', photos: []});
  throw new Error(`Unexpected request ${options.url}`);
 });
 seed(env);
 let menuIndex = null;
 let confirmed = false;
 let confirmationCount = 0;
 env.wx.showActionSheet = options => {
  assert.deepEqual(Array.from(options.itemList), ['更换照片', '删除照片']);
  if (menuIndex === null) options.fail({errMsg: 'cancel'});
  else options.success({tapIndex: menuIndex});
 };
 env.wx.showModal = options => {
  confirmationCount++;
  options.success({confirm: confirmed});
 };
 env.wx.chooseMedia = options => options.success({tempFiles: [{tempFilePath: 'photo.jpg', size: 100}]});
 env.wx.getImageInfo = options => options.success({type: 'jpg'});
 env.wx.uploadFile = options => options.success({statusCode: 200});
 env.wx.showToast = () => {};
 env.load('pages/photos/index');
 const page = env.page;
 page.setData = values => Object.assign(page.data, values);
 await page.load();
 const event = id => ({currentTarget: {dataset: {id}}, detail: {}});
 const writes = () => env.calls.filter(call => call.url.includes('/people/1/photos') && call.method !== 'GET');

 await page.photoMenu(event('LEFT_FACE'));
 assert.equal(confirmationCount, 0);
 assert.equal(writes().length, 0);

 menuIndex = 1;
 await page.photoMenu(event('LEFT_FACE'));
 assert.equal(confirmationCount, 1);
 assert.equal(writes().length, 0);

 menuIndex = 0;
 await page.photoMenu(event('LEFT_FACE'));
 assert.equal(writes()[0].method, 'POST');
 assert.deepEqual({...writes()[0].data}, {version: '7', fileId: 'new-file', position: 1, angle: 'LEFT_FACE', replacePhotoId: 'side-photo'});

 await page.upload(event('PORTRAIT'));
 assert.deepEqual({...writes()[1].data}, {version: '8', fileId: 'new-file', angle: 'PORTRAIT', position: 1});

 menuIndex = 1;
 confirmed = true;
 await page.photoMenu(event('LEFT_FACE'));
 assert.equal(confirmationCount, 2);
 assert.equal(writes()[2].method, 'DELETE');
 assert.ok(writes()[2].url.endsWith('/photos/side-photo?version=9'));
 assert.equal(page.data.version, '10');
 assert.ok(page.data.rows.every(row => row.photo === null));
});


test('personal photo consent is per person and cancellation makes no request', async () => {
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.endsWith('/photos') && options.method === 'GET')
   return response({version:'0', photoConsentAt:null, photos:[]});
  if (options.url.endsWith('/people/1/photo-consent'))
   return response({id:'1', version:'1', photoConsentAt:'2026-12-01'});
  if (options.url.endsWith('/files/upload-authorizations'))
   return response({fileId:'70', key:'key', uploadUrl:'https://uploads.example'});
  if (options.url.endsWith('/70/complete')) return response({status:'TEMP'});
  if (options.url.endsWith('/people/1/photos') && options.method === 'POST')
   return response({version:'2', photoConsentAt:'2026-12-01', photos:[{...options.data,id:'30'}]});
  if (options.url.endsWith('/70/access')) return response({url:'https://images.example/photo'});
  throw new Error('unexpected path');
 });
 seed(env);
 let accepted = false;
 let choices = 0;
 let prompts = 0;
 env.wx.showModal = options => {
  assert.equal(options.content, '这是我的照片，或我已获本人授权');
  prompts++;
  options.success({confirm:accepted});
 };
 env.wx.chooseMedia = options => {
  choices++;
  options.success({tempFiles:[{tempFilePath:'photo.jpg', size:100}]});
 };
 env.wx.getImageInfo = options => options.success({type:'jpg'});
 env.wx.uploadFile = options => options.success({statusCode:200});
 env.wx.showToast = () => {};
 env.load('pages/photos/index');
 const page = env.page;
 page.setData = values => Object.assign(page.data, values);
 await page.load();
 assert.equal(page.data.rows.length, 10);
 const event = {currentTarget:{dataset:{id:'SUPPLEMENT-5'}}};
 const before = env.calls.length;
 await page.upload(event);
 assert.equal(choices, 0);
 assert.equal(env.calls.length, before);
 accepted = true;
 await page.upload(event);
 assert.equal(page.data.error, '');
 assert.equal(choices, 1);
 const writes = env.calls.filter(call => call.method === 'POST');
 assert.ok(writes[0].url.endsWith('/people/1/photo-consent'));
 assert.deepEqual({...writes[0].data}, {version:'0', accepted:true});
 assert.ok(writes[1].url.endsWith('/files/upload-authorizations'));
 assert.deepEqual({...writes[1].data}, {scope:'PERSON_PHOTO', personId:'1', originalName:'photo.jpg', sizeBytes:100, mimeType:'image/jpeg'});
 assert.ok(writes[3].url.endsWith('/people/1/photos'));
 assert.deepEqual({...writes[3].data}, {version:'1', fileId:'70', angle:'SUPPLEMENT', position:5});
 assert.equal(page.data.rows.at(-1).photo.id, '30');
 env.load('lib/storage').writeStored('current-person','2');
 await page.load();
 accepted = false;
 await page.upload(event);
 assert.equal(prompts,3);
 assert.equal(choices,1);
 assert.equal(page.data.rows.at(-1).photo,null);
});

test('personal photos discard late responses and stop uploads when the current person changes', async () => {
 let resolveList;
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.endsWith('/people/1/photos')) return new Promise(resolve => { resolveList = resolve; });
  if (options.url.endsWith('/people/2/photos')) return response({version:'3', photoConsentAt:'2026-12-01', photos:[]});
  throw new Error('unexpected path');
 });
 seed(env);
 env.load('pages/photos/index');
 const page = env.page;
 page.setData = values => Object.assign(page.data, values);
 const pending = page.load();
 await new Promise(resolve => setImmediate(resolve));
 env.load('lib/storage').writeStored('current-person','2');
 await page.load();
 resolveList(response({version:'7', photos:[{angle:'PORTRAIT',position:1,id:'3',fileId:'1'}]}));
 await pending;
 assert.equal(page.data.version, '3');
 assert.equal(page.data.rows[0].photo,null);
 env.wx.chooseMedia = options => {
  env.load('lib/storage').writeStored('current-person','1');
  options.success({tempFiles:[{tempFilePath:'photo.jpg', size:100}]});
 };
 await page.upload({currentTarget:{dataset:{id:'PORTRAIT'}}});
 assert.equal(env.calls.filter(call => call.method !== 'GET').length,0);
});

test('clothing recognition edits target the selected photo and keep the unsaved clothing form', async () => {
 const first = {id: '1', fileId: 'file-1', recognitionId: 'job', version: '1', effectiveFeatures: {description: '正面'}};
 const second = {id: '2', fileId: 'file-2', recognitionId: 'job', version: '7', effectiveFeatures: {description: '侧面'}};
 const original = {id: '10', name: '旧名称', images: [first, second], recognition: {status: 'SUCCEEDED'}};
 let rejected = true;
 const env = environment(() => rejected
  ? {statusCode: 400, data: {code: 'VALIDATION_ERROR', message: '描述过长'}}
  : response({...original, images: [first, {...second, version: '8', effectiveFeatures: {description: '新描述'}}]}));
 seed(env);
 env.wx.showActionSheet = options => options.success({tapIndex: options.itemList.indexOf('查看识别')});
 env.wx.showToast = () => {};
 env.load('pages/dress-edit/index');
 const page = env.page;
 page.setData = values => Object.assign(page.data, values);
 const draftImages = [first, second].map(image => ({...image, url: `/test/${image.fileId}`}));
 page.setData({dressId: '10', dress: original, name: '未保存的新名称', images: draftImages});

 await page.photoMenu({currentTarget: {dataset: {id: 'file-2'}}});
 assert.equal(page.data.recognitionVisible, true);
 assert.equal(page.data.recognitionEditing, false);
 assert.equal(page.data.recognitionThumb, '/test/file-2');
 assert.equal(page.data.features.find(row => row.key === 'description').text, '侧面');
 page.beginRecognitionEdit();
 page.changeFeature({detail: {value: '1'}});
 assert.equal(page.data.featureValue, '侧面');
 page.setData({featureValue: '新描述'});

 const save = {currentTarget: {dataset: {}}};
 await page.saveFeature(save);
 assert.equal(page.data.recognitionEditError, '描述过长');
 assert.equal(page.data.featureValue, '新描述');
 assert.equal(page.data.recognitionEditing, true);
 rejected = false;
 await page.saveFeature(save);
 assert.ok(env.calls.every(call => call.url.endsWith('/people/1/dresses/10/images/2')));
 assert.equal(env.calls[1].data.version, '7');
 assert.equal(env.calls[1].data.manualFeatures.description, '新描述');
 assert.equal(page.data.recognitionEditing, false);
 assert.equal(page.data.features.find(row => row.key === 'description').text, '新描述');
 assert.equal(page.data.name, '未保存的新名称');
 assert.equal(page.data.images, draftImages);
});

const tabWorkspace = (id = '1') => ({
 currentPerson: {id, name: '同名人物', status: 'ACTIVE'}, defaultPersonId: '1', activeGroup: null, recentGroups: []
});

function wardrobeEnvironment({dresses = [], outfits = [], total = dresses.length, loadCategories = () => [], failPage, failImage, pageName = 'wardrobe'} = {}) {
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.endsWith('/workspace?personId=1')) return response(tabWorkspace());
  if (options.url.endsWith('/dresses/categories')) return response(loadCategories());
  if (options.url.includes('/outfit-groups?')) return response({items: [], page: 1, pageSize: 20, total: 0});
  if (options.url.includes('/dresses?') || options.url.includes('/outfits?')) {
   const params = new URL(options.url).searchParams;
   const page = Number(params.get('page'));
   if (failPage?.(page, params)) throw new Error('offline');
   const items = options.url.includes('/dresses?') ? dresses : outfits;
   if (params.get('categoryId')) {
    const matches = items.filter(item => item.categoryId === params.get('categoryId'));
    return response({items: matches.slice((page - 1) * 20, page * 20), page, pageSize: 20, total: matches.length});
   }
   return response({items: items.slice((page - 1) * 20, page * 20), page, pageSize: 20, total});
  }
  if (options.url.endsWith('/access')) return response({url: `${options.url}?signature=${env.calls.length}`, expiresAt: '2099-01-01'});
  throw new Error(`Unexpected request ${options.url}`);
 });
 seed(env);
 const downloads = [];
 env.wx.downloadFile = options => {
  downloads.push(options);
  if (failImage?.(options.url)) options.fail({});
  else options.success({statusCode: 200, tempFilePath: `local-cover-${downloads.length}`});
 };
 env.load(`pages/${pageName}/index`);
 const page = env.page;
 page.setData = values => applyData(page.data, values);
 return {env, page, downloads};
}

const wardrobeDress = id => ({id: String(id), name: `衣物 ${id}`, images: [{fileId: `file-${id}`}], categoryId: null});

test('wardrobe confirms an empty list only after the selected query succeeds', async () => {
 const category = {id: 'tops', name: '上装'};
 let offline = false;
 const {page} = wardrobeEnvironment({loadCategories: () => [category], failPage: () => offline});

 assert.equal(page.data.listLoaded, false);
 const opening = page.load();
 assert.equal(page.data.listLoaded, false);
 await opening;
 assert.equal(page.data.listLoaded, true);
 assert.equal(page.data.items.length, 0);

 const refreshing = page.load();
 assert.equal(page.data.listLoaded, true);
 await refreshing;

 const filtering = page.chooseCategory({currentTarget: {dataset: {id: category.id}}});
 assert.equal(page.data.listLoaded, false);
 await filtering;
 assert.equal(page.data.listLoaded, true);
 assert.equal(page.data.items.length, 0);

 offline = true;
 const switching = page.outfits();
 assert.equal(page.data.listLoaded, false);
 await switching;
 assert.equal(page.data.listLoaded, false);
 assert.ok(page.data.error);

 offline = false;
 await page.retry();
 assert.equal(page.data.listLoaded, true);
 assert.equal(page.data.outfits.length, 0);
 assert.equal(page.data.error, '');

 const returning = page.clothes();
 assert.equal(page.data.listLoaded, false);
 await returning;
 assert.equal(page.data.listLoaded, true);
});

test('wardrobe reports an invalid category response and reloads the actual list on retry', async () => {
 const category = {id: 'tops', code: 'TOP', name: '上装', sortOrder: 10};
 let categories;
 const {page} = wardrobeEnvironment({
  dresses: [{...wardrobeDress(1), categoryId: category.id}],
  loadCategories: () => categories
 });

 await page.load();
 assert.equal(page.data.error, '衣物分类加载失败，请重新加载');
 assert.equal(page.data.categories.length, 0);
 assert.equal(page.data.busy, false);

 categories = [category];
 await page.load();
 await tick();
 assert.equal(page.data.error, '');
 assert.equal(page.data.total, 1);
 assert.equal(page.data.items[0].metaLabel, category.name);
 assert.equal(page.data.items[0].cover, 'local-cover-1');
});

test('wardrobe filters on the server and clears the previous query even if the new first page fails', async () => {
 const bottom = {id: 'bottom', name: '下装'};
 const skirt = {id: 'skirt', name: '连衣裙'};
 let failFilter = true;
 const {env, page} = wardrobeEnvironment({
  dresses: [
   {...wardrobeDress(1), name: '连衣裙', color: '白色', categoryId: skirt.id},
   {...wardrobeDress(2), name: '牛仔裤', color: '蓝色', categoryId: bottom.id}
  ],
  loadCategories: () => [bottom, skirt],
  failPage: (_, params) => failFilter && params.get('categoryId') === bottom.id
 });
 const choose = id => page.chooseCategory({currentTarget: {dataset: {id}}});

 await page.load();
 assert.equal(page.data.items[0].metaLabel, '白色');
 const changing = choose(bottom.id);
 assert.equal(page.data.items.length, 0);
 assert.equal(page.data.total, 0);
 await changing;
 assert.ok(page.data.error);
 assert.equal(page.data.items.length, 0);
 failFilter = false;
 await page.retry();
 assert.equal(page.data.total, 1);
 assert.equal(page.data.items[0].metaLabel, '蓝色 · 下装');
 const listRequest = env.calls.filter(call => call.url.includes('/dresses?')).at(-1);
 assert.equal(new URL(listRequest.url).searchParams.get('page'), '1');
 assert.equal(new URL(listRequest.url).searchParams.get('categoryId'), bottom.id);
 const calls = env.calls.length;
 await choose(bottom.id);
 assert.equal(env.calls.length, calls);
 await choose('');
 assert.equal(page.data.total, 2);
 assert.equal(env.calls.length, calls + 1);
 assert.equal(env.calls.filter(call => call.url.endsWith('/dresses/categories')).length, 1);
});

test('wardrobe retries an append without discarding the first twenty items', async () => {
 let failed = true;
 const dresses = Array.from({length: 21}, (_, index) => wardrobeDress(index));
 const {env, page} = wardrobeEnvironment({dresses, failPage: page => page === 2 && failed});
 await page.load();
 await page.more();
 assert.ok(page.data.error);
 assert.equal(page.data.items.length, 20);
 failed = false;
 await page.retry();
 assert.equal(page.data.items.length, 21);
 assert.equal(page.data.error, '');
 const pages = env.calls.filter(call => call.url.includes('/dresses?')).map(call => new URL(call.url).searchParams.get('page'));
 assert.deepEqual(pages, ['1', '2', '2']);
});

test('wardrobe reaching the end preserves covers without requesting access again', async () => {
 const {env, page} = wardrobeEnvironment({dresses: [wardrobeDress(1)]});
 await page.load();
 await tick();
 assert.equal(page.data.items.length, 1);
 const cover = page.data.items[0].cover;
 const calls = env.calls.length;
 await page.more();
 await page.more();
 assert.equal(page.data.hasMore, false);
 assert.equal(env.calls.length, calls);
 assert.equal(page.data.items[0].cover, cover);
});

test('wardrobe appending and refreshing over the cache limit preserves displayed local covers', async () => {
 const dresses = Array.from({length: 101}, (_, index) => wardrobeDress(index));
 const {env, page, downloads} = wardrobeEnvironment({dresses});
 await page.load();
 await tick();
 const firstCover = page.data.items[0].cover;
 assert.match(firstCover, /^local-cover-/);
 while (page.data.hasMore) {
  const previous = page.data.items.map(item => item.cover);
  await page.more();
  await tick();
  assert.deepEqual(page.data.items.slice(0, previous.length).map(item => item.cover), previous);
 }
 assert.equal(downloads.length, dresses.length);
 const accesses = env.calls.filter(call => call.url.endsWith('/access')).length;
 await page.load();
 await tick();
 assert.equal(page.data.items.length, 20);
 assert.equal(page.data.items[0].cover, firstCover);
 assert.equal(downloads.length, dresses.length);
 assert.equal(env.calls.filter(call => call.url.endsWith('/access')).length, accesses);
});

test('wardrobe image failures preserve list metadata and successful covers until refresh retries', async () => {
 let failed = true;
 const {page, downloads} = wardrobeEnvironment({dresses: [wardrobeDress(1), wardrobeDress(2)], failImage: url => failed && url.includes('/file-2/')});
 await page.load();
 await tick();
 assert.equal(page.data.items.length, 2);
 assert.equal(page.data.total, 2);
 assert.equal(page.data.error, '');
 assert.ok(page.data.imageWarning);
 const successfulCover = page.data.items[0].cover;
 assert.ok(successfulCover);
 assert.equal(page.data.items[1].cover, '');
 failed = false;
 await page.load();
 await tick();
 assert.equal(downloads.length, 3);
 assert.equal(page.data.items[0].cover, successfulCover);
 assert.ok(page.data.items[1].cover);
 assert.equal(page.data.imageWarning, '');
 const oldCover = page.data.items[1].cover;
 page.imageError({currentTarget: {dataset: {kind: 'items', id: '2', fileId: 'file-2', cover: oldCover}}});
 assert.equal(page.data.items[0].cover, successfulCover);
 assert.equal(page.data.items[1].cover, '');
 await page.load();
 await tick();
 assert.equal(downloads.length, 4);
 assert.notEqual(page.data.items[1].cover, oldCover);
 const updatedCover = page.data.items[1].cover;
 page.imageError({currentTarget: {dataset: {kind: 'items', id: '2', fileId: 'file-2', cover: oldCover}}});
 assert.equal(page.data.items[1].cover, updatedCover);
});

test('wardrobe first-page failure remains retryable through load more', async () => {
 let failed = true;
 const {page} = wardrobeEnvironment({dresses: [wardrobeDress(1)], failPage: () => failed});
 await page.load();
 await tick();
 assert.equal(page.data.items.length, 0);
 assert.ok(page.data.error);
 failed = false;
 await page.more();
 assert.equal(page.data.items.length, 1);
 assert.equal(page.data.error, '');
});

test('wardrobe outfit covers share local images and do not reload on refresh or reaching the end', async () => {
 const outfit = {id: 'outfit-1', name: '搭配', sourceOutputFileId: 'file-1', items: [{dressName: '上衣', imageFileIds: ['file-2']}], scenes: ['日常']};
 const {env, page, downloads} = wardrobeEnvironment({dresses: [wardrobeDress(1)], outfits: [outfit], total: 1});
 await page.load();
 await tick();
 const clothesCover = page.data.items[0].cover;
 await page.outfits();
 await tick();
 assert.equal(page.data.outfits[0].coverParts.length, 1);
 assert.equal(page.data.outfits[0].coverParts[0].url, clothesCover);
 assert.equal(page.data.outfits[0].scenesText, '日常');
 await page.load();
 await tick();
 const calls = env.calls.length;
 await page.more();
 assert.equal(env.calls.length, calls);
 assert.equal(downloads.length, 1);
 assert.equal(page.data.outfits[0].coverParts[0].url, clothesCover);
});

test('manual outfit covers use at most two distinct garments and recover individual missing parts', async () => {
 const outfit = {id: 'manual', items: [
  {imageFileIds: []}, {imageFileIds: ['coat', 'unused-side']}, {imageFileIds: ['coat']},
  {imageFileIds: ['jeans']}, {imageFileIds: ['unused-third']}
 ]};
 let failed = true;
 const {page, downloads} = wardrobeEnvironment({outfits: [outfit], total: 1, failImage: url => failed && url.includes('/jeans/')});
 await page.outfits();
 await tick();
 const parts = () => Array.from(page.data.outfits[0].coverParts, part => part.fileId);
 assert.deepEqual(parts(), ['coat']);
 assert.equal(downloads.length, 2);
 const coat = page.data.outfits[0].coverParts[0].url;
 failed = false;
 await page.load();
 await tick();
 assert.deepEqual(parts(), ['coat', 'jeans']);
 assert.equal(downloads.length, 3);
 const error = (fileId, cover) => page.imageError({currentTarget: {dataset: {kind: 'outfits', id: 'manual', fileId, cover}}});
 error('coat', coat);
 assert.deepEqual(parts(), ['jeans']);
 error('jeans', page.data.outfits[0].coverParts[0].url);
 assert.deepEqual(parts(), []);
 await page.load();
 await tick();
 error('coat', coat);
 assert.deepEqual(parts(), ['coat', 'jeans']);
});

test('wardrobe drops old-account image results during download', async () => {
 const {env, page} = wardrobeEnvironment({dresses: [wardrobeDress(1)]});
 let download;
 env.wx.downloadFile = options => { download = options; };
 const pending = page.load();
 while (!download) await Promise.resolve();
 env.load('lib/session').saveSession(authenticated('B'));
 download.success({statusCode: 200, tempFilePath: 'account-A-local'});
 await pending;
 await tick();
 assert.equal(page.data.items.length, 0);
 assert.equal(page.data.coverAccountId, '');
 assert.ok(env.navigation.includes('/pages/home/index'));
});

test('wardrobe image cards disable whole-card opacity hover feedback', () => {
 const template = fs.readFileSync(path.resolve(source, 'pages/wardrobe/index.wxml'), 'utf8');
 const cards = template.match(/<t-button[^>]*t-class="lm-custom-root wardrobe-item"[^>]*>/g);
 assert.equal(cards.length, 2);
 assert.ok(cards.every(card => card.includes('hover-class="none"')));
});

const savedOutfit = id => ({id: String(id), name: `搭配 ${id}`, sourceOutputFileId: `file-${id}`, items: [{dressName: '上衣', imageFileIds: [`dress-${id}`]}], scenes: ['日常']});
const outfitsEnvironment = options => wardrobeEnvironment({...options, pageName: 'outfits', total: options.outfits.length});

test('outfits list reaching the end preserves its cover without requesting access again', async () => {
 const {env, page} = outfitsEnvironment({outfits: [savedOutfit(1)]});
 await page.load(true);
 await tick();
 const cover = page.data.items[0].cover;
 const accesses = env.calls.filter(call => call.url.endsWith('/access')).length;
 const calls = env.calls.length;
 await page.load();
 await page.load();
 assert.equal(env.calls.filter(call => call.url.endsWith('/access')).length, accesses);
 assert.equal(env.calls.length, calls);
 assert.equal(page.data.items[0].cover, cover);
});

test('outfits list appends only new covers and reuses them after refresh and filtering over the cache limit', async () => {
 const outfits = Array.from({length: 101}, (_, index) => savedOutfit(index));
 const {env, page, downloads} = outfitsEnvironment({outfits});
 await page.load(true);
 await tick();
 const firstCover = page.data.items[0].cover;
 assert.match(firstCover, /^local-cover-/);
 while (page.data.more) {
  const previous = page.data.items.map(item => item.cover);
  await page.load();
  await tick();
  assert.deepEqual(page.data.items.slice(0, previous.length).map(item => item.cover), previous);
 }
 assert.equal(downloads.length, outfits.length);
 page.setData({groupId: 'commute', scene: '通勤'});
 await page.refresh();
 await tick();
 assert.equal(page.data.items[0].cover, firstCover);
 assert.equal(downloads.length, outfits.length);
 const listRequest = env.calls.filter(call => call.url.includes('/outfits?')).at(-1);
 const query = new URL(listRequest.url).searchParams;
 assert.equal(query.get('page'), '1');
 assert.equal(query.get('groupId'), 'commute');
 assert.equal(query.get('scene'), '通勤');
});

test('outfits list isolates failed images and retries them without changing successful covers', async () => {
 let failed = true;
 const {page, downloads} = outfitsEnvironment({outfits: [savedOutfit(1), savedOutfit(2)], failImage: url => failed && url.includes('/file-2/')});
 await page.load(true);
 await tick();
 assert.equal(page.data.items.length, 2);
 assert.equal(page.data.total, 2);
 assert.equal(page.data.error, '');
 assert.ok(page.data.imageWarning);
 const successfulCover = page.data.items[0].cover;
 assert.ok(successfulCover);
 assert.equal(page.data.items[1].cover, '');
 failed = false;
 await page.refresh();
 await tick();
 assert.equal(downloads.length, 3);
 assert.equal(page.data.items[0].cover, successfulCover);
 assert.ok(page.data.items[1].cover);
 assert.equal(page.data.imageWarning, '');
 const oldCover = page.data.items[1].cover;
 page.imageError({currentTarget: {dataset: {id: '2', fileId: 'file-2', cover: oldCover}}});
 await page.load(true);
 await tick();
 assert.equal(downloads.length, 4);
 assert.equal(page.data.items[0].cover, successfulCover);
 const newCover = page.data.items[1].cover;
 assert.notEqual(newCover, oldCover);
 page.imageError({currentTarget: {dataset: {id: '2', fileId: 'file-2', cover: oldCover}}});
 assert.equal(page.data.items[1].cover, newCover);
});

test('outfits list first-page and later-page failures remain retryable', async () => {
 let failed = true;
 const {page} = outfitsEnvironment({outfits: Array.from({length: 21}, (_, index) => savedOutfit(index)), failPage: () => failed});
 await page.load(true);
 assert.equal(page.data.items.length, 0);
 assert.ok(page.data.error);
 failed = false;
 await page.load();
 await tick();
 assert.equal(page.data.items.length, 20);
 const firstCover = page.data.items[0].cover;
 failed = true;
 await page.load();
 assert.equal(page.data.items.length, 20);
 assert.equal(page.data.items[0].cover, firstCover);
 failed = false;
 await page.load();
 assert.equal(page.data.items.length, 21);
 assert.equal(page.data.error, '');
 failed = true;
 await page.load(true);
 assert.equal(page.data.items.length, 21);
 assert.ok(page.data.error);
 failed = false;
 await page.load();
 assert.equal(page.data.items.length, 20);
 assert.equal(page.data.items[0].cover, firstCover);
 assert.equal(page.data.error, '');
});

test('outfits list rejects old-account image results during download', async () => {
 const {env, page} = outfitsEnvironment({outfits: [savedOutfit(1)]});
 let download;
 env.wx.downloadFile = options => { download = options; };
 const pending = page.load(true);
 while (!download) await Promise.resolve();
 env.load('lib/session').saveSession(authenticated('B'));
 download.success({statusCode: 200, tempFilePath: 'account-A-local'});
 await pending;
 await tick();
 assert.equal(page.data.items.length, 0);
 assert.equal(page.data.coverAccountId, '');
 assert.ok(env.navigation.includes('/pages/home/index'));
});

const homeWork = n => ({groupId: String(n), coverFileId: 'file-'+n, status: 'SUCCEEDED'});
function homeEnvironment({recentGroups = [], failImage, workspace = () => ({recentGroups}), runtime = {}} = {}) {
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.includes('/catalogs/')) return response({items: [], page: 1, pageSize: 2, total: 0});
  if (options.url.endsWith('/workspace?personId=1')) return response({...tabWorkspace(), ...workspace()});
  if (options.url.endsWith('/access')) return response({url: `${options.url}?signature=${env.calls.length}`, expiresAt: '2099-01-01'});
  throw new Error(`Unexpected request ${options.url}`);
 }, runtime);
 seed(env);
 const downloads = [];
 env.wx.downloadFile = options => {
  downloads.push(options);
  if (failImage?.(options.url)) options.fail({});
  else options.success({statusCode: 200, tempFilePath: `local-home-${downloads.length}`});
 };
 env.load('pages/home/index');
 const page = env.page;
 page.setData = values => applyData(page.data, values);
 return {env, page, downloads};
}

test('home recent work covers remain local and stable across repeated refreshes and cache eviction', async () => {
 const {env, page, downloads} = homeEnvironment({recentGroups: [homeWork(1)]});
 await page.refresh();
 const cover = page.data.recentGroups[0].cover;
 const accesses = env.calls.filter(call => call.url.endsWith('/access')).length;
 await page.refresh();
 await page.refresh();
 assert.equal(env.calls.filter(call => call.url.endsWith('/access')).length, accesses);
 assert.equal(page.data.recentGroups[0].cover, cover);
 assert.match(cover, /^local-home-/);
 const {fileImageUrl} = env.load('lib/files');
 for (let index = 0; index < 80; index++) await fileImageUrl(`other-${index}`);
 const count = downloads.length;
 await page.refresh();
 assert.equal(downloads.length, count);
 assert.equal(page.data.recentGroups[0].cover, cover);
});

test('home recent work image failures retain cards and retry without clearing successful or reordered covers', async () => {
 let failed = true;
 const recentGroups = [homeWork(1), homeWork(2)];
 const {page, downloads} = homeEnvironment({recentGroups, failImage: url => failed && url.includes('/file-2/')});
 await page.refresh();
 assert.equal(page.data.loaded, true);
 assert.equal(page.data.error, '');
 assert.equal(page.data.recentGroups.length, 2);
 assert.equal(page.data.recentGroups[1].groupId, '2');
 assert.ok(page.data.recentWarning);
 const firstCover = page.data.recentGroups[0].cover;
 assert.ok(firstCover);
 assert.equal(page.data.recentGroups[1].cover, '');
 failed = false;
 await page.refresh();
 assert.equal(downloads.length, 3);
 assert.equal(page.data.recentGroups[0].cover, firstCover);
 assert.equal(page.data.recentWarning, '');
 const oldCover = page.data.recentGroups[1].cover;
 recentGroups.reverse();
 await page.refresh();
 page.recentImageError({currentTarget: {dataset: {id: '2', cover: oldCover, index: 1}}});
 assert.equal(page.data.recentGroups[0].cover, '');
 assert.equal(page.data.recentGroups[1].cover, firstCover);
 await page.refresh();
 assert.equal(downloads.length, 4);
 const newCover = page.data.recentGroups[0].cover;
 assert.notEqual(newCover, oldCover);
 page.recentImageError({currentTarget: {dataset: {id: '2', cover: oldCover, index: 0}}});
 assert.equal(page.data.recentGroups[0].cover, newCover);
});

test('home recent work covers reject an account change during download', async () => {
 const {env, page} = homeEnvironment({recentGroups: [homeWork(1)]});
 let download;
 env.wx.downloadFile = options => { download = options; };
 const pending = page.refresh();
 await new Promise(resolve=>setImmediate(resolve));
 assert.ok(download);
 env.load('lib/session').saveSession(authenticated('B'));
 download.success({statusCode: 200, tempFilePath: 'account-A-local'});
 await pending;
 await tick();
 assert.equal(page.data.recentGroups.length, 0);
 assert.equal(page.data.loaded, false);
 assert.equal(page.data.coverAccountId, '');
 assert.ok(env.navigation.includes('/pages/home/index'));
});

test('editing an existing dress sends only changed fields and preserves the identity of retained images', async () => {
 const original = {id:'10', personId:'1', version:'9007199254740993', name:'衬衫', categoryId:'1', color:'白', notes:null, seasons:[], images:[
  {id:'17', fileId:'19'}, {id:'20', fileId:'21'}
 ]};
 let saved = original;
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.endsWith('/dresses/categories')) return response([{id:'1',name:'上衣'}]);
  if (options.url.endsWith('/access')) return response({url:'local-image'});
  if (options.url.endsWith('/dresses/10') && options.method === 'GET') return response(saved);
  assert.equal(options.header['X-HTTP-Method-Override'], 'PATCH');
  const {images, ...fields} = options.data;
  if (images) assert.ok(images.every(image => Object.keys(image).length === 1));
  assert.equal(fields.version, saved.version);
  saved = {...saved, ...fields, version: String(BigInt(saved.version) + 1n), images: images ? images.map(image =>
   image.imageId ? saved.images.find(old => old.id === image.imageId) : {id:'30',fileId:image.fileId}) : saved.images};
  return response(saved);
 });
 seed(env);
 env.wx.showToast = () => {};
 env.load('pages/dress-edit/index');
 const page = env.page;
 page.setData = values => Object.assign(page.data, values);
 page.setData({dressId:'10'});
 await page.load();
 page.setData({name:'白衬衫'});
 await page.save();
 const writes = () => env.calls.filter(call => call.header['X-HTTP-Method-Override'] === 'PATCH');
 assert.deepEqual(structuredClone(writes()[0].data), {name:'白衬衫',version:'9007199254740993'});
 assert.equal(page.data.error,'');
 page.setData({images:[page.data.images[1],{fileId:'31',url:'new'}],color:''});
 await page.save();
 assert.deepEqual(structuredClone(writes()[1].data), {version:'9007199254740994',color:null,images:[{imageId:'20'},{fileId:'31'}]});
 assert.deepEqual(Array.from(page.data.images, image => image.id), ['20','30']);
 await page.save();
 assert.equal(writes().length, 2);
});

test('outfit pagination uses the applied scene and retries a failed filter change from page one', async () => {
 let fail = false;
 const {env, page} = outfitsEnvironment({outfits:Array.from({length:42},(_,i)=>savedOutfit(i)),failPage:()=>fail});
 const requests = () => env.calls.filter(call=>call.url.includes('/outfits?')).map(call=>new URL(call.url).searchParams);
 await page.load(true);
 page.scene({detail:{value:'旅行'}});
 await page.load();
 assert.equal(requests().at(-1).get('page'),'2');
 assert.equal(requests().at(-1).get('scene'),null);
 fail = true;
 await page.applyScene();
 assert.ok(page.data.error);
 assert.equal(page.data.items.length,0);
 assert.equal(page.data.loaded,false);
 fail = false;
 await page.load();
 assert.equal(requests().at(-1).get('page'),'1');
 assert.equal(requests().at(-1).get('scene'),'旅行');
 assert.equal(page.data.items.length,20);
 await page.load();
 assert.equal(requests().at(-1).get('page'),'2');
 assert.equal(requests().at(-1).get('scene'),'旅行');
});

test('home preserves active tasks through failed recent covers and polls only the workspace', async () => {
 const timers = new Map(); let timerId = 0;
 const runtime = {setTimeout:fn=>{timers.set(++timerId,fn);return timerId;},clearTimeout:id=>timers.delete(id)};
 let activeGroup = {groupId:'task',status:'PLANNING'};
 const {env,page} = homeEnvironment({
  workspace:()=>({activeGroup,recentGroups:[homeWork(2)]}),
  failImage:url=>url.includes('/file-2/'),runtime
 });
 const count = path => env.calls.filter(call => call.url.includes(path)).length;
 page.visible = true;
 await page.refresh();
 assert.equal(page.data.error,'');
 assert.equal(page.data.loaded,true);
 assert.equal(page.data.recentGroups[0].cover,'');
 assert.ok(page.data.recentWarning);
 assert.equal(page.data.recentGroups.length,1);
 assert.equal(page.data.active.groupId,'task');
 assert.equal(timers.size,1);
 const recheck = async () => {
  const run = timers.get(page.timer);
  assert.ok(run);
  timers.delete(page.timer);
  run();
  await new Promise(resolve=>setImmediate(resolve));
 };
 await recheck();
 assert.deepEqual([count('/workspace'),count('/catalogs/'),count('/outfits?'),count('/access')],[2,3,0,1]);
 const stale = timers.get(page.timer);
 page.onHide();
 stale();
 assert.equal(count('/workspace'),2);
 page.visible = true;
 await page.refresh();
 activeGroup = null;
 await recheck();
 assert.equal(page.data.active,null);
 assert.equal(timers.size,0);
});

test('gallery and home use inline signed covers without additional access requests', async () => {
 const {env,page,downloads}=homeEnvironment();
 const send=env.wx.request;
 const thumbnail={url:'https://images.example/cover.webp?token=signed',expiresAt:'2099-01-01T00:00:00Z'};
 const paths=[];
 env.wx.request=options=>{
  const path=new URL(options.url).pathname;
  paths.push(path);
  if(path==='/api/catalogs/TEMPLATE')return options.success(response({items:[{
   kind:'TEMPLATE',key:'coast',name:'海边',availability:'AVAILABLE',thumbnail,
   image:{url:'/api/catalogs/TEMPLATE/assets/v1/coast.png'}
  }],page:1,pageSize:3,total:1}));
  if(path==='/api/catalogs/HAIR' && new URL(options.url).searchParams.get('pageSize')==='6')return options.success(response({items:[{
   key:'hair',kind:'HAIR',images:[{url:'/api/hairstyles/assets/v2/hair.png'}],thumbnail:{...thumbnail,url:thumbnail.url+'2'}
  }],page:1,pageSize:20,total:1}));
  send(options);
 };
 await page.refresh();
 assert.equal(page.data.templates[0]?.cover,'local-home-1');
 env.load('pages/design/index');
 const gallery=env.page;
 gallery.setData=values=>applyData(gallery.data,values);
 await gallery.load();
 await tick();
 assert.equal(gallery.data.items[0]?.cover,'local-home-2');
 assert.equal(gallery.data.items[0]?.thumbnail,undefined);
 assert.deepEqual(downloads.map(o=>o.url),[thumbnail.url,thumbnail.url+'2']);
 assert.ok(paths.every(path=>!path.endsWith('/access')));
});

test('catalogue binderror evicts only the failed rendered path and retries without rereading the list', async () => {
 let downloads = 0;
 const env = environment(options => {
  if(options.url.endsWith('/auth/me')) return response(account('A'));
  if(options.url.includes('/catalogs/HAIR?')) return response({items:[{key:'hair',kind:'HAIR',images:[{url:'/api/hairstyles/assets/v2/hair.png'}]}],page:1,pageSize:20,total:1});
  if(options.url.includes('/access?')) return response({url:'https://storage.example/hair'});
  throw Error(options.url);
 });
 seed(env);
 env.wx.downloadFile = options => options.success({statusCode:200,tempFilePath:'local-'+ ++downloads});
 env.load('pages/design/index');
 const page=env.page;
 page.setData=values=>applyData(page.data,values);
 await page.load();
 await tick();
 const event={currentTarget:{dataset:{id:'hair', mode:'HAIRSTYLE', cover:page.data.items[0].cover}}};
 page.imageError(event);
 assert.ok(page.data.imageWarning);
 await page.retryImages();
 assert.equal(downloads,2);
 assert.equal(page.data.items[0].cover,'local-2');
 assert.equal(env.calls.filter(call=>call.url.includes('/catalogs/HAIR?')).length,1);
 page.imageError(event);
 assert.equal(page.data.items[0].cover,'local-2');
 assert.equal(page.data.imageWarning,'');
});

test('home resumes exactly one workspace poll after returning during a pending refresh', async () => {
 const timers = new Map();
 let next = 0;
 const runtime = {setTimeout:fn=>{timers.set(++next,fn);return next;},clearTimeout:id=>timers.delete(id)};
 const {env,page} = homeEnvironment({workspace:()=>({activeGroup:{groupId:'task',status:'PLANNING'}}),runtime});
 page.visible = true;
 await page.refresh();
 const stalePoll = timers.get(page.timer);
 let release;
 const originalRequest = env.wx.request;
 env.wx.request = options => {
  if (release || !options.url.includes('/catalogs/TEMPLATE?')) return originalRequest(options);
  release = () => originalRequest(options);
 };
 const refresh = page.refresh();
 await new Promise(resolve=>setImmediate(resolve));
 assert.ok(release);
 page.onHide();
 page.onShow();
 assert.equal(timers.size,0);
 release();
 await refresh;
 assert.equal(page.data.loaded,true);
 assert.equal(timers.size,1);
 const queries = () => env.calls.filter(call=>call.url.endsWith('/workspace?personId=1')).length;
 assert.equal(queries(),3);
 stalePoll();
 assert.equal(queries(),3);
 const run = timers.get(page.timer);
 timers.delete(page.timer);
 run();
 await new Promise(resolve=>setImmediate(resolve));
 assert.equal(queries(),4);
 assert.equal(timers.size,1);
 page.onUnload();
 assert.equal(timers.size,0);
});

test('home discards the deferred return refresh if the session changes during an initial refresh', async () => {
 const {env,page}=homeEnvironment({workspace:()=>({activeGroup:{groupId:'A-task',status:'PLANNING'}})});
 page.visible = true;
 let release;
 const originalRequest = env.wx.request;
 env.wx.request = options => { release = () => originalRequest(options); };
 const refresh = page.refresh();
 assert.ok(release);
 page.onHide();
 env.load('lib/session').saveSession(authenticated('B'));
 page.onShow();
 release();
 await refresh;
 assert.equal(env.calls.filter(call=>call.url.endsWith('/workspace?personId=1')).length,0);
 assert.equal(page.data.loaded,false);
 assert.ok(env.navigation.includes('/pages/home/index'));
 page.onUnload();
});

test('records retries page one for the new condition and keeps same-condition rows on failure', async () => {
 const requests = [];
 let fail = true;
 const env = environment(options => {
  const url = new URL(options.url);
  if (url.pathname.endsWith('/auth/me')) return response(account('A'));
  const page = Number(url.searchParams.get('page'));
  const filter = url.searchParams.get('kind') || 'all';
  requests.push([filter,page]);
  if (fail && filter === 'STUDIO') return {statusCode:503,data:{message:'稍后重试'}};
  const items = Array.from({length:20}, (_,i) => (groupRecord(filter+'-'+(20*(page-1)+i))));
  return response({page,pageSize:20,total:60,items});
 });
 seed(env);env.load('pages/records/index');
 const page=env.page;page.setData=d=>Object.assign(page.data,d);
 await page.load();
 assert.equal(page.data.items.length,20);
 await page.filter({currentTarget:{dataset:{id:'STUDIO'}}});
 while(page.data.busy) await new Promise(resolve=>setTimeout(resolve,1));
 assert.equal(page.data.items.length,0);
 assert.ok(page.data.error);
 fail=false;
 await page.more();
 const newKey='STUDIO';
 assert.deepEqual(requests.slice(-2),[[newKey,1],[newKey,1]]);
 assert.ok(page.data.items.every(row=>row.id.startsWith(newKey)));
 fail=true;
 await page.more();
 assert.ok(page.data.error);assert.equal(page.data.items.length,20);
 fail=false;
 await page.retry();
 assert.deepEqual(requests.slice(-2),[[newKey,2],[newKey,2]]);
 assert.equal(page.data.items.length,40);
 await page.more();
 assert.equal(page.data.items.length,60);
 fail=true;
 await page.load();
 assert.ok(page.data.error);assert.equal(page.data.items.length,60);
 fail=false;
 await page.retry();
 assert.deepEqual(requests.slice(-2),[[newKey,1],[newKey,1]]);
 assert.equal(page.data.items.length,20);
});

test('new dress shows field errors, keeps user input and becomes an existing dress after a successful save', async () => {
 const titles = [], scrolled = [];
 const categories = [{id:'1',name:'上装'},{id:'2',name:'下装'}];
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.endsWith('/dresses/categories')) return response(categories);
  if (options.url.endsWith('/files/upload-authorizations')) {
   assert.equal(options.data.scope,'DRESS');
   assert.equal(options.data.personId,'1');
   return response({fileId:'jeans-photo', key:'jeans', uploadUrl:'/test-upload', token:'test'});
  }
  if (options.url.endsWith('/complete')) return response({status:'TEMP'});
  if (options.url.endsWith('/access')) return response({url:'local-photo'});
  assert.ok(options.url.endsWith('/people/1/dresses') && options.method === 'POST');
  return response({...options.data,id:'new-dress',images:[{id:'image-1',fileId:'jeans-photo'}]});
 });
 seed(env);
 env.wx.setNavigationBarTitle = event => titles.push(event.title);
 env.wx.nextTick = callback => callback();
 env.wx.pageScrollTo = event => scrolled.push(event.selector);
 env.wx.showToast = () => {};
 env.wx.chooseMedia = event => event.success({tempFiles:[{tempFilePath:'test.jpg',size:2000}]});
 env.wx.getImageInfo = event => event.success({type:'jpg'});
 env.wx.uploadFile = event => event.success({statusCode:200});
 env.load('pages/dress-edit/index');
 const page = env.page;
 page.setData = data => Object.assign(page.data, data);
 await page.onLoad({});
 assert.deepEqual(titles, ['添加衣物']);
 page.field({currentTarget:{dataset:{key:'notes'}},detail:{value:'保留这条备注'}});
 await page.save();
 assert.ok(Object.values(page.data.fieldErrors).every(Boolean));
 assert.equal(scrolled.at(-1), '#dress-photos');
 await page.add();
 assert.equal(page.data.fieldErrors.photos,'');
 await page.save();
 assert.equal(scrolled.at(-1), '#dress-name');
 page.field({currentTarget:{dataset:{key:'name'}},detail:{value:'牛仔裤'}});
 assert.equal(page.data.fieldErrors.name,'');
 await page.save();
 assert.equal(scrolled.at(-1), '#dress-category');
 page.category({detail:{value:'1'}});
 assert.equal(page.data.fieldErrors.category,'');
 assert.equal(page.data.categoryIndex,1);
 page.season({detail:{value:['SPRING','WINTER']}});
 assert.deepEqual(Array.from(page.data.seasonOptions.filter(option=>option.checked), option=>option.label),['春','冬']);
 assert.equal(env.calls.filter(call => call.url.endsWith('/dresses')).length,0);
 await page.save();
 assert.deepEqual(titles,['添加衣物','衣物详情']);
 assert.equal(page.data.dressId,'new-dress');
 assert.equal(page.data.notes,'保留这条备注');
 assert.equal(page.data.categoryIndex,1);
 assert.equal(page.data.saving,false);
});

test('dress photo picker respects remaining slots and cancel keeps the draft available', async () => {
 const env = environment();
 seed(env);
 const limits = [];
 env.wx.chooseMedia = options => {
  limits.push(options.count);
  options.fail({errMsg:'chooseMedia:fail cancel'});
 };
 env.load('pages/dress-edit/index');
 const page = env.page;
 page.setData = changes => Object.assign(page.data, changes);
 const photos = Array.from({length:8}, (_,i)=>({fileId:String(i),url:'photo-'+i}));
 page.setData({name:'原名称',images:photos.slice(0,7)});
 await page.add();
 assert.equal(page.data.images.length,7);
 assert.equal(page.data.error,'');
 assert.equal(page.data.name,'原名称');
 page.setData({images:photos});
 await page.add();
 assert.deepEqual(limits,[1]);
 assert.equal(env.calls.length,0);
});

test('dress load failure can be retried and a rejected save preserves the edit without a reload prompt', async () => {
 let failedLoad = true;
 const dress = {id:'10',name:'原名称',categoryId:'2',seasons:[],images:[{id:'11',fileId:'12'}]};
 const env = environment(options => {
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.endsWith('/dresses/categories')) return response([{id:'1',name:'上衣'},{id:'2',name:'下装'}]);
  if (options.url.endsWith('/access')) return response({url:'image'});
  if (options.method === 'GET') {
   if (failedLoad) throw new Error('offline');
   return response(dress);
  }
  return {statusCode:400,data:{code:'VALIDATION_ERROR',message:'请修改后重试'}};
 });
 seed(env);
 const titles = [];
 env.wx.setNavigationBarTitle = event => titles.push(event.title);
 env.load('pages/dress-edit/index');
 const page = env.page;
 page.setData = changes => Object.assign(page.data, changes);
 await page.onLoad({id:'10'});
 assert.deepEqual(titles,['衣物详情']);
 assert.equal(page.data.loadFailed,true);
 failedLoad = false;
 await page.load();
 assert.equal(page.data.loadFailed,false);
 assert.equal(page.data.categoryIndex,1);
 page.field({currentTarget:{dataset:{key:'name'}},detail:{value:'新名称'}});
 await page.save();
 assert.equal(page.data.error,'请修改后重试');
 assert.equal(page.data.name,'新名称');
 assert.equal(page.data.loadFailed,false);
 assert.equal(page.data.saving,false);
});

test('dress form values and native controls are protected while a save is pending', async () => {
 const dress={id:'1',name:'原名称',categoryId:'1',color:null,notes:null,seasons:[],images:[{id:'1',fileId:'9'}]};
 let finish;
 const env=environment(options=>{
  assert.equal(options.header['X-HTTP-Method-Override'],'PATCH');
  return new Promise(resolve=>{finish=()=>resolve(response({...dress,...options.data}));});
 });
 seed(env);env.wx.showToast=()=>{};env.load('pages/dress-edit/index');
 const page=env.page;page.setData=d=>Object.assign(page.data,d);
 page.setData({categories:[{id:'1',name:'上衣'},{id:'2',name:'外套'}]});
 page.showDress(dress,{'9':'local-9'});page.setData({name:'提交名称'});
 const save=page.save();
 while(!finish) await Promise.resolve();
 assert.equal(page.data.saving,true);
 await page.save();
 assert.equal(env.calls.length,1);
 page.field({detail:{value:'后输入'},currentTarget:{dataset:{key:'name'}}});
 page.category({detail:{value:'1'}});page.season({detail:{value:['SPRING']}});
 assert.equal(page.data.name,'提交名称');assert.equal(page.data.categoryId,'1');assert.equal(page.data.seasons.length,0);
 finish();await save;
 assert.equal(page.data.name,'提交名称');assert.equal(page.data.busy,false);assert.equal(page.data.saving,false);
 const template=fs.readFileSync(path.join(source,'pages/dress-edit/index.wxml'),'utf8');
 const controls=template.match(/<(?:input|picker|textarea|checkbox)\b[^>]*(?:bindinput="field"|bindchange="category"|class="season-checkbox")[^>]*>/g);
 assert.equal(controls.length,6);
 for(const tag of controls) assert.equal(tag.match(/disabled="{{busy}}"/g)?.length,1);
});

for(const scenario of [
 {name:'衣物',page:'outfit-detail',path:'dresses',rows:'dresses',request:'loadDresses',retry:'retryDressCovers',renderError:'dressCoverFailed',error:'dressPageError',more:'moreDresses'},
]){
 test(scenario.name+' picker retries its own failed first or subsequent data page',async()=>{
  let fail = true;
  const pages = [];
  const env = environment(options => {
   const url = new URL(options.url);
   assert.ok(url.pathname.endsWith('/'+scenario.path));
   const page = Number(url.searchParams.get('page'));
   pages.push(page);
   if(fail) return {statusCode:503,data:{message:'请重试'}};
   const items = Array.from({length:20},(_,i)=>({
    id:String(20*(page-1)+i+1), images:[],items:[],scenes:[],fileId:'',photoType:'FULL_BODY'
   }));
   return response({items,page,pageSize:20,total:40});
  });
  seed(env);env.load('pages/'+scenario.page+'/index');
  const page=env.page;page.setData=d=>Object.assign(page.data,d);page.onLoad({});page.account='A';
  const template=fs.readFileSync(path.join(source,'pages/'+scenario.page+'/index.wxml'),'utf8');
  const retryButton=template.match(/<t-button\b[^>]*>/g).find(button=>button.includes('bind:tap="'+scenario.more+'"'));
  assert.ok(retryButton.includes(scenario.error));
  for(const count of [0,20]){
   fail=true;
   await page[scenario.request](count===0);
   assert.ok(page.data[scenario.error]);
   assert.equal(page.data[scenario.rows].length,count);
   fail=false;
   await page[scenario.more]();
   assert.equal(page.data[scenario.error],'');
   assert.equal(page.data[scenario.rows].length,count+20);
  }
  assert.deepEqual(pages,[1,1,2,2]);
 });
 test(scenario.name+' picker displays new pages despite one bad image and retries only the missing cover',async()=>{
  const access=[];const pages=[];let bad=true;
  const env=environment(options=>{
   const url=new URL(options.url);
   if(url.pathname.endsWith('/'+scenario.path)){
    const p=Number(url.searchParams.get('page'));pages.push(p);
    const items=Array.from({length:20},(_,i)=>{
     const id=String(20*(p-1)+i+1),fileId='file-'+id;
     if(scenario.path==='dresses')return {id,name:id,images:[{fileId}]};
     return {id,fileId,photoType:'FULL_BODY'};
    });return response({items,page:p,pageSize:20,total:60});
   }
   const id=url.pathname.split('/').at(-2);access.push(id);
   if(id==='file-21'&&bad)return {statusCode:503,data:{message:'图片不可用'}};
   return response({url:'https://image.test/'+id});
  });
  let downloaded=0;
  seed(env);env.wx.downloadFile=o=>o.success({statusCode:200,tempFilePath:'/tmp/cover-'+ ++downloaded});
  env.load('pages/'+scenario.page+'/index');
  const page=env.page;page.setData=d=>applyData(page.data,d);page.onLoad({});page.account='A';
  await page[scenario.request](true);await page[scenario.request]();await page[scenario.request]();
  assert.deepEqual(pages,[1,2,3]);assert.equal(page.data[scenario.rows].length,60);
  assert.equal(access.length,60);assert.equal(page.data[scenario.rows][20].cover,'');
  assert.ok(page.data[scenario.rows][21].cover);
  bad=false;await Promise.all([page[scenario.retry](),page[scenario.retry]()]);
  assert.deepEqual(pages,[1,2,3]);assert.equal(access.length,61);assert.equal(access.at(-1),'file-21');
  assert.ok(page.data[scenario.rows][20].cover);
  const event={currentTarget:{dataset:{id:'file-1',cover:page.data[scenario.rows][0].cover}}};
  page[scenario.renderError](event);
  assert.equal(page.data[scenario.rows][0].cover,'');
  await page[scenario.retry]();
  const repaired=page.data[scenario.rows][0].cover;
  assert.ok(repaired);assert.notEqual(repaired,event.currentTarget.dataset.cover);
  assert.equal(access.length,62);assert.equal(access.at(-1),'file-1');
  page[scenario.renderError](event);
  assert.equal(page.data[scenario.rows][0].cover,repaired);
  assert.deepEqual(pages,[1,2,3]);
 });
}

function groupRecord(groupId, changes={}) {
 return {groupId,kind:'STUDIO',status:'SUCCEEDED',total:1,succeeded:1,failed:0,unknown:0,
    participants:[{personId:'1',name:'小雨',roleKey:'r1'}],shots:[],actions:[],summary:null,
    createdAt:'2026-11-01T03:30:00Z',...changes};
}

function recordsEnvironment(records, pageSize = 20) {
 const reads = [], accesses = [], downloads = [];
 const env = environment(options => {
  const url = new URL(options.url);
  if (url.pathname.endsWith('/auth/me')) return response(account('A'));
  if (url.pathname.endsWith('/access')) {
   const fileId = url.pathname.split('/').at(-2);
   accesses.push(fileId);
   assert.equal(options.data.variant, 'THUMBNAIL');
   return response({url: 'https://example.invalid/' + fileId});
  }
  assert.ok(url.pathname.endsWith('/designs'));
  const {personId, kind, page, pageSize: size} = Object.fromEntries(url.searchParams);
  reads.push({personId, kind, page: Number(page), pageSize: Number(size)});
  const rows = records.filter(row => (!personId || row.participants.some(person => person.personId === personId))
    && (!kind || row.kind === kind));
  const start = (Number(page) - 1) * pageSize;
  return response({items: rows.slice(start, start + pageSize), total: rows.length, page: Number(page), pageSize});
 });
 seed(env);
 env.wx.downloadFile = options => downloads.push(options);
 env.load('pages/records/index');
 const page = env.page;
 page.setData = values => applyData(page.data, values);
 page.onLoad();
 if (pageSize !== 20) {
  const {PagedList} = env.load('features/account-list');
  page.pager = new PagedList(pageSize);
 }
 return {env, page, reads, accesses, downloads};
}

test('records group local days across pages, open group details and filter by participant and kind on the server', async () => {
 const stamp = new Date(2025,10,25,23,47).toISOString();
 const ordinary = groupRecord('9007199254740993', {status:'FAILED', createdAt:stamp, summary:'已有文字'});
 const outfit = groupRecord('2', {kind:'OUTFIT_EVALUATION', createdAt:stamp, participants:[{personId:'2',name:'小星'}]});
 const {env,page,reads} = recordsEnvironment([ordinary, outfit, groupRecord('3',{createdAt:new Date(2025,10,24,9,10).toISOString()})], 1);
 const tap = id => ({currentTarget:{dataset:{id}}});
 await page.load();
 assert.match(page.data.items[0].dateHeading, /11月25日/);
 assert.equal(page.data.items[0].timeText,'23:47');
 assert.equal(page.data.items[0].titleText,'小雨');
 assert.equal(page.data.items[0].description,'已有文字');
 await page.more();
 assert.equal(page.data.items[1].dateHeading,'');
 assert.equal(page.data.items[1].typeText,'搭配评价');
 assert.equal(page.data.items[1].progress,'');
 await page.more();
 assert.match(page.data.items[2].dateHeading, /11月24日/);
 const readCount = env.calls.length;
 page.onReachBottom();
 await page.more();
 assert.equal(env.calls.length,readCount);
 page.open(tap('2'));
 page.open(tap(ordinary.groupId));
 assert.deepEqual(env.navigation,['/pages/design-detail/index?id=2','/pages/design-detail/index?id=9007199254740993']);
 await page.togglePerson();
 assert.deepEqual(reads.at(-1),{personId:'1',kind:undefined,page:1,pageSize:1});
 assert.equal(page.data.hasFilters,true);
 await page.filter(tap('OUTFIT_EVALUATION'));
 assert.deepEqual(reads.at(-1),{personId:'1',kind:'OUTFIT_EVALUATION',page:1,pageSize:1});
 assert.equal(page.data.total,0);
 assert.equal(page.data.listLoaded,true);
 assert.equal(page.data.items.length,0);
 env.load('lib/storage').rememberPersonId('A','2');
 await page.load();
 assert.equal(reads.at(-1).personId,'2');
 assert.equal(page.data.items[0].titleText,'小星');
 await page.resetFilters();
 assert.equal(page.data.hasFilters,false);
 assert.equal(page.data.total,3);
 assert.equal(reads.at(-1).page,1);
});

test('records show text immediately and resolve only saved successful output covers for the current query', async () => {
 const shot = {shotId:'11',status:'SUCCEEDED',outputFileId:'f1'};
 const {page,env,accesses,downloads} = recordsEnvironment([
  groupRecord('1',{shots:[shot]}),
  groupRecord('2',{status:'FAILED',shots:[{...shot,status:'FAILED',outputFileId:'bad-file'}]}),
  groupRecord('3',{kind:'OUTFIT_EVALUATION',shots:[{...shot,outputFileId:'text-only'}]}),
  groupRecord('4',{kind:'OUTFIT_TRY_ON',createdAt:null})]);
 await page.load();
 assert.equal(page.data.items.length,4);
 assert.equal(page.data.items[3].dateHeading,'日期未知');
 assert.equal(page.data.items[3].timeText,'');
 assert.equal(page.data.items[3].description,'');
 assert.equal(page.data.busy,false);
 assert.ok(page.data.items.every(row=>row.cover===''));
 await tick();
 assert.deepEqual(accesses,['f1']);
 assert.equal(downloads.length,1);
 await page.filter({currentTarget:{dataset:{id:'OUTFIT_TRY_ON'}}});
 downloads[0].success({statusCode:200,tempFilePath:'cached:f1'});
 await tick();
 assert.equal(page.data.items.length,1);
 assert.equal(page.data.items[0].cover,'');
 await page.resetFilters();
 await tick();
 assert.equal(page.data.items[0].cover,'cached:f1');
 page.imageError({currentTarget:{dataset:{id:'1',cover:'stale'}}});
 assert.equal(page.data.items[0].cover,'cached:f1');
 page.imageError({currentTarget:{dataset:{id:'1',cover:'cached:f1',fileId:'old-file'}}});
 assert.equal(page.data.items[0].cover,'cached:f1');
 page.imageError({currentTarget:{dataset:{id:'1',cover:'cached:f1'}}});
 assert.equal(page.data.items[0].cover,'');
 await page.load();
 await tick();
 assert.deepEqual(accesses,['f1','f1']);
 assert.equal(downloads.length,2);
 env.load('lib/session').saveSession(authenticated('B'));
 downloads[1].success({statusCode:200,tempFilePath:'late-A'});
 await tick();
 assert.equal(page.data.items[0].cover,'');
 assert.equal(page.data.error,'');
 await page.load();
 assert.equal(page.data.items.length,0);
 assert.deepEqual(env.navigation,['/pages/home/index']);
});

function personTabs(handler, listPeople) {
 let picker;
 const env = environment(options => {
  const url = new URL(options.url);
  const path = url.pathname.slice('/api'.length);
  if (path === '/auth/me') return response(account('A'));
  if (path === '/dresses/categories') return response([]);
  if (path.startsWith('/catalogs/')) return response({items:[],page:1,pageSize:2,total:0});
  if (path === '/people') {
   const page = Number(url.searchParams.get('page'));
   if (listPeople) return response(listPeople(page));
   return response({page, pageSize:20, total:21, items:Array.from({length: page === 1 ? 20 : 1}, (_, i) => tabWorkspace(String((page-1)*20+i+1)).currentPerson)});
  }
  const id = url.searchParams.get('personId') ?? path.split('/')[2];
  const value = handler?.(path, id);
  if (value) return value;
  if (path === '/workspace') return response({...tabWorkspace(id),recentGroups:[{groupId:'group-'+id,status:'SUCCEEDED',coverFileId:null}]});
  if (path.endsWith('/outfits')) return response({items:[{id:'outfit-'+id, items:[]}],total:1,page:1,pageSize:4});
  if (path.endsWith('/dresses')) return response({items:[{id:'dress-'+id, images:[]}],total:1,page:1,pageSize:20});
  if (path.endsWith('/profile')) return response({gender:id==='1'?'FEMALE':'MALE'});
  if (path.endsWith('/recommendation')) return response({channels:[],version:'0'});
  throw Error(path);
 }, {Component(definition) { picker = definition; }});
 seed(env);
 const toasts = [];
 env.wx.showToast = ({title}) => toasts.push(title);
 const make = name => {
  env.load('pages/'+name+'/index');
  const page=env.page;
  page.setData=values=>Object.assign(page.data,values);
  return page;
 };
 env.load('components/person-selector/index');
 const events = [];
 const selector = { ...picker.methods, data:{...picker.data}, setData(values){ Object.assign(this.data,values); },
  triggerEvent(name,detail){ events.push({name,detail}); } };
 const choose = id => selector.choose({currentTarget:{dataset:{id}}});
 return {env, make, selector, choose, toasts, events, current:env.load('lib/current-person')};
}

test('cold launch uses the default from auth/me even if the session lacks a person', async () => {
 const {env, make}=personTabs();
 const session=authenticated();
 delete session.account.defaultPersonId;
 env.load('lib/session').saveSession(session);
 const page=make('home');
 await page.refresh();
 assert.equal(page.data.personScope,'A:1');
 assert.equal(page.data.recentGroups[0].groupId,'group-1');
});

test('selector distinguishes names across pages and recomputes notes and selection on refresh', async () => {
 const first = Array.from({length:20}, (_,index) => ({id:String(index+1), name:'人物'+index}));
 first[0].relationship = '伴侣';
 const last = {id:'9007199254740993', name:first[0].name};
 const {env,selector} = personTabs(undefined, page => ({page,pageSize:20,total:21,items:page===1?first:[last]}));
 selector.data.person = first[0];
 await selector.showPicker();
 assert.equal(selector.data.choices[0].note,'伴侣');
 assert.equal(selector.data.choices[0].selected,true);
 assert.equal(selector.data.choices[1].note,'');
 assert.equal(env.calls.length,1);
 await selector.more();
 assert.equal(selector.data.choices[0].note,'伴侣 · #1');
 assert.equal(selector.data.choices[20].note,'#9007199254740993');
 assert.equal(selector.data.choices[20].selected,false);
 await selector.refresh();
 assert.equal(selector.data.choices.length,20);
 assert.equal(selector.data.choices[0].note,'伴侣');
 assert.deepEqual(env.calls.map(call=>new URL(call.url).searchParams.get('page')),['1','2','1']);
});

test('selector checks names against the current person outside the loaded page and same-page peers', async () => {
 const items = [{id:'2',name:'小林'}, {id:'3',name:'小王'}, {id:'4',name:'小王'}];
 const {selector} = personTabs(undefined, page => ({page,pageSize:20,total:3,items}));
 selector.data.person = {id:'1',name:'小林'};
 await selector.showPicker();
 assert.deepEqual(Array.from(selector.data.choices,item=>item.note),['#2','#3','#4']);
 assert.ok(selector.data.choices.every(item=>!item.selected));
});

test('selector pages, last tap wins, and a failed switch preserves the account and person', async () => {
 let finish;
 const {env,selector,choose,current,events} = personTabs((path,id)=>{
  if (id==='2') return new Promise(resolve=>{finish=resolve;});
  if (id==='4') throw Error('offline');
 });
 await selector.showPicker();
 assert.equal(selector.data.choices.length,20);
 await selector.more();
 assert.equal(selector.data.choices.length,21);
 assert.deepEqual(env.calls.map(call=>new URL(call.url).searchParams.get('page')),['1','2']);
 const slow = choose('2');
 assert.equal(current.currentPersonId(),'1');
 await choose('3');
 finish(response(tabWorkspace('2')));
 await slow;
 assert.equal(current.currentPersonId(),'3');
 assert.deepEqual(events.filter(event=>event.name==='change').map(event=>event.detail.currentPerson.id),['3']);
 await selector.showPicker();
 await choose('4');
 assert.ok(selector.data.selectionError);
 assert.equal(current.currentPersonPath('/profile'),'/people/3/profile');
 assert.equal(env.load('lib/session').session().token,'old');
});

test('canceling a pending person change keeps the current person and ignores its late response', async () => {
 let finish;
 const {selector,choose,current,events}=personTabs((path,id)=>{
  if (path==='/workspace' && id==='2') return new Promise(resolve=>{ finish=resolve; });
 });
 await selector.showPicker();
 const pending=choose('2');
 await new Promise(resolve=>setImmediate(resolve));
 selector.close();
 finish(response(tabWorkspace('2')));
 await pending;
 assert.equal(selector.data.open,false);
 assert.equal(current.currentPersonId(),'1');
 assert.deepEqual(events.map(event=>[event.name,event.detail.active]),[['switching',true],['switching',false]]);
});

test('selection is isolated by account and an archived person falls back to the server default', async () => {
 const {env,make,selector,choose,current,toasts}=personTabs((path,id)=>{
  if(path==='/workspace' && id==='9')return {statusCode:404,data:{code:'NOT_FOUND',message:'无此人物'}};
 });
 await selector.showPicker();
 await choose('9007199254740993');
 assert.equal(current.currentPersonScope(),'A:9007199254740993');
 env.load('lib/session').saveSession(authenticated('B'));
 assert.equal(current.currentPersonScope(),'B:1');
 env.load('lib/session').saveSession(authenticated('A'));
 assert.equal(current.currentPersonScope(),'A:9007199254740993');
 env.load('lib/storage').writeStored('current-person','9');
 const me=make('me');
 await me.load();
 assert.equal(current.currentPersonScope(),'A:1');
 assert.equal(me.data.person.id,'1');
 assert.equal(toasts.length,1);
 const paths=env.calls.map(call=>call.url.split('/api').at(-1));
 assert.deepEqual(paths.filter(path=>path.startsWith('/workspace')).slice(-2),['/workspace?personId=9','/workspace']);
 assert.deepEqual(paths.filter(path=>path.endsWith('/recommendation')),['/people/1/recommendation']);
});

test('a late wardrobe response cannot replace the selected person or merge their clothes', async () => {
 let finish;
 const {make,selector,choose,events}=personTabs(path=>{
  if (path==='/people/1/dresses') return new Promise(resolve=>{finish=resolve;});
 });
 const wardrobe=make('wardrobe');
 const pending=wardrobe.load();
 await new Promise(resolve=>setImmediate(resolve));
 await selector.showPicker();
 await choose('2');
 const change=events.find(event=>event.name==='change');
 await wardrobe.changePerson(change);
 assert.equal(wardrobe.data.items[0].id,'dress-2');
 finish(response({items:[{id:'dress-1',images:[]}],page:1,pageSize:20,total:1}));
 await pending;
 assert.equal(wardrobe.data.items.length,1);
 assert.equal(wardrobe.data.items[0].id,'dress-2');
 assert.equal(wardrobe.data.personScope,'A:2');
});

test('home, wardrobe, me and the new design default all follow the verified person', async () => {
 const {env,make,selector,choose}=personTabs();
 const home=make('home');
 await home.refresh();
 assert.equal(home.data.recentGroups[0].groupId,'group-1');
 await selector.showPicker();
 await choose('2');
 const refreshing=home.refresh();
 assert.equal(home.data.recentGroups.length,0);
 assert.equal(home.data.drafts.length,0);
 await refreshing;
 assert.equal(home.data.recentGroups[0].groupId,'group-2');
 home.openCreate();
 home.chooseCreate({currentTarget:{dataset:{id:'free'}}});
 assert.equal(env.navigation.at(-1),'/pages/design-create/index?mode=OVERALL&personId=2');
 const wardrobe=make('wardrobe');
 await wardrobe.load();
 assert.equal(wardrobe.data.items[0].id,'dress-2');
 const me=make('me');
 await me.load();
 assert.equal(me.data.account.id,'A');
 assert.equal(me.data.person.id,'2');
 const design=make('design');
 design.data.mode='OVERALL';
 await design.refreshPerson();
 assert.equal(design.data.overallExampleGender,'MALE');
 design.create({currentTarget:{dataset:{}}});
 assert.ok(env.navigation.at(-1).endsWith('&personId=2'));
});

test('a late studio preview after switching person never submits the old outfit', async () => {
 let finish;
 const env = environment(options => {
  if (options.url.endsWith('/people/1/profile')) return response({id:'1',version:'3'});
  assert.ok(options.url.endsWith('/designs/preview'));
  return new Promise(resolve=>{finish=resolve;});
 });
 seed(env);
 env.load('pages/outfit-detail/index');
 const page = env.page;
 page.setData = d=>Object.assign(page.data,d);
 page.account='A';
 page.visible=true;
 Object.assign(page.data,{outfitId:'o1',name:'搭配',outfit:{id:'o1',revision:'2',name:'搭配',note:null,pinned:false,items:[],groups:[],scenes:[]}});
 const preview = page.generate({currentTarget:{dataset:{kind:'OUTFIT_EVALUATION'}}});
 await new Promise(resolve=>setImmediate(resolve));
 env.load('lib/storage').writeStored('current-person','2','A');
 finish(response({participants:[]}));
 await preview;
 assert.equal(env.calls.length,2);
});

test('switching person discards late dress details and blocks writes from the old editor', async () => {
 let finish;
 const env = environment(o=>{
  if (o.url.endsWith('/auth/me')) return response(account('A'));
  if (o.url.endsWith('/dresses/categories')) return response([]);
  if (o.url.endsWith('/people/1/dresses/10')) return new Promise(resolve=>{finish=resolve;});
  throw new Error('unexpected request');
 });
 seed(env);
 env.load('pages/dress-edit/index');
 const page = env.page;
 page.setData = d=>Object.assign(page.data,d);
 page.data.dressId = '10';
 const pending = page.load();
 await new Promise(resolve=>setImmediate(resolve));
 env.load('lib/storage').writeStored('current-person','2','A');
 finish(response({id:'10',version:'2',personId:'1',images:[],name:'别人的上衣',seasons:[]}));
 await pending;
 assert.equal(page.data.dress,null);
 assert.equal(page.data.name,'');
 assert.equal(env.navigation[0],'/pages/wardrobe/index');
 await page.add();
 await page.save();
 assert.ok(env.calls.every(call=>call.method==='GET'));
});

test('deletion checks the current dress version, cancellation never deletes and retry uses recognition id', async () => {
 let confirmed = false;
 const env = environment(o=>response(o.method==='DELETE'?null:{id:'91',status:'PENDING'}));
 seed(env);
 env.wx.showModal=o=>o.success({confirm:confirmed});
 env.wx.navigateBack=()=>env.navigation.push('back');
 env.load('pages/dress-edit/index');
 const page = env.page;
 page.setData = d=>Object.assign(page.data,d);
 page.setData({dressId:'10',dress:{id:'10',version:'9007199254740995',personId:'1',recognition:{id:'90',status:'UNKNOWN'}}});
 await page.remove();
 await page.retry();
 assert.equal(env.calls.length,0);
 confirmed = true;
 await page.retry();
 assert.ok(env.calls[0].url.endsWith('/people/1/dresses/10/recognition-retry'));
 assert.deepEqual(structuredClone(env.calls[0].data),{recognitionId:'90',confirmUnknown:true});
 await page.remove();
 assert.ok(env.calls[1].url.endsWith('/people/1/dresses/10?version=9007199254740995'));
 assert.equal(env.calls[1].method,'DELETE');
 assert.equal(env.navigation[0],'back');
});

test('same-name outfit groups use the selected person and reject a stale group edit',async()=>{
 const created=[];
 const env=environment(o=>{
  if(o.url.endsWith('/auth/me')) return response(account('A'));
  const path=new URL(o.url).pathname;
  if(o.method==='POST'){created.push([path,o.data.name]);return response({id:'80'});}
  return response({items:[{id:'80',name:'旅行',version:'1'}],total:1,page:1,pageSize:20});
 });
 seed(env);
 env.wx.showToast=()=>{};
 env.load('pages/outfits/index');
 function listPage(){
  const page={...env.page,data:structuredClone(env.page.data)};
  page.setData=d=>Object.assign(page.data,d);
  return page;
 }
 const first=listPage();
 await first.groups(true);
 first.data.groupName='旅行';
 await first.saveGroup();
 first.editGroup({currentTarget:{dataset:{id:'80'}}});
 env.load('lib/storage').writeStored('current-person','2','A');
 await first.saveGroup();
 assert.equal(created.length,1);
 const second=listPage();
 await second.groups(true);
 second.data.groupName='旅行';
 await second.saveGroup();
 assert.deepEqual(created,[['/api/people/1/outfit-groups','旅行'],['/api/people/2/outfit-groups','旅行']]);
});

for (const manual of [false, true]) {
 test((manual ? 'manual image feature save' : 'recognition refresh') + ' cannot rebase a dress draft on another device’s version', async () => {
  const image = {id:'31',fileId:'71',version:'7',recognitionId:'86'};
  const original = {id:'5',personId:'1',version:'0',name:'白衬衫',categoryId:'1',color:null,notes:null,
   seasons:[],images:[image],recognition:{id:'86',status:'PENDING'}};
  const remote = {...original,version:'1',name:'浅色短袖',images:[
   {...image,version:'8',effectiveFeatures:{description:'纯棉'}},{id:'32',fileId:'72',version:'1'}
  ],recognition:{id:'86',status:'SUCCEEDED'}};
  let discard = false;
  const env=environment(o=>{
   if (o.url.endsWith('/auth/me')) return response(account('A'));
   if (o.url.endsWith('/dresses/categories')) return response([{id:'1',name:'上衣'}]);
   if (o.url.endsWith('/access')) return response({url:'local-image'});
   if (o.url.endsWith('/people/1/dresses/5/images/31')) {
    assert.equal(o.data.version,'7');
    assert.equal(o.data.manualFeatures.description,'纯棉');
   } else assert.ok(o.url.endsWith('/people/1/dresses/5') && o.method==='GET');
   return response(remote);
  });
  seed(env);
  env.wx.showModal=o=>o.success({confirm:discard});
  env.wx.showToast=()=>{};
  env.load('pages/dress-edit/index');
  const page=env.page;
  page.setData=d=>Object.assign(page.data,d);
  page.showDress(original,{'71':'first'});
  page.setData({notes:'周一要穿'});
  if (manual) {
   page.openRecognition(image,'first',1);
   page.setData({recognitionEditing:true,featureKey:'description',featureValue:'纯棉'});
   await page.saveFeature({currentTarget:{dataset:{}}});
  } else await page.refreshRecognition();
  assert.equal(page.data.dress.version,'0');
  assert.equal(page.data.dress.name,'白衬衫');
  assert.equal(page.data.images.length,1);
  assert.equal(page.data.notes,'周一要穿');
  assert.match(page.data.versionWarning,/已更新/);
  if (manual) assert.match(page.data.versionWarning,/修订已保存/);
  await page.save();
  await page.remove();
  await page.reloadEditor();
  assert.equal(page.data.notes,'周一要穿');
  assert.equal(env.calls.length,1);
  discard=true;
  await page.reloadEditor();
  assert.equal(page.data.versionWarning,'');
  assert.equal(page.data.dress.version,'1');
  assert.equal(page.data.name,'浅色短袖');
  assert.equal(page.data.images.length,2);
  assert.equal(page.data.notes,'');
 });
}

test('home keeps saved designs off the main page and offers them only inside the create menu', async () => {
 const home=fs.readFileSync(path.join(source,'pages/home/index.wxml'),'utf8');
 assert.doesNotMatch(home,/继续上次的设计|home-drafts|draft-entry/);
 assert.match(home,/<template is="create-menu"[^>]*drafts:drafts/);
 const menu=fs.readFileSync(path.join(source,'features/create-menu.wxml'),'utf8');
 assert.match(menu,/<picker[^>]*drafts.length[^>]*bindchange="chooseDraft"/);
 const {env,page}=homeEnvironment();
 const drafts=env.load('features/studio-drafts');
 const {initial}=env.load('features/studio');
 const first=drafts.createDraft('A','1',{...initial('OUTFIT'),requirements:'通勤'});
 const pick=()=>page.chooseDraft({detail:{value:'0'}});
 await page.refresh();
 page.openCreate();
 pick();
 assert.equal(page.data.createOpen,false);
 assert.equal(env.navigation.at(-1),'/pages/design-create/index?mode=OUTFIT&personId=1&draftId='+first.draftId);
 drafts.createDraft('A','1',initial('HAIRSTYLE'));
 await page.refresh();
 page.openCreate();
 page.chooseDraft({detail:{value:'1'}});
 assert.equal(env.navigation[1],env.navigation[0]);
 page.openCreate();
 page.closeCreate();
 pick();
 page.openCreate();
 env.load('lib/storage').rememberPersonId('A','2');
 pick();
 assert.equal(env.navigation.length,2);
 assert.equal(drafts.listDrafts('A','1').length,2);
});

test('first studio entry needs neither an outfit nor a previous work and scopes saved drafts', async () => {
 const {env,page}=homeEnvironment();
 const drafts=env.load('features/studio-drafts');
 const {initial}=env.load('features/studio');
 drafts.createDraft('A','2',initial('HAIRSTYLE'));
 drafts.createDraft('B','1',initial('OUTFIT'));
 await page.refresh();
 assert.equal(page.data.active,null);
 assert.equal(page.data.recentGroups.length,0);
 assert.equal(page.data.drafts.length,0);
 page.openCreate();
 page.chooseCreate({currentTarget:{dataset:{id:'free'}}});
 assert.equal(env.navigation.at(-1),'/pages/design-create/index?mode=OVERALL&personId=1');
 const first=drafts.createDraft('A','1',{...initial('OUTFIT'),requirements:'通勤'});
 await page.refresh();
 assert.equal(page.data.drafts.length,1);
 assert.equal(page.data.drafts[0].url,'/pages/design-create/index?mode=OUTFIT&personId=1&draftId='+first.draftId);
 const second=drafts.createDraft('A','1',{...initial('OUTFIT'),requirements:'约会'});
 await page.refresh();
 assert.deepEqual(Array.from(page.data.drafts, d => d.draftId), [second.draftId, first.draftId]);
 assert.match(page.data.drafts[0].title,/约会/);
 drafts.updateDraft(first,{...first.form,style:'休闲'});
 await page.refresh();
 assert.deepEqual(Array.from(page.data.drafts, d => d.draftId), [first.draftId,second.draftId]);
});

test('the home page opens a group by string id and picks up the completed shot without reloading catalogues', async () => {
 const groupId = '900719925474099321';
 let finished = false;
 const {env,page}=homeEnvironment({workspace:()=>({
   activeGroup: finished ? null : {groupId, status:'RUNNING',participantNames:['另一位人物']},
   recentGroups: finished ? [{groupId, status:'SUCCEEDED',coverFileId:'output'}] : []
 })});
 await page.refresh();
 assert.equal(page.data.active.names,'另一位人物');
 assert.equal(page.data.statusLabel.RUNNING,'正在生成');
 page.task();
 assert.equal(env.navigation.at(-1),'/pages/design-detail/index?id='+groupId);
 page.visible=true;
 finished=true;
 await page.poll('A',page.pollVersion);
 await tick();
 assert.equal(page.data.active,null);
 assert.equal(page.data.recentGroups[0].groupId,groupId);
 assert.ok(page.data.recentGroups[0].cover);
 assert.equal(env.calls.filter(c=>c.url.includes('/outfits?')).length,0);
 assert.equal(env.calls.filter(c=>c.url.includes('/catalogs/')).length,3);
});

for (const tab of ['home', 'design']) {
 test(tab + ' opens group and shared-reference creation only for the verified current person', () => {
  const env = environment();
  seed(env);
  env.load('pages/' + tab + '/index');
  const page = env.page;
  Object.assign(page.data, {person:{id:'1'}, personScope:'A:1'});
  page.setData=values=>Object.assign(page.data,values);
  const tap = id => {
   const event = {currentTarget:{dataset:{id}}};
   page.openCreate();
   page.chooseCreate(event);
   assert.equal(page.data.createOpen,false);
  };
  tap('group');
  tap('reference');
  assert.deepEqual(env.navigation, [
   '/pages/design-create/index?mode=OVERALL&personId=1&group=1',
   '/pages/design-create/index?mode=OVERALL&personId=1&origin=REFERENCE'
  ]);
  page.data.switching = true;
  tap('group');
  page.data.switching = false;
  env.load('lib/storage').rememberPersonId('A','2');
  tap('reference');
  assert.equal(env.navigation.length,2);
  assert.equal(env.calls.length,0);
 });
}

test('one four-person record is returned once for each participant and the whole account',async()=>{
 const participants=['小雨','小雨','林舟','小星'].map((name,index)=>({name,personId:String(index+1),roleKey:'p'+(index+1)}));
 const {env,page,reads}=recordsEnvironment([groupRecord('81',{participants})]);
 await page.load();
 assert.equal(page.data.items[0].typeText,'4 人合影');
 assert.equal(page.data.items[0].titleText,'小雨、小雨、林舟、小星');
 for(const {personId} of participants) {
  env.load('lib/storage').rememberPersonId('A',personId);
  if(!page.data.currentOnly) await page.togglePerson();
  else await page.load();
  assert.equal(reads.at(-1).personId, personId);
  assert.equal(page.data.total,1);
  assert.deepEqual(Array.from(page.data.items,row=>row.id),['81']);
 }
 await page.togglePerson();
 assert.equal(reads.at(-1).personId,undefined);
 assert.equal(page.data.total,1);
});

test('featured templates use a bounded home query and one-shot navigation scoped to the current person', async () => {
 const {env,page} = homeEnvironment();
 const send = env.wx.request;
 const routes = [];
 env.wx.switchTab = options => routes.push(options.url);
 env.wx.request = options => {
  if (options.url.includes('/catalogs/TEMPLATE?')) {
   assert.ok(options.url.endsWith('/catalogs/TEMPLATE?page=1&pageSize=3&personId=1&scope=recommended'));
   options.success(response({items:[{kind:'TEMPLATE',key:'coast',name:'海边',availability:'AVAILABLE',
    image:{url:'/api/catalogs/TEMPLATE/assets/v1/coast.png'}}],page:1,pageSize:3,total:19}));
  } else if (options.url.endsWith('/access?variant=THUMBNAIL')) {
   options.success(response({url:'https://images.example/coast.png'}));
  } else send(options);
 };
 await page.refresh();
 assert.equal(page.data.templates[0].cover,'local-home-1');
 const {takeCatalogEntry} = env.load('features/catalog');
 const tap = (id, key) => page.catalog({currentTarget:{dataset:{id,key}}});
 tap('TEMPLATE','coast');
 assert.deepEqual(routes,['/pages/design/index']);
 assert.equal(takeCatalogEntry().key,'coast');
 assert.equal(takeCatalogEntry(),undefined);
 tap('HAIR');
 assert.equal(takeCatalogEntry().kind,'HAIR');
 tap('OUTFIT');
 env.load('lib/session').saveSession(authenticated('B'));
 assert.equal(takeCatalogEntry(),undefined);
});

test('the template library stays reachable without covers and returns to the strip after a retry', async () => {
 let offline=true;
 const {env,page}=homeEnvironment({failImage:()=>offline});
 const send=env.wx.request;
 const items=['one','two'].map(key=>({
  kind:'TEMPLATE',key,name:key,availability:'AVAILABLE',image:{url:'/api/catalogs/TEMPLATE/assets/v1/'+key+'.png'}
 }));
 env.wx.request=options=>{
  if(options.url.includes('/catalogs/TEMPLATE?')) return options.success(response({items,total:2,page:1,pageSize:3}));
  if(options.url.endsWith('/access?variant=THUMBNAIL')) return options.success(response({url:'https://images.example/photo'}));
  send(options);
 };
 await page.refresh();
 assert.equal(page.data.templates.length,0);
 assert.ok(page.data.templateWarning);
 env.wx.switchTab=options=>assert.equal(options.url,'/pages/design/index');
 page.catalog({currentTarget:{dataset:{id:'TEMPLATE'}}});
 const entry=env.load('features/catalog').takeCatalogEntry();
 assert.equal(entry.kind,'TEMPLATE');
 assert.equal(entry.key,undefined);
 offline=false;
 await page.refresh();
 assert.equal(page.data.templateWarning,'');
 const [first,last]=page.data.templates;
 const fail=({key,cover})=>page.catalogImageError({currentTarget:{dataset:{id:'TEMPLATE',key,cover}}});
 fail(first);
 assert.equal(page.data.templates.length,2);
 assert.ok(page.data.templates[1].cover);
 fail(last);
 assert.equal(page.data.templates.length,0);
 assert.ok(page.data.templateWarning);
 await page.refresh();
 assert.equal(page.data.templates.length,2);
 assert.equal(page.data.templateWarning,'');
});

test('home menu dismissals and late taps never create drafts or open the old person’s studio', async () => {
 const {env,page}=homeEnvironment({workspace:()=>({activeGroup:{groupId:'active',status:'PLANNING'}})});
 const drafts=env.load('features/studio-drafts');
 const initial=env.load('features/studio').initial;
 const draft=drafts.createDraft('A','1',initial('OVERALL'));
 await page.refresh();
 assert.equal(page.data.active.groupId,'active');
 assert.equal(page.data.drafts[0].draftId,draft.draftId);
 const count=env.calls.length;
 const tap=()=>page.chooseCreate({currentTarget:{dataset:{id:'reference'}}});
 for (const dismiss of [()=>page.closeCreate(),()=>page.createVisibility({detail:{visible:false}}),()=>page.onHide()]) {
  page.openCreate();
  assert.equal(page.data.createOpen,true);
  dismiss();
  assert.equal(page.data.createOpen,false);
  tap();
 }
 page.openCreate();
 env.load('lib/storage').rememberPersonId('A','2');
 tap();
 assert.equal(page.data.createOpen,false);
 assert.equal(env.calls.length,count);
 assert.equal(env.navigation.length,0);
 assert.equal(drafts.listDrafts('A','1').length,1);
 assert.equal(drafts.listDrafts('A','2').length,0);
});

test('home bounds visible groups before requesting covers on refresh and poll', async () => {
 const recentGroups=[1,2,3,4,5,6].map(homeWork);
 const {page,downloads}=homeEnvironment({recentGroups});
 await page.refresh();
 assert.deepEqual(Array.from(page.data.recentGroups,row=>row.groupId),['1','2','3']);
 assert.equal(downloads.length,3);
 const previous=page.data.recentGroups;
 page.visible=true;
 recentGroups[3]=homeWork(7);
 await page.poll('A',page.pollVersion);
 assert.equal(page.data.recentGroups,previous);
 recentGroups.unshift(homeWork(8));
 await page.poll('A',page.pollVersion);
 await tick();
 assert.deepEqual(Array.from(page.data.recentGroups,row=>row.groupId),['8','1','2']);
 assert.equal(downloads.length,4);
});

test('home isolates failed catalogues, interleaves two bounded sources and retries only invalid covers', async () => {
 const {env,page,downloads}=homeEnvironment({recentGroups:[homeWork(1)]});
 const send=env.wx.request;
 const requests=[];
 let offline=true;
 env.wx.request=options=>{
  const url=new URL(options.url);
  if (url.pathname.endsWith('/access') && url.searchParams.has('variant')) {
   return options.success(response({url:'https://images.example'+url.pathname}));
  }
  if (!url.pathname.startsWith('/api/catalogs/')) return send(options);
  const kind=url.pathname.split('/').at(-1);
  requests.push(kind+url.search);
  if (offline && kind==='HAIR') return options.fail({});
  const root={HAIR:'hairstyles',OUTFIT:'outfit-inspirations',TEMPLATE:'catalogs/TEMPLATE'}[kind];
  const items=['a','b'].map((key,index)=>({
   key,kind,name:kind+key,participants:[index+1],availability:'AVAILABLE',image:{url:'/api/'+root+'/assets/v1/'+key+'.png'}
  }));
  options.success(response({items,page:1,pageSize:Number(url.searchParams.get('pageSize')),total:10}));
 };
 await page.refresh();
 assert.deepEqual(requests.sort(),['HAIR?page=1&pageSize=2','OUTFIT?page=1&pageSize=2','TEMPLATE?page=1&pageSize=3'].map(url=>url+'&personId=1&scope=recommended'));
 assert.equal(page.data.error,'');
 assert.ok(page.data.inspirationWarning);
 assert.equal(page.data.templateWarning,'');
 assert.equal(page.data.templates[1].peopleLabel,'双人写真');
 assert.ok(page.data.recentGroups[0].cover);
 assert.deepEqual(Array.from(page.data.inspirations,row=>row.kind),['OUTFIT','OUTFIT']);
 page.openCreate();
 assert.equal(page.data.createOpen,true);
 page.closeCreate();
 offline=false;
 await page.refresh();
 assert.deepEqual(Array.from(page.data.inspirations,row=>row.kind),['HAIR','OUTFIT','HAIR','OUTFIT']);
 assert.equal(new Set(page.data.inspirations.map(row=>row.uid)).size,4);
 assert.equal(page.data.inspirationWarning,'');
 const {cover,key,kind}=page.data.inspirations[0];
 const event={currentTarget:{dataset:{cover,key,id:kind}}};
 const count=downloads.length;
 page.catalogImageError(event);
 assert.equal(page.data.inspirations[0].cover,'');
 assert.ok(page.data.inspirations[1].cover);
 assert.ok(page.data.inspirationWarning);
 await page.refresh();
 assert.equal(downloads.length,count+1);
 const replacement=page.data.inspirations[0].cover;
 assert.ok(replacement);
 assert.notEqual(replacement,cover);
 page.catalogImageError(event);
 assert.equal(page.data.inspirations[0].cover,replacement);
 assert.equal(page.data.inspirationWarning,'');
});

test('a late home cover cannot replace the newly selected person’s works', async () => {
 const {env,page}=homeEnvironment({recentGroups:[homeWork(1)]});
 let finish;
 env.wx.downloadFile=options=>{finish=()=>options.success({statusCode:200,tempFilePath:'first-person'})};
 const loading=page.refresh();
 await new Promise(resolve=>setImmediate(resolve));
 assert.ok(finish);
 env.load('lib/storage').rememberPersonId('A','2');
 await page.changePerson({detail:{...tabWorkspace('2'),recentGroups:[{groupId:'2',coverFileId:null}]}});
 finish();
 await loading;
 await tick();
 assert.equal(page.data.personScope,'A:2');
 assert.deepEqual(Array.from(page.data.recentGroups,row=>row.groupId),['2']);
 assert.equal(page.data.recentGroups[0].cover,'');
});

test('home reserves the initial feature area through a slow template response, even if recent works are empty', async () => {
 const {env,page}=homeEnvironment();
 const send=env.wx.request;
 let fail;
 env.wx.request=options=>{
  if (options.url.includes('/catalogs/TEMPLATE?')) fail=()=>options.fail({});
  else send(options);
 };
 const loading=page.refresh();
 await new Promise(resolve=>setImmediate(resolve));
 assert.ok(fail);
 assert.equal(page.data.busy,true);
 assert.equal(page.data.loaded,false);
 fail();
 await loading;
 assert.equal(page.data.loaded,true);
 assert.ok(page.data.templateWarning);
 assert.equal(page.data.error,'');
 env.load('lib/storage').rememberPersonId('A','2');
 const change=page.changePerson({detail:tabWorkspace('2')});
 await new Promise(resolve=>setImmediate(resolve));
 assert.equal(page.data.loaded,false);
 assert.equal(page.data.templateWarning,'');
 fail();
 await change;
 assert.equal(page.data.loaded,true);
});

test('wardrobe publishes names and usable cards before the first cover, then patches only the ready cover', async () => {
 const {env,page}=wardrobeEnvironment({dresses:[wardrobeDress(1),wardrobeDress(2)]});
 const downloads=[];
 env.wx.downloadFile=options=>downloads.push(options);
 const loading=page.load();
 await tick();
 assert.deepEqual(Array.from(page.data.items,row=>row.name),['衣物 1','衣物 2']);
 const rows=page.data.items;
 downloads[1].success({statusCode:200,tempFilePath:'second'});
 await tick();
 assert.equal(page.data.items,rows);
 assert.equal(rows[1].cover,'second');
 assert.equal(rows[0].coverLoading,true);
 assert.equal(page.data.busy,false);
 downloads[0].fail({});
 await loading;
 await tick();
 assert.equal(rows[0].coverLoading,false);
 assert.ok(page.data.imageWarning);
});

test('home shows recent cards independently and keeps completed covers on a failed refresh', async () => {
 let offline=false;
 const {env,page}=homeEnvironment({workspace:()=>{
  if(offline) throw Error('offline');
  return {recentGroups:[homeWork(1),homeWork(2)]};
 }});
 const downloads=[];
 env.wx.downloadFile=options=>downloads.push(options);
 const loading=page.refresh();
 await tick();
 assert.equal(page.data.recentGroups.length,2);
 downloads[1].success({statusCode:200,tempFilePath:'second'});
 await tick();
 assert.equal(page.data.recentGroups[1].cover,'second');
 downloads[0].fail({});
 await loading;
 offline=true;
 await page.refresh();
 assert.ok(page.data.error);
 assert.equal(page.data.recentGroups[1].cover,'second');
});

test('records settle each thumbnail independently and ignore late completions after filter changes', async () => {
 const {page,downloads}=recordsEnvironment(['a','b'].map(id=>groupRecord(id,{shots:[{shotId:id,status:'SUCCEEDED',outputFileId:id}]})));
 await page.load();
 await tick();
 downloads[1].success({statusCode:200,tempFilePath:'record-b'});
 await tick();
 assert.equal(page.data.items[1].cover,'record-b');
 assert.equal(page.data.items[0].coverLoading,true);
 await page.filter({currentTarget:{dataset:{id:'OUTFIT_TRY_ON'}}});
 downloads[0].success({statusCode:200,tempFilePath:'late'});
 await tick();
 assert.equal(page.data.items.length,0);
});

test('a late wardrobe cover cannot replace a card at the same position in another category', async () => {
 const dresses=[{...wardrobeDress(1),categoryId:'a'},{...wardrobeDress(2),categoryId:'b'}];
 const {env,page}=wardrobeEnvironment({dresses});
 const downloads=[];
 env.wx.downloadFile=options=>downloads.push(options);
 await page.load();
 await tick();
 await page.chooseCategory({currentTarget:{dataset:{id:'b'}}});
 await tick();
 assert.equal(page.data.items.length,1);
 assert.equal(downloads.length,2);
 downloads[1].success({statusCode:200,tempFilePath:'new'});
 downloads[0].success({statusCode:200,tempFilePath:'old'});
 await tick();
 assert.equal(page.data.items[0].id,'2');
 assert.equal(page.data.items[0].cover,'new');
});

test('home shows template names before covers, keeps a pending neighbor after an error and hides signatures', async () => {
 const {env,page}=homeEnvironment();
 const send=env.wx.request;
 const items=['a','b'].map(key=>({
  kind:'TEMPLATE',key,name:key,availability:'AVAILABLE',image:{url:'/api/catalogs/TEMPLATE/assets/v1/'+key+'.png'}
 }));
 env.wx.request=options=>{
  if(options.url.includes('/catalogs/TEMPLATE?')) return options.success(response({items,total:2,page:1,pageSize:3}));
  if(options.url.endsWith('/access?variant=THUMBNAIL')) return options.success(response({url:'https://files.test/'+options.url.split('/').at(-2)}));
  send(options);
 };
 const downloads=[];
 env.wx.downloadFile=options=>downloads.push(options);
 const loading=page.refresh();
 await tick();
 assert.equal(page.data.loaded,true);
 assert.equal(page.data.busy,false);
 assert.deepEqual(Array.from(page.data.templates,item=>item.name),['a','b']);
 assert.ok(page.data.templates.every(item=>item.coverLoading && !item.cover && !('thumbnail' in item)));
 downloads[0].fail({});
 await tick();
 assert.ok(page.data.templateWarning);
 assert.equal(page.data.templates.length,2);
 assert.equal(page.data.templates[0].coverLoading,false);
 downloads[1].success({statusCode:200,tempFilePath:'ready'});
 await loading;
 await tick();
 assert.equal(page.data.templates[1].cover,'ready');
 assert.ok(page.data.templateWarning);
});

test('wardrobe keeps existing cards and only signals bottom loading for pagination', async () => {
 const {env,page}=wardrobeEnvironment({dresses:Array.from({length:21},(_,i)=>wardrobeDress(i))});
 await page.load();
 await tick();
 const send=env.wx.request;
 let release;
 env.wx.request=options=>{
  if(options.url.includes('/dresses?')) release=()=>send(options);
  else send(options);
 };
 for(const append of [true,false]){
  const rows=page.data.items;
  const loading=append ? page.more() : page.load();
  await tick();
  assert.ok(page.data.busy);
  assert.equal(page.data.busyAction==='more',append);
  assert.equal(page.data.items,rows);
  assert.ok(page.data.listLoaded);
  release();
  await loading;
  await tick();
  assert.equal(page.data.busy,false);
  assert.equal(page.data.busyAction,'');
  assert.equal(page.data.items.length,append ? 21 : 20);
 }
});

test('home finishes pull-to-refresh and runs workspace polls independently from slow covers', async () => {
 const timers=new Map();
 let next=0,group=1,stopped=0;
 const runtime={setTimeout:fn=>{timers.set(++next,fn);return next;},clearTimeout:id=>timers.delete(id)};
 const {env,page}=homeEnvironment({runtime,workspace:()=>({
  activeGroup:{groupId:'task',status:'PLANNING'},recentGroups:[homeWork(group)]
 })});
 const downloads=[];
 env.wx.downloadFile=options=>downloads.push(options);
 env.wx.stopPullDownRefresh=()=>stopped++;
 page.visible=true;
 page.onPullDownRefresh();
 await tick();
 assert.equal(stopped,1);
 assert.equal(page.data.busy,false);
 assert.equal(timers.size,1);
 group=2;
 timers.get(page.timer)();
 await tick();
 assert.equal(timers.size,1);
 assert.equal(downloads.length,2);
 downloads[1].success({statusCode:200,tempFilePath:'new'});
 downloads[0].success({statusCode:200,tempFilePath:'late'});
 await tick();
 assert.equal(page.data.recentGroups[0].groupId,'2');
 assert.equal(page.data.recentGroups[0].cover,'new');
 page.onUnload();
});

test('outfits refresh reads folders and releases the spinner while a cover is in flight', async () => {
 const {env,page}=outfitsEnvironment({outfits:[savedOutfit('1')]});
 let download,stopped=false;
 env.wx.downloadFile=options=>{download=options;};
 env.wx.stopPullDownRefresh=()=>{stopped=true;};
 page.onPullDownRefresh();
 await tick();
 assert.equal(stopped,true);
 assert.ok(env.calls.some(call=>call.url.includes('/outfit-groups?')));
 assert.equal(page.data.items[0].coverLoading,true);
 download.success({statusCode:200,tempFilePath:'done'});
 await tick();
 assert.equal(page.data.items[0].cover,'done');
});

test('home silently falls back only for unpublished recommendations and keeps the same bounded thumbnail queries',async()=>{
 const {env,page}=homeEnvironment();
 const send=env.wx.request;
 const calls=[];
 env.wx.request=options=>{
  const url=new URL(options.url);
  if(!url.pathname.startsWith('/api/catalogs/'))return send(options);
  const kind=url.pathname.split('/').pop();
  const {scope,pageSize,personId}=Object.fromEntries(url.searchParams);
  calls.push([kind,scope,pageSize,personId]);
  if(scope && kind!=='OUTFIT')return options.success({statusCode:503,data:{code:'CATALOG_NOT_READY'}});
  return options.success(response({items:[],total:0,page:1,pageSize:Number(pageSize)}));
 };
 await page.refresh();
 assert.deepEqual(calls.filter(row=>!row[1]).sort(),[
  ['HAIR',undefined,'2',undefined],['TEMPLATE',undefined,'3',undefined]
 ]);
 assert.equal(page.data.templateWarning,'');
 assert.equal(page.data.inspirationWarning,'');
 assert.equal(page.data.error,'');
});

const welcomeChoice = {detail:{channels:['HIKING', 'NATURE']}};

async function registeredHome({flow='create', onRead, onSave, beforeLoad} = {}) {
 const reads=[],writes=[];
 const env=environment(options=>{
  if (options.url.endsWith('/auth/wechat/login')) {
   return response(flow==='login' || flow==='recover' ? authenticated() :
       {status:'UNBOUND',ticket:'ticket',expiresAt:'2099-01-01'});
  }
  if (options.url.endsWith('/auth/wechat/register') || options.url.endsWith('/auth/wechat/bind')) return response(authenticated());
  if (options.url.endsWith('/auth/me')) return response(account('A'));
  if (options.url.includes('/workspace?personId=')) return response(tabWorkspace(options.url.split('=').at(-1)));
  if (options.url.includes('/catalogs/')) return response({items:[],total:0});
  if (options.url.endsWith('/recommendation')) {
   if (options.method==='GET') {
    reads.push(options);
    return onRead?.(reads.length) ?? response({channels:[],version:'0'});
   }
   writes.push(options);
   return onSave?.(writes.length) ?? response({channels:welcomeChoice.detail.channels,version:'1'});
  }
  throw new Error('Unexpected request '+options.url);
 },{getCurrentPages:()=>[{route:flow==='scan'?'pages/scan/index':'pages/home/index'},{route:'pages/login/index'}]});
 env.wx.navigateBack=()=>env.navigation.push('back');
 env.wx.switchTab=o=>env.navigation.push(o.url);
 env.load('pages/login/index');
 const login=env.page;
 login.setData=v=>Object.assign(login.data,v);
 if (flow==='recover') {
  env.load('lib/session').saveSession({...authenticated(),expiresAt:'2020-01-01'});
 } else {
  await login.login();
  if (flow==='bind') {
   Object.assign(login.data,{username:'alice',password:'password'});
   await login.bind();
  } else if (flow!=='login') await login.create();
 }
 assert.equal(login.data.error,'');
 if(flow==='scan')return {env,reads,writes};
 beforeLoad?.(env);
 env.load('pages/home/index');
 const page=env.page;
 page.setData=v=>applyData(page.data,v);
 page.onLoad({});
 page.onShow();
 await tick();
 return {env,page,reads,writes};
}

test('registration welcome skips the preference lookup and honours dismissal after returning',async()=>{
 const {page,env,reads,writes}=await registeredHome();
 assert.equal(page.data.welcomeOpen,true);
 assert.deepEqual(env.navigation,['/pages/home/index']);
 page.skipWelcome();
 await page.refresh();
 page.onHide();
 page.onShow();
 await tick();
 assert.equal(page.data.welcomeOpen,false);
 assert.deepEqual([reads.length,writes.length],[0,0]);
 const scan=await registeredHome({flow:'scan'});
 assert.deepEqual(scan.env.navigation,['back']);
 assert.deepEqual([scan.reads.length,scan.writes.length],[0,0]);
});

test('returning users can choose preferences once after login, binding or session recovery',async()=>{
 for (const flow of ['login','bind','recover']) {
  const {env,page,reads,writes}=await registeredHome({flow});
  assert.equal(page.data.welcomeOpen,true,flow);
  assert.equal(reads.length,1);
  assert.ok(reads[0].url.endsWith('/people/1/recommendation'));
  if(flow==='login'){
   await page.confirmWelcome(welcomeChoice);
   assert.equal(writes.length,1);
   assert.equal(writes[0].data.version,'0');
   assert.deepEqual(Array.from(page.data.welcomeChannels,c=>c.code),welcomeChoice.detail.channels);
  }else page.skipWelcome();
  await page.refresh();
  page.onHide();
  page.onShow();
  await tick();
  assert.equal(page.data.welcomeOpen,false);
  assert.equal(reads.length,1);
  assert.equal(writes.length,flow==='login'?1:0);
  const again=await registeredHome({flow:'login',beforeLoad:next=>{
   for(const [k,v] of env.stored)next.stored.set(k,v);
  }});
  assert.equal(again.page.data.welcomeOpen,false);
  assert.equal(again.reads.length,0);
 }
});

test('welcome ignores configured, cleared and non-default profiles and does not repeat lookups',async()=>{
 for (const saved of [{version:'1',channels:['COAST']},{version:'2',channels:[]},{version:'0',channels:['STREET']}]) {
  const {page,reads,writes}=await registeredHome({flow:'login',onRead:()=>response(saved)});
  assert.equal(page.data.welcomeOpen,false);
  await page.refresh();
  page.onHide();
  page.onShow();
  await tick();
  assert.equal(page.data.welcomeOpen,false);
  assert.deepEqual([reads.length,writes.length],[1,0]);
 }
 const {page,reads,env}=await registeredHome({flow:'login',beforeLoad:env=>env.load('lib/storage').rememberPersonId('A','2')});
 assert.equal(page.data.welcomeOpen,false);
 env.load('lib/storage').rememberPersonId('A','1');
 await page.changePerson({detail:tabWorkspace('1')});
 assert.equal(page.data.welcomeOpen,false);
 assert.equal(reads.length,0);
});

test('dismissing welcome on one account does not suppress it for another account',async()=>{
 const {env,page}=await registeredHome({flow:'login'});
 page.skipWelcome();
 page.onHide();
 const request=env.wx.request;
 env.load('lib/session').saveSession(authenticated('B'));
 env.wx.request=options=>options.url.endsWith('/auth/me')?options.success(response(account('B'))):request(options);
 page.onShow();
 await tick();
 assert.equal(page.data.welcomeOpen,true);
 assert.equal(page.data.personScope,'B:1');
});

test('welcome lookup failure leaves home usable and retries on the next visit, not on refresh',async()=>{
 const {page,reads}=await registeredHome({flow:'recover',onRead:n=>{if(n===1)throw Error('offline');}});
 assert.equal(page.data.welcomeOpen,false);
 assert.equal(page.data.error,'');
 assert.equal(page.data.loaded,true);
 await page.refresh();
 assert.equal(reads.length,1);
 page.onHide();
 page.onShow();
 await tick();
 assert.equal(page.data.welcomeOpen,true);
 assert.equal(reads.length,2);
});

test('a late welcome lookup never interrupts another page, account, person or the creation menu',async()=>{
 for(const action of ['hide','owner','switch','create','unload']){
  let finish;
  const {env,page,reads,writes}=await registeredHome({flow:'login',onRead:()=>new Promise(resolve=>{finish=resolve;})});
  assert.equal(reads.length,1);
  assert.equal(page.data.busy,false);
  if(action==='hide')page.onHide();
  if(action==='owner')env.load('lib/session').saveSession(authenticated('B'));
  if(action==='switch'){
   env.load('lib/storage').rememberPersonId('A','2');
   await page.changePerson({detail:tabWorkspace('2')});
  }
  if(action==='create')page.openCreate();
  if(action==='unload')page.onUnload();
  finish(response({version:'0',channels:[]}));
  await tick();
  assert.equal(page.data.welcomeOpen,false,action);
  assert.equal(writes.length,0);
 }
});

test('registration welcome keeps the panel on error, retries once and opens the selected scene channel',async()=>{
 const {page,env,writes}=await registeredHome({onSave:n=>{if (n===1) throw new Error('offline');}});
 await page.confirmWelcome(welcomeChoice);
 assert.equal(page.data.welcomeOpen,true);
 assert.ok(page.data.welcomeError);
 assert.equal(page.data.welcomeSaving,false);
 await Promise.all([page.confirmWelcome(welcomeChoice),page.confirmWelcome(welcomeChoice)]);
 assert.equal(writes.length,2);
 assert.ok(writes.every(o=>o.url.endsWith('/people/1/recommendation') && o.method==='PUT' && o.data.version==='0'));
 assert.deepEqual(Array.from(writes[1].data.channels),['HIKING','NATURE']);
 assert.equal(page.data.welcomeOpen,false);
 assert.deepEqual(Array.from(page.data.welcomeChannels,c=>c.label),['户外徒步','自然四季']);
 page.openWelcomeChannel({currentTarget:{dataset:{id:'NATURE'}}});
 assert.equal(env.navigation.at(-1),'/pages/design/index');
 assert.equal(env.load('features/catalog').takeCatalogEntry().channel,'NATURE');
 page.onHide();
 assert.equal(page.data.welcomeChannels.length,0);
});

test('registration welcome never replaces an already edited preference version',async()=>{
 const {page,writes}=await registeredHome({onSave:()=>({statusCode:409,data:{code:'VERSION_CONFLICT',message:'conflict'}})});
 await page.confirmWelcome(welcomeChoice);
 assert.equal(page.data.welcomeOpen,true);
 assert.match(page.data.welcomeError,/我的 → 拍摄偏好/);
 page.skipWelcome();
 assert.equal(page.data.welcomeChannels.length,0);
 assert.equal(writes.length,1);
});

test('registration welcome does not follow a different person or account, even during a write',async()=>{
 const switched=await registeredHome({beforeLoad:env=>env.load('lib/storage').rememberPersonId('A','2')});
 assert.equal(switched.page.data.welcomeOpen,false);
 const stale=await registeredHome();
 stale.env.load('lib/session').saveSession(authenticated('B'));
 await stale.page.confirmWelcome(welcomeChoice);
 assert.equal(stale.writes.length,0);
 assert.equal(stale.page.data.welcomeOpen,false);
 let finish;
 const {env,page,writes}=await registeredHome({onSave:()=>new Promise(resolve=>{finish=resolve;})});
 const saved=page.confirmWelcome(welcomeChoice);
 await tick();
 env.load('lib/storage').rememberPersonId('A','2');
 await page.changePerson({detail:tabWorkspace('2')});
 finish(response({channels:['HIKING'],version:'1'}));
 await saved;
 assert.equal(writes.length,1);
 assert.equal(page.data.welcomeOpen,false);
 assert.equal(page.data.welcomeChannels.length,0);
});
