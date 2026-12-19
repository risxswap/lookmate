import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';

const source = new URL('../src/', import.meta.url);
const editor = new URL('pages/design-create/index.ts', source);
const tap = (id, value) => ({ currentTarget: { dataset: { id } }, detail: { value } });
const ok = data => ({ statusCode: 200, data: { data } });
const rejection = (code, message, statusCode = 409) => ({ statusCode, data: { code, message } });
const portrait = { id: '1', fileId: 'portrait', angle: 'PORTRAIT', position: 1 };
const fullBody = { id: '2', fileId: 'full-body', angle: 'FULL_BODY', position: 1 };
const select = (key, id) => ({currentTarget:{dataset:{key,id}}});
const savedClothing = {mode:'WARDROBE',requiredItems:[{dressId:'22',version:'1',ownerPersonId:'1'}]};
const ids = form => Array.from(form.clothing.requiredItems ?? [], item => item.dressId);
const dress = id => ({ id, personId:'1', version:'1', name: '衣物 ' + id, images: [] });
const reference = { id: '9', name: '自然短碎发', version: '3', availability: 'AVAILABLE', images: [{ url: 'https://example.invalid/reference', angle: 'FRONT' }] };

function environment() {
    const account = { id: 'A', defaultPersonId: '1' };
    const stored = new Map();
    const modules = new Map();
    const calls = [], navigation = [], titles = [];
    let pageDefinition;
    let intercept = () => undefined;
    let photos = [portrait, fullBody];
    const pages = { 1: [dress('21')], 2: [dress('22')] };
    const wx = {
        getStorageSync: key => stored.get(key),
        setStorageSync: (key, value) => stored.set(key, structuredClone(value)),
        removeStorageSync: key => stored.delete(key),
        setNavigationBarTitle: opts => titles.push(opts.title),
        hideKeyboard() {},
        nextTick: queueMicrotask,
        stopPullDownRefresh() {},
        navigateTo: opts => navigation.push(opts.url),
        reLaunch: opts => navigation.push(opts.url),
        redirectTo: opts => navigation.push(opts.url),
        getUserCryptoManager: () => ({ getRandomValues: options => options.success({ randomValues: new Uint8Array(16).fill(7).buffer }) }),
        request(options) {
            const url = new URL(options.url);
            const call = { method: options.method, path: url.pathname.slice(4), params: url.searchParams, body: options.data, headers: options.header, timeout:options.timeout };
            calls.push(call);
            Promise.resolve().then(() => intercept(call) ?? respond(call)).then(options.success, options.fail);
        }
    };
    function respond(call) {
        const { path, params } = call;
        if (path === '/studio/capabilities') return ok({maxParticipants:1,outputCounts:[1],ratios:['3:4'],maxReferenceImages:8});
        if (path === '/people') return ok({page:1,pageSize:20,total:2,items:[{id:'1',name:'我'},{id:'2',name:'林舟'}]});
        if (path === '/dresses/categories') return ok([{id:'5',name:'外套'}]);
        if (path === '/designs/preview') {
            const p = call.body.participants[0];
            return ok({previewToken:'token', expiresAt:'2099-01-01T00:00:00Z',warnings:['容量有限'],
                participants:[{...p, name:'我', photos:photos.slice(0,1), items:[]}],referenceSummary:call.body.references,output:call.body.output});
        }
        if (path === '/auth/me') return ok(account);
        if (path.endsWith('/material-uses')) return ok({});
        if (path === '/people/1/profile') return ok({ id: '1', version: '6', currentMeasurementId: 'current' });
        if (path === '/people/1/photos') return ok({photos, version:'6',photoConsentAt:'2026-01-01T00:00:00Z'});
        if (path.startsWith('/files/')) return ok({ url: 'https://example.invalid' + path });
        if (path === '/hairstyles/9') return ok(reference);
        if (path === '/people/1/dresses/22') return ok(dress('22'));
        if (path === '/people/1/dresses') {
            const page = Number(params.get('page'));
            return ok({ page, pageSize: 20, total: 21, items: pages[page] });
        }
        throw Error('Unexpected request to ' + path);
    }
    function load(url) {
        if (modules.has(url.href)) return modules.get(url.href).exports;
        const module = { exports: {} };
        modules.set(url.href, module);
        const script = ts.transpileModule(readFileSync(url, 'utf8'), {
            compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS }
        }).outputText;
        runInNewContext(`(function(require,module,exports){${script}\n})`, {
            wx, Error, Date, Uint8Array, Page: definition => { pageDefinition = definition; }
        })(specifier => load(new URL(`${specifier}.ts`, url)), module, module.exports);
        return module.exports;
    }
    const session = load(new URL('lib/session.ts', source));
    session.saveSession({ account, token: 'test-token', expiresAt: '2099-01-01' });
    const storage = load(new URL('lib/storage.ts', source));
    const drafts = load(new URL('features/studio-drafts.ts', source));
    const {initial} = load(new URL('features/studio.ts', source));
    load(editor);
    const newPage = () => ({ ...pageDefinition, data: structuredClone(pageDefinition.data), setData(values) { Object.assign(this.data, values); } });
    const page = newPage();
    return {
        picker() { load(new URL('pages/design/picker.ts',source)); return newPage(); },
        page, calls, navigation, titles, storage, drafts, stored, session, wx, request:load(new URL("lib/request.ts",source)),
        seed(mode, form) {
            return drafts.createDraft('A', storage.currentPersonId(), {...initial(mode), ...form}).draftId;
        },
        current(mode) {
            return drafts.listDrafts('A', storage.currentPersonId()).find(d => d.form.designType === mode)?.form ?? null;
        },
        get dressPages() { return calls.filter(call => call.path === '/people/1/dresses').map(call => call.params.get('page')); },
        set intercept(handler) { intercept = handler; },
        set photos(value) { photos = value; },
    };
}

test('reference and visible form fields remain local before explicit preview', async () => {
    const env = environment();
    const { page } = env;
    env.seed('HAIRSTYLE', { occasion: '约会' });
    env.seed('OUTFIT', { style: '简约' });
    await page.onLoad({ mode: 'HAIRSTYLE', referenceId: '9', referenceVersion: '3' });
    assert.deepEqual(env.titles, ['形象设计']);
    assert.equal(page.data.reference.name, '自然短碎发');
    assert.equal(page.data.reference.url, reference.images[0].url);
    assert.equal(page.data.input.occasion, '');
    assert.equal(env.drafts.listDrafts('A','1').at(-1).form.occasion, '约会');
    assert.equal(page.data.input.style, '');
    assert.equal(page.data.photoCount, 2);
    page.field(tap('style', '自然'));
    await page.chooseStyle(select('composition','FULL_BODY'));

    assert.equal(env.current('HAIRSTYLE').style, '自然');
    assert.equal(env.current('HAIRSTYLE').composition, 'FULL_BODY');
    assert.equal(env.current('OUTFIT').style, '简约');
    assert.equal(env.calls.some(call => call.path.startsWith('/designs')), false);
    const template = readFileSync(new URL('pages/design-create/index.wxml', source), 'utf8');
    assert.match(template, /预览设计/);
    assert.match(template, /<template name="dressChoices">/);
    assert.match(template, /bind:tap="previewDesign"/);
});

test('a design draft and its photos stay with their person after switching', async () => {
    const env = environment();
    await env.page.onLoad({mode:'OVERALL'});
    env.page.field(tap('requirements', '本人'));
    env.storage.writeStored('current-person', '2');
    env.seed('OVERALL', {requirements:'另一人'});
    env.page.onHide();
    env.page.onShow();
    assert.equal(env.page.data.ready, false);
    assert.deepEqual(env.navigation, ['/pages/design/index']);
    assert.equal(env.current('OVERALL').requirements,'另一人');
    env.storage.writeStored('current-person', '1');
    assert.equal(env.current('OVERALL').requirements,'本人');
});

test('a delayed photo response cannot populate a draft or trigger thumbnail reads after switching', async () => {
    const env = environment();
    let finish;
    env.intercept = call => call.path === '/people/1/photos' ? new Promise(resolve => {finish=resolve;}) : undefined;
    const loading = env.page.onLoad({mode:'OVERALL'});
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(typeof finish, 'function');
    env.storage.writeStored('current-person','2');
    finish(ok({photos:[portrait,fullBody],version:'6'}));
    await loading;
    assert.equal(env.current('OVERALL'), null);
    assert.equal(env.page.data.ready, false);
    assert.ok(!env.calls.some(call => call.path.startsWith('/files/')));
});

test('overall design opens photo management when empty and keeps the draft after adding a photo', async () => {
    const env = environment();
    const { page } = env;
    env.photos = [];
    await page.onLoad({ mode: 'OVERALL' });
    page.field(tap('requirements', '保留长发'));
    page.addPhoto();
    assert.deepEqual(env.navigation, ['/pages/photos/index']);
    env.photos = [portrait, fullBody];
    await page.load();
    assert.equal(page.data.photoCount, 2);
    assert.equal(page.data.input.requirements, '保留长发');
});

test('clothing selection restores a saved item, loads lazily and retries the failed server page', async () => {
    const env = environment();
    const { page } = env;
    const draftId = env.seed('OUTFIT', { clothing:savedClothing });
    await page.onLoad({ mode: 'OUTFIT', draftId });
    assert.equal(page.data.selectedDresses[0].name, '衣物 22');
    assert.deepEqual(env.dressPages, []);
    await page.openDressPicker();
    assert.deepEqual(env.dressPages, ['1']);
    page.dress(tap('21'));
    assert.deepEqual(Array.from(page.data.stagedDresses, i => i.id), ['22', '21']);

    env.intercept = call => call.path === '/people/1/dresses' && rejection('UNAVAILABLE', '加载失败', 503) || undefined;
    await page.moreDresses();
    assert.equal(page.data.dressError, '加载失败');
    assert.equal(page.data.dresses.length, 1);
    env.intercept = () => undefined;
    await page.moreDresses();
    assert.deepEqual(env.dressPages, ['1', '2', '2']);
    assert.equal(page.data.dresses[1].selected, true);
    assert.equal(page.data.dressMore, false);

    env.intercept = call => call.path === '/people/1/dresses' && rejection('UNAVAILABLE', '刷新失败', 503) || undefined;
    await page.refreshDressPicker();
    assert.equal(page.data.dressError, '刷新失败');
    env.intercept = () => undefined;
    await page.moreDresses();
    assert.deepEqual(env.dressPages, ['1', '2', '2', '1', '1']);
    page.removeDress(tap('22'));
    page.applyDressPicker();
    assert.deepEqual(ids(page.data.input), ['21']);
    assert.equal(page.data.stagedDresses, null);
    assert.equal(page.data.selectedDresses[0].id, '21');
});

test('missing photos and a failed reference preserve the draft', async () => {
    const env = environment();
    const { page } = env;
    env.photos = [];
    env.intercept = call => call.path === '/hairstyles/9' && rejection('HAIRSTYLE_UNAVAILABLE', '下架', 404) || undefined;
    await page.onLoad({ mode: 'HAIRSTYLE', referenceId: '9', referenceVersion: '3' });
    assert.equal(page.data.reference.name, '发型参考');
    assert.equal(page.data.input.hairstyleId, '9');
    assert.equal(env.current('HAIRSTYLE').hairstyleId, '9');
    assert.equal(page.data.photoCount, 0);
    assert.ok(page.data.reference.warning);
    page.clearReference();
    assert.equal(page.data.reference, null);
    assert.equal(env.current('HAIRSTYLE').hairstyleId, null);
});

test('overall preferences toggle independently, restore custom text and preserve custom typing through a preset match', async () => {
    const env = environment();
    const { page } = env;
    const draftId = env.seed('OVERALL', { occasion: '春季露营', style: '简约' });
    await page.onLoad({ mode: 'OVERALL', draftId });
    assert.equal(page.data.customPreference.occasion, true);
    assert.equal(page.data.customPreference.style, false);
    const choose = (key, choice) => page.choosePreference({ currentTarget: { dataset: { key, choice } } });
    const readCount = env.calls.length;
    choose('occasion', '通勤');
    assert.equal(page.data.input.occasion, '通勤');
    assert.equal(page.data.customPreference.occasion, false);
    choose('occasion', '通勤');
    assert.equal(page.data.input.occasion, '');
    assert.equal(page.data.input.style, '简约');
    choose('style', 'custom');
    page.field(tap('style', '休闲'));
    assert.equal(page.data.customPreference.style, true);
    page.field(tap('style', '休闲复古'));
    page.keyboardBlurred(tap('style'));
    choose('occasion', '日常');
    assert.equal(env.calls.length, readCount);
    assert.equal(env.current('OVERALL').style, '休闲复古');
    assert.equal(env.current('OVERALL').occasion, '日常');
    choose('style', 'custom');
    assert.equal(page.data.input.style, '');
    assert.equal(page.data.customPreference.style, false);
});

test('overall wardrobe picker stages across server pages and commits only on Done', async () => {
    const env = environment();
    const { page } = env;
    const draftId = env.seed('OVERALL', { clothing:savedClothing, requirements: '舒适一点' });
    await page.onLoad({ mode: 'OVERALL', draftId });
    assert.deepEqual(env.dressPages, []);
    const savedIds = () => ids(env.current('OVERALL'));

    await page.openDressPicker();
    assert.deepEqual(env.dressPages, ['1']);
    page.dress(tap('21'));
    assert.deepEqual(Array.from(page.data.stagedDresses, item => item.id), ['22', '21']);
    assert.deepEqual(ids(page.data.input), ['22']);
    assert.deepEqual(savedIds(), ['22']);

    env.intercept = call => call.path === '/people/1/dresses' && rejection('UNAVAILABLE', '加载失败', 503) || undefined;
    await page.nextDressPage();
    await page.nextDressPage();
    assert.deepEqual(env.dressPages, ['1', '2']);
    assert.deepEqual(Array.from(page.data.dresses, item => item.id), ['21']);
    env.intercept = () => undefined;
    await page.moreDresses();
    assert.equal(page.data.dresses[1].selected, true);
    await page.nextDressPage();
    assert.deepEqual(env.dressPages, ['1', '2', '2']);

    page.removeDress(tap('22'));
    page.closeDressPicker({ detail: { visible: false } });
    assert.deepEqual(savedIds(), ['22']);
    await page.openDressPicker();
    assert.deepEqual(env.dressPages, ['1', '2', '2']);
    assert.deepEqual(Array.from(page.data.dresses, item => item.selected), [false, true]);
    page.dress(tap('21'));
    page.applyDressPicker();
    assert.deepEqual(savedIds(), ['22', '21']);
    assert.deepEqual(Array.from(page.data.selectedDresses, item => item.id), ['22', '21']);
    assert.equal(page.data.stagedDresses, null);

    await page.openDressPicker();
    page.removeDress(tap('21'));
    page.removeDress(tap('22'));
    page.applyDressPicker();
    assert.deepEqual(savedIds(), []);
    assert.deepEqual(env.dressPages, ['1', '2', '2']);
});

test('refreshing the open wardrobe retries page one and preserves the tentative selection', async () => {
    const env = environment();
    const { page } = env;
    await page.onLoad({ mode: 'OVERALL' });
    await page.openDressPicker();
    await page.nextDressPage();
    page.dress(tap('22'));
    env.intercept = call => call.path === '/people/1/dresses' && rejection('UNAVAILABLE', '刷新失败', 503) || undefined;
    await page.refreshDressPicker();
    assert.equal(page.data.dressRefreshing, false);
    assert.equal(page.data.dressError, '刷新失败');
    assert.deepEqual(Array.from(page.data.dresses, item => item.id), ['21', '22']);
    assert.deepEqual(Array.from(page.data.stagedDresses, item => item.id), ['22']);
    env.intercept = call => call.path === '/people/1/dresses' ? ok({ items: [dress('23')], page: 1, pageSize: 20, total: 1 }) : undefined;
    await page.moreDresses();
    assert.deepEqual(env.dressPages, ['1', '2', '1', '1']);
    assert.deepEqual(Array.from(page.data.dresses, item => item.id), ['23']);
    assert.equal(page.data.dressMore, false);
    assert.deepEqual(Array.from(page.data.stagedDresses, item => item.id), ['22']);
    assert.deepEqual(ids(env.current('OVERALL')), []);
    page.closeDressPicker();
    await page.refreshDressPicker();
    assert.equal(env.dressPages.length, 4);
});

test('the free studio accepts an empty wardrobe without leaking local controls into its request', async () => {
    const {page,calls} = environment();
    await page.onLoad({personId:'1'});
    page.field(tap('requirements','通勤造型'));
    const input = page.buildInput();
    const person = input.participants[0];
    assert.equal(input.kind,'STUDIO');
    assert.equal(person.personId,'1');
    assert.equal(person.version,'6');
    assert.equal(person.photos.mode,'AUTO');
    assert.equal(person.hair.mode,'KEEP');
    assert.equal(person.clothing.mode,'AI');
    assert.equal(input.frame.composition,'FULL_BODY');
    assert.equal(input.output.count,1);
    assert.equal(input.requirements,'通勤造型');
    assert.ok(!JSON.stringify(input).includes('personFileId'));
    assert.ok(!calls.some(call=>call.path.includes('/dresses') || call.path.includes('/designs')));
});

test('the same studio preserves catalog keys and versions for hair and clothing', async () => {
    const hair = environment();
    await hair.page.onLoad({mode:'HAIRSTYLE',referenceId:'9',referenceVersion:'3'});
    const first = hair.page.buildInput();
    assert.equal(first.frame.composition,'PORTRAIT');
    assert.deepEqual({...first.participants[0].hair},{mode:'CATALOG', key:'9',version:'3'});
    assert.equal(first.participants[0].clothing.mode,'KEEP');
    const outfit = environment();
    outfit.intercept = ({path})=>path==='/outfit-inspirations/7' ? ok({id:'7',version:'v1',name:'春日'}) : undefined;
    await outfit.page.onLoad({mode:'OUTFIT',referenceId:'7',referenceVersion:'v1'});
    const {clothing} = outfit.page.buildInput().participants[0];
    assert.equal(clothing.mode,'WARDROBE');
    assert.deepEqual({...clothing.inspiration},{key:'7',version:'v1'});
    outfit.storage.rememberPersonId('A','2');
    assert.throws(()=>outfit.page.buildInput(),/重新加载/);
});

test('same-person workspaces restore only the explicit draft and never reapply removed catalog items', async () => {
    const {drafts, page, wx} = environment();
    const open = {mode:'HAIRSTYLE',referenceId:'9',referenceVersion:'3'};
    await page.onLoad(open);
    page.clearReference();
    page.field(tap('requirements','保持自然'));
    const first = page.draft;
    page.onHide();
    await page.onLoad(open);
    const second = page.draft;
    assert.notEqual(first.draftId, second.draftId);
    assert.equal(page.data.input.requirements,'');
    assert.equal(page.data.input.hairstyleId,'9');
    await page.onLoad({...open,draftId:first.draftId});
    assert.equal(page.data.input.requirements,'保持自然');
    assert.equal(page.data.input.hairstyleId,null);
    await page.load();
    assert.equal(page.data.input.hairstyleId,null);
    wx.showModal = o => o.success({confirm:true});
    wx.navigateBack = () => page.onUnload();
    await page.clearDraft();
    assert.deepEqual(Array.from(drafts.listDrafts('A','1'),d=>d.draftId),[second.draftId]);
});

test('a missing draft never falls back to another draft or a new one', async () => {
    const {page,drafts} = environment();
    await page.onLoad({draftId:'not-found'});
    assert.match(page.data.error,/找不到/);
    assert.equal(drafts.listDrafts('A','1').length,0);
});

test('pending survives unknown result, disallows duplicate submissions and preserves edits after acceptance', async () => {
    const {page,drafts} = environment();
    await page.onLoad({mode:'OVERALL'});
    const d=page.draft;
    const input=page.buildInput();
    const p=await drafts.beginSubmission(d,input);
    assert.match(p.key,/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/);
    assert.equal(drafts.pendingFor(d).key,p.key);
    await assert.rejects(drafts.beginSubmission(d,input),/上一次提交/);
    assert.throws(()=>drafts.removeDraft(d),/提交结果/);
    page.field(tap('requirements','后来修改'));
    assert.equal(drafts.pendingFor(page.draft).input.requirements,undefined);
    assert.equal(drafts.finishSubmission(p,true),false);
    assert.equal(drafts.pendingFor(d),null);
    assert.equal(drafts.openDraft('A','1',d.draftId).form.requirements,'后来修改');
    assert.throws(()=>drafts.updateDraft(d,{...d.form,requirements:'迟到'}),/草稿已更新/);
});

test('definite failure keeps all drafts and acceptance removes just the submitted revision', async () => {
    const {page,drafts,seed}=environment();
    const other=seed('OVERALL',{requirements:'另一份'});
    await page.onLoad({mode:'OVERALL'});
    const d=page.draft;
    const submit=()=>drafts.beginSubmission(d,page.buildInput());
    assert.equal(drafts.finishSubmission(await submit(),false),false);
    assert.equal(drafts.listDrafts('A','1').length,2);
    assert.equal(drafts.pendingFor(d),null);
    assert.equal(drafts.finishSubmission(await submit(),true),true);
    page.onUnload();
    assert.deepEqual(Array.from(drafts.listDrafts('A','1'),x=>x.draftId),[other]);
});

test('switching the originating person while allocating a key cancels submission', async () => {
    const {page,drafts,storage}=environment();
    await page.onLoad({mode:'OVERALL'});
    const preparing=drafts.beginSubmission(page.draft,page.buildInput());
    storage.rememberPersonId('A','2');
    await assert.rejects(preparing,/人物已切换/);
    assert.equal(drafts.pendingFor(page.draft),null);
});

test('explicit preview uses the returned automatic selection, warnings and exact input without creating a task', async () => {
    const env = environment();
    env.photos = [{id:'3', fileId:'left',angle:'LEFT_FACE',position:1}];
    const {page,calls} = env;
    await page.onLoad({mode:'HAIRSTYLE'});
    assert.equal(calls.filter(c=>c.path==='/studio/capabilities' && c.method==='GET').length,1);
    assert.deepEqual(calls.filter(c=>c.path.startsWith('/files/')).map(c=>[c.path,c.body.variant]),[['/files/left/access','THUMBNAIL']]);
    assert.match(page.data.cover.url,/left/);
    assert.equal(page.buildInput().participants[0].useMeasurements,undefined);
    page.measurement(tap('',true));
    for (const mode of ['NATURAL','RETOUCH','REAL','CUSTOM']) {
        await page.chooseStyle(select('beauty',mode));
        assert.equal(page.data.input.beauty.mode,mode);
    }
    await page.previewDesign();
    assert.match(page.data.error,/美化要求/);
    assert.equal(calls.some(c=>c.path.startsWith('/designs')),false);
    page.describe(tap('beauty','轻微提亮'));
    await page.previewDesign();
    const [preview] = calls.filter(c=>c.path.startsWith('/designs'));
    assert.equal(preview.method,'POST');
    assert.equal(preview.path,'/designs/preview');
    assert.deepEqual(page.data.previewInput,preview.body);
    assert.equal(page.data.preview.previewToken,'token');
    assert.equal(page.data.preview.warnings[0],'容量有限');
    assert.equal(page.data.previewPhotos[0].label,'左侧脸');
    assert.match(page.data.previewPhotos[0].url,/left/);
    assert.equal(preview.body.participants[0].photos.mode,'AUTO');
    assert.equal(preview.body.participants[0].useMeasurements,true);
    assert.equal(preview.body.requirements,undefined);
    assert.equal(preview.body.participants[0].beauty.description,'轻微提亮');
    assert.equal(calls.some(c=>c.path==='/designs'),false);
    assert.doesNotMatch(JSON.stringify(env.current('HAIRSTYLE')),/https:|previewToken/);
    await page.chooseStyle(select('composition','FULL_BODY'));
    assert.equal(page.data.preview,null);
    assert.equal(page.data.previewInput,null);
    assert.equal(page.buildInput().frame.composition,'FULL_BODY');
    page.measurement(tap('',false));
    assert.equal('useMeasurements' in page.buildInput().participants[0],false);
});

test('missing photos, budget rejection and late preview do not produce a usable token', async () => {
    const env = environment();
    const {page,calls} = env;
    env.photos=[];
    await page.onLoad({});
    for (const [code,message] of [['PERSON_PHOTO_REQUIRED','林舟缺少可用照片'],['REFERENCE_BUDGET_EXCEEDED','林舟的图片超限']]) {
        env.intercept=({path})=>path==='/designs/preview' ? rejection(code,message,422) : undefined;
        await page.previewDesign();
        assert.equal(page.data.error,message);
        assert.equal(page.data.previewInput,null);
    }
    let finish;
    env.intercept=({path})=>path==='/designs/preview' ? new Promise(resolve=>{finish=resolve;}) : undefined;
    const pending=page.previewDesign();
    await new Promise(resolve=>setImmediate(resolve));
    env.storage.rememberPersonId('A','2');
    finish(ok({previewToken:'late',participants:[{personId:'1',photos:[portrait]}]}));
    await pending;
    assert.equal(page.data.preview,null);
    assert.ok(!calls.some(c=>c.path.startsWith('/files/')));
});

test('borrowed garments keep their owner, wearer, version and category filter across pages and both fill modes', async () => {
    const env=environment();
    const {page,calls}=env;
    let version='4';
    const borrowed=()=>({...dress('45'),name:'外套',personId:'2',version});
    env.intercept=({path,params})=>{
        if(path==='/people/2') return ok({id:'2',name:'林舟'});
        if(path==='/people/2/dresses/45') return ok(borrowed());
        if(path==='/people/2/dresses') {
            const page=Number(params.get('page'));
            return ok({page,pageSize:20,total:21,items:page===1 ? [borrowed()] : [{...dress('46'),personId:'2'}]});
        }
    };
    await page.onLoad({});
    await page.chooseStyle(select('clothing','WARDROBE'));
    await page.chooseStyle(select('fill','AI'));
    assert.throws(()=>page.buildInput(),/必穿单品/);
    await page.openDressPicker();
    assert.equal(calls.filter(c=>c.path==='/people/2/dresses').length,0);
    await page.filterDresses(select('owner','2'));
    await page.filterDresses(select('category','5'));
    page.dress(tap('45'));
    await page.nextDressPage();
    assert.deepEqual(calls.filter(c=>c.path==='/people/2/dresses').map(c=>[c.params.get('page'),c.params.get('categoryId')]),
        [['1',null],['1','5'],['2','5']]);
    page.applyDressPicker();
    for(const mode of ['WARDROBE','AI']) {
        await page.chooseStyle(select('fill',mode));
        const person=page.buildInput().participants[0];
        assert.equal(person.personId,'1');
        assert.equal(person.clothing.fillMode,mode);
        assert.deepEqual({...person.clothing.requiredItems[0]},{ownerPersonId:'2',dressId:'45',version:'4'});
        assert.equal(person.clothing.requiredDressIds,undefined);
    }
    version='5';
    await page.load();
    assert.equal(page.data.ownerNames['2'],'林舟');
    assert.match(page.data.selectedDresses[0].warning,/重新选择/);
    assert.throws(()=>page.buildInput(),/重新选择/);
    await page.openDressPicker();
    page.removeDress(tap('45'));
    page.dress(tap('45'));
    page.applyDressPicker();
    assert.equal(page.buildInput().participants[0].clothing.requiredItems[0].version,'5');
    await page.chooseStyle(select('clothing','KEEP'));
    assert.equal(page.data.selectedDresses.length,0);
    assert.deepEqual({...page.buildInput().participants[0].clothing},{mode:'KEEP'});
});

test('fixed outfit uses a current revision and requires a new selection after an edit', async () => {
    const env=environment();
    const {page}=env;
    let revision='7';
    const outfit=()=>({id:'31',name:'散步',revision,items:[{dressName:'裙子'}]});
    env.intercept=({path})=>{
        if(path==='/people/1/outfits') return ok({page:1,pageSize:20,total:2,items:[outfit(),{id:'32',items:[{missing:true}]}]});
        if(path==='/people/1/outfits/31') return ok(outfit());
    };
    await page.onLoad({});
    await page.chooseStyle(select('clothing','FIXED'));
    page.chooseOutfit(tap('32'));
    assert.throws(()=>page.buildInput(),/常用搭配/);
    page.chooseOutfit(tap('31'));
    assert.deepEqual({...page.buildInput().participants[0].clothing},{mode:'FIXED',outfitId:'31',revision:'7'});
    revision='8';
    await page.load();
    assert.throws(()=>page.buildInput(),/已更新/);
    await page.openOutfits();
    page.chooseOutfit(tap('31'));
    assert.equal(page.buildInput().participants[0].clothing.revision,'8');
});

test('hair and clothing uploads are independent account references with explicit replacement and removal', async () => {
    const env=environment();
    const {page,wx,calls}=env;
    wx.chooseMedia=o=>o.success({tempFiles:[{tempFilePath:'temp.jpg',size:20}]});
    wx.getImageInfo=o=>o.success({type:'jpg'});
    wx.uploadFile=o=>o.success({statusCode:200});
    let file=30;
    env.intercept=({path})=>{
        if(path==='/files/upload-authorizations') return ok({fileId:String(++file)});
        if(path.endsWith('/complete')) return ok({status:'TEMP'});
    };
    await page.onLoad({mode:'HAIRSTYLE',referenceId:'9',referenceVersion:'3'});
    await page.chooseStyle(select('hair','REFERENCE'));
    assert.equal(page.data.reference,null);
    assert.throws(()=>page.buildInput(),/发型参考图/);
    await page.uploadReference(tap('HAIR'));
    await page.chooseStyle(select('clothing','REFERENCE'));
    assert.throws(()=>page.buildInput(),/穿搭参考图/);
    await page.uploadReference(tap('CLOTHING'));
    assert.deepEqual(structuredClone(page.buildInput().references),[{fileId:'31',uses:['HAIR']},{fileId:'32',uses:['CLOTHING']}]);
    await page.load();
    assert.equal(page.data.uploads.HAIR.fileId,'31');
    assert.equal(page.data.uploads.CLOTHING.fileId,'32');
    assert.doesNotMatch(JSON.stringify(env.current('HAIRSTYLE')),/https:|temp.jpg/);
    await page.uploadReference(tap('HAIR'));
    assert.deepEqual(structuredClone(page.buildInput().references),[{fileId:'32',uses:['CLOTHING']},{fileId:'33',uses:['HAIR']}]);
    const auth=calls.filter(c=>c.path==='/files/upload-authorizations');
    assert.equal(auth.length,3);
    assert.ok(auth.every(c=>c.body.scope==='REFERENCE' && !('personId' in c.body)));
    await page.chooseStyle(select('hair','AI'));
    page.describe(tap('hair','短发'));
    assert.deepEqual(structuredClone(page.buildInput().references),[{fileId:'32',uses:['CLOTHING']}]);
    await page.chooseStyle(select('clothing','AI'));
    page.describe(tap('clothing','白裙'));
    const input=page.buildInput();
    assert.equal(input.references.length,0);
    assert.equal(input.participants[0].hair.description,'短发');
    assert.equal(input.participants[0].clothing.description,'白裙');
});

test('the confirmed preview is frozen before the only POST and onHide never recreates it', async () => {
    const env = environment();
    const { page, drafts, calls, navigation } = env;
    const sibling = env.seed('OVERALL', {requirements:'保留'});
    await page.onLoad({});
    page.field(tap('requirements','原输入'));
    await page.previewDesign();
    const draft = page.draft;
    let stored;
    env.intercept = ({path}) => {
        if (path === '/designs') {
            stored = drafts.pendingFor(draft);
            return ok({groupId:'81',status:'QUEUED'});
        }
    };
    const submitting = page.submitDesign();
    assert.equal(page.data.busyAction, 'submit');
    assert.equal(page.data.preview?.previewToken, 'token');
    await Promise.all([submitting, page.submitDesign()]);
    assert.equal(page.data.busyAction, '');
    assert.equal(page.data.preview, null);
    const submissions = calls.filter(c => c.path === '/designs');
    assert.equal(submissions.length,1);
    assert.equal(submissions[0].headers['Idempotency-Key'],stored.key);
    assert.equal(submissions[0].body.previewToken,'token');
    assert.deepEqual(structuredClone(submissions[0].body.input),stored.input);
    assert.equal(stored.input.requirements,'原输入');
    assert.deepEqual(navigation,[]);
    assert.equal(page.data.acceptedId,'81');
    assert.equal(page.data.ready,true);
    page.onHide();
    assert.equal(drafts.pendingFor(draft),null);
    assert.deepEqual(Array.from(drafts.listDrafts('A','1'),d => d.draftId),[sibling]);
});

test('expired, edited and stale previews never reuse a token and preserve the draft', async () => {
    const env = environment();
    const { page, calls, drafts } = env;
    await page.onLoad({});
    await page.previewDesign();
    page.data.preview.expiresAt = '2020-01-01T00:00:00Z';
    await page.submitDesign();
    assert.match(page.data.error,/过期/);
    assert.equal(page.data.preview,null);
    await page.previewDesign();
    page.field(tap('requirements','修改后'));
    await page.submitDesign();
    assert.equal(calls.filter(c=>c.path==='/designs').length,0);
    await page.previewDesign();
    env.intercept = ({path}) => path === '/designs' ? rejection('VERSION_CONFLICT','资料已改变') : undefined;
    await page.submitDesign();
    assert.equal(page.data.preview,null);
    assert.match(page.data.error,/资料已改变/);
    assert.equal(drafts.pendingFor(page.draft),null);
    assert.equal(env.current('OVERALL').requirements,'修改后');
    assert.equal(calls.filter(c=>c.path==='/designs').length,1);
});

test('a restored session looks up the original key without replaying the generation', async () => {
    const env = environment();
    const { page, calls, request, navigation } = env;
    await page.onLoad({});
    await page.previewDesign();
    request.installRecovery(async () => {});
    env.intercept = ({path}) => {
        if (path === '/designs') return rejection('UNAUTHORIZED','登录过期',401);
        if (path.startsWith('/designs/by-request/')) return ok({groupId:'42',status:'RUNNING'});
    };
    await page.submitDesign();
    const [post, lookup] = calls.filter(c=> c.path.startsWith('/designs') && c.path !== '/designs/preview');
    assert.equal(lookup.method,'GET');
    assert.equal(lookup.path,'/designs/by-request/'+post.headers['Idempotency-Key']);
    assert.equal(calls.filter(c=>c.path==='/designs').length,1);
    assert.deepEqual(navigation,[]);
    assert.equal(page.data.acceptedId,'42');
    assert.equal(page.data.ready,true);
});

test('timeout keeps the pending key across reopen, and a missing result requires explicit release', async () => {
    const env = environment();
    const { page, drafts, calls, wx } = env;
    await page.onLoad({});
    await page.previewDesign();
    const draft = page.draft;
    env.intercept = ({path}) => {
        if (path === '/designs') throw Error('timeout');
        if (path.startsWith('/designs/by-request/')) return rejection('DESIGN_NOT_FOUND','暂未找到',404);
    };
    await page.submitDesign();
    const pending = drafts.pendingFor(draft);
    assert.ok(pending);
    const start = calls.length;
    await page.onLoad({draftId:draft.draftId});
    assert.deepEqual(calls.slice(start).filter(c=>c.path!=='/auth/me').map(c=>c.path),['/designs/by-request/'+pending.key]);
    assert.equal(page.data.notFound,true);
    wx.showModal = o=>o.success({confirm:false});
    await page.abandonLookup();
    assert.equal(drafts.pendingFor(draft).key,pending.key);
    wx.showModal = o=>o.success({confirm:true});
    await page.abandonLookup();
    assert.equal(drafts.pendingFor(draft),null);
    assert.equal(page.draft.draftId,draft.draftId);
    assert.equal(page.data.ready,true);
    assert.equal(page.data.preview,null);
    assert.equal(calls.filter(c=>c.path==='/designs').length,1);
});

test('late acceptance after switching people is recovered on the correct draft and retains later edits', async () => {
    const env = environment();
    const {page, navigation, storage, drafts} = env;
    await page.onLoad({});
    await page.previewDesign();
    const draft = page.draft;
    env.intercept = ({path}) => {
        if (path === '/designs') {
            drafts.updateDraft(draft,{...draft.form,requirements:'稍后编辑'});
            storage.rememberPersonId('A','2');
            return ok({groupId:'34',status:'QUEUED'});
        }
        if (path.startsWith('/designs/by-request/')) return ok({groupId:'34',status:'SUCCEEDED'});
    };
    await page.submitDesign();
    assert.deepEqual(navigation,[]);
    assert.ok(drafts.pendingFor(draft));
    storage.rememberPersonId('A','1');
    await page.onLoad({draftId:draft.draftId});
    assert.equal(drafts.pendingFor(draft),null);
    assert.equal(env.current('OVERALL').requirements,'稍后编辑');
    assert.deepEqual(navigation,[]);
    assert.equal(page.data.acceptedId,'34');
    assert.equal(page.data.ready,true);
});

test('failed lookup keeps the key, and a hidden editor recovers the group without leaving the page', async () => {
    const env = environment();
    const {page, drafts, calls, navigation} = env;
    await page.onLoad({});
    await page.previewDesign();
    const draft = page.draft;
    env.intercept = ({path}) => {
        if (path === '/designs') return rejection('SERVER_ERROR','请求中断',500);
        if (path.startsWith('/designs/by-request/')) throw Error('查询中断');
    };
    await page.submitDesign();
    const pending = drafts.pendingFor(draft);
    assert.equal(page.data.pending,true);
    assert.equal(page.data.notFound,false);
    assert.match(page.data.error,/网络/);
    env.intercept = ({path}) => {
        if (path === '/designs/by-request/'+pending.key) {
            page.onHide();
            return ok({groupId:'75',status:'SUCCEEDED'});
        }
    };
    await page.load();
    assert.deepEqual(navigation,[]);
    assert.equal(drafts.pendingFor(draft),null);
    await page.onShow();
    assert.deepEqual(navigation,[]);
    assert.equal(page.data.acceptedId,'75');
    assert.equal(page.data.ready,true);
    assert.equal(calls.filter(c=>c.path==='/designs').length,1);
});

function groupStudio() {
    const env=environment();
    let file=90;
    let hook;
    env.wx.chooseMedia=o=>o.success({tempFiles:[{tempFilePath:'temp.jpg',size:20}]});
    env.wx.getImageInfo=o=>o.success({type:'jpg'});
    env.wx.uploadFile=o=>o.success({statusCode:200});
    env.intercept=call=>{
        const other=hook?.(call);
        if (other !== undefined) return other;
        const {path,body}=call;
        if (path==='/studio/capabilities') return ok({maxParticipants:4,outputCounts:[1],ratios:['3:4']});
        if (path==='/people') return ok({page:1,pageSize:20,total:5,items:['1','2','3','4','5'].map(id=>({id,name:'同名'}))});
        const match=path.match(/^\/people\/(\d+)\/(profile|photos)$/);
        if(match) return match[2]==='profile'
            ? ok({id:match[1],displayName:'同名',version:match[1],currentMeasurementId:match[1]==='1' ? '5' : null})
            : ok({photos:[portrait]});
        if(path==='/files/upload-authorizations') return ok({fileId:String(++file)});
        if(path.endsWith('/complete')) return ok({status:'TEMP'});
        if(path==='/designs/preview') {
            const participants=body.participants.map(p=>({...p,name:'同名',items:[],photos:[{...portrait,fileId:'portrait-'+p.personId}]}));
            const referenceSummary=body.references.map(ref=>{
                const uses=ref.uses.filter(use=>['POSE','HAIR','CLOTHING','EXPRESSION'].includes(use));
                if(!uses.length || participants.length===1) return ref;
                const target=participants.filter(p=>!ref.targetRoleKeys || ref.targetRoleKeys.includes(p.roleKey));
                return {...ref,roleToken:ref.roleToken || 'signed-'+ref.fileId,
                    roles:target.map(p=>({referenceRole:'r'+p.personId,label:'位置'+p.personId})),
                    bindings:ref.bindings ?? target.map(p=>({roleKey:p.roleKey,referenceRole:'r'+p.personId,uses}))};
            });
            return ok({previewToken:'token',expiresAt:'2099-01-01T00:00:00Z',participants,referenceSummary,output:body.output,warnings:[]});
        }
        if(path==='/designs') return ok({groupId:'77',status:'QUEUED'});
    };
    const page=env.page;
    return {env,page,async add(id) { await page.openMembers(); await page.includePerson(tap(id)); },
        hook(handler) {hook=handler;}};
}

test('group shortcut opens an explicit paged picker, restores the cast and keeps styling with each role',async()=>{
    const {env,page,add}=groupStudio();
    await page.onLoad({group:'1'});
    assert.equal(page.data.adding,true);
    assert.equal(page.data.members.length,1);
    assert.equal(page.data.available.length,4);
    assert.equal(env.calls.find(call=>call.path==='/people').params.get('page'),'1');
    await page.includePerson(tap('2'));
    assert.equal(page.data.profile.id,'2');
    page.field(tap('expression','微笑'));
    await page.chooseStyle(select('beauty','RETOUCH'));
    page.chooseGaze(tap('p1'));
    await page.selectPerson(tap('p1'));
    page.measurement(tap('',true));
    page.field(tap('expression','平静'));
    page.movePerson(tap('right'));
    await page.chooseStyle(select('composition','PORTRAIT'));
    let request=page.buildInput();
    assert.equal(request.participants[0].personId,'2');
    assert.equal(request.participants[0].beauty.mode,'RETOUCH');
    assert.equal(request.participants[0].expression,'微笑');
    assert.equal(request.participants[0].gazeTargetRoleKey,'p1');
    assert.equal(request.participants[0].useMeasurements,undefined);
    assert.equal(request.participants[1].useMeasurements,true);
    assert.equal(request.participants[1].expression,'平静');
    assert.equal(request.frame.composition,'PORTRAIT');
    await page.load();
    assert.deepEqual(structuredClone(page.buildInput()),structuredClone(request));
    await page.excludePerson();
    assert.equal(page.data.profile.id,'2');
    assert.match(page.data.notice,/视线/);
    assert.equal(page.buildInput().participants[0].gazeTargetRoleKey,undefined);
    assert.equal(env.storage.currentPersonId(),'1');
    assert.equal(page.draft.personId,'1');
    await add('3'); await add('4'); await add('5');
    assert.equal(page.buildInput().participants.length,4);
    assert.equal(page.data.members[3].roleKey,'p5');
    await page.openMembers();
    assert.equal(page.data.adding,false);
    assert.equal(new Set(page.data.members.map(m=>m.label)).size,4);
});

test('guest clothing, outfits and private hairstyle upload use the guest even after switching roles',async()=>{
    const {page,add,hook,env}=groupStudio();
    const item={id:'9',revision:'7',name:'秋',items:[{dressName:'裙子'}]};
    hook(({path})=>{
        if(path==='/people/2/outfits') return ok({page:1,pageSize:20,total:1,items:[item]});
        if(path==='/people/2/outfits/9') return ok(item);
        if(path==='/people/2/dresses') return ok({page:1,pageSize:20,total:1,items:[{...dress('2'),personId:'2'}]});
    });
    await page.onLoad({});
    await add('2');
    await page.chooseStyle(select('clothing','WARDROBE'));
    await page.openDressPicker();
    assert.equal(page.data.dresses[0].ownerPersonId,'2');
    page.closeDressPicker();
    await page.chooseStyle(select('clothing','FIXED'));
    page.chooseOutfit(tap('9'));
    await page.chooseStyle(select('hair','REFERENCE'));
    await page.uploadReference(tap('HAIR'));
    await page.selectPerson(tap('p1'));
    await page.selectPerson(tap('p2'));
    assert.equal(page.data.fixed.id,'9');
    const input=page.buildInput();
    assert.equal(input.participants[1].clothing.outfitId,'9');
    assert.deepEqual(structuredClone(input.references[0].targetRoleKeys),['p2']);
    assert.ok(!env.calls.some(c=>c.path.startsWith('/people/1/outfits')));
    await page.previewDesign();
    assert.equal(page.data.previewInput.references[0].bindings[0].roleKey,'p2');
});

test('same upload supports all seven uses, binding exchange changes pose alone and forces re-preview',async()=>{
    const {page,env,add}=groupStudio();
    await page.onLoad({origin:'REFERENCE'});
    assert.equal(page.data.showCommon,true);
    await add('2');
    page.field(tap('expression','微笑'));
    await page.uploadCommon();
    for(const use of ['SCENE','POSE','CLOTHING','LIGHT','COMPOSITION','HAIR','EXPRESSION']) page.chooseUse(tap(use));
    assert.equal(page.buildInput().references[0].sceneMode,'PRESERVE');
    page.sceneMode(tap('RECREATE'));
    page.applyPanel();
    await page.previewDesign();
    const first=page.data.previewInput;
    assert.equal(first.references[0].sceneMode,'RECREATE');
    assert.equal(first.references[0].roleToken,'signed-91');
    assert.equal(first.participants[1].expression,undefined);
    assert.equal(first.participants[1].clothing.mode,'REFERENCE');
    assert.equal(first.references[0].roles,undefined);
    assert.equal(page.data.previewPhotos.length,2);
    const index=page.data.mappings.findIndex(row=>row.use==='POSE' && row.roleKey==='p1');
    page.assignRole(tap(index,1));
    assert.equal(page.data.needsPreview,true);
    assert.equal(page.data.previewInput.frame.composition,'FULL_BODY');
    await page.submitDesign();
    assert.equal(env.calls.filter(c=>c.path==='/designs').length,0);
    page.closePreview();
    page.chooseDirection(select('scene','TEXT'));
    page.describeDirection(tap('scene','咖啡馆'));
    const changed=page.buildInput();
    assert.equal(changed.frame.scene.description,'咖啡馆');
    assert.ok(!changed.references[0].uses.includes('SCENE'));
    assert.equal(changed.references[0].sceneMode,undefined);
    const refFor=(role,use)=>changed.references[0].bindings.find(b=>b.roleKey===role && b.uses.includes(use)).referenceRole;
    assert.equal(refFor('p1','POSE'),'r2');
    assert.equal(refFor('p2','POSE'),'r1');
    assert.equal(refFor('p1','CLOTHING'),'r1');
    assert.equal(refFor('p2','HAIR'),'r2');
    assert.equal(refFor('p2','EXPRESSION'),'r2');
    await page.previewDesign();
    assert.deepEqual(env.calls.filter(c=>c.path==='/designs/preview').map(c=>c.timeout),[60000,20000]);
    assert.equal(env.calls.filter(c=>c.path==='/files/upload-authorizations').length,1);
    await page.submitDesign();
    assert.equal(env.calls.filter(c=>c.path==='/designs').length,1);
    assert.deepEqual(structuredClone(env.calls.find(c=>c.path==='/designs').body.input),structuredClone(changed));
    assert.deepEqual(env.navigation,[]);
    assert.equal(page.data.acceptedId,'77');
    assert.equal(page.data.ready,true);
});

test('global references skip recognition, photo replacement clears assignments and expired credentials are renewed on demand',async()=>{
    const {page,env,add,hook}=groupStudio();
    await page.onLoad({});
    await add('2');
    await page.uploadCommon();
    page.chooseUse(tap('SCENE'));
    await page.previewDesign();
    assert.equal(page.data.previewInput.participants[0].hair.mode,'KEEP');
    assert.equal(page.data.previewInput.participants[1].clothing.mode,'AI');
    assert.equal(env.calls.find(c=>c.path==='/designs/preview').timeout,20000);
    page.closePreview();
    page.chooseUse(tap('POSE'));
    await page.previewDesign();
    page.closePreview();
    hook(({path})=>path==='/designs/preview'?rejection('PREVIEW_STALE','预览过期'):undefined);
    await page.previewDesign();
    assert.equal(page.buildInput().references[0].roleToken,undefined);
    hook();
    await page.previewDesign();
    assert.equal(page.data.previewInput.references[0].roleToken,'signed-91');
    page.closePreview();
    await page.uploadCommon();
    assert.equal(page.buildInput().references[0].roleToken,undefined);
    hook(({path})=>path==='/designs/preview'?Promise.reject(Error('timeout')):undefined);
    await page.previewDesign();
    assert.equal(env.calls.filter(c=>c.path==='/designs/preview' && c.body.references[0].fileId==='92').length,1);
    assert.equal(page.data.preview,null);
    assert.ok(page.data.error);
    assert.ok(!env.calls.some(c=>c.path==='/designs'));
});

test('removal preserves surviving multi-person mappings and later additions never inherit a removed identifier',async()=>{
    const {page,add}=groupStudio();
    await page.onLoad({});
    await add('2'); await add('3');
    await page.uploadCommon();
    page.chooseUse(tap('POSE'));
    await page.previewDesign();
    page.assignRole(tap(0,1));
    page.closePreview();
    await page.excludePerson();
    const [first,second]=page.buildInput().references[0].bindings;
    assert.equal(first.referenceRole,'r2');
    assert.equal(second.referenceRole,'r1');
    await add('4');
    assert.equal(page.buildInput().references[0].roleToken,undefined);
    assert.equal(page.data.editing,'p4');
    page.removeCommon();
    page.chooseDirection(select('scene','KEEP'));
    assert.throws(()=>page.buildInput(),/共同场景/);
    page.chooseDirection(select('scene','AI'));
    page.chooseDirection(select('pose','TEXT'));
    assert.throws(()=>page.buildInput(),/动作描述/);
    page.describeDirection(tap('pose','并肩站立'));
    assert.equal(page.buildInput().frame.pose.description,'并肩站立');
});

test('an archived guest does not erase the draft and can be removed with explicit confirmation',async()=>{
    const {page,add,hook,env}=groupStudio();
    await page.onLoad({});
    page.field(tap('requirements','保留共同画面'));
    page.field(tap('expression','保留表情'));
    await add('2');
    hook(({path})=>path==='/people/2/profile'?rejection('ACTION_NOT_ALLOWED','请先恢复已归档人物'):undefined);
    env.wx.showModal=o=>o.success({confirm:false});
    await page.load();
    assert.match(page.data.error,/已保留/);
    assert.equal(env.current('OVERALL').cast.length,2);
    env.wx.showModal=o=>o.success({confirm:true});
    await page.load();
    assert.equal(page.buildInput().participants.length,1);
    assert.equal(page.buildInput().participants[0].expression,'保留表情');
    assert.equal(page.buildInput().requirements,'保留共同画面');
});

const galleryEntry = (catalogKey='SUNSET_PAIR',catalogKind='TEMPLATE') =>
    ({mode:'OVERALL',personId:'1',catalogKind,catalogKey,catalogVersion:'v1'});
function catalogStudio() {
    const harness=groupStudio();
    const {env,hook}=harness;
    const source = {
        kind:'TEMPLATE', key:'SUNSET_PAIR', version:'v1', name:'海边日落', participants:[2],
        presets:{scene:'海滩',pose:'两人牵手',composition:'FULL_BODY',hair:'自然卷；短发',clothing:'裙子；短袖',light:'夕阳'},
        availability:'AVAILABLE',image:{url:'/api/catalogs/TEMPLATE/assets/v1/pair.png'}
    };
    const redirects=[];
    env.wx.switchTab=opts=>redirects.push(opts.url);
    env.wx.downloadFile=opts=>opts.success({statusCode:200,tempFilePath:'sample.png'});
    let extra;
    hook(call=>{
        const response=extra?.(call);
        if (response) return response;
        if (call.path==='/catalogs/TEMPLATE/SUNSET_PAIR') return ok(source);
        if (call.path==='/catalogs/TEMPLATE/assets/v1/pair.png/access') return ok({url:'https://example.invalid/pair.png'});
        if (call.path==='/designs/preview' && call.body.template) {
            const {body}=call;
            const adjusted=body.participants.length!==2;
            return ok({
                previewToken:'signed-template',expiresAt:'2099-01-01T00:00:00Z',warnings:adjusted ? ['动作已调整'] : [],
                template:{...body.template,name:source.name,light:body.references.some(ref=>ref.uses.includes('LIGHT'))?'':'夕阳',adjusted},
                frame:{...(!body.references.some(ref=>ref.uses.includes('COMPOSITION')) && {composition:'FULL_BODY'}),scene:{mode:'TEXT',description:'海滩'},
                    pose:{mode:'TEXT',description:adjusted?'独自散步':'两人牵手'},layout:adjusted?'居中':'从左至右依次为 p1、p2。',...body.frame},
                participants:body.participants.map(p=>({name:'同名',hair:{mode:'AI',description:'短发'},clothing:{mode:'AI',description:'上衣'},
                    ...p,items:[],photos:[portrait]})),referenceSummary:body.references,output:body.output
            });
        }
    });
    return {...harness,source,redirects,intercept(handler){extra=handler;}};
}

test('direct template opens the effective preview once and submits only the confirmed sparse choices',async()=>{
    const {page,env}=catalogStudio();
    await page.onLoad({...galleryEntry(),preview:'1'});
    assert.equal(page.data.catalogs.TEMPLATE.url,'sample.png');
    assert.equal(env.calls.find(c=>c.path.endsWith('/access')).params.get('variant'),'DISPLAY');
    const {preview,previewInput,previewFrame}=page.data;
    assert.equal(preview.template.adjusted,true);
    assert.equal(previewFrame.pose.description,'独自散步');
    assert.equal(previewFrame.layout,'居中');
    assert.equal(previewInput.origin,'TEMPLATE');
    assert.deepEqual({...previewInput.template},{key:'SUNSET_PAIR',version:'v1'});
    assert.deepEqual({...previewInput.frame},{ratio:'3:4'});
    assert.equal('hair' in previewInput.participants[0],false);
    assert.equal('clothing' in previewInput.participants[0],false);
    assert.equal(env.calls.some(c=>c.path==='/designs'),false);
    assert.equal(JSON.stringify(env.current('OVERALL')).includes('sample.png'),false);
    await page.submitDesign();
    const submit=env.calls.find(c=>c.path==='/designs');
    assert.equal(submit.body.previewToken,preview.previewToken);
    assert.deepEqual(submit.body.input,previewInput);
    assert.equal(page.data.acceptedId,'77');
});

test('only one role overrides inherited hair across reordering, resume, detach and a fresh template',async()=>{
    const {page,env,add}=catalogStudio();
    await page.onLoad(galleryEntry());
    assert.equal(page.data.preview,null);
    await add('2');
    await page.chooseStyle(select('hair','KEEP'));
    page.movePerson(tap('left'));
    await page.previewDesign();
    assert.equal(page.data.previewFrame.pose.description,'两人牵手');
    assert.equal(page.data.preview.template.adjusted,false);
    assert.equal(page.data.previewFrame.layout,'从左至右依次为 2 · 同名、1 · 同名。');
    const request=page.data.previewInput;
    assert.equal(request.participants[0].roleKey,'p2');
    assert.equal(request.participants[0].hair.mode,'KEEP');
    assert.equal(request.participants[1].hair,undefined);
    assert.ok(request.participants.every(p=>!p.clothing));
    page.closePreview();
    const draftId=page.draft.draftId;
    await page.onLoad({draftId,preview:'1'});
    assert.deepEqual(structuredClone(page.buildInput()),structuredClone(request));
    assert.equal(page.data.preview,null);
    await page.chooseStyle(select('hair','TEMPLATE'));
    assert.equal(page.buildInput().participants[0].hair,undefined);
    await page.chooseStyle(select('hair','AI'));
    page.describe(tap('hair','自然长发'));
    await page.selectPerson(tap('p1'));
    page.clearCatalog(tap('TEMPLATE'));
    const detached=page.buildInput();
    assert.equal(detached.origin,'FREE');
    assert.equal(detached.participants[0].hair.description,'自然长发');
    assert.equal(detached.participants[1].hair.mode,'KEEP');
    assert.equal(detached.participants[1].clothing.mode,'AI');
    await page.onLoad(galleryEntry());
    assert.notEqual(page.draft.draftId,draftId);
    assert.equal(page.buildInput().participants[0].hair,undefined);
    assert.equal(env.drafts.listDrafts('A','1').length,2);
});

test('frame, light, references and wardrobe can be overridden and individually restored',async()=>{
    const {page}=catalogStudio();
    await page.onLoad(galleryEntry());
    page.chooseDirection(select('pose','TEXT'));
    page.describeDirection(tap('pose','背对镜头'));
    await page.chooseStyle(select('composition','PORTRAIT'));
    await page.chooseStyle(select('clothing','KEEP'));
    await page.uploadCommon();
    page.chooseUse(tap('LIGHT'));
    page.chooseUse(tap('SCENE'));
    const explicit=page.buildInput();
    assert.equal(explicit.origin,'TEMPLATE');
    assert.equal(explicit.frame.pose.description,'背对镜头');
    assert.equal(explicit.frame.scene.mode,'REFERENCE');
    assert.equal(explicit.frame.composition,'PORTRAIT');
    assert.equal(explicit.participants[0].clothing.mode,'KEEP');
    assert.equal(explicit.participants[0].hair,undefined);
    page.chooseDirection(select('scene','TEMPLATE'));
    page.chooseDirection(select('pose','TEMPLATE'));
    await page.chooseStyle(select('composition','TEMPLATE'));
    await page.chooseStyle(select('clothing','TEMPLATE'));
    const inherited=page.buildInput();
    assert.deepEqual(Array.from(inherited.references[0].uses),['LIGHT']);
    assert.deepEqual({...inherited.frame},{ratio:'3:4'});
    assert.equal(inherited.participants[0].clothing,undefined);
    page.chooseUse(tap('COMPOSITION'));
    await page.previewDesign();
    assert.equal(page.data.preview.template.light,'');
    assert.equal(page.data.previewFrame.composition,undefined);
});

test('retired and superseded catalog entries keep the draft, allow reselect and never auto-submit',async()=>{
    const {page,env,source,redirects}=catalogStudio();
    source.version='v2';
    await page.onLoad({...galleryEntry(),preview:'1'});
    const draftId=page.draft.draftId;
    assert.match(page.data.catalogs.TEMPLATE.warning,/更新/);
    await page.previewDesign();
    assert.match(page.data.error,/更新/);
    source.version='v1';
    source.availability='UNAVAILABLE';
    await page.onPullDownRefresh();
    page.reselectCatalog();
    assert.deepEqual(redirects,['/pages/design/index']);
    assert.equal(env.current('OVERALL').template.version,'v1');
    assert.throws(()=>page.buildInput(),/下架/);
    source.availability='AVAILABLE';
    await page.onPullDownRefresh();
    assert.equal(page.data.catalogs.TEMPLATE.warning,'');
    assert.equal(page.draft.draftId,draftId);
    assert.equal(env.calls.some(c=>c.path.startsWith('/designs')),false);
});

test('missing photos block direct preview without losing a valid template',async()=>{
    const {page,env,intercept}=catalogStudio();
    intercept(c=>c.path==='/people/1/photos' ? ok({photos:[]}) : undefined);
    await page.onLoad({...galleryEntry(),preview:'1'});
    assert.match(page.data.notice,/照片/);
    assert.equal(env.calls.some(c=>c.path.startsWith('/designs')),false);
    page.addPhoto();
    assert.deepEqual(env.navigation,['/pages/photos/index']);
    assert.equal(env.current('OVERALL').template.key,'SUNSET_PAIR');
});

test('catalog directions enforce count, clear cleanly and do not become templates',async()=>{
    const {page,add,intercept}=catalogStudio();
    intercept(c=>{
        const match=c.path.match(/^\/catalogs\/(POSE|SCENE)\/(\w+)$/);
        if(match) return ok({kind:match[1],key:match[2],version:'v1',name:'示例',participants:[1],presets:{},availability:'AVAILABLE'});
    });
    await page.onLoad(galleryEntry('STAND','POSE'));
    assert.deepEqual({...page.buildInput().frame.pose},{mode:'CATALOG',key:'STAND',version:'v1'});
    await add('2');
    assert.throws(()=>page.buildInput(),/人数/);
    page.chooseDirection(select('pose','AI'));
    assert.equal(page.data.catalogs.POSE,null);
    assert.equal(page.buildInput().frame.pose.mode,'AI');
    await page.onLoad(galleryEntry('CAFE','SCENE'));
    assert.equal(page.buildInput().frame.scene.key,'CAFE');
    page.clearCatalog(tap('SCENE'));
    assert.equal(page.data.catalogs.SCENE,null);
    assert.equal(page.buildInput().frame.scene,undefined);
});

test('v2 text scene keeps its description in the studio and sends only key and version to preview and submit',async()=>{
    const {page,env,intercept,add}=catalogStudio();
    const scene = {kind:'SCENE',key:'WUGONG',version:'v2',name:'武功山 · 草甸山脊',participants:[1,2,3,4],
        presets:{scene:'晨光映亮草甸，山径沿着山脊延伸。'},availability:'AVAILABLE',image:null};
    intercept(c=>c.path==='/catalogs/SCENE/WUGONG' ? ok(scene) : undefined);
    await page.onLoad({...galleryEntry('WUGONG','SCENE'), catalogVersion:'v2'});
    assert.equal(page.data.catalogs.SCENE.textScene,true);
    assert.equal(page.data.catalogs.SCENE.presets.scene,scene.presets.scene);
    assert.equal(page.data.catalogs.SCENE.warning,'');
    await add('2');
    await page.previewDesign();
    const selected = {mode:'CATALOG',key:'WUGONG',version:'v2'};
    assert.deepEqual(structuredClone(page.data.previewInput.frame.scene),selected);
    await page.submitDesign();
    const submit = env.calls.find(c=>c.path==='/designs');
    assert.deepEqual(structuredClone(submit.body.input.frame.scene),selected);
    assert.equal(env.calls.some(c=>c.path.startsWith('/catalogs/') && c.path.endsWith('/access')),false);
});

test('failed or late template reads cannot cause a free design or open another person’s preview',async()=>{
    const {page,env,intercept,source}=catalogStudio();
    const route='/catalogs/TEMPLATE/SUNSET_PAIR';
    intercept(c=>c.path===route ? rejection('UNAVAILABLE','读取失败',503) : undefined);
    await page.onLoad({...galleryEntry(),preview:'1'});
    assert.match(page.data.catalogs.TEMPLATE.warning,/下拉刷新/);
    assert.throws(()=>page.buildInput(),/下拉刷新/);
    const previousDraft=page.draft;
    let release;
    intercept(c=>c.path===route ? new Promise(resolve=>{release=resolve;}) : undefined);
    const reading=page.onPullDownRefresh();
    await new Promise(resolve=>setImmediate(resolve));
    env.storage.writeStored('current-person','2');
    release(ok(source));
    await reading;
    assert.equal(env.calls.some(c=>c.path.startsWith('/designs')),false);
    assert.equal(page.draft,previousDraft);
    assert.equal(env.current('OVERALL'),null);
});

test('group count and variation belong to the frame, survive drafts and cannot bypass a lower cap',async()=>{
    const {page,env,hook,add}=groupStudio();
    let counts=[1,2,4,6];
    hook(({path})=>path==='/studio/capabilities' ? ok({maxParticipants:4,outputCounts:counts,ratios:['3:4']}) : undefined);
    await page.onLoad({});
    for (const n of ['2','3','4']) await add(n);
    assert.deepEqual(structuredClone(page.buildInput().output),{count:1});
    for (const [count,variation] of [[2,'SAME_PLAN'],[4,'POSE_VARIANTS'],[6,'FREE_SERIES']]) {
        page.chooseCount(tap(String(count)));
        page.chooseVariation(tap(variation));
        await page.previewDesign();
        assert.equal(page.data.previewInput.participants.length,4);
        assert.deepEqual(structuredClone(page.data.previewInput.output),{count,variation});
        page.closePreview();
    }
    assert.equal(env.current('OVERALL').output.variation,'FREE_SERIES');
    counts=[1,2];
    await page.load();
    assert.equal(page.data.outputUnavailable,true);
    page.chooseCount(tap('4'));
    await page.previewDesign();
    assert.match(page.data.error,/张数/);
    assert.equal(env.calls.filter(c=>c.path==='/designs/preview').length,3);
    page.chooseCount(tap('2'));
    await page.previewDesign();
    assert.equal(page.data.previewInput.output.count,2);
    page.chooseCount(tap('1'));
    assert.equal(page.data.previewInput,null);
    assert.deepEqual(structuredClone(page.buildInput().output),{count:1});
});
test('a changed output in the preview cannot be submitted',async()=>{
    const {page,hook,env}=groupStudio();
    hook(({path,body})=>path==='/designs/preview' ? ok({previewToken:'wrong',participants:body.participants,output:{count:2,variation:'SAME_PLAN'}}) : undefined);
    await page.onLoad({});
    await page.previewDesign();
    assert.match(page.data.error,/张数/);
    await page.submitDesign();
    assert.ok(!env.calls.some(c=>c.path==='/designs'));
});

test('continue from third image keeps source roles and sparse settings across edits, roster changes and drafts',async()=>{
    const {env,page,hook,add}=groupStudio();
    const entry={sourceGroupId:'901',sourceShotId:'904',personId:'1'};
    let available=true;
    hook(({path,body})=>{
        if (path==='/designs/901') return ok({groupId:'901',shots:[1,2,3,4].map(i=>({
            shotId:String(901+i),position:i,status:'SUCCEEDED',outputFileId:String(10+i),actions:available?['CONTINUE']:[]
        })),participants:[{roleKey:'p3',personId:'2'},{roleKey:'p1',personId:'1'}]});
        if (path==='/designs/preview') return ok({previewToken:'proof',source:{...body.source,outputFileId:'13'},
            participants:body.participants.map(p=>({...p,photos:[portrait]})),output:body.output,referenceSummary:[]});
    });
    await page.onLoad(entry);
    assert.equal(page.data.source.position,3);
    assert.equal(page.data.editing,'p3');
    page.chooseGaze(tap('看向远处'));
    await page.previewDesign();
    const input=page.data.previewInput;
    assert.equal(input.origin,'CONTINUE');
    assert.equal(input.source.shotId,'904');
    assert.equal(input.participants[0].gaze,'看向远处');
    assert.ok(input.participants.every(p=>!p.hair && !p.clothing));
    assert.deepEqual(Object.keys(input.frame),['ratio']);
    page.closePreview();
    await page.chooseStyle(select('hair','KEEP'));
    await add('3');
    assert.equal(page.data.editing,'p4');
    assert.ok(!page.data.options.hair.some(o=>o.id==='SOURCE'));
    assert.equal(page.buildInput().participants[2].clothing.mode,'AI');
    page.onHide();
    const draftId=page.draft.draftId;
    await page.onLoad({draftId});
    assert.equal(page.buildInput().participants[0].hair.mode,'KEEP');
    assert.equal(page.buildInput().participants.length,3);
    available=false;
    await page.load();
    assert.equal(page.data.ready,false);
    assert.equal(page.data.source,null);
    assert.match(page.data.error,/原图不可用/);
});

function poseStudio() {
    const harness = catalogStudio();
    const {env,page,intercept} = harness;
    const scene = {kind:'SCENE',key:'WUGONG',version:'v2',name:'武功山 · 草甸山脊',participants:[1,2,3,4],
        category:'LANDMARK',presets:{scene:'山脊'},availability:'AVAILABLE',image:null};
    const pose = {kind:'POSE',key:'RIDGE_PAIR',version:'v3',name:'一前一后沿山脊走',participants:[2],category:'HIKING',
        roles:[{key:'p1',label:'左前领路'},{key:'p2',label:'右后跟随'}],
        presets:{pose:'沿山径行走',styles:'RELAXED,CINEMATIC',requires:'山径',source:'TEXT'},availability:'AVAILABLE',image:null};
    const scenes = [scene,{...scene,key:'LAKE',name:'湖边',presets:{scene:'湖边草地'}}];
    const list = [];
    let route, returned = false;
    env.wx.navigateTo = next=>{ route = next; };
    env.wx.navigateBack = ()=>{ returned = true; };
    intercept(({path,params,body,method})=>{
        if (path === '/studio/capabilities') return ok({maxParticipants:4,outputCounts:[1,2],ratios:['3:4']});
        if (path === '/catalogs/SCENE/categories') return ok(['LANDMARK']);
        if (['/catalogs/SCENE','/catalogs/POSE','/catalog-favorites'].includes(path)) {
            list.push({path,...Object.fromEntries(params)});
            const items = path.endsWith('SCENE') ? scenes : [{...pose,recommended:params.get('sceneKey')==='WUGONG'}];
            return ok({items,total:items.length,page:1,pageSize:20});
        }
        if (path === '/catalogs/POSE/'+pose.key) return ok({...pose});
        if (path.startsWith('/catalogs/SCENE/')) return ok(scenes.find(item=>path.endsWith('/'+item.key)));
        if (path === '/catalog-favorites/POSE/RIDGE_PAIR') {
            pose.favorited = method==='PUT';
            return ok({favorited:pose.favorited});
        }
        if (path === '/designs/preview' && body.frame.pose?.mode==='CATALOG') {
            const layout = body.frame.pose.roleOrder.map((key,i)=>pose.roles[i].label+'（'+key+'）').join('、');
            return ok({previewToken:'position-token',expiresAt:'2099-01-01T00:00:00Z',warnings:[],
                participants:body.participants.map(p=>({...p,name:'同名',items:[],photos:[portrait]})),
                frame:{...body.frame,layout,pose:{mode:'TEXT',description:pose.presets.pose}},
                referenceSummary:body.references,output:body.output});
        }
    });
    async function open(kind) {
        returned = false;
        route = null;
        page.pickCatalog(tap(kind));
        page.onHide();
        const url = new URL(route.url,'https://offline');
        assert.equal(url.pathname,'/pages/design/picker');
        const picker = env.picker();
        picker.getOpenerEventChannel = ()=>({emit:(event,item)=>route.events[event](item)});
        picker.onLoad(Object.fromEntries(url.searchParams));
        await picker.onShow();
        assert.equal(picker.data.error,'');
        return picker;
    }
    async function choose(picker,key) {
        await picker.detail(tap(key));
        picker.create();
        assert.ok(returned);
        picker.onUnload();
        await page.onShow();
        assert.equal(page.data.error,'');
    }
    return {...harness,pose,open,choose,list};
}

test('studio picker keeps one draft, prioritizes the selected scene, supports text poses and swaps positions independently',async()=>{
    const {page,env,add,open,choose,list} = poseStudio();
    await page.onLoad({});
    const draftId = page.draft.draftId;
    await add('2');
    await page.chooseStyle(select('hair','AI'));
    page.describe(tap('hair','短发'));
    await page.chooseStyle(select('clothing','KEEP'));
    const cast = structuredClone(page.buildInput().participants);
    await choose(await open('SCENE'),'WUGONG');
    const picker = await open('POSE');
    assert.deepEqual(list.at(-1),{path:'/catalogs/POSE',page:'1',pageSize:'6',participants:'2',sceneKey:'WUGONG',scope:'recommended',personId:'1'});
    assert.equal(picker.data.sceneName,'武功山 · 草甸山脊');
    assert.equal(picker.data.items[0].recommended,true);
    assert.equal(picker.data.items[0].textPose,true);
    const apply=(scope,filters={})=>picker.changeFilters({detail:{scope,filters}});
    await apply('all');
    assert.equal(list.at(-1).sceneKey,undefined);
    assert.equal(picker.data.items[0].recommended,false);
    await apply('featured');
    assert.equal(list.at(-1).sceneKey,'WUGONG');
    const filters={category:'HIKING',style:'CINEMATIC,RELAXED'};
    await apply('all',filters);
    assert.deepEqual(list.at(-1),{path:'/catalogs/POSE',page:'1',pageSize:'20',participants:'2',
        sceneKey:'WUGONG',scope:'recommended',personId:'1',range:'all',...filters});
    await picker.detail(tap('RIDGE_PAIR'));
    assert.equal(picker.data.detail.poseSource,'文字示范');
    assert.deepEqual(structuredClone(picker.data.presets),[{label:'场地与道具',value:'山径'},{label:'适合风格',value:'松弛感 · 电影感'}]);
    await picker.favorite();
    picker.close();
    await apply('favorites',filters);
    assert.deepEqual(list.at(-1),{path:'/catalogs/POSE',page:'1',pageSize:'20',participants:'2',
        sceneKey:'WUGONG',scope:'recommended',personId:'1',range:'favorites',...filters});
    await choose(picker,'RIDGE_PAIR');
    assert.equal(page.draft.draftId,draftId);
    assert.equal(env.drafts.listDrafts('A','1').length,1);
    assert.equal(page.data.catalogs.POSE.poseSource,'文字示范');
    assert.equal(page.data.catalogs.SCENE.key,'WUGONG');
    assert.equal(env.calls.some(c=>c.path.startsWith('/catalogs/') && c.path.endsWith('/access')),false);
    assert.deepEqual(Array.from(page.data.positions,row=>row.roleKey),['p1','p2']);
    page.chooseCount(tap('2'));
    page.chooseVariation(tap('POSE_VARIANTS'));
    await page.previewDesign();
    assert.equal(page.data.previewFrame.layout,'左前领路（1 · 同名）、右后跟随（2 · 同名）');
    page.assignPosition(tap('0',1));
    assert.equal(page.data.needsPreview,true);
    await page.submitDesign();
    assert.ok(!env.calls.some(c=>c.path==='/designs'));
    await page.previewDesign();
    assert.equal(page.data.previewFrame.layout,'左前领路（2 · 同名）、右后跟随（1 · 同名）');
    page.closePreview();
    await choose(await open('SCENE'),'LAKE');
    const next = await open('POSE');
    assert.equal(list.at(-1).sceneKey,'LAKE');
    next.onUnload();
    await page.onShow();
    await page.onLoad({personId:'1',draftId});
    const input = page.buildInput();
    assert.deepEqual(structuredClone(input.participants),cast);
    assert.deepEqual(structuredClone(input.frame.pose),{mode:'CATALOG',key:'RIDGE_PAIR',version:'v3',roleOrder:['p2','p1']});
    assert.equal(input.frame.scene.key,'LAKE');
    assert.equal(input.output.variation,'POSE_VARIANTS');
    await page.previewDesign();
    await page.submitDesign();
    assert.deepEqual(structuredClone(env.calls.find(c=>c.path==='/designs').body.input),structuredClone(input));
});

test('pose first, independent removals, common upload conflicts and retired assets preserve the other inputs',async()=>{
    const {env,page,add,open,choose,pose} = poseStudio();
    await page.onLoad({...galleryEntry('RIDGE_PAIR','POSE'),catalogVersion:'v3'});
    assert.match(page.data.catalogWarnings.POSE,/人数/);
    await add('2');
    page.assignPosition(tap(0,1));
    await choose(await open('SCENE'),'WUGONG');
    await page.uploadCommon();
    page.chooseUse(tap('LIGHT'));
    page.chooseUse(tap('POSE'));
    await page.previewDesign();
    assert.match(page.data.error,/动作来源重复/);
    assert.ok(!env.calls.some(c=>c.path==='/designs/preview'));
    assert.equal(page.data.input.pose.key,pose.key);
    page.chooseUse(tap('POSE'));
    page.chooseUse(tap('SCENE'));
    assert.throws(()=>page.buildInput(),/场景来源重复/);
    page.clearCatalog(tap('SCENE'));
    assert.equal(page.buildInput().frame.scene.mode,'REFERENCE');
    assert.deepEqual(Array.from(page.buildInput().frame.pose.roleOrder),['p2','p1']);
    page.chooseUse(tap('SCENE'));
    await choose(await open('SCENE'),'WUGONG');
    pose.version='v4';
    await page.onPullDownRefresh();
    assert.throws(()=>page.buildInput(),/更新/);
    page.clearCatalog(tap('POSE'));
    assert.equal(page.buildInput().frame.pose,undefined);
    assert.equal(page.buildInput().frame.scene.key,'WUGONG');
    assert.deepEqual(Array.from(page.buildInput().references[0].uses),['LIGHT']);
});

test('replacing a participant keeps surviving positions and a late picker cannot cross people',async()=>{
    const {page,env,add,open,choose}=poseStudio();
    await page.onLoad({});
    await add('2');
    await choose(await open('POSE'),'RIDGE_PAIR');
    page.assignPosition(tap(0,1));
    await page.excludePerson();
    assert.throws(()=>page.buildInput(),/人数/);
    await add('3');
    assert.deepEqual(Array.from(page.buildInput().frame.pose.roleOrder),['p3','p1']);
    page.movePerson(tap('left'));
    assert.deepEqual(Array.from(page.data.positions,p=>p.index),[0,1]);
    const picker=await open('SCENE');
    await picker.detail(tap('WUGONG'));
    env.storage.rememberPersonId('A','2');
    picker.create();
    picker.getOpenerEventChannel().emit('choose',picker.data.detail);
    await page.onShow();
    assert.equal(page.data.ready,false);
    assert.equal(env.drafts.listDrafts('A','1')[0].form.scene,undefined);
    assert.equal(env.drafts.listDrafts('A','2').length,0);
});

test('three and four person poses from the catalogue use every position once without reordering the cast', async()=>{
    const catalog=JSON.parse(readFileSync('../server/src/main/resources/studio-catalog/v3/catalog.json','utf8'));
    for (const count of [3,4]) {
        const {page,add,open,choose,pose}=poseStudio();
        Object.assign(pose,catalog.find(item=>item.participants[0]===count));
        await page.onLoad({});
        for (let i=2;i<=count;i++) await add(String(i));
        const people=structuredClone(page.buildInput().participants);
        await choose(await open('POSE'),pose.key);
        assert.deepEqual(Array.from(page.data.positions,row=>row.label),pose.roles.map(row=>row.label));
        page.assignPosition(tap('0',count-1));
        page.assignPosition(tap('1',0));
        await page.previewDesign();
        const {frame,participants}=page.data.previewInput;
        assert.deepEqual(structuredClone(participants),people);
        assert.deepEqual(Array.from(frame.pose.roleOrder),count===3?['p3','p1','p2']:['p4','p1','p3','p2']);
        assert.ok(page.data.previewFrame.layout.includes(pose.roles[0].label+'（'+count+' · 同名）'));
    }
});

test('a picker result from another account cannot modify a draft even with the same person id',async()=>{
    const {page,env,open}=poseStudio();
    await page.onLoad({});
    const picker=await open('SCENE');
    await picker.detail(tap('WUGONG'));
    env.session.saveSession({account:{id:'B',defaultPersonId:'1'},token:'new',expiresAt:'2099-01-01'});
    picker.getOpenerEventChannel().emit('choose',picker.data.detail);
    await page.onShow();
    assert.equal(page.data.ready,false);
    assert.equal(env.drafts.listDrafts('A','1')[0].form.scene,undefined);
    assert.equal(env.drafts.listDrafts('B','1').length,0);
});

test('picker handles encoded and already decoded scene names containing a literal percent',()=>{
    const picker=environment().picker();
    const label='100% 自然';
    for (const sceneName of [encodeURIComponent(label),label]) {
        picker.onLoad({kind:'POSE',participants:'2',sceneKey:'WUGONG',sceneName});
        assert.equal(picker.data.sceneName,label);
    }
});

test('editor keeps an unconfirmed material change out of drafts and recent items even across a picker round trip',async()=>{
    const {page,env,add}=poseStudio();
    await page.onLoad({});
    await add('2');
    const before=structuredClone(env.current('OVERALL'));
    const pose={detail:{kind:'POSE',key:'RIDGE_PAIR',version:'v3',name:'双人徒步',url:''}};
    await page.openPanel(tap('POSE'));
    await page.chooseMaterial(pose);
    assert.equal(page.data.input.pose.key,'RIDGE_PAIR',page.data.error);
    page.onHide();await page.onShow();
    assert.deepEqual(env.current('OVERALL'),before);
    page.cancelPanel();
    assert.equal(page.data.input.pose,undefined);
    assert.equal(env.storage.readStored('studio-recent:1:POSE'),null);
    assert.ok(!env.calls.some(c=>c.path.endsWith('/material-uses')));
    await page.openPanel(tap('POSE'));await page.chooseMaterial(pose);
    page.applyPanel();
    assert.equal(page.data.tool,'');
    assert.equal(env.current('OVERALL').pose.key,'RIDGE_PAIR');
    assert.deepEqual(env.storage.readStored('studio-recent:1:POSE'),[{key:'RIDGE_PAIR',version:'v3'}]);
    assert.equal(page.data.positions.length,2);
    await page.openPanel(tap('POSE'));
    page.applyPanel();
    await new Promise(resolve=>setImmediate(resolve));
    const uses=env.calls.filter(c=>c.path.endsWith('/material-uses'));
    assert.deepEqual(uses.map(c=>[c.method,c.path]),[['POST','/people/1/material-uses']]);
    assert.deepEqual(structuredClone(uses[0].body.items),[{kind:'POSE',key:'RIDGE_PAIR',version:'v3'}]);
    assert.equal(env.calls.filter(c=>c.path.startsWith('/designs')).length,0);
});

test('two material types coexist for one person and cancelling another person’s change restores the originating role',async()=>{
    const {page,env,add}=groupStudio();
    await page.onLoad({});await add('2');
    const hair={kind:'HAIR',key:'9',version:'3',name:'自然短碎发',url:'https://example.invalid/hair'};
    const outfit={kind:'OUTFIT',key:'10',version:'8',name:'蓝衬衫',url:'https://example.invalid/outfit'};
    for(const detail of [hair,outfit]){
        await page.openPanel(tap(detail.kind));await page.chooseMaterial({detail});page.applyPanel();
    }
    await new Promise(resolve=>setImmediate(resolve));
    const uses=env.calls.filter(c=>c.path.endsWith('/material-uses'));
    assert.deepEqual(uses.map(c=>[c.path,c.body.items[0].kind]),[
        ['/people/2/material-uses','HAIR'],['/people/2/material-uses','OUTFIT']
    ]);
    assert.deepEqual(env.storage.readStored('studio-recent:2:HAIR'),[{key:'9',version:'3'}]);
    assert.equal(env.storage.readStored('studio-recent:1:HAIR'),null);
    const [,second]=page.buildInput().participants;
    assert.equal(second.hair.key,'9');
    assert.equal(second.clothing.inspiration.key,'10');
    assert.deepEqual(Array.from(page.data.summary.groups[1].rows,x=>x.value),[hair.name,outfit.name]);
    const before=structuredClone(env.current('OVERALL'));
    await page.openPanel(tap('assets'));
    await page.openPanel({currentTarget:{dataset:{id:'HAIR',role:'p1'}}});
    await page.chooseMaterial({detail:hair});
    assert.equal(page.data.input.hairstyleId,'9');
    page.cancelPanel();
    assert.deepEqual(env.current('OVERALL'),before);
    assert.equal(page.data.editing,'p2');
    assert.equal(page.buildInput().participants[0].hair.mode,'KEEP');
    assert.doesNotMatch(JSON.stringify(before),/https:/);
    await page.openPanel(tap('HAIR'));
    page.clearReference(tap('HAIR'));
    page.applyPanel();
    assert.equal(page.data.hairRef,null);
    assert.equal(page.data.outfitRef.name,outfit.name);
    assert.equal(page.buildInput().participants[1].clothing.inspiration.key,'10');
});

test('a queued receipt leaves the editor ready, subsequent updates and progress do not modify the previous request',async()=>{
    const {page,env,hook}=groupStudio();
    let submissions=0;
    hook(({path})=>{
        if(path==='/designs')return ok({groupId:String(++submissions),status:submissions===1?'RUNNING':'WAITING'});
        if(path.endsWith('/rounds'))return ok({items:[],page:1,pageSize:6,total:0});
    });
    await page.onLoad({});
    page.field(tap('requirements','第一轮'));
    await page.previewDesign();await page.submitDesign();
    const first=env.calls.find(c=>c.path==='/designs');
    assert.equal(page.data.ready,true);assert.equal(page.data.pending,false);
    assert.equal(page.data.roundAnchor,'1');
    assert.equal(page.data.input.requirements,'第一轮');
    assert.equal(page.draft.transient,true);
    page.field(tap('requirements','换个动作'));
    page.taskProgress({detail:{ahead:1}});
    assert.equal(page.data.ahead,1);
    assert.equal(page.data.input.requirements,'换个动作');
    assert.equal(page.draft.transient,false);
    await page.previewDesign();await page.submitDesign();
    assert.equal(submissions,2);
    assert.equal(page.data.ready,true);
    assert.equal(page.data.roundAnchor,'2');
    assert.equal(first.body.input.requirements,'第一轮');
    assert.deepEqual(env.navigation,[]);
});

test('output settings opened from preview return on cancel and only changed counts request a new preview',async()=>{
    const {page,env,hook}=groupStudio();
    hook(({path})=>path==='/studio/capabilities'?ok({maxParticipants:4,outputCounts:[1,2,4],ratios:['3:4']}):undefined);
    await page.onLoad({});
    await page.previewDesign();
    const initial=page.data.preview;
    const requests=()=>env.calls.filter(c=>c.path==='/designs/preview').length;
    await page.openPanel(tap('output'));
    assert.equal(page.data.preview,null);
    page.chooseCount(tap('2'));
    await page.submitDesign();
    assert.equal(env.calls.some(c=>c.path==='/designs'),false);
    page.cancelPanel();
    assert.equal(page.data.preview,initial);
    assert.equal(page.data.input.output.count,1);
    await page.openPanel(tap('output'));await page.applyPanel();
    assert.equal(requests(),1);
    await page.openPanel(tap('output'));
    page.chooseCount(tap('4'));
    page.chooseVariation(tap('POSE_VARIANTS'));
    await page.applyPanel();
    assert.deepEqual(structuredClone(page.data.preview.output),{count:4,variation:'POSE_VARIANTS'});
    assert.equal(requests(),2);
    assert.equal(env.calls.some(c=>c.path==='/designs'),false);
});

test('photo management updates the avatar even if a separate person edit is cancelled',async()=>{
    const env=environment(),{page}=env;
    env.photos=[];
    await page.onLoad({});
    await page.openPanel(tap('person'));
    page.field(tap('expression','微笑'));
    page.addPhoto();
    page.onHide();
    env.photos=[portrait];
    await page.onShow();
    assert.equal(page.data.photoCount,1);
    assert.equal(page.data.input.expression,'微笑');
    page.cancelPanel();
    assert.notEqual(page.data.input.expression,'微笑');
    assert.equal(page.data.photoCount,1);
    assert.equal(page.data.cover.url,page.data.faces['1']);
    assert.ok(page.data.cover.url);
});

test('cancelling the reference shortcut leaves a usable draft without an implicit upload requirement',async()=>{
    const {page,env}=groupStudio();
    await page.onLoad({origin:'REFERENCE'});
    assert.equal(page.data.tool,'reference');
    const before=structuredClone(env.current('OVERALL'));
    await page.uploadCommon();
    page.chooseUse(tap('HAIR'));
    page.cancelPanel();
    assert.deepEqual(env.current('OVERALL'),before);
    assert.equal(page.buildInput().origin,'FREE');
    assert.equal(page.buildInput().references.length,0);
});

test('selecting a pending material reuses the tile download after applying and ignores replaced choices', async () => {
    const {page,env}=groupStudio();
    await page.onLoad({});
    let release;
    const hair={kind:'HAIR',key:'9',version:'3',name:'自然短碎发',url:''};
    page.selectComponent=()=>({pendingCover:key=>{
        assert.equal(key,'9');
        return new Promise(resolve=>release=resolve);
    }});
    await page.openPanel(tap('HAIR'));
    await page.chooseMaterial({detail:hair});
    assert.equal(page.data.hairRef.name,hair.name);
    page.applyPanel();
    assert.equal(page.data.tool,'');
    release('local-hair');
    await new Promise(resolve=>setImmediate(resolve));
    assert.equal(page.data.hairRef.url,'local-hair');
    assert.equal(page.data.cover.url,'local-hair');
    assert.doesNotMatch(JSON.stringify(env.current('OVERALL')),/local-hair/);
    await page.openPanel(tap('HAIR'));
    await page.chooseMaterial({detail:hair});
    await page.chooseMaterial({detail:{...hair,version:'4',url:'local-new'}});
    release('stale-cover');
    await new Promise(resolve=>setImmediate(resolve));
    assert.equal(page.data.hairRef.url,'local-new');
});

test('a pending outfit cover cannot cross roles or update an unloaded editor',async()=>{
    const {page,add}=groupStudio();
    await page.onLoad({});
    await add('2');
    const outfit={kind:'OUTFIT',key:'10',version:'8',name:'蓝衬衫',url:''};
    const pending=[];
    page.selectComponent=()=>({pendingCover:()=>new Promise(resolve=>pending.push(resolve))});
    await page.openPanel(tap('OUTFIT'));
    await page.chooseMaterial({detail:outfit});
    await page.selectPerson(tap('p1'));
    await page.chooseMaterial({detail:outfit});
    pending[0]('other-role');
    await new Promise(resolve=>setImmediate(resolve));
    assert.equal(page.data.outfitRef.url,'');
    page.onUnload();
    pending[1]('after-unload');
    await new Promise(resolve=>setImmediate(resolve));
    assert.equal(page.data.outfitRef.url,'');
});

test('wardrobe choices are usable before slow covers, including an item already selected', async () => {
    const env = environment();
    const { page } = env;
    const downloads = [];
    env.wx.downloadFile = options => downloads.push(options);
    const draw = page.setData.bind(page);
    page.setData = patch => {
        for (const [key, value] of Object.entries(patch)) {
            const part = key.match(/^(dresses|stagedDresses|selectedDresses)\[(\d+)\]\.(url|coverLoading)$/);
            if (part) page.data[part[1]][part[2]][part[3]] = value;
            else draw({[key]: value});
        }
    };
    const draftId = env.seed('OUTFIT', {clothing: savedClothing});
    await page.onLoad({ mode: 'OUTFIT', draftId });
    env.intercept = ({path}) => path === '/people/1/dresses' ? ok({
        page: 1, pageSize: 20, total: 2, items: ['20','21'].map(id => ({...dress(id), images:[{fileId:id}]}))
    }) : undefined;
    await page.openDressPicker();
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(page.data.busy, false);
    assert.equal(page.data.dresses[1].name, '衣物 21');
    page.dress(tap('21'));
    assert.equal(downloads.length, 2);
    downloads[1].success({statusCode: 200, tempFilePath: 'ready'});
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(page.data.dresses[0].coverLoading, true);
    assert.equal(page.data.dresses[1].url, 'ready');
    assert.equal(page.data.stagedDresses.at(-1).url, 'ready');
    downloads[0].fail({});
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(page.data.dresses[0].coverLoading, false);
    assert.equal(page.data.dresses[1].url, 'ready');
});
