import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';

function applyPatch(data,patch) {
  for (const [key,value] of Object.entries(patch)) {
    const match=/^items\[(\d+)\](?:\.(\w+))?$/.exec(key);
    if (!match) data[key]=value;
    else if (match[2]) data.items[match[1]][match[2]]=value;
    else data.items[match[1]]=value;
  }
}

const tick=()=>new Promise(resolve=>setImmediate(resolve));
const tap=id=>({currentTarget:{dataset:{id}}});
const ok=data=>({statusCode:200,data:{data}});
const fail=(statusCode=500)=>({statusCode,data:{code:'CATALOG_UNAVAILABLE',message:'请稍后重试'}});
const item=(key,patch={})=>({key,kind:'POSE',version:'1',name:'动作 '+key,availability:'AVAILABLE',
    image:{url:'/api/catalogs/POSE/assets/v1/'+key+'.jpg'},participants:[2],
    thumbnail:{url:'https://example.invalid/'+key,expiresAt:'2099-01-01T00:00:00Z'}, ...patch});
const page=(items,page=1,total=items.length)=>ok({items,page,total,pageSize:12});
const compiled=new Map();

function fixture(){
    const calls=[],events=[],stored=new Map(),modules=new Map();
    const env={calls,events,handle:()=>page([])};
    const wx={
        getStorageSync:key=>stored.get(key),
        setStorageSync:(key,value)=>stored.set(key,structuredClone(value)),
        removeStorageSync:key=>stored.delete(key),
        downloadFile(options){
            if(env.download)return env.download(options);
            options.success({statusCode:200,tempFilePath:'local-'+options.url.split('/').pop()});
        },
        request(options){
            const url=new URL(options.url);
            const call={path:url.pathname.slice(4),...Object.fromEntries(url.searchParams)};
            calls.push(call);
            Promise.resolve(env.handle(call)).then(options.success,options.fail);
        }
    };
    function load(url){
        if(modules.has(url.href)) return modules.get(url.href);
        const exports={};
        modules.set(url.href,exports);
        if(!compiled.has(url.href)) compiled.set(url.href,ts.transpileModule(readFileSync(url,'utf8'),{
            compilerOptions:{target:ts.ScriptTarget.ES2020,module:ts.ModuleKind.CommonJS}
        }).outputText);
        runInNewContext(compiled.get(url.href),{
            require:spec=>load(new URL(spec+'.ts',url)),exports,wx,Error,Component:def=>env.def=def
        });
        return exports;
    }
    const module=id=>load(new URL('../src/'+id+'.ts',import.meta.url));
    env.login=id=>module('lib/session').saveSession({account:{id,defaultPersonId:'1'},token:'token',expiresAt:'2099-01-01'});
    env.login('A');
    env.storage=module('lib/storage');
    env.recent=module('features/studio-recent');
    module('components/studio-materials/index');
    const def=env.def;
    env.mount=async(kind='POSE')=>{
        const view={...def.methods,data:{...structuredClone(def.data),kind,participants:2,sceneKey:'COAST',disabled:false,selectedKey:''},
            setData(patch){applyPatch(this.data,structuredClone(patch));},triggerEvent(name,detail){events.push([name,detail]);}};
        def.lifetimes.attached.call(view);
        await tick();
        return view;
    };
    return env;
}

test('recommendations and favorites use real filters, server pagination, retained rows and retry',async()=>{
    const env=fixture();
    env.handle=()=>page([item('a')],1,13);
    const view=await env.mount();
    assert.deepEqual(env.calls[0],{path:'/catalogs/POSE',participants:'2',sceneKey:'COAST',page:'1',pageSize:'12'});
    env.handle=()=>fail();
    await view.next();
    assert.ok(view.data.error);
    assert.equal(view.data.items[0].key,'a');
    env.handle=()=>page([item('b'),item('a')],2,13);
    await view.retry();
    assert.equal(env.calls.at(-1).page,'2');
    assert.deepEqual(view.data.items.map(row=>row.key),['a','b']);
    assert.equal(view.data.more,false);
    env.handle=()=>fail();
    const loading=view.refresh();
    assert.equal(view.data.refreshing,true);
    await loading;
    assert.equal(view.data.refreshing,false);
    assert.equal(view.data.items.length,2);
    env.handle=()=>page([item('c')]);
    await view.retry();
    assert.equal(env.calls.at(-1).page,'1');
    assert.deepEqual(view.data.items.map(row=>row.key),['c']);
    env.handle=()=>page([]);
    await view.switchTab(tap(1));
    assert.deepEqual(env.calls.at(-1),{path:'/catalog-favorites',kind:'POSE',participants:'2',sceneKey:'COAST',page:'1',pageSize:'12'});
    assert.deepEqual(view.data.items,[]);
    await view.chooseFilter({detail:{value:1}});
    assert.equal(env.calls.at(-1).category,'PAIR');
    await view.chooseFilter({detail:{value:view.data.options.findIndex(opt=>opt.key==='style:STREET')}});
    assert.equal(env.calls.at(-1).style,'STREET');
    assert.equal(env.calls.at(-1).category,undefined);
});

test('a late page, detached selection and an account change cannot overwrite or select another scope',async()=>{
    const env=fixture();
    let release;
    env.handle=()=>new Promise(resolve=>release=resolve);
    const view=await env.mount();
    env.handle=()=>page([item('fresh'),item('retired',{availability:'UNAVAILABLE'})]);
    await view.switchTab(tap('1'));
    release(page([item('old')]));
    await tick();
    assert.deepEqual(view.data.items.map(row=>row.key),['fresh','retired']);
    view.choose(tap('retired'));
    view.data.disabled=true;
    view.choose(tap('fresh'));
    view.data.disabled=false;
    view.choose(tap('fresh'));
    assert.deepEqual(structuredClone(env.events),[['choose',{key:'fresh',kind:'POSE',version:'1',name:'动作 fresh',url:'local-fresh'}]]);
    env.handle=()=>new Promise(resolve=>release=resolve);
    const pending=view.refresh();
    env.login('B');
    release(page([item('late')]));
    await pending;
    assert.equal(view.data.items[0].key,'fresh');
    view.choose(tap('fresh'));
    env.def.lifetimes.detached.call(view);
    env.login('A');
    view.choose(tap('fresh'));
    assert.equal(env.events.length,1);
});

test('recent materials are bounded keys, revalidated for version, availability, people and current account',async()=>{
    const env=fixture();
    for(const key of ['lost','gone','stale','invalid','retired','b','a','b'])env.recent.rememberMaterial('POSE',key,'1');
    const stored=env.storage.readStored('studio-recent:1:POSE');
    assert.equal(stored.length,6);
    assert.deepEqual(stored[0],{key:'b',version:'1'});
    const view=await env.mount();
    env.handle=({path})=>{
        if(path.endsWith('/access'))return ok({url:'https://example.invalid/'+path.split('/').at(-2)});
        const key=path.split('/').pop();
        if(key==='gone')return fail(404);
        const patch={stale:{version:'2'},invalid:{participants:[1]},retired:{availability:'UNAVAILABLE'}}[key];
        return ok(item(key,{...patch,thumbnail:undefined}));
    };
    await view.switchTab(tap(2));
    await tick();
    assert.deepEqual(view.data.items.map(row=>row.key),['b','a']);
    assert.deepEqual(view.data.items.map(row=>row.url),['local-b.jpg','local-a.jpg']);
    assert.deepEqual(env.calls.filter(call=>call.path.endsWith('/access')).map(call=>call.variant),['THUMBNAIL','THUMBNAIL']);
    env.storage.rememberPersonId('A','2');
    assert.equal((await env.recent.recentMaterials('POSE',2)).length,0);
    env.login('B');
    assert.equal((await env.recent.recentMaterials('POSE',2)).length,0);
});

test('hair and clothing are individual choices, while scenes include participant count and photo attribution',async()=>{
    const env=fixture();
    for(const kind of ['HAIR','OUTFIT','SCENE']){
        const root={HAIR:'hairstyles',OUTFIT:'outfit-inspirations',SCENE:'catalogs/SCENE'}[kind];
        env.handle=()=>page([item('CLOUD_DECK',{kind,version:'v2',image:{url:'/api/'+root+'/assets/v2/cloud.jpg'}})]);
        const view=await env.mount(kind);
        assert.equal(env.calls.at(-1).participants,kind==='SCENE'?'2':undefined);
        assert.equal(env.calls.at(-1).sceneKey,undefined);
        if(kind==='SCENE')assert.equal(view.data.items[0].credit.author,'Leeinm');
        await view.chooseFilter({detail:{value:1}});
        assert.equal(env.calls.at(-1).category,{HAIR:'SHORT',OUTFIT:'DAILY',SCENE:'STREET_PHOTO'}[kind]);
    }
});

test('material tiles appear before slow downloads, remain selectable and ignore stale thumbnails',async()=>{
    const env=fixture();
    let slow;
    const requests=[];
    env.download=options=>{
        requests.push(options.url);
        if(options.url.endsWith('/slow'))slow=options;
        else options.success({statusCode:200,tempFilePath:'local-fast'});
    };
    env.handle=()=>page([item('slow'),item('fast'),item('text',{image:null})],1,13);
    const view=await env.mount();
    assert.equal(view.data.loading,false);
    assert.deepEqual(view.data.items.map(tile=>[tile.url,tile.coverLoading]),[['',true],['local-fast',false],['',false]]);
    assert.equal(view.data.items[0].thumbnail,undefined);
    view.choose(tap('slow'));
    assert.equal(env.events[0][1].key,'slow');
    env.handle=()=>page([item('next')],2,13);
    await view.next();
    assert.equal(requests.length,3);
    env.handle=()=>page([item('slow',{thumbnail:{url:'https://example.invalid/new',expiresAt:'2099-01-01'}})]);
    await view.switchTab(tap(1));
    slow.success({statusCode:200,tempFilePath:'late'});
    await tick();
    assert.equal(view.data.items[0].url,'local-fast');
});

test('failed material thumbnails retry separately without reloading the list or successful tiles',async()=>{
    const env=fixture();
    let failed=true;
    env.download=options=>{
        if(failed && options.url.endsWith('/bad'))options.fail();
        else options.success({statusCode:200,tempFilePath:'local-'+options.url.split('/').pop()});
    };
    env.handle=call=>call.path.endsWith('/access')?fail():page([item('bad'),item('good')]);
    const view=await env.mount();
    assert.equal(view.data.items[0].coverFailed,true);
    assert.equal(view.data.items[1].url,'local-good');
    failed=false;
    await view.retryImage(tap('bad'));
    await tick();
    assert.equal(view.data.items[0].url,'local-bad');
    assert.equal(view.data.items[0].coverFailed,false);
    assert.equal(env.calls.length,2);
});

test('the selected cover can finish after panel teardown without patching detached tiles',async()=>{
    const env=fixture();
    let request;
    env.download=options=>request=options;
    env.handle=()=>page([item('a',{kind:'HAIR'})]);
    const view=await env.mount('HAIR');
    const pending=view.pendingCover('a');
    env.def.lifetimes.detached.call(view);
    request.success({statusCode:200,tempFilePath:'selected'});
    assert.equal(await pending,'selected');
    assert.equal(view.data.items[0].url,'');
});

test('a selected tile retries only the rendered file and shares the replacement with the editor',async()=>{
    const env=fixture();
    let downloads=0;
    env.handle=()=>page([item('hair',{kind:'HAIR'})]);
    env.download=options=>options.success({statusCode:200,tempFilePath:'local-'+ ++downloads});
    const view=await env.mount('HAIR');
    view.data.selectedKey='hair';
    const event={currentTarget:{dataset:{id:'hair',url:'local-1'}}};
    view.imageError(event);
    assert.equal(view.data.items[0].coverFailed,true);
    const retry=view.retryImage(tap('hair'));
    assert.deepEqual(structuredClone(env.events),[['coverretry',{kind:'HAIR',key:'hair',version:'1'}]]);
    assert.equal(await view.pendingCover('hair'),'local-2');
    await retry;
    view.imageError(event);
    assert.equal(view.data.items[0].url,'local-2');
    assert.equal(view.data.items[0].coverFailed,false);
    assert.equal(env.calls.length,1);
});
