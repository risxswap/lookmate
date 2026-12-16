import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';

const user = { id: 'A' };
const subject = { id:'9007199254740993', name:'林舟', relationship:'伴侣', version:'9007199254740995', status:'ACTIVE', isDefault:true };
const other = { ...subject, id:'9007199254740992', isDefault:false };
const tap = id => ({currentTarget:{dataset:{id}}});
const listing = (items, total=items.length, page=1) => ({items, total, page, pageSize:20});
const ok = data => ({statusCode:200, data:{data}});
const conflict = {statusCode:409, data:{code:'VERSION_CONFLICT',message:'资料已更新，请刷新'}};

function environment(handler) {
    const source = new URL('../src/', import.meta.url);
    const calls = [], storage = new Map(), modules = new Map(), dialogs = [];
    let page, random = 0;
    const wx = {
        getStorageSync:k=>storage.get(k), setStorageSync:(k,v)=>storage.set(k,v), removeStorageSync:k=>storage.delete(k),
        showToast(){}, reLaunch(){}, pageScrollTo(){}, stopPullDownRefresh(){},
        showModal(options) { dialogs.push(options.content); options.success({confirm:true}); },
        getUserCryptoManager:()=>({getRandomValues:o=>o.success({randomValues:new Uint8Array(16).fill(++random).buffer})}),
        request(options) {
            const url = new URL(options.url);
            if(url.pathname.endsWith('/auth/me')) return options.success(ok(user));
            const call = {path:url.pathname.slice(4), method:options.header['X-HTTP-Method-Override'] ?? options.method,
                params:url.searchParams, body:options.data && structuredClone(options.data)};
            calls.push(call);
            Promise.resolve().then(()=>handler(call)).then(options.success, options.fail);
        }
    };
    function load(name, base = source) {
        const file = new URL(name+'.ts',base);
        if(modules.has(file.href)) return modules.get(file.href);
        const result = {};
        modules.set(file.href,result);
        const js = ts.transpileModule(readFileSync(file,'utf8'),{compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}}).outputText;
        runInNewContext(`(function(require,exports){${js}\n})`,{wx, Error, Uint8Array, Page(definition) {
            page = definition;
            page.setData = patch=>Object.assign(page.data,patch);
        }})(specifier=>load(specifier,file),result);
        return result;
    }
    const session=load('lib/session');
    session.saveSession({account:user,token:'T',expiresAt:'2099-01-01T00:00:00Z'});
    load('pages/people/index');
    return {page, calls, dialogs, session};
}

test('people use string IDs, scoped server pagination and retry the failed page',async()=>{
    let failed=false;
    const {page,calls}=environment(({params})=>{
        if(params.get('status')==='ARCHIVED') return ok(listing([]));
        if(params.get('page')==='1') return ok(listing([subject],21));
        if(!failed){ failed=true; throw new Error(); }
        return ok(listing([other],21,2));
    });
    await page.onLoad();
    assert.equal(calls[0].params.get('status'),'ACTIVE');
    assert.equal(calls[0].params.get('pageSize'),'20');
    await page.onReachBottom();
    assert.equal(page.data.items.length,1);
    assert.ok(page.data.error);
    await page.retry();
    assert.deepEqual(calls.map(c=>c.params.get('page')),['1','2','2']);
    assert.deepEqual(Array.from(page.data.items,p=>p.id),[subject.id,other.id]);
    await page.switchStatus(tap('ARCHIVED'));
    assert.equal(page.data.items.length,0);
    assert.equal(calls.at(-1).params.get('page'),'1');
});

test('a lost create response preserves form and request UUID until explicit retry',async()=>{
    let failed=false;
    const {page,calls}=environment(({method})=>{
        if(method==='GET') return ok(listing([subject]));
        if(!failed){ failed=true; throw new Error(); }
        return ok(other);
    });
    await page.onLoad();
    page.add();
    page.setData({name:' 林舟 ',relationship:' '});
    await page.save();
    assert.ok(page.data.error);
    assert.ok(page.data.editing);
    await page.save();
    const writes = calls.filter(c=>c.method==='POST');
    assert.equal(writes.length,2);
    assert.equal(writes[0].body.name,'林舟');
    assert.ok(!('relationship' in writes[0].body));
    assert.match(writes[0].body.clientRequestId,/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/);
    assert.deepEqual(writes[1].body,writes[0].body);
    assert.equal(page.data.editing,false);
    page.add();
    page.setData({name:'林舟'});
    await page.save();
    assert.notEqual(calls.filter(c=>c.method==='POST').at(-1).body.clientRequestId,writes[0].body.clientRequestId);
});

test('editing sends an explicit clear with the string version and does not lose input on conflict', async()=>{
    const {page,calls}=environment(({method})=>method==='PATCH'?conflict:ok(listing([subject])));
    await page.onLoad();
    page.edit(tap(subject.id));
    page.setData({name:'小林', relationship:''});
    await page.save();
    assert.equal(calls.at(-1).path,'/people/'+subject.id);
    assert.deepEqual(calls.at(-1).body,{name:'小林',relationship:null,version:subject.version});
    assert.match(page.data.error,/更新/);
    assert.equal(page.data.name,'小林');
    assert.equal(page.data.editing,true);
});

test('archiving a default requires explicit replacement and restoration keeps the same person ID',async()=>{
    const archived={...subject,isDefault:false,status:'ARCHIVED',version:'9007199254740996'};
    const {page,calls}=environment(({method,path,params})=>{
        if(method==='GET')return ok(listing(params.get('status')==='ARCHIVED'?[archived]:[subject,other]));
        return ok(path.endsWith('archive')?archived:subject);
    });
    await page.onLoad();
    await page.archive(tap(subject.id));
    assert.equal(calls.length,1);
    await page.replace(tap(other.id));
    await page.switchStatus(tap('ARCHIVED'));
    await page.restore(tap(archived.id));
    const writes=calls.filter(c=>c.method==='POST');
    assert.equal(writes[0].path,'/people/'+subject.id+'/archive');
    assert.deepEqual(writes[0].body,{version:subject.version,replacementPersonId:other.id});
    assert.equal(writes[1].path,'/people/'+subject.id+'/restore');
    assert.deepEqual(writes[1].body,{version:archived.version});
});

test('retry after a rejected archive refreshes the list without replaying a write',async()=>{
    const {page,calls}=environment(({method})=>method==='POST'?conflict:ok(listing([other])));
    await page.onLoad();
    await page.archive(tap(other.id));
    assert.equal(page.data.items.length,1);
    await page.retry();
    assert.deepEqual(calls.map(c=>c.method),['GET','POST','GET']);
    assert.equal(calls.at(-1).params.get('page'),'1');
});

test('the last active person is protected and a changed session cannot write their info',async()=>{
    const {page,calls,session}=environment(()=>ok(listing([subject])));
    await page.onLoad();
    await page.archive(tap(subject.id));
    assert.equal(page.data.replacing,null);
    page.edit(tap(subject.id));
    session.saveSession({account:{id:'B'},token:'T2',expiresAt:'2099-01-01T00:00:00Z'});
    page.onShow();
    assert.equal(page.data.items.length,0);
    assert.equal(page.data.editing,false);
    await page.save();
    assert.equal(calls.length,1);
});
