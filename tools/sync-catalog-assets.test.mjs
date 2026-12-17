import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { catalogueAssets, parseProperties, qiniuEtag, sign, studioCoverage, studioInventory, syncAsset, validatePoses } from './sync-catalog-assets.mjs';
import { registerPosePhoto } from './register-pose-photo.mjs';
import { registerScenePhoto } from './register-scene-photo.mjs';

const config = { bucket: 'private', accessKey: 'test-access', secretKey: 'test-secret', uploadUrl: 'https://upload.example' };
const reply = (status, data) => ({ status, ok: status >= 200 && status < 300, json: async () => data });

test('Qiniu signatures preserve Base64 padding and match the Java SDK fixed vector', () => {
  assert.equal(sign('test-secret', 'test-message'), 'LphxF9dQFKmNDW_rKo95YX5aWpg=');
  assert.equal(qiniuEtag(Buffer.alloc(0)), 'Fto5o-5ea0sNMlW_75VgGJCv2AcJ');
  assert.equal(qiniuEtag(Buffer.alloc(5 * 1024 * 1024)), 'lrMhp7oU8rzWSRlmUeGJ73Q2pVa-');
});

test('Java properties values retain escaped characters and line continuations', () => {
  assert.deepEqual(parseProperties('# ignored\nlookmate.assets.bucket=private\nsecret : part\\=one\\\\two\nkey=first\\\n  second\n'), {
    'lookmate.assets.bucket': 'private', secret: 'part=one\\two', key: 'firstsecond'
  });
});

test('immutable objects skip matching bytes, reject mismatches and use insert-only upload tokens', async () => {
  const directory = await fs.mkdtemp(path.join(os.tmpdir(), 'lookmate-catalog-test-'));
  try {
    const file = path.join(directory, 'image.png');
    const bytes = Buffer.from('test-image');
    await fs.writeFile(file, bytes);
    const sha256 = createHash('sha256').update(bytes).digest('hex');
    const asset = { file, sha256, key: `platform-catalog/hairstyles/v1/${sha256}/image.png`, filename: 'image.png', mime: 'image/png' };
    const metadata = { fsize: bytes.length, hash: qiniuEtag(bytes) };
    let calls = 0;
    assert.equal(await syncAsset(asset, config, async () => { calls++; return reply(200, metadata); }), 'existing');
    assert.equal(calls, 1);
    await assert.rejects(syncAsset(asset, config, async () => reply(200, { ...metadata, hash: 'different' })), /内容不一致/);
    assert.equal(await syncAsset(asset, config, async (url, options) => {
      if (url.startsWith('https://rs.qiniu.com/')) return reply(612, {});
      const token = options.body.get('token');
      assert.ok(token.split(':')[1].endsWith('='));
      const policy = JSON.parse(Buffer.from(token.split(':')[2], 'base64url').toString());
      assert.equal(policy.insertOnly, 1);
      assert.equal(policy.scope, `private:${asset.key}`);
      return reply(200, { key: asset.key, hash: metadata.hash });
    }), 'uploaded');
    calls = 0;
    await assert.rejects(syncAsset(asset, config, async url => {
      calls++;
      return reply(url.startsWith('https://rs.qiniu.com/') ? 612 : 614, {});
    }), /并发上传核验失败/);
    assert.equal(calls, 3);
    await fs.writeFile(file, 'changed');
    await assert.rejects(syncAsset(asset, config, async () => { throw new Error('must not access remote'); }), /同步前发生变化/);
  } finally { await fs.rm(directory, { recursive: true, force: true }); }
});

test('all five catalog types share one offline asset scan without dropping the existing images', async () => {
  const all = await catalogueAssets();
  assert.equal(all.filter(a => !a.key.includes('/studio-catalog/')).length, 175);
  for (const filename of ['CAFE.png', 'WALK.png']) {
    const asset = all.find(a => a.filename === filename);
    assert.ok(asset);
    assert.equal(asset.key, 'platform-catalog/studio-catalog/v1/' + asset.sha256 + '/' + filename);
  }
  const manifest = new URL('../apps/server/src/main/resources/studio-catalog/v2/catalog.json', import.meta.url);
  const scenes = JSON.parse(await fs.readFile(manifest, 'utf8')).filter(row => row.active);
  const groups = Object.groupBy(scenes, row => row.category);
  assert.deepEqual(Object.fromEntries(Object.entries(groups).map(([key, rows]) => [key, rows.length])), {
    STREET_PHOTO: 15, DINING: 10, NATURE: 15, COAST: 10, HERITAGE: 10, DAILY: 10, ART: 8, TRAVEL: 10,
    NIGHT: 10, SEASON: 10, SPORT: 6, STUDIO: 6, HIKING: 12, LANDMARK: 18
  });
  assert.equal(new Set(scenes.map(row => row.presets.scene)).size, 150);
  assert.equal(new Set(scenes.map(row => row.name)).size, 150);
  for (const key of ['CAFE', 'STREET', 'RIDGE_TRAIL', 'WUGONG', 'ERHAI', 'HONGYA']) {
    assert.ok(scenes.slice(0, 20).find(row => row.key === key)?.image);
  }
  const current = await studioInventory(all);
  const legacy = await studioInventory(all, 'v1', 'v1');
  assert.equal(current.scenes, 150);
  assert.equal(current.textOnly + current.counts.场景.active, current.scenes);
  assert.equal(current.counts.场景.target, 150);
  assert.equal(legacy.counts.场景.target, 60);
  assert.deepEqual(current.counts.写真模板, legacy.counts.写真模板);
  assert.equal(legacy.counts.单人动作.target, 60);
  assert.equal(legacy.poses, 7);
  assert.equal(current.poses, 220);
  const names = ['单人动作', '双人动作', '三人动作', '四人动作'];
  assert.deepEqual(names.map(name => current.counts[name].target), [120, 60, 20, 20]);
  const photos = all.filter(asset => asset.studio?.version === 'v3');
  assert.equal(current.pendingPoses + photos.length, 220);
  for (const [index, name] of names.entries()) {
    assert.equal(current.counts[name].active, photos.filter(photo => photo.studio.roles === index + 1).length);
    assert.ok(current.counts[name].active > 0);
  }
  const example = photos.find(asset => asset.studio.key === 'TWO_ROWS');
  assert.equal(studioCoverage(all, 'v3', { 'POSE/TWO_ROWS': example.sha256 }).四人动作.approved, 1);
  assert.throws(() => studioCoverage(all, 'v3', { 'POSE/TWO_ROWS': '0'.repeat(64) }), /摘要/);
  assert.throws(() => studioCoverage(all, 'v3', { 'POSE/UNKNOWN': '0'.repeat(64) }), /缺失/);
});

test('only an explicit null on a v2 scene may skip upload and it cannot count as approved', async t => {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), 'lookmate-text-'));
  t.after(() => fs.rm(root, { recursive: true, force: true }));
  for (const name of ['hairstyles', 'outfit-inspirations']) await fs.mkdir(path.join(root, name));
  const entry = {
    kind: 'SCENE', version: 'v2', key: 'LAKE', active: true, category: 'NATURE',
    participants: [1], name: '湖畔', roles: [], presets: { scene: '树影倒映在湖面上。' }, image: null
  };
  for (const version of ['v1', 'v2']) {
    const dir = path.join(root, 'studio-catalog', version);
    await fs.mkdir(dir, { recursive: true });
    const scan = async changes => {
      await fs.writeFile(path.join(dir, 'catalog.json'), JSON.stringify([{ ...entry, version, ...changes }]));
      return catalogueAssets(root);
    };
    if (version === 'v1') {
      await assert.rejects(scan({}), /清单/);
      await fs.rm(dir, { recursive: true });
      continue;
    }
    await assert.rejects(scan({ image: undefined }), /清单/);
    await assert.rejects(scan({ image: {} }), /清单/);
    await assert.rejects(scan({ kind: 'POSE', presets: { pose: '坐姿' }, roles: [{ key: 'p', label: '人物' }] }), /清单/);
    const assets = await scan({});
    assert.deepEqual(assets, []);
    assert.equal((await studioInventory(assets, version, version, root)).textOnly, 1);
    await fs.writeFile(path.join(dir, 'approved.json'), JSON.stringify({ 'SCENE/LAKE': '0'.repeat(64) }));
    await assert.rejects(studioInventory(assets, version, version, root), /缺失/);
  }
});

test('offline registration adds only previously missing photos and never replaces files', async t => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), 'lookmate-photo-'));
  t.after(() => fs.rm(dir, { recursive: true, force: true }));
  const file = path.join(dir, 'catalog.json');
  const entries = ['LAKE', 'RIVER'].map(key => ({ key, kind: 'SCENE', version: 'v2', active: true, image: null }));
  await fs.writeFile(file, JSON.stringify(entries));
  const photo = new URL('../apps/server/src/main/resources/studio-catalog/v2/CAFE.jpg', import.meta.url);
  const bytes = await fs.readFile(photo);
  await assert.rejects(registerScenePhoto('../LAKE', photo, dir), /无效/);
  await assert.rejects(registerScenePhoto('UNKNOWN', photo, dir), /未找到/);
  await assert.rejects(registerScenePhoto('LAKE', file, dir), /格式/);
  const target = path.join(dir, 'LAKE.jpg');
  await fs.writeFile(target, 'original');
  await assert.rejects(registerScenePhoto('LAKE', photo, dir), { code: 'EEXIST' });
  assert.equal(await fs.readFile(target, 'utf8'), 'original');
  await fs.unlink(target);
  const image = await registerScenePhoto('LAKE', photo, dir);
  assert.deepEqual(image, { filename: 'LAKE.jpg', sizeBytes: bytes.length, sha256: createHash('sha256').update(bytes).digest('hex') });
  await assert.rejects(registerScenePhoto('LAKE', photo, dir), /覆盖/);
  await assert.rejects(registerScenePhoto('RIVER', photo, dir), /重复/);
  assert.deepEqual(JSON.parse(await fs.readFile(file, 'utf8')), [{ ...entries[0], image }, entries[1]]);
  assert.deepEqual((await fs.readdir(dir)).sort(), ['LAKE.jpg', 'catalog.json']);
});

test('studio check rejects invalid entries and preserves archived images for accepted designs', async t => {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), 'lookmate-studio-'));
  t.after(() => fs.rm(root, { recursive: true, force: true }));
  for (const name of ['hairstyles', 'outfit-inspirations']) await fs.mkdir(path.join(root, name));
  const dir = path.join(root, 'studio-catalog/v4');
  await fs.mkdir(dir, { recursive: true });
  const bytes = Buffer.from('test-image');
  const entry = {
    kind: 'TEMPLATE', key: 'duo', version: 'v4', name: '合照', category: 'PORTRAIT', active: false,
    participants: [2], roles: [{ key: 'left', label: '左侧站立者' }, { key: 'right', label: '右侧坐着的人' }],
    presets: {
      scene: '咖啡馆', pose: '一坐一站', hair: '保留发型', clothing: '休闲装', composition: 'PORTRAIT', light: '窗边自然光'
    },
    image: { filename: 'duo.png', sha256: createHash('sha256').update(bytes).digest('hex'), sizeBytes: bytes.length }
  };
  const scan = async (...rows) => {
    await fs.writeFile(path.join(dir, 'catalog.json'), JSON.stringify(rows));
    return catalogueAssets(root);
  };
  await assert.rejects(scan(entry), /ENOENT/);
  await fs.writeFile(path.join(dir, entry.image.filename), bytes);
  const assets = await scan(entry);
  assert.equal(assets.length, 1);
  assert.equal(assets[0].active, false);
  const pair = {
    ...entry, active: true,
    presets: { ...entry.presets, hair: '左侧：短发；右侧：长发', clothing: '左侧：衬衫；右侧：外套' }
  };
  assert.equal((await scan(pair))[0].active, true);
  assert.equal((await scan({ ...entry, active: true, participants: [1], roles: [entry.roles[0]] }))[0].active, true);
  for (const field of ['hair', 'clothing']) {
    for (const value of ['未分配', '左侧：甲；左侧 ：乙', '左侧：甲；右侧： ', ' ：甲；右侧：乙', '左侧甲；右侧：乙', '左侧：甲；右侧：乙；']) {
      await assert.rejects(scan({ ...pair, presets: { ...pair.presets, [field]: value } }), /清单/);
    }
  }
  await assert.rejects(scan(entry, entry), /重复/);
  await fs.writeFile(path.join(dir, 'copy.png'), bytes);
  const copy = { ...entry, key: 'copy', image: { ...entry.image, filename: 'copy.png' } };
  await assert.rejects(scan(entry, copy), /图片内容重复/);
  await assert.rejects(scan({ ...entry, image: { ...entry.image, sha256: '0'.repeat(64) } }), /摘要/);
  await assert.rejects(scan({ ...entry, image: { ...entry.image, sizeBytes: 1 } }), /大小/);
  await assert.rejects(scan({ ...entry, image: { ...entry.image, filename: '../secret.png' } }), /文件名/);
  for (const change of [
    { version: 'v2' }, { participants: [1] }, { active: 'false' }, { roles: [entry.roles[0], entry.roles[0]] },
    { presets: { ...entry.presets, composition: '半身' } }, { roles: [{ key: 'left', label: ' ' }, entry.roles[1]] },
    { presets: { ...entry.presets, light: '' } }, { category: '' }, { kind: 'UNSUPPORTED' }, { unknown: true }
  ]) await assert.rejects(scan({ ...entry, ...change }), /清单/);
});

test('studio coverage counts approved active photos once by role count within the selected version', () => {
  const poses = [1, 2, 3, 4].map(roles => ({
    active: true, sha256: String(roles).repeat(64), studio: { kind: 'POSE', key: 'p' + roles, version: 'v1', roles }
  }));
  const inactive = { ...poses[0], active: false, studio: { ...poses[0].studio, key: 'old' } };
  const earlier = { ...poses[0], studio: { ...poses[0].studio, version: 'v2' } };
  const assets = [...poses, inactive, earlier];
  const approved = { 'POSE/p2': poses[1].sha256, 'POSE/p4': poses[3].sha256 };
  assert.deepEqual(studioCoverage(assets, 'v1', approved), {
    场景: { active: 0, approved: 0, target: 60 },
    单人动作: { active: 1, approved: 0, target: 60 },
    双人动作: { active: 1, approved: 1, target: 30 },
    多人动作: { active: 2, approved: 1, target: 20 },
    写真模板: { active: 0, approved: 0, target: 50 }
  });
  assert.throws(() => studioCoverage(assets, 'v1', []), /验收清单/);
  assert.throws(() => studioCoverage(assets, 'v1', { 'POSE/p2': poses[0].sha256 }), /验收摘要/);
  assert.throws(() => studioCoverage(assets, 'v1', { 'POSE/old': inactive.sha256 }), /已下架/);
  assert.throws(() => studioCoverage(assets, 'v2', approved), /缺失/);
});

const studioRoot = new URL('../apps/server/src/main/resources/studio-catalog/', import.meta.url);
const manifest = async version => JSON.parse(await fs.readFile(new URL(version + '/catalog.json', studioRoot), 'utf8'));

test('v3 retains the seven previous choices and ranks the named travel and hiking examples', async () => {
  const poses = await manifest('v3');
  assert.ok(poses.every(row => row.kind === 'POSE' && row.version === 'v3'));
  for (const old of (await manifest('v1')).filter(row => row.kind === 'POSE')) {
    const current = poses.find(row => row.key === old.key);
    assert.equal(current.name, old.name);
    assert.deepEqual(current.participants, old.participants);
  }
  const matching = (n, key) => poses.filter(row => row.participants[0] === n
    && row.presets.sceneKeys?.split(',').includes(key)).map(row => row.key);
  assert.deepEqual(matching(2, 'WUGONG').slice(0, 3), ['RIDGE_PAIR', 'PEAK_PAIR', 'REACH_BACK']);
  for (const [key, solo, pair] of [
    ['WUGONG', 'POLE_VIEW', 'RIDGE_PAIR'], ['SIGUNIANG', 'PACK_FIT', 'PEAK_PAIR'],
    ['ERHAI', 'LAKE_STROLL', 'SHORE_HANDS'], ['CAFE', 'REST_CHIN', 'TABLE_EYES'],
    ['BUND', 'HALF_TURN', 'NIGHT_PAIR'], ['PALACE', 'SLOW_TURN', 'BRIDGE_WALK'], ['BEACH', 'WADE', 'JUMP_PAIR']
  ]) {
    assert.ok(matching(1, key).includes(solo));
    assert.ok(matching(2, key).includes(pair));
    assert.ok(matching(3, key).length && matching(4, key).length);
  }
  assert.match(poses.find(row => row.key === 'POLE_VIEW').presets.requires, /登山杖/);
});

test('v3 inventory rejects duplicate poses, category drift, bad roles, unknown tags and source mismatches', async () => {
  const scenes = await manifest('v2');
  const poses = await manifest('v3');
  for (const change of [
    row => { row.name = poses[1].name; },
    row => { row.presets.pose = poses[1].presets.pose; },
    row => { row.category = 'HIKING'; },
    row => { row.roles[0].key = 'p2'; },
    row => { row.presets.styles = 'HK,HK'; },
    row => { row.presets.styles = 'UNKNOWN'; },
    row => { row.presets.sceneKeys = 'UNKNOWN'; },
    row => { row.presets.sceneCategories = 'UNKNOWN'; },
    row => { row.presets.source = 'TEXT'; },
    row => { row.image = null; }
  ]) {
    const copy = structuredClone(poses[0]);
    change(copy);
    assert.throws(() => validatePoses([copy, ...poses.slice(1)], scenes), /动作/);
  }
  assert.throws(() => validatePoses(poses.slice(1), scenes), /数量/);
});

test('pose registration checks 3:4 and source, records bytes once, and never approves a sample', async t => {
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), 'lookmate-pose-'));
  t.after(() => fs.rm(dir, { recursive: true, force: true }));
  const file = path.join(dir, 'catalog.json');
  const rows = ['TEST_A', 'TEST_B'].map(key => ({
    key, kind: 'POSE', version: 'v3', active: true, presets: { source: 'TEXT' }, image: null
  }));
  await fs.writeFile(file, JSON.stringify(rows));
  const png = new URL('v3/STAND.png', studioRoot);
  await assert.rejects(registerPosePhoto('../TEST_A', 'AI', png, dir), /无效/);
  await assert.rejects(registerPosePhoto('TEST_A', 'TEXT', png, dir), /来源/);
  await assert.rejects(registerPosePhoto('TEST_A', 'AI', file, dir), /格式/);
  await assert.rejects(registerPosePhoto('TEST_A', 'PHOTO', new URL('v1/STAND.png', studioRoot), dir), /3:4/);
  await assert.rejects(registerPosePhoto('TEST_A', 'PHOTO', new URL('v2/CAFE.jpg', studioRoot), dir), /3:4/);
  await assert.rejects(registerPosePhoto('UNKNOWN', 'AI', png, dir), /未找到/);
  assert.deepEqual(JSON.parse(await fs.readFile(file, 'utf8')), rows);
  const target = path.join(dir, 'TEST_A.png');
  await fs.writeFile(target, 'original');
  await assert.rejects(registerPosePhoto('TEST_A', 'AI', png, dir), { code: 'EEXIST' });
  assert.equal(await fs.readFile(target, 'utf8'), 'original');
  await fs.unlink(target);
  const image = await registerPosePhoto('TEST_A', 'AI', png, dir);
  const bytes = await fs.readFile(png);
  assert.deepEqual(image, { filename: 'TEST_A.png', sizeBytes: bytes.length, sha256: createHash('sha256').update(bytes).digest('hex') });
  assert.deepEqual(await fs.readFile(target), bytes);
  await assert.rejects(registerPosePhoto('TEST_A', 'AI', png, dir), /覆盖/);
  await assert.rejects(registerPosePhoto('TEST_B', 'PHOTO', png, dir), /重复/);
  assert.deepEqual(JSON.parse(await fs.readFile(file, 'utf8')), [{ ...rows[0], image, presets: { source: 'AI' } }, rows[1]]);
  assert.deepEqual((await fs.readdir(dir)).sort(), ['TEST_A.png', 'catalog.json']);
});
