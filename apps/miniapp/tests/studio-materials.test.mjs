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
const change=(scope,filters={})=>({detail:{scope,filters}});
const ok=data=>({statusCode:200,data:{data}});
const fail=(statusCode=500)=>({statusCode,data:{code:'CATALOG_UNAVAILABLE',message:'请稍后重试'}});
const item=(key,patch={})=>({key,kind:'POSE',version:'1',name:'动作 '+key,availability:'AVAILABLE',
    image:{url:'/api/catalogs/POSE/assets/v1/'+key+'.jpg'},participants:[2],
    thumbnail:{url:'https://example.invalid/'+key,expiresAt:'2099-01-01T00:00:00Z'}, ...patch});
const page=(items,page=1,total=items.length)=>ok({items,page,total,pageSize:6,batch:'4',release:'lm1'});
const compiled=new Map();

function fixture(){
    const calls=[],events=[],stored=new Map(),modules=new Map();
    const env={calls,events,handle:()=>page([]),writes:[]};
    const wx={
        showModal(options){options.success({confirm:env.confirm});},
        showToast(){},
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
            if(options.method!=='GET')env.writes.push({method:options.method,path:call.path,body:structuredClone(options.data)});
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
    env.interestPicker=()=>{
        module('components/interest-picker/index');
        const picker=env.def;
        return {...picker.methods,data:{...structuredClone(picker.data),personId:'2'},
            setData(patch){applyPatch(this.data,structuredClone(patch));},triggerEvent(name,detail){events.push([name,structuredClone(detail)]);}};
    };
    env.filter=(kind='HAIR',options={})=>{
        module('components/catalog-filter/index');
        const {data,methods,observers,pageLifetimes}=env.def;
        return {...methods, observers, pageLifetimes, data:{...structuredClone(data), kind, personId:'2', fixedCount:0,
            categories:[], filters:{}, scope:'featured', ...options},
            setData(patch){applyPatch(this.data,structuredClone(patch));},
            triggerEvent(name,detail){events.push([name,structuredClone(detail)]);}};
    };
    env.mount=async(kind='POSE',personId='1')=>{
        const view={...def.methods,data:{...structuredClone(def.data),kind,personId,participants:2,sceneKey:'COAST',disabled:false,selectedKey:''},
            setData(patch){applyPatch(this.data,structuredClone(patch));},triggerEvent(name,detail){events.push([name,detail]);}};
        def.lifetimes.attached.call(view);
        await tick();
        return view;
    };
    return env;
}

test('recommendations and favorites use real filters, server pagination, retained rows and retry',async()=>{
    const env=fixture();
    env.handle=()=>page([item('a')],1,7);
    const view=await env.mount();
    assert.deepEqual(env.calls[0],{path:'/catalogs/POSE',participants:'2',sceneKey:'COAST',page:'1',pageSize:'6',scope:'recommended',personId:'1'});
    env.handle=()=>fail();
    await view.next();
    assert.ok(view.data.error);
    assert.equal(view.data.items[0].key,'a');
    env.handle=()=>page([item('b'),item('a')],2,7);
    await view.retry();
    assert.equal(env.calls.at(-1).page,'2');
    assert.equal(env.calls.at(-1).batch,'4');
    assert.equal(env.calls.at(-1).release,'lm1');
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
    await view.changeFilters(change('favorites'));
    assert.deepEqual(env.calls.at(-1),{path:'/catalog-favorites',kind:'POSE',participants:'2',sceneKey:'COAST',page:'1',pageSize:'12'});
    assert.deepEqual(view.data.items,[]);
    await view.changeFilters(change('favorites',{category:'PAIR,FRIENDS',style:'STREET,HK'}));
    assert.deepEqual(env.calls.at(-1), {path:'/catalogs/POSE',scope:'recommended',range:'favorites',personId:'1',
        page:'1',pageSize:'12',participants:'2',sceneKey:'COAST',category:'PAIR,FRIENDS',style:'STREET,HK'});
});

test('a late page, detached selection and an account change cannot overwrite or select another scope',async()=>{
    const env=fixture();
    let release;
    env.handle=()=>new Promise(resolve=>release=resolve);
    const view=await env.mount();
    env.handle=()=>page([item('fresh'),item('retired',{availability:'UNAVAILABLE'})]);
    await view.changeFilters(change('favorites'));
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
    await view.changeFilters(change('recent'));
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
        const filters={HAIR:{length:'SHORT,LONG'},OUTFIT:{occasion:'DAILY,TRAVEL'},SCENE:{category:'ART,NIGHT'}}[kind];
        await view.changeFilters(change('all',filters));
        const query=env.calls.at(-1);
        assert.equal(query.range,'all');
        assert.equal(query.participants,kind==='SCENE'?'2':undefined);
        for(const [key,value] of Object.entries(filters))assert.equal(query[key],value);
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
    await view.changeFilters(change('favorites'));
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

test('a retired batch restarts the first page without mixing releases, a failed restart retries from page one',async()=>{
    const env=fixture();
    env.handle=()=>page([item('old')],1,14);
    const view=await env.mount();
    const expired={statusCode:409,data:{code:'RECOMMENDATION_EXPIRED',message:'刷新'}};
    env.handle=call=>call.page==='2'?expired:fail();
    await view.next();
    assert.ok(view.data.error);
    assert.deepEqual(view.data.items,[]);
    assert.deepEqual(env.calls.map(c=>[c.page,c.batch]),[['1',undefined],['2','4'],['1',undefined]]);
    env.handle=()=>ok({page:1,pageSize:6,total:7,batch:'0',release:'lm2',items:[item('new')]});
    await view.retry();
    assert.equal(env.calls.at(-1).page,'1');
    assert.deepEqual(view.data.items.map(i=>i.key),['new']);
    env.handle=call=>call.page==='2'?expired:page([item('latest')]);
    await view.next();
    assert.equal(env.calls.at(-2).batch,'0');
    assert.equal(env.calls.at(-2).release,'lm2');
    assert.deepEqual(view.data.items.map(i=>i.key),['latest']);
});

test('empty channels stay empty and only an unpublished catalogue falls back, preserving cast filters',async()=>{
    const env=fixture();
    const view=await env.mount();
    await view.changeFilters(change('all',{channel:'STREET'}));
    assert.equal(env.calls.length,2);
    assert.equal(env.calls.at(-1).channel,'STREET');
    assert.deepEqual(view.data.items,[]);
    env.handle=call=>call.scope?{statusCode:503,data:{code:'CATALOG_NOT_READY'}}:page([item(call.page)],Number(call.page),7);
    await view.refresh();
    assert.ok(!view.data.feedNotice);
    assert.equal(view.data.error,'');
    await view.next();
    assert.deepEqual(view.data.items.map(i=>i.key),['1','2']);
    assert.deepEqual(env.calls.at(-1),{path:'/catalogs/POSE',participants:'2',page:'2',pageSize:'6',sceneKey:'COAST'});
    env.handle=()=>page([]);
    await view.refresh();
    assert.equal(env.calls.at(-1).scope,'recommended');
    assert.deepEqual(view.data.items,[]);
    await view.showAll();
    assert.deepEqual(env.calls.at(-1),{path:'/catalogs/POSE',participants:'2',page:'1',pageSize:'6'});
});

test('an editor change resets the temporary channel and ignores a late personalized page',async()=>{
    const env=fixture();
    const view=await env.mount('HAIR','2');
    assert.equal(env.calls[0].personId,'2');
    let finish;
    env.handle=()=>new Promise(resolve=>finish=resolve);
    const stale=view.changeFilters(change('all',{channel:'COAST'}));
    env.handle=()=>page([item('new',{kind:'HAIR'})]);
    view.data.personId='3';
    env.def.observers['kind,participants,sceneKey,personId'].call(view);
    await tick();
    finish(page([item('old',{kind:'HAIR'})]));
    await stale;
    assert.equal(env.calls.at(-1).personId,'3');
    assert.equal(env.calls.at(-1).channel,undefined);
    assert.equal(view.data.scope,'featured');
    assert.deepEqual(view.data.items.map(i=>i.key),['new']);
});

test('the preference editor saves only explicit edits and confirms clearing history without losing unsaved choices',async()=>{
    const env=fixture(), picker=env.interestPicker();
    assert.deepEqual(env.calls,[]);
    env.handle=()=>ok({version:'3',channels:['COAST']});
    await picker.openEditor();
    assert.equal(env.calls[0].path,'/people/2/recommendation');
    assert.equal(picker.data.options.length,9);
    assert.equal(picker.data.options[0].code,'COAST');
    picker.select(tap('HERITAGE'));
    assert.deepEqual(env.events,[]);
    picker.select(tap('COAST'));
    picker.close();
    assert.deepEqual(env.writes,[]);
    await picker.openEditor();
    picker.select(tap('STREET'));
    env.handle=()=>fail(409);
    await picker.save();
    assert.equal(picker.data.conflict,true);
    assert.equal(picker.data.options.filter(row=>row.on).length,2);
    await picker.save();
    assert.deepEqual(env.writes,[{method:'PUT',path:'/people/2/recommendation',body:{version:'3',channels:['COAST','STREET']}}]);
    env.handle=()=>ok({version:'4',channels:['COAST']});
    await picker.openEditor();
    picker.select(tap('COAST'));
    env.handle=()=>ok({version:'5',channels:[]});
    await picker.save();
    assert.deepEqual(env.writes[1].body,{version:'4',channels:[]});
    assert.deepEqual(env.events.at(-1),['saved',{personId:'2',channels:[],version:'5'}]);
    await picker.openEditor();
    picker.select(tap('COAST'));
    picker.select(tap('STREET'));
    env.confirm=false;
    await picker.clear();
    assert.equal(env.writes.length,2);
    env.confirm=true;
    await picker.clear();
    assert.deepEqual(env.writes[2],{method:'DELETE',path:'/people/2/material-uses',body:undefined});
    assert.equal(picker.data.opened,true);
    assert.equal(picker.data.count,2);
    assert.equal(env.events.length,1);
});

test('a late interest read cannot overwrite another person and does not save on dismissal',async()=>{
    const env=fixture(), picker=env.interestPicker();
    let finish;
    env.handle=()=>new Promise(resolve=>finish=resolve);
    const stale=picker.openEditor();
    picker.data.personId='3';
    env.def.observers.personId.call(picker);
    env.handle=()=>ok({channels:['DAILY'],version:'2'});
    await picker.openEditor();
    finish(ok({channels:['TRAVEL'],version:'3'}));
    await stale;
    assert.equal(picker.data.options[0].code,'DAILY');
    assert.equal(picker.data.version,'2');
    assert.equal(env.writes.length,0);
});

test('confirming a scene preserves its channel and page, while a different pose context reloads exactly once',async()=>{
    const env=fixture(), observe=env.def.observers['kind,participants,sceneKey,personId'];
    env.handle=call=>page([item('mountain'+call.page,{kind:'SCENE'})],Number(call.page),7);
    const view=await env.mount('SCENE');
    await view.changeFilters(change('all',{channel:'HIKING'}));
    await view.next();
    const count=env.calls.length;
    view.choose(tap('mountain2'));
    assert.equal(env.events.at(-1)[1].key,'mountain2');
    for(const sceneKey of ['','mountain2','mountain2']){
        view.data.sceneKey=sceneKey;
        observe.call(view);
    }
    await tick();
    assert.equal(env.calls.length,count);
    assert.equal(view.data.filters.channel,'HIKING');
    assert.deepEqual(view.data.items.map(row=>row.key),['mountain1','mountain2']);
    view.data.participants=3;
    observe.call(view);
    await tick();
    assert.equal(env.calls.length,count+1);
    assert.equal(env.calls.at(-1).participants,'3');
    view.data.kind='POSE';
    observe.call(view);
    await tick();
    assert.equal(env.calls.at(-1).sceneKey,'mountain2');
    view.data.sceneKey='mountain1';
    observe.call(view);
    observe.call(view);
    await tick();
    assert.equal(env.calls.length,count+3);
    assert.equal(env.calls.at(-1).sceneKey,'mountain1');
    for(const kind of ['HAIR','OUTFIT']){
        view.data.kind=kind;
        observe.call(view);
        await tick();
        const reads=env.calls.length;
        view.data.participants++;
        view.data.sceneKey=kind;
        observe.call(view);
        await tick();
        assert.equal(env.calls.length,reads);
    }
});

test('direct preference editor restores all nine photo options, retries in edit mode and reports the server selection',async()=>{
    const env=fixture(), picker=env.interestPicker();
    env.handle=()=>fail();
    await picker.openEditor();
    assert.ok(picker.data.error);
    picker.select(tap('STREET'));
    await picker.save();
    assert.deepEqual(env.writes,[]);
    env.handle=()=>ok({version:'5',channels:['HIKING','HERITAGE']});
    await picker.openEditor();
    assert.equal(picker.data.count,2);
    assert.equal(new Set(picker.data.options.map(row=>row.cover)).size,9);
    assert.deepEqual(picker.data.options.filter(row=>row.on).map(row=>row.code),['HIKING','HERITAGE']);
    picker.select(tap('HIKING'));
    picker.select(tap('HERITAGE'));
    assert.equal(picker.data.count,0);
    env.handle=()=>fail(409);
    await picker.save();
    assert.equal(picker.data.conflict,true);
    env.handle=()=>ok({version:'6',channels:['SPORT']});
    await picker.openEditor();
    assert.equal(picker.data.count,1);
    picker.select(tap('SPORT'));
    env.handle=()=>ok({version:'7',channels:[]});
    await Promise.all([picker.save(),picker.save()]);
    assert.equal(env.writes.length,2);
    assert.deepEqual(env.writes[1],{method:'PUT',path:'/people/2/recommendation',body:{channels:[],version:'6'}});
    assert.deepEqual(env.events,[['saved',{personId:'2',channels:[],version:'7'}]]);
    assert.equal(picker.data.opened,false);
});

test('changing person while saving preferences discards the former person’s result',async()=>{
    const env=fixture(), picker=env.interestPicker();
    env.handle=()=>ok({version:'0',channels:[]});
    await picker.openEditor();
    picker.select(tap('STUDIO'));
    let finish;
    env.handle=()=>new Promise(resolve=>finish=resolve);
    const save=picker.save();
    picker.data.personId='3';
    env.def.observers.personId.call(picker);
    finish(ok({version:'1',channels:['STUDIO']}));
    await save;
    assert.deepEqual(env.events,[]);
    assert.equal(picker.data.opened,false);
});

test('the shared filter only commits on apply and supports clearing, restoring and removing individual chips',()=>{
    const env=fixture(), panel=env.filter();
    panel.open();
    assert.deepEqual(panel.data.groups.map(row=>row.title),['兴趣频道','发长','刘海','质感']);
    for(const id of ['channel:STREET','channel:NATURE','length:SHORT','length:LONG','texture:WAVY'])panel.toggle(tap(id));
    assert.deepEqual(env.events,[]);
    assert.equal(panel.data.opened,true);
    panel.apply();
    const filters={channel:'STREET,NATURE',length:'SHORT,LONG',texture:'WAVY'};
    assert.deepEqual(env.events,[['change',{scope:'all',filters}]]);
    assert.equal(panel.data.opened,false);
    Object.assign(panel.data,env.events[0][1]);
    panel.observers['kind,fixedCount,categories,filters'].call(panel);
    assert.equal(panel.data.selected.length,5);
    panel.open();
    panel.reset();
    assert.deepEqual(panel.data.draft,{});
    panel.close({detail:{visible:false}});
    assert.equal(panel.data.opened,false);
    panel.open();
    assert.deepEqual(panel.data.draft,filters);
    assert.equal(panel.data.groups[1].options.filter(o=>o.selected).length,2);
    panel.pageLifetimes.hide.call(panel);
    assert.equal(env.events.length,1);
    panel.remove(tap('length:LONG'));
    assert.deepEqual(env.events.at(-1),['change',{scope:'all',filters:{...filters,length:'SHORT'}}]);
    panel.open();
    panel.reset();
    panel.apply();
    assert.deepEqual(env.events.at(-1),['change',{scope:'all',filters:{}}]);
    assert.equal(env.calls.length,0);
});

test('favorites keep filters and opening featured drops all constraints; favorites-only never changes range',()=>{
    const env=fixture(), panel=env.filter('OUTFIT',{scope:'all',filters:{style:'MINIMAL'}});
    panel.switchScope(tap('favorites'));
    assert.deepEqual(env.events.at(-1),['change',{scope:'favorites',filters:{style:'MINIMAL'}}]);
    panel.switchScope(tap('featured'));
    assert.deepEqual(env.events.at(-1),['change',{scope:'featured',filters:{}}]);
    panel.data.scope='favorites';
    panel.data.favoritesOnly=true;
    panel.open();
    panel.toggle(tap('occasion:DAILY'));
    panel.toggle(tap('occasion:DATE'));
    panel.apply();
    assert.deepEqual(env.events.at(-1),['change',{scope:'favorites',filters:{style:'MINIMAL',occasion:'DAILY,DATE'}}]);
    panel.switchScope(tap('all'));
    assert.equal(env.events.length,3);
});

test('scene filters have a single channel and category group; templates allow several cast sizes',()=>{
    const env=fixture(), panel=env.filter('SCENE',{categories:['STREET_PHOTO','NIGHT','HERITAGE','LANDMARK','SPORT']});
    panel.open();
    assert.deepEqual(panel.data.groups.map(g=>g.title),['场景与频道','出镜人数']);
    const labels=panel.data.groups[0].options.map(o=>o.label);
    assert.equal(new Set(labels).size,11);
    assert.equal(labels.length,11);
    panel.toggle(tap('channel:STREET'));
    panel.toggle(tap('category:NIGHT'));
    panel.apply();
    assert.deepEqual(env.events[0][1],{scope:'all',filters:{channel:'STREET',category:'NIGHT'}});
    panel.data.kind='TEMPLATE';
    panel.data.categories=['INDOOR','OUTDOOR'];
    panel.open();
    assert.deepEqual(panel.data.groups[2].options.map(o=>o.label),['室内','户外']);
    panel.toggle(tap('participants:1'));
    panel.toggle(tap('participants:3'));
    panel.apply();
    assert.deepEqual(env.events.at(-1)[1],{scope:'all',filters:{participants:'1,3'}});
});

test('pose categories follow the union of selected counts and never expose a fixed count',()=>{
    const env=fixture(), panel=env.filter('POSE');
    panel.open();
    for(const id of ['participants:1','participants:2','category:PAIR','category:STANDING','style:HK'])panel.toggle(tap(id));
    const options=panel.data.groups[2].options;
    assert.deepEqual(options.filter(item=>item.selected).map(item=>item.id),['category:STANDING','category:PAIR']);
    panel.toggle(tap('participants:1'));
    assert.deepEqual(panel.data.draft,{participants:'2',category:'PAIR',style:'HK'});
    panel.data.fixedCount=3;
    panel.observers['personId,kind,fixedCount,scope,disabled'].call(panel);
    assert.equal(panel.data.opened,false);
    panel.open();
    assert.deepEqual(panel.data.groups.map(g=>g.title),['兴趣频道','动作类别','动作风格']);
    assert.equal(panel.data.groups[1].options.some(item=>item.id==='category:PAIR'),false);
});

test('unpublished multi-select favorites retain filters and pagination without showing non-favorites',async()=>{
    const env=fixture();
    const view=await env.mount('HAIR');
    env.handle=call=>call.scope?{statusCode:503,data:{code:'CATALOG_NOT_READY'}}:page([item(call.page)],Number(call.page),13);
    await view.changeFilters(change('favorites',{channel:'COAST,STREET',length:'SHORT,LONG'}));
    await view.next();
    assert.deepEqual(env.calls.slice(-2),['1','2'].map(page=>({
        path:'/catalog-favorites',kind:'HAIR',page,pageSize:'12',length:'SHORT,LONG'
    })));
    assert.deepEqual(view.data.items.map(i=>i.key),['1','2']);
});

test('late template categories preserve an open draft; ambiguous outfit chips identify their group',()=>{
    const panel=fixture().filter('TEMPLATE');
    panel.open();
    panel.toggle(tap('participants:2'));
    panel.data.categories=['INDOOR'];
    panel.observers['kind,fixedCount,categories,filters'].call(panel);
    assert.equal(panel.data.groups[2].options[0].label,'室内');
    assert.equal(panel.data.groups[1].options[1].selected,true);
    panel.data.kind='OUTFIT';
    panel.data.filters={occasion:'COMMUTE',style:'COMMUTE'};
    panel.observers['kind,fixedCount,categories,filters'].call(panel);
    assert.deepEqual(panel.data.selected.map(o=>o.label),['穿着场合 · 通勤','穿搭风格 · 通勤']);
});
