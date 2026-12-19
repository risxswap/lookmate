import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';

function fixture() {
    const account = { id: 'A' };
    const state = { personId: '1', opened: 0, requests: [], reply: () => ({ version: '0', channels: [] }) };
    const mocks = {
        'lib/auth': { getAccount: () => account, requireAccount: async () => account },
        'lib/current-person': {
            currentPersonId: () => state.personId,
            currentPersonScope: () => account.id + ':' + state.personId,
            selectPerson: async id => ({ currentPerson: { id } })
        },
        'lib/request': {
            request: async (path, options) => {
                state.requests.push([path, options]);
                return state.reply();
            }
        },
        'lib/ui': { errorMessage: error => error.message },
        'lib/files': {}, 'lib/storage': {}, 'lib/pagination': {}, 'features/page': {},
        'features/catalog': {}, 'features/account-list': {}
    };
    function load(file) {
        const key = file.pathname.split('/src/')[1].replace(/\.ts$/, '');
        if (mocks[key]) return mocks[key];
        const exports = {};
        const js = ts.transpileModule(readFileSync(file, 'utf8'), {
            compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS }
        }).outputText;
        runInNewContext(js, {
            exports, require: name => load(new URL(name + '.ts', file)),
            Page: page => { state.page = page; }
        });
        return exports;
    }
    load(new URL('../src/pages/me/index.ts', import.meta.url));
    const page = state.page;
    page.setData = data => Object.assign(page.data, data);
    page.selectComponent = selector => {
        assert.equal(selector, '#preferences');
        return { openEditor: () => state.opened++ };
    };
    return state;
}

test('me opens the photo preference editor and updates the summary without refreshing', async () => {
    const state = fixture();
    const { page } = state;
    await page.load();
    assert.equal(page.data.interestSummary, '去选择');
    page.openInterests();
    assert.equal(state.opened, 1);
    page.interestsSaved({ detail: { personId: '1', channels: ['HIKING', 'COAST'], version: '1' } });
    assert.equal(page.data.interestSummary, '户外徒步、海边度假');
    page.interestsSaved({ detail: { personId: '1', channels: [], version: '2' } });
    assert.equal(page.data.interestSummary, '去选择');
    assert.deepEqual(structuredClone(state.requests), [['/people/1/recommendation', {}]]);
});

test('late reads never replace a new save or a different person’s summary', async () => {
    const state = fixture();
    const { page } = state;
    const first = Promise.withResolvers();
    state.reply = () => first.promise;
    const read = page.load({ currentPerson: { id: '1' } });
    page.interestsSaved({ detail: { personId: '1', channels: ['NATURE'], version: '1' } });
    first.resolve({ channels: [], version: '0' });
    await read;
    assert.equal(page.data.interestSummary, '自然四季');

    const stale = Promise.withResolvers();
    state.reply = () => stale.promise;
    const refresh = page.load({ currentPerson: { id: '1' } });
    state.personId = '2';
    state.reply = () => ({ channels: ['STREET', 'NATURE', 'STUDIO'], version: '3' });
    await page.changePerson({ detail: { currentPerson: { id: '2' } } });
    stale.resolve({ channels: ['HIKING'], version: '1' });
    await refresh;
    page.interestsSaved({ detail: { personId: '1', channels: [], version: '2' } });
    assert.equal(state.requests.at(-1)[0], '/people/2/recommendation');
    assert.equal(page.data.interestSummary, '城市街拍等 3 项');
});

test('a failed summary read keeps the profile and editor accessible', async () => {
    const state = fixture();
    state.reply = () => { throw Error('offline'); };
    const { page } = state;
    await page.load();
    assert.equal(page.data.account.id, 'A');
    assert.equal(page.data.error, '');
    assert.equal(page.data.interestSummary, '');
    page.openInterests();
    assert.equal(state.opened, 1);
    state.reply = () => ({ channels: ['TRAVEL'], version: '1' });
    await page.load();
    assert.equal(page.data.interestSummary, '旅行打卡');
});
