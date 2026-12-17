import {test, before, after} from 'node:test';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import vm from 'node:vm';

const project = fs.mkdtempSync(path.join(os.tmpdir(), 'lookmate-device-'));
const device = path.join(project, 'device-test');
const prefix = 'lookmate:mini-device:';

// Exercise the actual compiler without changing either of the developer's open projects.
before(() => {
    for (const entry of ['scripts', 'src', 'project.config.json']) {
        fs.cpSync(entry, path.join(project, entry), {recursive: true});
    }
    fs.symlinkSync(path.resolve('node_modules'), path.join(project, 'node_modules'), 'dir');
    fs.mkdirSync(device);
    fs.writeFileSync(path.join(device, 'project.private.config.json'), '{"private":true}');
    for (const flags of [['--device'], []]) {
        for (const script of ['build', 'check']) {
            execFileSync(process.execPath, [`scripts/${script}.mjs`, ...flags], {cwd: project});
        }
    }
});
after(() => fs.rmSync(project, {recursive: true, force: true}));

function runtime(directory, platform, version, stored = new Map()) {
    const modules = new Map(), calls = [], reads = [], notices = [];
    let app;
    const wx = {
        getDeviceInfo: () => ({platform}),
        getAccountInfoSync: typeof version === 'function' ? version : () => ({miniProgram: {envVersion: version}}),
        getStorageSync(key) { reads.push(key); return stored.get(key); },
        setStorageSync: (key, value) => stored.set(key, value),
        showToast: ({title}) => notices.push(title),
        showModal: ({content}) => notices.push(content),
        login: options => options.success({code: 'test'}),
        request(options) { calls.push(options.url); options.fail(); }
    };
    function load(name) {
        const file = path.resolve(directory, 'dist', name) + '.js';
        if (modules.has(file)) return modules.get(file);
        const exports = {};
        modules.set(file, exports);
        vm.runInNewContext(fs.readFileSync(file, 'utf8'), {
            exports, wx, App: value => { app = value; },
            require: spec => load(path.resolve(path.dirname(file), spec))
        });
        return exports;
    }
    return {load, launch() { load('app'); app.onLaunch(); }, calls, reads, notices, stored};
}

test('device project keeps its own settings, the same AppID and URL checks after a normal build', () => {
    const read = (dir, name = 'project.config.json') => JSON.parse(fs.readFileSync(path.join(dir, name)));
    assert.equal(read(device).appid, read(project).appid);
    assert.notEqual(read(device).projectname, read(project).projectname);
    assert.equal(read(device).miniprogramRoot, 'dist/');
    assert.equal(read(device).setting.urlCheck, true);
    assert.deepEqual(read(device, 'project.private.config.json'), {private: true});
    for (const [platform, version, development] of [
        ['ios', 'develop', false], ['android', 'develop', false], ['devtools', 'develop', true],
        ['devtools', 'trial', false], ['ios', 'release', false]
    ]) {
        const normal = runtime(project, platform, version).load('config');
        assert.equal(normal.API_BASE, development ? 'https://lookmate-dev.labno3.com/api' : 'https://lookmate.labno3.com/api');
        assert.equal(normal.STORAGE_PREFIX, development ? 'lookmate:mini-dev:' : 'lookmate:mini:');
    }
    const broken = runtime(project, 'devtools', () => { throw Error('unavailable'); });
    assert.throws(() => broken.launch(), /unavailable/);
    assert.deepEqual(broken.reads, []);
});

test('device previews identify the environment and never retry a failed login in production', async () => {
    for (const platform of ['ios', 'android', 'devtools']) {
        const env = runtime(device, platform, 'develop');
        env.launch();
        assert.match(env.notices[0], /真机测试.*开发环境/);
        await assert.rejects(env.load('lib/auth').manualLogin(), /网络连接失败/);
        assert.deepEqual(env.calls, ['https://lookmate-dev.labno3.com/api/auth/wechat/login']);
        assert.equal(env.load('config').STORAGE_PREFIX, prefix);
    }
});

test('device previews isolate and restore sessions, selected people, drafts and submission keys', () => {
    const session = {token: 'test', expiresAt: '2099-01-01', account: {id: 'a', defaultPersonId: '1'}};
    const stored = new Map(['lookmate:mini:', 'lookmate:mini-dev:'].map(key => [key + 'session:v1', session]));
    const env = runtime(device, 'ios', 'develop', stored);
    env.launch();
    assert.equal(env.load('lib/session').session(), null);
    assert.deepEqual(env.reads, [prefix + 'session:v1']);
    env.load('lib/session').saveSession({...session, token: 'device'});
    const storage = env.load('lib/storage');
    storage.rememberPersonId('a', '2');
    storage.writeStored('studio-drafts:2', ['draft']);
    storage.writeStored('studio-pending:2:3', {key: 'pending'});
    for (const key of ['lookmate:mini:', 'lookmate:mini-dev:']) assert.equal(stored.get(key + 'session:v1'), session);
    const restart = runtime(device, 'ios', 'develop', stored);
    restart.launch();
    const restored = restart.load('lib/storage');
    assert.equal(restart.load('lib/session').session().token, 'device');
    assert.equal(restored.currentPersonId(), '2');
    assert.deepEqual(restored.readStored('studio-drafts:2'), ['draft']);
    assert.deepEqual(restored.readStored('studio-pending:2:3'), {key: 'pending'});
    assert.ok(restart.reads.every(key => key.startsWith(prefix)));
});

test('device builds refuse trial, release and unreadable versions before accessing storage or APIs', async () => {
    for (const version of ['trial', 'release', undefined, () => { throw Error('unavailable'); }]) {
        const env = runtime(device, 'android', version);
        env.launch();
        assert.match(env.notices[0], /仅限开发版/);
        await assert.rejects(env.load('lib/auth').manualLogin(), /仅限开发版/);
        await assert.rejects(env.load('lib/request').request('/auth/me'), /仅限开发版/);
        assert.throws(() => env.load('lib/storage').writeStored('draft', 'x', 'a'), /仅限开发版/);
        assert.deepEqual([env.calls, env.reads, env.stored.size], [[], [], 0]);
    }
});
