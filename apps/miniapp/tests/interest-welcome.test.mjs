import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';

function component() {
    let definition;
    const events = [];
    const modules = new Map();
    function load(file) {
        if (modules.has(file.href)) return modules.get(file.href);
        const exports = {};
        modules.set(file.href, exports);
        const js = ts.transpileModule(readFileSync(file, 'utf8'), {
            compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS }
        }).outputText;
        runInNewContext(js, {
            exports, wx: {}, Error,
            require: name => load(new URL(name + '.ts', file)),
            Component: value => { definition = value; }
        });
        return exports;
    }
    load(new URL('../src/components/interest-welcome/index.ts', import.meta.url));
    const view = {
        ...definition.methods,
        data: { ...structuredClone(definition.data), saving:false, error:'' },
        setData(patch) { Object.assign(this.data, patch); },
        triggerEvent(name, detail) { events.push([name, structuredClone(detail)]); }
    };
    return { view, events, cards:load(new URL('../src/features/interest-cards.ts', import.meta.url)).interestCards, select: id => view.toggle({ currentTarget:{ dataset:{ id } } }) };
}

test('welcome cards use nine different bundled channel photos', () => {
    const { view, cards } = component();
    const { options } = view.data;
    assert.deepEqual(options.map(({selected, ...card}) => card), structuredClone(cards));
    assert.equal(options.length, 9);
    assert.equal(new Set(options.map(x => x.code)).size, 9);
    assert.equal(new Set(options.map(x => x.cover)).size, 9);
    for (const option of options) {
        assert.match(option.cover, /^\/assets\/interest-welcome\/[A-Z_]+\.jpg$/);
        assert.equal(readFileSync('src' + option.cover).readUInt16BE(0), 0xffd8);
        assert.ok(option.label);
        assert.equal(option.selected, false);
    }
});

test('welcome allows more than three interests, ignores empty saves, and keeps choices on retry', () => {
    const { view, select, events } = component();
    view.confirm();
    select('HIKING');
    select('HIKING');
    view.confirm();
    assert.deepEqual(events, []);
    for (const code of ['HIKING','HERITAGE','COAST','SPORT']) select(code);
    view.confirm();
    const expected = ['confirm', { channels:['HIKING','HERITAGE','COAST','SPORT'] }];
    assert.deepEqual(events, [expected]);
    view.setData({ saving:true });
    select('STREET');
    view.confirm();
    view.skip();
    assert.deepEqual(events, [expected]);
    view.setData({ saving:false, error:'保存失败，请重试' });
    view.confirm();
    assert.deepEqual(events, [expected, expected]);
});

test('skipping or closing discards choices without a save', () => {
    const { view, select, events } = component();
    select('COAST');
    view.skip();
    assert.deepEqual(events, [['skip', undefined]]);
    const reopened = component();
    reopened.view.confirm();
    reopened.view.close({ detail:{ visible:true } });
    assert.deepEqual(reopened.events, []);
    reopened.view.close({ detail:{ visible:false } });
    assert.deepEqual(reopened.events, [['skip', undefined]]);
});
