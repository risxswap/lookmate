import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import ts from 'typescript';

function applyPatch(data,patch) {
  for (const [key,value] of Object.entries(patch)) {
    const match=/^items\[(\d+)\](?:\.(\w+))?$/.exec(key);
    if (!match) data[key]=value;
    else if (match[2]) data.items[match[1]][match[2]]=value;
    else data.items[match[1]]=value;
  }
}

const source = path.resolve('src');

class MockApiError extends Error {
  constructor(code) { super(code); this.detail = { code }; }
}

function designPage(api, request = async () => undefined, displayUrl = async url => url, { forgetReferenceImage, requireAccount, currentPersonId = () => '1', scope = 'all', ...wxMethods } = {}) {
  let definition;
  const modules = new Map();
  const mocks = {
    'lib/auth.ts': { getAccount: () => ({ id: 'account' }), requireAccount: requireAccount ?? (async () => ({ id: 'account' })) },
    'lib/api.ts': { api },
    'lib/current-person.ts': {
      currentPersonId, currentPersonScope: () => 'account:' + currentPersonId(),
      selectPerson: async id => ({ currentPerson: { id, name: '我', status: 'ACTIVE' } })
    },
    'lib/request.ts': { request, ApiError: MockApiError },
    'lib/files.ts': { displayUrl, forgetReferenceImage, catalogThumbnail: url => displayUrl(url, 'THUMBNAIL') }
  };
  function load(name) {
    const file = path.resolve(source, name.endsWith('.ts') ? name : `${name}.ts`);
    const relative = path.relative(source, file);
    if (mocks[relative]) return mocks[relative];
    if (modules.has(file)) return modules.get(file).exports;
    const module = { exports: {} };
    modules.set(file, module);
    const compiled = ts.transpileModule(fs.readFileSync(file, 'utf8'), {
      compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS }
    }).outputText;
    vm.runInNewContext(`(function(require, module, exports) { ${compiled}\n})`, {
      Page: value => { definition = value; }, wx: { stopPullDownRefresh() {}, ...wxMethods }, Error, Date, console
    })(specifier => load(path.relative(source, path.resolve(path.dirname(file), specifier))), module, module.exports);
    return module.exports;
  }
  load('pages/design/index');
  return { ...definition, openCatalog: load('features/catalog').openCatalog, data: {...structuredClone(definition.data),scope}, setData(values) { applyPatch(this.data, values); } };
}

const hair = id => ({
  id, name: id, version: '1', length: 'SHORT', bangs: 'NONE', texture: 'STRAIGHT',
  description: '', careAdvice: '', images: [{ id: `image-${id}`, angle: 'FRONT', url: `https://images.example/${id}` }],
  availability: 'AVAILABLE', favorited: false, favoritedAt: null
});
const pageResult = (items, page = 1, total = items.length) => ({ items, page, pageSize: 20, total });
const applyFilters = (page, scope, filters = {}) => page.changeFilters({detail:{scope,filters}});
const modeEvent = id => ({ currentTarget: { dataset: { id } }, detail: {} });

test('creation menu separates free design, matching specialties and viewing examples from selecting a reference', async () => {
  const routes = [];
  let profiles = 0;
  const page = designPage({
    hairstyles: async () => pageResult([hair('short')]),
    inspirations: async () => pageResult([]),
    profile: async () => { profiles++; return { gender: 'MALE' }; }
  }, undefined, undefined, { navigateTo: ({url}) => routes.push(url) });
  await page.onShow();
  const choose = async entry => {
    page.openCreate();
    assert.equal(page.data.createOpen, true);
    await page.chooseCreate(modeEvent(entry));
    assert.equal(page.data.createOpen, false);
    await page.chooseCreate(modeEvent(entry));
  };
  await choose('free');
  assert.equal(page.data.mode, 'HAIRSTYLE');
  await choose('HAIRSTYLE');
  await page.mode(modeEvent('OUTFIT'));
  await choose('HAIRSTYLE');
  await choose('OUTFIT');
  assert.equal(profiles, 0);
  await choose('OVERALL');
  assert.equal(page.data.mode, 'OVERALL');
  assert.equal(page.data.overallExampleGender, 'MALE');
  await choose('free');
  assert.equal(profiles, 1);
  assert.deepEqual(routes, ['OVERALL','HAIRSTYLE','OUTFIT','OVERALL'].map(mode =>
    '/pages/design-create/index?mode=' + mode + '&personId=1'));
});

test('dismissing the design menu preserves the filtered gallery and ignores stale taps and person changes', async () => {
  let person = '1', reads = 0;
  const routes = [];
  const page = designPage({
    hairstyles: async () => { reads++; return pageResult([hair('short')]); }
  }, async () => {
    reads++;
    return {...pageResult([catalogItem('HAIR','short',hair('short'))]),batch:'1',release:'lm1'};
  }, undefined, { currentPersonId: () => person, navigateTo: ({url}) => routes.push(url) });
  await page.onShow();
  await applyFilters(page,'favorites',{length:'SHORT'});
  assert.ok(page.data.hasFilters);
  const snapshot = {...page.data}, count = reads;
  for (const close of [() => page.closeCreate(), () => page.createVisibility({detail:{visible:false}}),
    () => page.switching({detail:{active:true}}), () => page.onHide()]) {
    page.openCreate();
    assert.equal(page.data.createOpen, true);
    close();
    assert.equal(page.data.createOpen, false);
    page.switching({detail:{active:false}});
    await page.chooseCreate(modeEvent('free'));
    assert.deepEqual(page.data, snapshot);
  }
  page.openCreate();
  person = '2';
  await page.chooseCreate(modeEvent('free'));
  assert.equal(page.data.createOpen, false);
  assert.equal(reads, count);
  assert.deepEqual(routes, []);
});

test('gallery captions use available Chinese attributes and skip missing or duplicate labels', async () => {
  const outfit = { id: 'outfit', image: null, primaryOccasion: 'COMMUTE', styles: ['MINIMAL'] };
  const page = designPage({
    hairstyles: async () => pageResult([hair('short'), { ...hair('archived'), length: null, texture: 'UNKNOWN', availability: 'UNAVAILABLE' }]),
    inspirations: async () => pageResult([
      outfit,
      { ...outfit, id: 'same-label', styles: ['COMMUTE'] },
      { id: 'old', name: '已下架的参考', availability: 'UNAVAILABLE', image: null }
    ])
  });
  await page.load();
  assert.deepEqual(Array.from(page.data.items, row => row.metaLabel), ['短发 · 直发', '']);
  await page.mode(modeEvent('OUTFIT'));
  assert.deepEqual(Array.from(page.data.items, row => row.metaLabel), ['通勤 · 简约', '通勤', '']);
  assert.equal(page.data.items[2].availability, 'UNAVAILABLE');
});

test('outfit details list the primary occasion first, summarize every known style and clear attributes for the next outfit', async () => {
  const full = {
    id: 'weekend', primaryOccasion: 'COMMUTE', occasions: ['DAILY', 'COMMUTE', 'OTHER', 'DATE'],
    styles: ['UNKNOWN', 'SOFT', 'COMMUTE', 'MINIMAL', 'SOFT'], image: { id: 'portrait', url: '/weekend' }
  };
  const archived = { id: 'archived', primaryOccasion: 'UNKNOWN', availability: 'UNAVAILABLE', image: null };
  const requests = [], images = [], previews = [];
  const page = designPage({ inspirations: async () => pageResult([]) }, async path => {
    requests.push(path);
    return path.endsWith('/weekend') ? full : archived;
  }, async (url, variant) => {
    images.push([url, variant]);
    return 'local:' + url;
  }, { previewImage: args => previews.push(structuredClone(args)) });
  await page.mode(modeEvent('OUTFIT'));
  await page.detail(modeEvent('weekend'));
  assert.equal(page.data.detailAttributes, '通勤 · 日常 · 约会 · 温柔 · 简约');
  page.preview({ currentTarget: { dataset: { url: page.data.detailImages[0].url } } });
  assert.deepEqual(previews, [{ current: 'local:/weekend', urls: ['local:/weekend'] }]);
  page.close();
  await page.detail(modeEvent('archived'));
  assert.equal(page.data.detailAttributes, '');
  assert.equal(page.data.detailImages.length, 0);
  assert.deepEqual(requests, ['/outfit-inspirations/weekend', '/outfit-inspirations/archived']);
  assert.deepEqual(images, [['/weekend', 'DISPLAY']]);
});

test('multi-select filters use the complete ranked catalogue, retain the batch and restrict favorites', async () => {
  const calls = [];
  const page = designPage({
    hairstyles: async () => pageResult([]),
    inspirations: async () => pageResult([])
  }, async path => {
    const {pathname,searchParams} = new URL(path,'https://offline');
    const kind = pathname.split('/').pop();
    const number = Number(searchParams.get('page'));
    calls.push({kind,...Object.fromEntries(searchParams)});
    return {...pageResult([catalogItem(kind,kind+number)],number,22),batch:'7',release:'lm1'};
  },undefined,{scope:'featured'});
  await page.onShow();
  assert.equal(calls[0].range,undefined);
  await page.more();
  const filters = {channel:'COAST,DAILY',length:'SHORT,LONG',bangs:'LIGHT',texture:'WAVY,STRAIGHT'};
  await applyFilters(page,'all',filters);
  const all = {kind:'HAIR',page:'1',pageSize:'20',scope:'recommended',personId:'1',range:'all',...filters};
  assert.deepEqual(calls.at(-1),all);
  assert.equal(page.data.total,22);
  assert.equal(page.data.items.length,1);
  await page.more();
  assert.deepEqual(calls.at(-1),{...all,page:'2',release:'lm1',batch:'7'});
  assert.equal(page.data.items.length,2);
  await applyFilters(page,'favorites',filters);
  assert.deepEqual(calls.at(-1),{...all,range:'favorites'});
  assert.equal(page.data.items.length,1);
  await page.mode(modeEvent('OUTFIT'));
  assert.equal(page.data.scope,'favorites');
  assert.equal(page.data.hasFilters,false);
  assert.deepEqual({...page.data.filters},{});
  await applyFilters(page,'favorites',{occasion:'DATE,DAILY',style:'SPORT_CASUAL,RETRO'});
  assert.deepEqual(calls.at(-1),{kind:'OUTFIT',page:'1',pageSize:'20',scope:'recommended',personId:'1',
      range:'favorites',occasion:'DATE,DAILY',style:'SPORT_CASUAL,RETRO'});
  await applyFilters(page,'all',{style:'RETRO'});
  assert.equal(calls.at(-1).occasion,undefined);
  assert.equal(calls.at(-1).style,'RETRO');
  await applyFilters(page,'featured');
  assert.deepEqual(calls.at(-1),{kind:'OUTFIT',page:'1',pageSize:'6',personId:'1',scope:'recommended'});
  assert.equal(page.data.hasFilters,false);
});

test('overall refresh reflects the latest profile gender and the galleries skip the profile request', async () => {
  let gender = 'MALE';
  let profileRequests = 0;
  const page = designPage({
    hairstyles: async () => pageResult([]),
    inspirations: async () => pageResult([]),
    profile: async () => {
      profileRequests++;
      return { gender };
    }
  });

  await page.load();
  await page.mode(modeEvent('OUTFIT'));
  assert.equal(profileRequests, 0);
  await page.mode(modeEvent('OVERALL'));
  assert.deepEqual(Array.from(page.data.overallExamples), ['MALE']);
  assert.equal(page.data.overallExampleGender, 'MALE');
  page.selectOverallExample(modeEvent('FEMALE'));
  assert.equal(page.data.overallExampleGender, 'MALE');
  assert.equal(profileRequests, 1);

  await page.more();
  assert.equal(profileRequests, 1);
  gender = 'FEMALE';
  await page.onPullDownRefresh();
  assert.deepEqual(Array.from(page.data.overallExamples), ['FEMALE']);
  assert.equal(page.data.overallExampleGender, 'FEMALE');
  assert.equal(profileRequests, 2);
});

test('overall shows both examples when profile gender is unset or unrecognized', async () => {
  let gender = null;
  const page = designPage({ profile: async () => ({ gender }) });
  await page.mode(modeEvent('OVERALL'));
  assert.deepEqual(Array.from(page.data.overallExamples), ['FEMALE', 'MALE']);
  assert.equal(page.data.error, '');

  gender = 'UNRECOGNIZED';
  await page.load();
  assert.deepEqual(Array.from(page.data.overallExamples), ['FEMALE', 'MALE']);
  assert.equal(page.data.error, '');
});

test('overall profile read failure keeps both examples and supports retry', async () => {
  let fail = true;
  const page = designPage({ profile: async () => {
    if (fail) throw new Error('offline');
    return { gender: 'MALE' };
  } });

  await page.mode(modeEvent('OVERALL'));
  assert.deepEqual(Array.from(page.data.overallExamples), ['FEMALE', 'MALE']);
  assert.equal(page.data.error, 'offline');
  assert.equal(page.data.busy, false);

  fail = false;
  await page.load();
  assert.deepEqual(Array.from(page.data.overallExamples), ['MALE']);
  assert.equal(page.data.error, '');
});

test('an offline account check still offers both bundled examples', async () => {
  const page = designPage({}, undefined, undefined, { requireAccount: async () => { throw Error('offline'); } });
  await page.mode(modeEvent('OVERALL'));
  assert.deepEqual(Array.from(page.data.overallExamples), ['FEMALE', 'MALE']);
  page.selectOverallExample(modeEvent('MALE'));
  assert.equal(page.data.overallExampleGender, 'MALE');
});

test('chosen example survives a refresh and opens its bundled image, while create uses no catalogue reference', async () => {
  let profileReads = 0, finishRefresh;
  const readFile = [], writeFile = [], previews = [], routes = [];
  const page = designPage({
    profile: async () => {
      if (++profileReads === 1) return { gender: null };
      return new Promise(resolve => { finishRefresh = resolve; });
    }
  }, undefined, undefined, {
    env: { USER_DATA_PATH: 'wxfile://usr' },
    getFileSystemManager: () => ({ readFile: options => readFile.push(options), writeFile: options => writeFile.push(options) }),
    previewImage: ({ current, urls }) => previews.push({ current, urls: Array.from(urls) }),
    navigateTo: ({ url }) => routes.push(url)
  });
  await page.mode(modeEvent('OVERALL'));
  page.selectOverallExample(modeEvent('MALE'));
  const refresh = page.onPullDownRefresh();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(page.data.overallExampleGender, 'MALE');
  finishRefresh({ gender: null });
  await refresh;
  assert.equal(page.data.overallExampleGender, 'MALE');

  const expectedFile = '/assets/overall-design-example-male.jpg';
  const destination = 'wxfile://usr/overall-design-example-male.jpg';
  const bytes = fs.readFileSync(path.join(source, expectedFile));
  for (let click = 0; click < 2; click++) {
    page.previewOverallExample();
    assert.equal(readFile[click].filePath, expectedFile);
    readFile[click].success({ data: bytes });
    assert.equal(writeFile[click].filePath, destination);
    assert.equal(writeFile[click].data, bytes);
    writeFile[click].success();
    assert.deepEqual(previews[click], { current: destination, urls: [destination] });
  }
  page.previewOverallExample();
  readFile[2].success({ data: bytes });
  page.onHide();
  writeFile[2].success();
  assert.equal(previews.length, 2);

  page.create(modeEvent(''));
  assert.deepEqual(routes, ['/pages/design-create/index?mode=OVERALL&personId=1']);
  assert.equal(profileReads, 2);
});

test('failed first request after a design mode change retries page one without mixing the old catalogue', async () => {
  const requests = [];
  let fail = true;
  const page = designPage({
    hairstyles: async () => pageResult([hair('old-hair')], 1, 40),
    inspirations: async pageNumber => {
      requests.push(pageNumber);
      if (fail) throw new Error('offline');
      return pageResult([{ id: 'outfit', name: 'Outfit', image: null }], pageNumber);
    }
  });
  await page.load();
  await page.mode({ currentTarget: { dataset: { id: 'OUTFIT' } }, detail: {} });
  assert.equal(page.data.error, 'offline');
  fail = false;
  await page.more();
  assert.deepEqual(requests, [1, 1]);
  assert.deepEqual(Array.from(page.data.items, item => item.id), ['outfit']);
});

test('a saved reference keeps its favorite state when a later page rebuilds the visible catalogue', async () => {
  const first = hair('first');
  const page = designPage({
    hairstyles: async pageNumber => pageNumber === 1
      ? pageResult([first], 1, 21)
      : pageResult([hair('next')], 2, 21)
  });
  await page.load();
  page.setData({ detail: first });
  await page.favorite();
  await page.more();
  assert.equal(page.data.items.find(item => item.id === 'first').favorited, true);
  assert.deepEqual(Array.from(page.data.items, item => item.id), ['first', 'next']);
});

test('a favorite that completes after close updates the gallery without reopening the detail', async () => {
  const item = hair('first');
  let finishFavorite;
  const page = designPage({ hairstyles: async () => pageResult([item]) }, url => {
    if (url.endsWith('/favorite')) return new Promise(resolve => { finishFavorite = resolve; });
    return item;
  });
  await page.load();
  await page.detail(modeEvent('first'));
  const save = page.favorite();
  page.close();
  finishFavorite();
  await save;
  assert.equal(page.data.detail, null);
  assert.equal(page.data.items[0].favorited, true);
  assert.equal(page.data.detailImages.length, 0);
});

test('removing a favorite refreshes the favorites scope and its server total', async () => {
  let favorites = [{ ...hair('first'), favorited: true }, { ...hair('second'), favorited: true }];
  const page = designPage({ hairstyles: async () => pageResult(favorites) }, async () => {
    favorites = favorites.filter(item => item.id !== 'first');
  });
  page.setData({ scope: 'favorites' });
  await page.load();
  page.setData({ detail: favorites[0] });
  await page.favorite();
  assert.equal(page.data.total, 1);
  assert.equal(page.data.detail.favorited, false);
  assert.deepEqual(Array.from(page.data.items, item => item.id), ['second']);
});

test('a failed reference image keeps the real catalogue and total and can be retried independently', async () => {
  let fail = true;
  let metadataRequests = 0;
  const page = designPage({ hairstyles: async () => {
    metadataRequests++;
    return pageResult([hair('first'), hair('second')], 1, 24);
  } }, undefined, async url => {
    if (fail && url.endsWith('/first')) throw new Error('download failed');
    return url;
  });
  await page.load();
  assert.equal(page.data.error, '');
  assert.equal(page.data.total, 24);
  assert.equal(page.data.items.length, 2);
  assert.equal(page.data.items[0].cover, '');
  assert.equal(page.data.items[1].cover, 'https://images.example/second');
  assert.ok(page.data.imageWarning);
  fail = false;
  await page.retryImages();
  assert.equal(metadataRequests, 1);
  assert.equal(page.data.items[0].cover, 'https://images.example/first');
  assert.equal(page.data.imageWarning, '');
});

test('reference detail keeps successful images and metadata when one image cannot load', async () => {
  const item = hair('first');
  item.images.push({ id: 'side', angle: 'SIDE', url: 'https://images.example/side' });
  const page = designPage({}, async () => item, async url => {
    if (url.endsWith('/first')) throw new Error('download failed');
    return url;
  });
  await page.detail({ currentTarget: { dataset: { id: 'first' } }, detail: {} });
  assert.equal(page.data.detail.id, 'first');
  assert.equal(page.data.error, '');
  assert.deepEqual(structuredClone(page.data.detailImages), [{ id: 'side', label: '侧面', url: 'https://images.example/side' }]);
  assert.ok(page.data.detailImageWarning);
});

test('reference covers request thumbnails and details request the display variant', async () => {
  const item = hair('first');
  const variants = [];
  const page = designPage({ hairstyles: async () => pageResult([item]) }, async () => item, async (url, variant) => {
    variants.push(variant);
    return url;
  });
  await page.load();
  await page.detail({ currentTarget: { dataset: { id: 'first' } }, detail: {} });
  assert.deepEqual(variants, ['THUMBNAIL', 'DISPLAY']);
});

test('hair angles follow their IDs, default to front and preview the selected local image without another read', async () => {
  const item = { ...hair('crop'), bangs: 'LIGHT', images: [
    { id: 'b', angle: 'BACK', url: '/back' }, { id: 'f', angle: 'FRONT', url: '/front' }, { id: 's', angle: 'SIDE', url: '/side' }
  ] };
  const reads = [], previews = [];
  const page = designPage({}, async path => path.endsWith('crop') ? item : hair('next'), async (url, variant) => {
    reads.push([url, variant]);
    return 'local:' + url;
  }, { previewImage: args => previews.push(structuredClone(args)) });
  await page.detail(modeEvent('crop'));
  assert.equal(page.data.detailAttributes, '短发 · 轻薄刘海 · 直发');
  assert.deepEqual(Array.from(page.data.detailImages, v => [v.id, v.label]), [['f', '正面'], ['s', '侧面'], ['b', '背面']]);
  assert.equal(page.data.detailImages[page.data.detailImageIndex].id, 'f');
  page.selectDetailImage(modeEvent('b'));
  page.preview({ currentTarget: { dataset: { url: 'local:/back' } } });
  assert.deepEqual(previews, [{ urls: ['local:/front', 'local:/side', 'local:/back'], current: 'local:/back' }]);
  assert.equal(reads.length, 3);
  assert.ok(reads.every(([, variant]) => variant === 'DISPLAY'));
  page.close();
  await page.detail(modeEvent('next'));
  assert.equal(page.data.detailImages[page.data.detailImageIndex].id, 'image-next');
});

test('retry loads only failed angles, preserves a usable choice and ignores late native image errors', async () => {
  const item = { ...hair('crop'), images: [
    { id: 'f', angle: 'FRONT', url: '/front' }, { id: 's', angle: 'SIDE', url: '/side' }, { id: 'b', angle: 'BACK', url: '/back' }
  ] };
  const reads = [], evictions = [];
  let fail = true;
  const page = designPage({}, async () => item, async url => {
    reads.push(url);
    if (fail && url === '/front') throw Error('offline');
    return url + '-' + reads.length;
  }, { forgetReferenceImage: (...args) => evictions.push(args) });
  await page.detail(modeEvent('crop'));
  assert.equal(page.data.detailImages[page.data.detailImageIndex].id, 's');
  page.selectDetailImage(modeEvent('b'));
  fail = false;
  await page.retryImages();
  assert.equal(reads.length, 4);
  assert.equal(reads.at(-1), '/front');
  assert.equal(page.data.detailImages[page.data.detailImageIndex].id, 'b');
  assert.equal(page.data.detailImageWarning, '');
  const badPath = page.data.detailImages[page.data.detailImageIndex].url;
  const error = { currentTarget: { dataset: { id: 'b', url: badPath } } };
  page.detailImageError(error);
  assert.deepEqual(evictions, [['/back', badPath, 'DISPLAY']]);
  assert.equal(page.data.detailImages[page.data.detailImageIndex].id, 'f');
  await page.retryImages();
  page.detailImageError(error);
  assert.equal(page.data.detailImages.length, 3);
  assert.equal(page.data.detailImageWarning, '');
});

test('an image resolving after close cannot replace the next reference or its single outfit image', async () => {
  let release, started;
  const loading = new Promise(resolve => { started = resolve; });
  const firstImage = new Promise(resolve => { release = resolve; });
  const outfit = { id: 'look', image: { id: 'full', url: '/outfit' } };
  const page = designPage({ inspirations: async () => pageResult([]) }, async path => path.endsWith('look') ? outfit : hair('first'), async url => {
    if (url.endsWith('first')) { started(); return firstImage; }
    return url;
  });
  const pending = page.detail(modeEvent('first'));
  await loading;
  await new Promise(resolve => setImmediate(resolve));
  page.close();
  await page.mode(modeEvent('OUTFIT'));
  await page.detail(modeEvent('look'));
  release('/old-photo');
  await pending;
  assert.equal(page.data.detail.id, 'look');
  assert.deepEqual(Array.from(page.data.detailImages, image => [image.id, image.url]), [['full', '/outfit']]);
  assert.equal(page.data.detailImageWarning, '');
});

function catalogItem(kind, key, overrides = {}) {
  return { kind, key, name: key, version: 'v1', roles: [], presets: { scene: '室内' },
    image: { url: '/api/catalogs/' + kind + '/assets/v1/' + key + '.png' },
    availability: 'AVAILABLE', favorited: false, participants: [1, 2], category: 'INDOOR', ...overrides };
}

test('home images open the selected item once in the corresponding design gallery', async () => {
  const details = [];
  const outfit = { id: 'linen', image: null, primaryOccasion: 'DAILY', styles: ['SOFT'] };
  const template = catalogItem('TEMPLATE', 'window');
  const page = designPage({
    hairstyles: async () => pageResult([hair('short'), hair('bob')]),
    inspirations: async () => pageResult([outfit])
  }, async path => {
    if (path.endsWith('/categories')) return ['INDOOR'];
    if (path.startsWith('/catalogs/TEMPLATE?')) return pageResult([template]);
    if (path.startsWith('/catalogs/HAIR?')) return pageResult([catalogItem('HAIR','bob',hair('bob'))]);
    if (path.startsWith('/catalogs/OUTFIT?')) return pageResult([catalogItem('OUTFIT','linen',outfit)]);
    details.push(path);
    return path.startsWith('/hairstyles/') ? hair('bob') : path.startsWith('/outfit-inspirations/') ? outfit : template;
  }, undefined, { switchTab() {} });
  for (const [kind, mode, key] of [['OUTFIT', 'OUTFIT', 'linen'], ['HAIR', 'HAIRSTYLE', 'bob'], ['TEMPLATE', 'TEMPLATE', 'window']]) {
    page.openCatalog(kind, key);
    await page.onShow();
    assert.equal(page.data.mode, mode);
    assert.equal(page.data.detail?.id, key);
    page.close();
    await page.onShow();
    assert.equal(page.data.detail, null);
  }
  assert.deepEqual(details, ['/outfit-inspirations/linen', '/hairstyles/bob', '/catalogs/TEMPLATE/window']);
});

test('a keyless template entry opens just the gallery and a different person cannot consume a pending entry', async () => {
  let person = '1';
  const requests = [];
  const page = designPage({ hairstyles: async () => pageResult([hair('bob')]) }, async path => {
    requests.push(path);
    return path.endsWith('/categories') ? ['INDOOR'] : pageResult([catalogItem('TEMPLATE', 'window')]);
  }, undefined, { switchTab() {}, currentPersonId: () => person });
  page.openCatalog('TEMPLATE');
  await page.onShow();
  assert.equal(page.data.mode, 'TEMPLATE');
  assert.equal(page.data.items[0].id, 'window');
  assert.equal(page.data.detail, null);
  page.openCatalog('HAIR', 'bob');
  for (person of ['2', '1']) {
    await page.onShow();
    assert.equal(page.data.person.id, person);
    assert.equal(page.data.mode, 'TEMPLATE');
    assert.equal(page.data.detail, null);
  }
  assert.ok(requests.every(path => path.endsWith('/categories') || path.startsWith('/catalogs/TEMPLATE?')));
});

test('new catalogues isolate late pages, send participants and category, preserve rows and retry failed reads', async () => {
  let resolveOld, failed = false;
  const queries = [];
  const page = designPage({}, async path => {
    if (path.endsWith('/categories')) return ['INDOOR'];
    if (path.startsWith('/catalogs/POSE?')) return new Promise(resolve => { resolveOld = resolve; });
    assert.ok(path.startsWith('/catalogs/SCENE?'));
    const { searchParams } = new URL(path, 'https://offline');
    queries.push(Object.fromEntries(searchParams));
    if (failed) throw Error('offline');
    const number = Number(searchParams.get('page'));
    return pageResult([catalogItem('SCENE', 'cafe' + number)], number, 21);
  });
  const stale = page.mode(modeEvent('POSE'));
  await new Promise(resolve => setImmediate(resolve));
  await page.mode(modeEvent('SCENE'));
  resolveOld(pageResult([catalogItem('POSE', 'old')]));
  await stale;
  assert.equal(page.data.items[0].key, 'cafe1');
  await applyFilters(page,'all',{participants:'2,3',category:'INDOOR'});
  assert.deepEqual(queries.at(-1), { page:'1',pageSize:'20',participants:'2,3',category:'INDOOR',
      scope:'recommended',personId:'1',range:'all' });
  failed = true;
  page.onReachBottom();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(page.data.error, 'offline');
  assert.equal(page.data.items.length, 1);
  failed = false;
  await page.more();
  assert.deepEqual(Array.from(page.data.items, x => x.key), ['cafe1','cafe2']);
  failed = true;
  await page.onPullDownRefresh();
  assert.equal(page.data.items.length, 2);
  failed = false;
  await page.more();
  assert.equal(queries.at(-1).page, '1');
  assert.equal(page.data.items.length, 1);
});

test('scene filters show all categories and text scenes can be saved and opened from favorites without image requests', async () => {
  const categories = {
    STREET_PHOTO:'城市街拍', DINING:'咖啡与餐饮', NATURE:'自然风光', COAST:'海边度假', HERITAGE:'中式古风',
    DAILY:'日常生活', ART:'文艺空间', TRAVEL:'旅行度假', NIGHT:'城市夜景', SEASON:'四季花海', SPORT:'运动休闲',
    STUDIO:'摄影棚', HIKING:'山野徒步', LANDMARK:'真实景点'
  };
  const item = catalogItem('SCENE', 'WUGONG', {version:'v2', name:'武功山 · 草甸山脊', category:'LANDMARK',
    participants:[1,2,3,4], image:null, presets:{scene:'晨光映亮草甸，山径沿着山脊延伸。'}});
  const requests = [], routes = [], images = [];
  const page = designPage({}, async (path, options) => {
    requests.push([path,options?.method]);
    if (path.endsWith('/categories')) return Object.keys(categories);
    if (options?.method) return {};
    if (path.endsWith('/WUGONG')) return {...item};
    return pageResult([item]);
  }, async url => images.push(url), {navigateTo: ({url}) => routes.push(url)});
  await page.mode(modeEvent('SCENE'));
  assert.deepEqual(Array.from(page.data.categories),Object.keys(categories));
  await applyFilters(page,'all',{category:'LANDMARK',channel:'HIKING,NATURE'});
  assert.equal(new URL(requests.at(-1)[0],'https://offline').searchParams.get('channel'),'HIKING,NATURE');
  assert.match(requests.at(-1)[0], /category=LANDMARK/);
  assert.equal(page.data.items[0].textScene, true);
  assert.equal(page.data.imageWarning, '');
  await page.detail(modeEvent('WUGONG'));
  assert.equal(page.data.detail.textScene, true);
  assert.equal(page.data.detail.presets.scene, item.presets.scene);
  assert.equal(page.data.detailImageWarning, '');
  assert.equal(page.data.presets.length, 0);
  await page.favorite();
  assert.deepEqual(requests.at(-1), ['/catalog-favorites/SCENE/WUGONG','PUT']);
  page.close();
  item.favorited = true;
  page.setData({favoritesOnly:true,scope:'favorites'});
  await applyFilters(page,'favorites');
  assert.match(requests.at(-1)[0], /^\/catalog-favorites\?kind=SCENE/);
  assert.equal(page.data.items[0].textScene,true);
  await page.detail(modeEvent('WUGONG'));
  const use = () => page.create({currentTarget:{dataset:{reference:true}}});
  use();
  assert.deepEqual(routes, ['/pages/design-create/index?mode=OVERALL&personId=1&catalogKind=SCENE&catalogKey=WUGONG&catalogVersion=v2']);
  item.availability = 'UNAVAILABLE';
  await page.detail(modeEvent('WUGONG'));
  assert.equal(page.data.detail.textScene, false);
  use();
  assert.equal(routes.length, 1);
  assert.deepEqual(images, []);
});

test('v2 scene credits match the photo register and only copy the two public links', async () => {
  const register = JSON.parse(fs.readFileSync('../../docs/02-需求文档/2026-12-17-场景库扩充与写实摄影/04-补充照片来源.json', 'utf8'));
  assert.equal(Object.keys(register).length, 144);
  const copied = [], routes = [];
  const page = designPage({}, async path => {
    const key = path.split('/').at(-1);
    return catalogItem('SCENE', key, {version:'v2', image:{url:'/api/catalogs/SCENE/assets/v2/' + key + '.jpg'}});
  }, undefined, {setClipboardData: ({data}) => copied.push(data), navigateTo: ({url}) => routes.push(url)});
  page.selectMode('SCENE');
  for (const [key, source] of Object.entries(register)) {
    await page.detail(modeEvent(key));
    if (source.license.startsWith('CC BY ')) {
      const {title, author, url, license} = source;
      const licenseUrl = 'https://creativecommons.org/licenses/by/' + license.split(' ').at(-1) + '/';
      assert.deepEqual(structuredClone(page.data.photoCredit), {title, author, url, license, licenseUrl}, key);
      page.copyPhotoLink(modeEvent('source'));
      page.copyPhotoLink(modeEvent('license'));
      assert.deepEqual(copied.splice(0), [source.url, licenseUrl]);
      assert.deepEqual(structuredClone(page.data.presets), [{label:'场景', value:'室内'}]);
      page.create({currentTarget:{dataset:{reference:true}}});
      assert.equal(routes.pop(), '/pages/design-create/index?mode=OVERALL&personId=1&catalogKind=SCENE&catalogKey=' + key + '&catalogVersion=v2');
    } else {
      assert.equal(page.data.photoCredit, null, key);
    }
    page.close();
    assert.equal(page.data.photoCredit, null);
  }
});

test('credits handle clipboard errors and never carry over to an old, text-only or non-scene detail', async () => {
  const key = 'CLOUD_DECK';
  let item = catalogItem('SCENE', key, {version:'v2'});
  const notices = [];
  const page = designPage({}, async () => item, undefined, {
    setClipboardData: ({fail}) => fail(), showToast: ({title}) => notices.push(title)
  });
  page.selectMode('SCENE');
  await page.detail(modeEvent(key));
  page.copyPhotoLink(modeEvent('source'));
  assert.match(notices[0], /复制失败/);
  for (const other of [catalogItem('SCENE', key), {...item, image:null}, {...item, kind:'POSE'}]) {
    item = other;
    await page.detail(modeEvent(key));
    assert.equal(page.data.photoCredit, null);
    page.copyPhotoLink(modeEvent('source'));
  }
  assert.equal(notices.length, 1);
});

test('a scene photo that fails to download stays retryable in the gallery and detail', async () => {
  const item = catalogItem('SCENE', 'RIDGE_TRAIL', {version:'v2', category:'HIKING',
    image:{url:'/api/catalogs/SCENE/assets/v2/ridge.jpg'}});
  let offline = true;
  const page = designPage({}, async path => {
    if (path.endsWith('/categories')) return ['HIKING'];
    return path.endsWith('/RIDGE_TRAIL') ? item : pageResult([item]);
  }, async (url, variant) => {
    assert.equal(url, item.image.url);
    if (offline) throw Error('offline');
    return variant;
  });
  await page.mode(modeEvent('SCENE'));
  assert.equal(page.data.items[0].textScene, false);
  assert.match(page.data.imageWarning, /重试/);
  offline = false;
  await page.retryImages();
  assert.equal(page.data.items[0].cover, 'THUMBNAIL');
  offline = true;
  await page.detail(modeEvent('RIDGE_TRAIL'));
  assert.equal(page.data.detail.textScene, false);
  assert.match(page.data.detailImageWarning, /重试/);
  offline = false;
  await page.retryImages();
  assert.equal(page.data.detailImages[0].url, 'DISPLAY');
  assert.equal(page.data.detailImageWarning, '');
});

test('template details show role and preset information, offer preview or editing, and retired items can only be removed', async () => {
  const calls = [], routes = [];
  const item = catalogItem('TEMPLATE','T1',{ roles:[{ key:'a', label:'主角' }], presets:{composition:'PORTRAIT',light:'日光'} });
  const page = designPage({}, async (path, options) => {
    if (path.endsWith('/categories')) return ['INDOOR'];
    if (options?.method) { calls.push([path, options.method]); return {}; }
    if (path.endsWith('/T1')) return {...item};
    return pageResult([item]);
  }, undefined, { navigateTo: args => routes.push(args.url) });
  await page.mode(modeEvent('TEMPLATE'));
  await page.detail(modeEvent('T1'));
  assert.match(page.data.detailAttributes, /主角/);
  assert.match(JSON.stringify(page.data.presets), /日光/);
  page.create({ currentTarget: { dataset: { reference: true, preview: true } } });
  page.create({ currentTarget: { dataset: { reference: true } } });
  const base = '/pages/design-create/index?mode=OVERALL&personId=1&catalogKind=TEMPLATE&catalogKey=T1&catalogVersion=v1';
  assert.deepEqual(routes, [base + '&preview=1', base]);
  await page.favorite();
  item.availability = 'UNAVAILABLE';
  item.favorited = true;
  await page.detail(modeEvent('T1'));
  page.create({ currentTarget: { dataset: { reference:true } } });
  assert.equal(routes.length, 2);
  await page.favorite();
  await page.favorite();
  assert.deepEqual(calls, [['/catalog-favorites/TEMPLATE/T1','PUT'],['/catalog-favorites/TEMPLATE/T1','DELETE']]);
});

test('platform favorites read each kind independently and keep specialist filters', async () => {
  const calls = [];
  const page = designPage({}, async path => {
    if (path.endsWith('/categories')) return ['INDOOR'];
    const {pathname,searchParams} = new URL(path,'https://offline');
    if (pathname === '/catalog-favorites') {
      calls.push(Object.fromEntries(searchParams));
      return pageResult([catalogItem(searchParams.get('kind'), 'first', {favorited:true})]);
    }
    calls.push({pathname,...Object.fromEntries(searchParams)});
    return {...pageResult([catalogItem('HAIR','filtered',{favorited:true})]),batch:'1',release:'lm1'};
  });
  page.setData({favoritesOnly:true,scope:'favorites'});
  for (const kind of ['TEMPLATE','HAIR','OUTFIT','POSE','SCENE']) {
    await page.mode(modeEvent(kind === 'HAIR' ? 'HAIRSTYLE' : kind));
    assert.deepEqual(calls.at(-1),{kind,page:'1',pageSize:'20'});
    assert.equal(page.data.items[0].kind,kind);
    if (kind === 'HAIR') {
      await applyFilters(page,'favorites',{bangs:'NONE,LIGHT'});
      assert.deepEqual(calls.at(-1),{pathname:'/catalogs/HAIR',page:'1',pageSize:'20',personId:'1',
        scope:'recommended',range:'favorites',bangs:'NONE,LIGHT'});
    }
    const count=calls.length;
    await applyFilters(page,'all');
    await applyFilters(page,'featured');
    assert.equal(calls.length,count);
    assert.equal(page.data.scope,'favorites');
  }
});

test('pose filters preserve valid cast and style combinations and reject late results across filters',async()=>{
  const queries = [];
  let finish;
  const page = designPage({},async path=>{
    const {pathname,searchParams} = new URL(path,'https://offline');
    assert.equal(pathname,'/catalogs/POSE');
    queries.push(Object.fromEntries(searchParams));
    if (searchParams.get('category')==='STANDING') return new Promise(resolve=>{ finish=resolve; });
    return {...pageResult([catalogItem('POSE','PAIR',{participants:[2],category:'COUPLE',image:null,presets:{pose:'两人对视'}})]),
      batch:'1',release:'lm1'};
  });
  await page.mode(modeEvent('POSE'));
  const stale=applyFilters(page,'all',{style:'HK',participants:'1',category:'STANDING'});
  await new Promise(resolve=>setImmediate(resolve));
  await applyFilters(page,'all',{style:'HK',participants:'2'});
  finish(pageResult([catalogItem('POSE','STALE')]));
  await stale;
  assert.equal(page.data.items[0].key,'PAIR');
  assert.equal(page.data.items[0].metaLabel,'情侣互动 · 2 人');
  assert.deepEqual(queries.at(-1),{page:'1',pageSize:'20',participants:'2',style:'HK',
      scope:'recommended',range:'all',personId:'1'});
  const filters={participants:'3,4',category:'FAMILY,FRIENDS',style:'HK,CINEMATIC'};
  await applyFilters(page,'all',filters);
  assert.deepEqual(queries.at(-1),{page:'1',pageSize:'20',...filters,scope:'recommended',range:'all',personId:'1'});
});

test('pose detail distinguishes AI, photography, unavailable snapshots and image download failures',async()=>{
  const pose=catalogItem('POSE','A',{category:'TRAVEL',participants:[1],presets:{source:'AI',pose:'迎风回眸'}});
  const page=designPage({},async()=>pose,async()=>{throw Error('offline');});
  page.selectMode('POSE');
  await page.detail(modeEvent('A'));
  assert.equal(page.data.detail.poseSource,'AI 生成示范');
  assert.equal(page.data.detail.textPose,false);
  assert.match(page.data.detailImageWarning,/失败/);
  assert.equal(page.data.presets[0].value,pose.presets.pose);
  pose.presets.source='PHOTO';
  await page.detail(modeEvent('A'));
  assert.equal(page.data.detail.poseSource,'实拍示范');
  pose.image=null;
  pose.availability='UNAVAILABLE';
  await page.detail(modeEvent('A'));
  assert.equal(page.data.detail.textPose,false);
  assert.equal(page.data.detailImageWarning,'');
});

test('gallery releases controls before slow covers, appends once and ignores stale covers after filtering', async () => {
  const tick = () => new Promise(resolve => setImmediate(resolve));
  const reads = [];
  let release, filtered = false;
  const page = designPage({ hairstyles: async number => {
    return number === 1 ? pageResult([hair('slow'), hair('fast')], 1, 21) : pageResult([hair('next')], 2, 21);
  } }, async () => ({...pageResult([catalogItem('HAIR','slow',hair('slow'))]),batch:'1',release:'lm1'}), async url => {
    reads.push(url);
    if (!filtered && url.endsWith('/slow')) return new Promise(resolve => { release = resolve; });
    return 'local-' + url.split('/').pop();
  });
  const first = page.onShow();
  await tick();
  assert.equal(page.data.busy, false);
  assert.deepEqual(Array.from(page.data.items, item => [item.name,item.cover,item.coverLoading]),
    [['slow','',true],['fast','local-fast',false]]);
  const second = page.more();
  assert.equal(page.data.loadingMore, true);
  await second;
  assert.equal(page.data.loadingMore, false);
  assert.equal(page.data.items[2].cover, 'local-next');
  assert.equal(reads.length, 3);
  filtered = true;
  await applyFilters(page,'all',{length:'SHORT'});
  release('stale-cover');
  await first;
  await tick();
  assert.equal(page.data.items.length, 1);
  assert.equal(page.data.items[0].cover, 'local-slow');
});

test('hidden gallery ignores late downloads and keeps retained covers retryable on a failed refresh', async () => {
  let fail = false, release;
  const page = designPage({hairstyles:async()=>{
    if (fail) throw Error('offline');
    return pageResult([hair('first')]);
  }}, undefined, async () => {
    if (fail) throw Error('offline');
    return new Promise(resolve => { release = resolve; });
  });
  await page.onShow();
  page.onHide();
  release('stale');
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(page.data.items[0].cover,'');
  fail = true;
  await page.onShow();
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(page.data.error,'offline');
  assert.equal(page.data.items[0].coverLoading,false);
  assert.ok(page.data.imageWarning);
});

test('all five featured catalogues retain professional labels and record only explicit, successful uses',async()=>{
  const outfit={id:'linen',name:'亚麻',version:'1',primaryOccasion:'DAILY',styles:['SOFT'],image:null,availability:'AVAILABLE'};
  const rows={
    HAIR:catalogItem('HAIR','crop',hair('crop')),OUTFIT:catalogItem('OUTFIT','linen',outfit),
    SCENE:catalogItem('SCENE','mountain'),POSE:catalogItem('POSE','walk'),TEMPLATE:catalogItem('TEMPLATE','sunset')
  };
  const requests=[],writes=[],routes=[];
  const page=designPage({},async(path,options)=>{
    if(path.endsWith('/categories'))return ['INDOOR'];
    if(path.includes('?')){
      const url=new URL(path,'https://offline');
      const kind=url.pathname.split('/').pop();
      requests.push({kind,...Object.fromEntries(url.searchParams)});
      return {...pageResult([rows[kind]]),batch:'4',release:'lm1'};
    }
    if(path.endsWith('/material-uses')){
      writes.push({path,...structuredClone(options)});
      throw Error('recording offline');
    }
    if(path.startsWith('/hairstyles/'))return hair('crop');
    if(path.startsWith('/outfit-inspirations/'))return outfit;
    return rows[path.split('/')[2]];
  },undefined,{
    scope:'featured',navigateTo:args=>routes.push(args),
    getUserCryptoManager:()=>({getRandomValues:options=>options.success({randomValues:new Uint8Array(16).buffer})})
  });
  await page.onShow();
  for(const [kind,row] of Object.entries(rows)){
    if(kind!=='HAIR')await page.mode(modeEvent(kind));
    assert.deepEqual(requests.at(-1),{kind,page:'1',pageSize:'6',personId:'1',scope:'recommended'});
    assert.equal(page.data.items[0].id,row.key);
    if(kind==='HAIR')assert.equal(page.data.items[0].metaLabel,'短发 · 直发');
    if(kind==='OUTFIT')assert.equal(page.data.items[0].metaLabel,'日常 · 温柔');
    await page.detail(modeEvent(row.key));
    const before=writes.length;
    page.create({currentTarget:{dataset:{reference:true}}});
    assert.equal(writes.length,before);
    routes.at(-1).success();
    await new Promise(resolve=>setImmediate(resolve));
    assert.equal(writes.length,before+1);
    assert.equal(writes.at(-1).path,'/people/1/material-uses');
    assert.equal(writes.at(-1).method,'POST');
    assert.match(writes.at(-1).body.eventId,/^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/);
    assert.deepEqual(writes.at(-1).body.items,[{kind,key:row.key,version:row.version}]);
    assert.equal(page.data.error,'');
    page.close();
  }
});

test('personalized filters reset when switching people; late reads cannot change the new list or batch',async()=>{
  let person='1',defer;
  const requests=[];
  const page=designPage({},async path=>{
    const query=Object.fromEntries(new URL(path,'https://offline').searchParams);
    requests.push(query);
    if(query.bangs)return new Promise(resolve=>defer=resolve);
    return {...pageResult([catalogItem('HAIR',person)],Number(query.page),8),batch:person,release:'lm1'};
  },undefined,{scope:'featured',currentPersonId:()=>person});
  await page.onShow();
  await applyFilters(page,'all',{channel:'STUDIO'});
  const stale=applyFilters(page,'all',{channel:'STUDIO',bangs:'NONE'});
  assert.equal(requests.at(-1).bangs,'NONE');
  assert.equal(requests.at(-1).channel,'STUDIO');
  person='2';
  await page.onShow();
  assert.deepEqual(requests.at(-1),{page:'1',pageSize:'6',personId:'2',scope:'recommended'});
  defer({...pageResult([catalogItem('HAIR','stale')]),batch:'1',release:'old'});
  await stale;
  assert.equal(page.data.items[0].id,'2');
  assert.equal(page.data.hasFilters,false);
  assert.equal(page.data.scope,'featured');
  await page.more();
  assert.equal(requests.at(-1).batch,'2');
  assert.equal(requests.at(-1).release,'lm1');
});

test('unpublished recommendations silently show regular gallery items',async()=>{
  const page=designPage({},async path=>{
    if(path.includes('scope=recommended'))throw new MockApiError('CATALOG_NOT_READY');
    return pageResult([catalogItem('HAIR','regular')]);
  },undefined,{scope:'featured'});
  await page.onShow();
  assert.equal(page.data.items[0].id,'regular');
  assert.equal(page.data.error,'');
  assert.ok(!page.data.feedNotice);
});

test('an empty four-person template selection leads to free design and never substitutes a smaller group',async()=>{
  const requests=[],routes=[];
  const page=designPage({},async path=>{
    if(path.endsWith('/categories'))return ['FAMILY'];
    requests.push(Object.fromEntries(new URL(path,'https://offline').searchParams));
    return {...pageResult([]),batch:'0',release:'lm1'};
  },undefined,{scope:'featured',navigateTo:({url})=>routes.push(url)});
  await page.onShow();
  await page.mode(modeEvent('TEMPLATE'));
  await applyFilters(page,'all',{participants:'4'});
  assert.equal(requests.at(-1).range,'all');
  assert.equal(requests.at(-1).participants,'4');
  assert.equal(requests.length,3);
  assert.equal(page.data.fourPersonTemplate,true);
  assert.equal(page.data.error,'');
  page.freeDesign();
  assert.deepEqual(routes,['/pages/design-create/index?mode=OVERALL&personId=1&group=1']);
  await applyFilters(page,'all',{participants:'3,4'});
  assert.equal(page.data.fourPersonTemplate,false);
  assert.equal(requests.at(-1).participants,'3,4');
  await applyFilters(page,'all');
  assert.equal(requests.at(-1).participants,undefined);
  assert.equal(requests.at(-1).scope,undefined);
});

test('registration welcome opens the requested scene channel once and without a detail', async()=>{
 const requests=[];
 const page=designPage({},async path=>{
  requests.push(path);
  if (path.endsWith('/categories')) return ['HIKING'];
  return {...pageResult([catalogItem('SCENE','RIDGE_TRAIL')]),release:'lm1',batch:'0'};
 },undefined,{switchTab(){}});
 page.openCatalog('SCENE',undefined,'HIKING');
 await page.onShow();
 assert.equal(page.data.mode,'SCENE');
 assert.equal(page.data.detail,null);
 assert.equal(page.data.scope,'all');
 assert.equal(page.data.filters.channel,'HIKING');
 assert.equal(page.data.hasFilters,true);
 assert.match(requests.at(-1),/range=all/);
 assert.ok(requests.some(path=>path.includes('channel=HIKING') && path.includes('scope=recommended')));
});
