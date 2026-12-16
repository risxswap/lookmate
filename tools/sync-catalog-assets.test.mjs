import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { catalogueAssets, parseProperties, qiniuEtag, sign, studioCoverage, syncAsset } from './sync-catalog-assets.mjs';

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
});

test('studio check rejects invalid entries and preserves archived images for accepted designs', async t => {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), 'lookmate-studio-'));
  t.after(() => fs.rm(root, { recursive: true, force: true }));
  for (const name of ['hairstyles', 'outfit-inspirations']) await fs.mkdir(path.join(root, name));
  const dir = path.join(root, 'studio-catalog/v3');
  await fs.mkdir(dir, { recursive: true });
  const bytes = Buffer.from('test-image');
  const entry = {
    kind: 'TEMPLATE', key: 'duo', version: 'v3', name: '合照', category: 'PORTRAIT', active: false,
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
