import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import ts from 'typescript';

const tick = () => new Promise(resolve => setImmediate(resolve));
const tap = (id,shot) => ({currentTarget:{dataset:{id,shot}},detail:{}});
const compiled = new Map();
const ok = data => ({statusCode:200,data:{data}});
const failure = (statusCode=500)=>({statusCode,data:{code:'ACTION_NOT_ALLOWED',message:'稍后重试'}});
const session = id=>({account:{id,defaultPersonId:'1'}, token:'test-'+id,expiresAt:'2099-01-01'});
const groupId='9007199254740995';
const group=(id=groupId,overrides={})=>({
    groupId:id,kind:'STUDIO',status:'SUCCEEDED',total:2,succeeded:2,waitingCount:0,
    participants:[{personId:'1',roleKey:'p1',name:'我'}],actions:['SAVE'],roundNumber:2,
    shots:[1,2].map(position=>({shotId:id+position,outputFileId:'9'+id+position,position,status:'SUCCEEDED',actions:['CONTINUE']})),
    ...overrides
});
const list=(items,params,total=items.length)=>ok({items,total,page:Number(params.get('page')),pageSize:Number(params.get('pageSize'))});
const queued = (id,status='WAITING') => group(id,{status,succeeded:0,actions:['CANCEL'],shots:[{position:1,shotId:id+'1',status:'WAITING_PLAN',actions:[]}]});
const running=()=>group('81',{status:'RUNNING',waitingCount:1,succeeded:1,actions:['CANCEL'],shots:[
    group('81').shots[0],{shotId:'812',position:2,status:'GENERATING',actions:[]}
]});
function fixture(){
    const modules=new Map(),saved=new Map(),timers=new Set(),events=[],calls=[];
    const state={timers,events,calls,tasks:[running(),queued('82')],rounds:[group(),group('21',{roundNumber:1})],handle:()=>undefined};
    function respond({route,params}){
        if(route==='/auth/me')return ok(session('A').account);
        if(route==='/studio/capabilities')return ok({maxParticipants:4,outputCounts:[1,2,4,6],ratios:['3:4']});
        if(route==='/people/1/profile')return ok({id:'1',displayName:'我',version:'1'});
        if(route==='/people/1/photos')return ok({photos:[{fileId:'65',position:1,angle:'PORTRAIT'}]});
        if(route.startsWith('/files/'))return ok({url:'https://example.invalid'+route});
        if(route==='/designs/tasks')return list(state.tasks,params);
        if(route.endsWith('/rounds'))return list(state.rounds,params);
        const record=[...state.rounds,...state.tasks].find(g=>route==='/designs/'+g.groupId);
        if(record)return ok(record);
        return failure(404);
    }
    const wx={
        getStorageSync:key=>saved.get(key),setStorageSync:(key,val)=>saved.set(key,structuredClone(val)),removeStorageSync:key=>saved.delete(key),
        getUserCryptoManager:()=>({getRandomValues:o=>o.success({randomValues:new Uint8Array(16).fill(3).buffer})}),
        request(o){
            const url=new URL(o.url);
            const call={route:url.pathname.slice(4),method:o.method,params:url.searchParams,body:o.data};
            calls.push(call);
            Promise.resolve(state.handle(call)??respond(call)).then(o.success,o.fail);
        },
        downloadFile:o=>o.success({statusCode:200,tempFilePath:'local/'+o.url.slice(24)}),
        previewImage:o=>{state.zoom=o;},showToast:o=>{state.message=o.title;},setNavigationBarTitle(){},
        nextTick:queueMicrotask,hideKeyboard(){},stopPullDownRefresh(){},navigateTo:o=>{state.route=o.url;}
    };
    function load(file){
        if(modules.has(file))return modules.get(file);
        const exports={};
        modules.set(file,exports);
        if(!compiled.has(file))compiled.set(file,ts.transpileModule(fs.readFileSync(file+'.ts','utf8'),{
            compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}
        }).outputText);
        vm.runInNewContext(compiled.get(file),{
            require:spec=>load(path.join(path.dirname(file),spec)),exports,wx,Error,
            Page:page=>state.page=page,Component:component=>state.definition=component,
            setTimeout:fn=>{timers.add(fn);return fn;},clearTimeout:fn=>timers.delete(fn)
        });
        return exports;
    }
    state.login=id=>load('src/lib/session').saveSession(session(id));
    state.login('A');
    state.drafts=load('src/features/studio-drafts');
    load('src/pages/design-create/index');
    load('src/components/studio-tasks/index');
    const setData=function(values){Object.assign(this.data,structuredClone(values));};
    state.page.setData=setData;
    const c=state.definition;
    state.bar={...c.methods,data:{editor:true,...structuredClone(c.data)},triggerEvent(name,detail){events.push([name,detail]);},setData};
    state.open=async()=>{
        await state.page.onLoad({personId:'1',sourceGroupId:groupId,sourceShotId:groupId+'2'});
        await tick();
    };
    state.poll=async()=>{assert.equal(timers.size,1);const timer=[...timers][0];timers.delete(timer);timer();await tick();};
    return state;
}

test('rounds keep string IDs, filter cancelled empty groups, preserve drafts and return to previous shot',async()=>{
    const f=fixture(),{page,drafts}=f;
    f.rounds.unshift(group('51',{status:'CANCELLED',shots:[],succeeded:0,roundNumber:3}));
    f.rounds.unshift(group('52',{status:'WAITING',shots:[],succeeded:0,roundNumber:4}));
    await f.open();
    assert.equal(page.data.roundIndex,1);
    assert.deepEqual(page.data.roundStrip.map(row=>row.label),['第1轮','第2轮','第4轮']);
    await page.zoomRound();
    assert.equal(f.zoom.current,f.zoom.urls[1]);
    await page.swipeRound({detail:{current:0,source:'touch'}});
    assert.equal(page.data.input.source.shotId,groupId+'1');
    assert.equal(drafts.listDrafts('A','1').length,0);
    page.field({currentTarget:{dataset:{id:'requirements'}},detail:{value:'换红色外套'}});
    await page.pickRound(tap('21'));
    await tick();
    assert.equal(page.data.input.requirements,'');
    assert.equal(page.data.input.source.groupId,'21');
    await page.showHistory();
    await page.pickRound(tap(groupId));
    assert.equal(page.data.input.source.shotId,groupId+'1');
    assert.equal(page.data.input.requirements,'换红色外套');
    assert.equal(drafts.listDrafts('A','1').length,1);
    assert.ok(!JSON.stringify(drafts.listDrafts('A','1')).includes('local/'));
    assert.ok(!f.calls.some(c=>c.route==='/designs'));
});

test('unavailable task shot never overwrites current edit; pending submission cannot be bypassed',async()=>{
    const f=fixture(),{page,drafts}=f;
    await f.open();
    await page.chooseTaskShot({detail:{groupId:'21',shotId:'2111'}});
    assert.equal(page.data.input.source.groupId,groupId);
    assert.match(page.data.error,/原图不可用/);
    const pending=await drafts.beginSubmission(page.draft,page.buildInput());
    assert.equal(drafts.listDrafts('A','1').length,1);
    await page.pickRound(tap('21'));
    assert.equal(page.data.input.source.groupId,groupId);
    assert.match(page.data.error,/查询/);
    assert.equal(drafts.pendingFor(page.draft).key,pending.key);
    assert.equal(drafts.findSourceDraft('A','1',{sourceGroupId:groupId,sourceShotId:groupId+'2'}).draftId,page.draft.draftId);
    assert.equal(drafts.finishSubmission(pending,true),true);
    assert.equal(drafts.listDrafts('A','1').length,0);
});

test('history pagination preserves earlier rows on failures and discards late responses',async()=>{
    const f=fixture(),{page}=f;
    let retry=false,reply;
    f.handle=({route,params})=>{
        if(!route.endsWith('/rounds'))return;
        if(Number(params.get('page'))===1)return list(f.rounds,params,7);
        return retry?list([group('66')],params,7):failure();
    };
    await f.open();
    await page.moreRounds();
    assert.match(page.data.roundError,/稍后/);
    assert.equal(page.data.roundItems.length,2);
    retry=true;
    await page.moreRounds();
    assert.equal(page.data.roundItems.length,3);
    assert.equal(page.data.roundMore,false);
    f.handle=({route})=>route.endsWith('/rounds')?new Promise(resolve=>{reply=resolve;}):undefined;
    const late=page.pullRounds();
    assert.equal(page.data.roundPulling,true);
    f.handle=({route,params})=>route.endsWith('/rounds')?list([group('25')],params):undefined;
    await page.refreshRounds();
    assert.equal(page.data.roundPulling,false);
    reply(ok({items:[group('37')],page:1,pageSize:6,total:1}));
    await late;
    assert.equal(page.data.roundItems[0].id,'25');
});

test('task bar only appears for active or waiting work and returns after a new submission',async()=>{
    const template=fs.readFileSync('src/components/studio-tasks/index.wxml','utf8');
    assert.match(template.match(/<view [^>]+aria-label="后台任务"[^>]*>/)?.[0]||'',/wx:elif="{{head.active \|\| head.waiting}}"/);
    const f=fixture(),{bar}=f;
    const shown=()=>!!(bar.data.head?.active||bar.data.head?.waiting);
    f.tasks=[];
    bar.start();
    await tick();
    assert.equal(shown(),false);
    for(const status of ['WAITING','QUEUED','PLANNING','RUNNING','CANCELLING']){
        f.tasks=[queued('82',status)];
        await bar.refresh();
        assert.equal(shown(),true,status);
    }
    f.tasks=[group('82',{status:'CANCELLED'})];
    await f.poll();
    assert.equal(shown(),false);
    assert.equal(f.timers.size,0);
    f.tasks=[running()];
    await bar.refresh();
    assert.equal(shown(),true);
    f.tasks=[group('81')];
    await f.poll();
    assert.equal(shown(),false);
    assert.equal(f.timers.size,0);
});

test('queue progress, confirmation, recheck and choose a completed shot while cancelling',async()=>{
    const f=fixture(),{bar}=f;
    bar.start();
    await tick();
    assert.equal(f.events[0][1].ahead,2);
    assert.equal(f.calls[0].params.get('pageSize'),'1');
    await bar.open();
    bar.ask(tap('81'));
    assert.equal(bar.data.confirm.expected,'ACTIVE');
    assert.match(bar.data.confirm.sent,/第 2 张/);
    bar.back();
    assert.equal(f.calls.filter(c=>c.method==='POST'&&c.route.includes('cancel')).length,0);
    f.handle=call=>{
        if(!call.route.endsWith('/cancel'))return;
        assert.equal(call.params.get('expected'),'ACTIVE');
        assert.equal(call.method,'POST');
        assert.equal(call.body,undefined);
        f.tasks[0]={...running(),status:'CANCELLING',actions:[]};
        return ok(f.tasks[0]);
    };
    bar.ask(tap('81'));
    await Promise.all([bar.cancel(),bar.cancel()]);
    assert.equal(f.calls.filter(c=>c.route.endsWith('/cancel')).length,1);
    assert.equal(bar.data.head.label,'取消中');
    assert.equal(bar.data.head.canCancel,false);
    f.tasks=[{...running(),status:'CANCELLED',actions:[],waitingCount:0,
        shots:[running().shots[0],{...running().shots[1],status:'CANCELLED'}]}];
    await f.poll();
    assert.equal(bar.data.groups[0].items[0].id,'81');
    assert.equal(f.timers.size,0);
    const detail=bar.showTask(tap('81'));
    assert.equal(bar.data.pulling,false);
    await detail;
    assert.deepEqual(bar.data.detail.shots.map(shot=>shot.cancelled),[false,true]);
    bar.select(tap('811'));
    assert.equal(f.events.find(([event])=>event==='choose')[1].shotId,'811');
});

test('a stale WAITING confirmation cannot cancel an active group even if refresh races',async()=>{
    const f=fixture(),{bar}=f;
    bar.start();
    await bar.open();
    bar.ask(tap('82'));
    assert.equal(bar.data.confirm.expected,'WAITING');
    f.tasks=[{...running(),groupId:'82'}];
    await f.poll();
    assert.equal(bar.data.confirm,null);
    assert.match(f.message,/重新确认/);
    f.tasks=[running(),queued('82')];
    await bar.refresh();
    bar.ask(tap('82'));
    f.handle=call=>{
        if(!call.route.endsWith('/cancel'))return;
        assert.equal(call.params.get('expected'),'WAITING');
        f.tasks=[{...running(),groupId:'82'}];
        return failure(409);
    };
    await bar.cancel();
    assert.equal(bar.data.confirm,null);
    assert.equal(bar.data.head.id,'82');
    assert.equal(f.calls.filter(c=>c.route.endsWith('/cancel')).length,1);
});

test('task lifecycle releases polling and rejects an old account response',async()=>{
    const f=fixture(),{bar,definition}=f;
    bar.start();
    await tick();
    assert.equal(f.timers.size,1);
    definition.pageLifetimes.hide.call(bar);
    assert.equal(f.timers.size,0);
    let release;
    f.handle=()=>new Promise(resolve=>{release=resolve;});
    definition.pageLifetimes.show.call(bar);
    f.login('B');
    release(list([running()],new URLSearchParams({page:1,pageSize:1})));
    await tick();
    assert.equal(bar.data.head,null);
    assert.equal(f.timers.size,0);
});

test('detail cancellation asks again if the task changes before the POST',async()=>{
    const f=fixture(),{bar}=f;
    bar.data.target='82';
    bar.data.waiting=true;
    bar.start();
    await bar.open();
    assert.equal(bar.data.confirm.expected,'WAITING');
    f.handle=({route})=>route.endsWith('/cancel')?failure(409):undefined;
    await bar.cancel();
    assert.ok(f.events.some(([event])=>event==='changed'));
    assert.equal(bar.data.visible,false);
    assert.equal(f.timers.size,0);
});

test('closed and cancelled queue entries paginate with retry and no stale detail updates', async()=>{
    const f=fixture(),{bar}=f;
    let retry=false,resolve;
    f.handle=({route,params})=>{
        if(route==='/designs/tasks'){
            if(params.get('page')==='2')return retry?list([group('20',{status:'CANCELLED'})],params,9):failure();
            return list(f.tasks,params,9);
        }
        if(route==='/designs/82')return new Promise(done=>{resolve=done;});
    };
    bar.start();
    await bar.open();
    assert.equal(bar.data.more,true);
    const pull=bar.pullTasks();
    assert.equal(bar.data.pulling,true);
    await pull;
    assert.equal(bar.data.pulling,false);
    await bar.moreTasks();
    assert.match(bar.data.error,/稍后/);
    assert.equal(bar.data.head.id,'81');
    retry=true;
    await bar.moreTasks();
    assert.equal(bar.data.groups.at(-1).items[0].id,'20');
    assert.equal(bar.data.more,false);
    const late=bar.showTask(tap('82'));
    bar.close();
    resolve(ok(queued('82')));
    await late;
    assert.equal(bar.data.detail,null);
    assert.equal(bar.data.visible,false);
});

test('an old waiting button may not silently switch the confirmation to an active cancellation',async()=>{
    const f=fixture(),{bar}=f;
    bar.data.target='81';
    bar.data.waiting=true;
    bar.start();
    await bar.open();
    assert.equal(bar.data.confirm,null);
    assert.match(f.message,/状态已变化/);
    assert.equal(bar.data.visible,false);
    assert.ok(f.events.some(([event])=>event==='changed'));
});

test('a fresh design can show its first active round before any success, then enter a partial shot',async()=>{
    const f=fixture(),{page,drafts}=f;
    await page.onLoad({personId:'1'});
    const draft=page.draft;
    const pending=await drafts.beginSubmission(draft,page.buildInput());
    assert.equal(drafts.finishSubmission(pending,true),true);
    f.rounds=[queued('81','QUEUED')];
    page.draft=drafts.createEditingDraft('A','1',page.data.input,'81');
    page.syncRounds('81');
    await tick();
    assert.equal(page.data.roundItems[0].active,true);
    assert.equal(page.data.roundItems[0].shots.length,0);
    assert.equal(drafts.listDrafts('A','1').length,0);
    page.field({currentTarget:{dataset:{id:'requirements'}},detail:{value:'刚写下的要求'}});
    f.rounds=[running()];
    page.syncRounds();
    await tick();
    assert.equal(page.data.input.requirements,'刚写下的要求');
    const saved=drafts.listDrafts('A','1')[0];
    assert.equal(saved.anchorId,'81');
    await page.pickRound(tap('81'));
    assert.equal(page.data.input.source.shotId,'811');
    assert.equal(page.data.input.requirements,'');
    assert.equal(drafts.listDrafts('A','1').length,1);
    assert.equal(page.data.roundSwitching,false);
    assert.equal(page.data.roundSlides.length,1);
});
