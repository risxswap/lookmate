import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import test from 'node:test';

const ts = createRequire(import.meta.url)('typescript');
function load(name, request, sessionStorage) {
  const src = readFileSync(new URL('../src/features/' + name + '.ts', import.meta.url), 'utf8');
  const { outputText } = ts.transpileModule(src, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  });
  const exports = {};
  new Function('require', 'exports', 'sessionStorage', outputText)(
    path => {
      assert.equal(path, '../../api/client');
      return { request };
    }, exports, sessionStorage);
  return exports;
}

test('追加效果图按设计、账号隔离恢复记录，迟到的成功回包不能移除新提交', () => {
  const store = {
    getItem(key) { return this[key] ?? null; },
    setItem(key, value) { this[key] = value; },
    removeItem(key) { delete this[key]; },
  };
  const { variantRecovery } = load('workspace/variants', undefined, store);
  const generation = load('generation/api', undefined, store);
  const first = { key: 'a', body: { baseFileId: '9007199254740995', scene: { mode: 'AUTO' }, pose: { mode: 'KEEP' } } };
  const second = { ...first, key: 'b' };
  const normal = { key: 'ordinary', accountId: '1', kind: 'CREATE' };
  generation.savePending(normal);
  const recovery = variantRecovery('1', '23');
  recovery.save(first);
  assert.deepEqual(recovery.read(), first);
  assert.deepEqual(generation.readPending('1'), normal);
  assert.equal(variantRecovery('12', '3').read(), null);
  assert.equal(variantRecovery('1', '24').read(), null);
  assert.equal(variantRecovery('2', '23').read(), null);
  recovery.save(second);
  recovery.clear(first);
  assert.deepEqual(recovery.read(), second);
  generation.clearGenerationRecovery();
  assert.equal(recovery.read(), null);
  assert.equal(generation.readPending('1'), null);
});

test('分页、封面与按原编号重提变体均保留字符串 ID', async () => {
  const calls = [];
  const { variantsApi } = load('workspace/variants', (path, options) => calls.push({ path, options }));
  const id = '9007199254740993';
  const fileId = '9007199254740995';
  const api = variantsApi(id);
  const { signal } = new AbortController();
  await api.page(2, signal);
  const body = { baseFileId: fileId, scene: { mode: 'PRESET', value: 'CAFE' }, pose: { mode: 'IMAGE', fileId } };
  const operation = { body, key: 'same-key' };
  await api.submit(operation);
  await api.submit(operation);
  await api.cover(fileId);
  assert.deepEqual(calls[0], { path: '/designs/' + id + '/variants?page=2&pageSize=20', options: { signal } });
  assert.deepEqual(calls[1], { path: '/designs/' + id + '/variants', options: {
    method: 'POST', headers: { 'Idempotency-Key': operation.key }, body,
  } });
  assert.deepEqual(calls[1], calls[2]);
  assert.deepEqual(calls[3], { path: '/designs/' + id + '/cover', options: { method: 'PUT', body: { fileId } } });
});
