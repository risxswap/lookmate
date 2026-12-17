import { fileImageUrl } from '../lib/files';
import { errorMessage,toast } from '../lib/ui';
import { id, isActive, samePerson, type Event } from './page';
import { groupSummary, studioApi, type StudioGroup } from './studio-api';
import { selectableShots, type readSource } from './studio-source';
import { pendingFor, updateDraft, type StudioDraft } from './studio-drafts';
import type { StudioForm } from './studio';
import { PagedList } from './account-list';
import { roundName, sourceLabel } from './studio-tasks';

type Slide = ReturnType<typeof selectableShots>[number] & {url:string};
type Source = Awaited<ReturnType<typeof readSource>>['source'];
type Row = ReturnType<typeof roundRow>;
const image=(fileId:string,full=false)=>fileImageUrl(fileId,full?'DISPLAY':'THUMBNAIL').catch(()=>'');
function roundRow(group: StudioGroup, number:number, last?:string) {
    const shots=selectableShots(group).map(shot=>({...shot,url:''}));
    const picked=shots.find(shot=>shot.shotId===last)||shots[0];
    const active=isActive(group.status);
    return {
        id:group.groupId, label:roundName(group.roundNumber||number), source:sourceLabel(group),
        note:group.requirements||group.summary||'', shots, picked:picked?.shotId||'', cover:'',
        visible:active||shots.length>0, waiting:group.status==='WAITING', active,
        statusText:groupSummary(group).statusText, progress:group.succeeded+' / '+group.total
    };
}

export const roundData={
    roundOpen:false, roundLoading:false, roundPulling:false, roundError:'', roundMore:false,
    roundSlides:[] as Slide[], roundIndex:0, roundItems:[] as Row[], roundStrip:[] as Row[],
    roundAnchor:'', roundSwitching:false
};

interface Editor {
    data:typeof roundData & {
        source:Source; input:StudioForm; busy:boolean; ready:boolean; pending:boolean; tool:string;
        error:string; preview:unknown; showCommon:boolean;
    };
    scope:string;
    visible:boolean;
    disposed:boolean;
    draft:StudioDraft|null;
    resumeId:string;
    entryReference:Record<string,string|undefined>;
    load():Promise<void>;
    setData(patch:Record<string,unknown>):void;
    selectComponent?(query:string):{open(id:string):void}|null;
}
class History {
    last=new Map<string,string>();
    pager=new PagedList<Row>(6);
    generation=0;
    anchor='';
}
const histories=new WeakMap<object,History>();
function history(view:Editor) {
    let result=histories.get(view);
    if(!result) { result=new History(); histories.set(view,result); }
    return result;
}
function eligible(view:Editor){
    return view.visible && view.data.ready && !view.data.pending && samePerson(view);
}
function render(view:Editor, log:History){
    const rows=log.pager.items.filter(item=>item.visible);
    const current=view.data.input.source?.groupId;
    const strip=rows.slice(0,4);
    let picked=rows.find(item=>item.id===current);
    // The chosen source can be older than the first page of its own tree.
    // Keep a route back to that round without reading the entire history.
    if(!picked && current && view.data.source && log.pager.hasMore){
        const source=view.data.source;
        picked={id:current,label:roundName(source.roundNumber),source:'',note:'',shots:view.data.roundSlides,
            picked:view.data.input.source?.shotId||'',cover:source.url,visible:true,waiting:false,
            active:false,statusText:'当前图片',progress:''};
    }
    if(picked && !strip.includes(picked))strip[Math.min(3,strip.length)]=picked;
    view.setData({roundItems:rows,roundStrip:strip.reverse(),roundMore:log.pager.hasMore,
        roundLoading:false,roundPulling:false,roundError:log.pager.error});
}

async function read(view:Editor, first:boolean){
    const log=history(view),pager=log.pager,anchor=log.anchor;
    if(!anchor||!eligible(view)||(!first&&(pager.loading||!pager.hasMore)))return;
    const ticket=++log.generation;
    const valid=()=>ticket===log.generation && eligible(view);
    view.setData({roundLoading:true,roundError:''});
    try{
        await pager.load(async(page,size)=>{
            const result=await studioApi.rounds(anchor,page,size);
            if(!valid())throw new Error('页面已更新');
            return {...result,items:result.items.map((g,i)=>roundRow(g,result.total-(page-1)*size-i,log.last.get(g.groupId)))};
        },first);
    }catch{ /* pager retains items and the failed page for retry */ }
    if(!valid())return;
    const groupId=view.data.input.source?.groupId;
    const current=pager.items.find(row=>row.id===groupId);
    if(current?.shots.some(shot=>shot.shotId===view.data.input.source?.shotId)){
        setSlides(view,current.shots);
    }
    render(view,log);
    await covers(view,log);
}
async function covers(view:Editor,log:History){
    const ticket=log.generation;
    const valid=()=>ticket===log.generation&&eligible(view);
    const {roundOpen,roundItems,roundStrip}=view.data;
    const shown=roundOpen?roundItems:roundStrip;
    await Promise.all(log.pager.items.filter(row=>shown.some(s=>s.id===row.id)).map(async row=>{
        const shots=row.shots.filter(shot=>!shot.url&&(roundOpen||shot.shotId===row.picked));
        await Promise.all(shots.map(async shot=>{shot.url=await image(shot.fileId);}));
        row.cover=row.shots.find(s=>s.shotId===row.picked)?.url||'';
    }));
    if(valid())render(view,log);
}

function setSlides(view:Editor,shots:ReturnType<typeof selectableShots>){
    const {source,input,roundSlides}=view.data;
    if(!source||!input.source)return;
    const index=shots.findIndex(shot=>shot.shotId===input.source?.shotId);
    if(index<0)return;
    const slides=shots.map(shot=>({...shot,url:roundSlides.find(s=>s.fileId===shot.fileId)?.url||
        (shot.fileId===source.fileId?source.url:'')}));
    view.setData({roundSlides:slides,roundIndex:index});
    void Promise.all(slides.map(async shot=>{
        const full=await image(shot.fileId,true);
        if(full)shot.url=full;
    })).then(()=>{
        if(eligible(view)&&view.data.input.source?.shotId===input.source?.shotId&&
            view.data.roundSlides.map(s=>s.shotId).join()===slides.map(s=>s.shotId).join())
            view.setData({roundSlides:slides});
    });
}

// Re-enter the existing editor loading path. It validates shot permissions,
// role membership and any pending submission before making a draft editable.
async function choose(view:Editor,groupId:string,shotId:string){
    if(!groupId||!shotId||!eligible(view)||view.data.busy||view.data.tool||view.data.preview||!view.draft)return;
    if(view.data.input.source?.shotId===shotId){
        view.setData({roundOpen:false});
        return;
    }
    try{
        if(pendingFor(view.draft))throw new Error('请先查询上次提交结果');
        view.draft=updateDraft(view.draft,view.data.input);
    }catch(error){view.setData({error:errorMessage(error),roundOpen:false});return;}
    const saved=view.draft;
    const log=history(view);
    log.generation++;
    log.pager.invalidate();
    view.draft=null;
    view.resumeId='';
    view.entryReference={sourceGroupId:groupId,sourceShotId:shotId};
    view.setData({roundOpen:false,roundSwitching:true,mode:'OVERALL',showCommon:false,acceptedId:''});
    try{
        await view.load();
        if(!samePerson(view)||view.data.pending||
            (view.data.ready && view.data.input.source?.shotId===shotId))return;
        const failure=view.data.error;
        view.draft=saved;
        view.entryReference={};
        await view.load();
        if(eligible(view))view.setData({error:failure||'图片不可用，请重新选择'});
    }finally{
        if(samePerson(view))view.setData({roundSwitching:false});
    }
}

export const roundMethods={
    syncRounds(this:Editor, groupId?:string){
        if(!eligible(this)||this.data.roundSwitching&&!this.draft)return;
        const log=history(this);
        const {source}=this.data.input;
        const anchor=groupId||source?.groupId||this.draft?.anchorId||'';
        if(source&&this.data.source){
            log.last.set(source.groupId,source.shotId);
            if(this.data.roundSlides[this.data.roundIndex]?.shotId!==source.shotId||!this.data.roundSlides[this.data.roundIndex]?.url)
                setSlides(this,this.data.source.slides);
        }
        if(anchor!==log.anchor){
            log.generation++;
            log.anchor=anchor;
            log.pager=new PagedList<Row>(6);
            this.setData({roundItems:[],roundStrip:[],roundMore:false,roundError:'',roundAnchor:anchor});
        }
        if(anchor && (groupId || !log.pager.loading))void read(this,true);
    },
    showHistory(this:Editor){
        if(!eligible(this)||this.data.busy)return;
        this.setData({roundOpen:true});
        if(this.data.roundError)return read(this,true);
        if(this.data.roundLoading)return;
        return covers(this,history(this));
    },
    closeHistory(this:Editor,e?:Event){ if(!e?.detail?.visible)this.setData({roundOpen:false}); },
    moreRounds(this:Editor){return read(this,false);},
    pullRounds(this:Editor){
        if(!this.data.roundAnchor || this.data.roundPulling || !eligible(this))return;
        this.setData({roundPulling:true});
        return read(this,true);
    },
    refreshRounds(this:Editor){return read(this,true);},
    pickRound(this:Editor,e:Event){
        const row=this.data.roundItems.find(item=>item.id===id(e))||this.data.roundStrip.find(item=>item.id===id(e));
        if(!row||!eligible(this)||this.data.busy)return;
        if(!row.picked){
            this.setData({roundOpen:false});
            this.selectComponent?.('#tasks')?.open(row.id);
            return;
        }
        if(row.id===this.data.input.source?.groupId){
            this.setData({roundOpen:true});
            return covers(this,history(this));
        }
        return choose(this,row.id,row.picked);
    },
    pickRoundShot(this:Editor,e:Event){
        const row=this.data.roundItems.find(item=>item.id===id(e));
        const shot=row?.shots.find(item=>item.shotId===e.currentTarget.dataset.shot);
        if(row&&shot)return choose(this,row.id,shot.shotId);
    },
    chooseTaskShot(this:Editor,e:Event){return choose(this,e.detail.groupId,e.detail.shotId);},
    swipeRound(this:Editor,e:Event){
        const shot=this.data.roundSlides[e.detail.current];
        const source=this.data.input.source;
        if(e.detail.source==='touch'&&shot&&source)return choose(this,source.groupId,shot.shotId);
    },
    async zoomRound(this:Editor){
        const {source,roundIndex,roundSlides}=this.data;
        if(!source||!eligible(this)||this.data.busy)return;
        const full=await image(source.fileId,true);
        if(!eligible(this)||this.data.source?.fileId!==source.fileId)return;
        const current=full||roundSlides[roundIndex]?.url;
        if(!current)return toast('图片无法加载，请下拉刷新');
        wx.previewImage({current,urls:roundSlides.map((shot,i)=>i===roundIndex?current:shot.url).filter(Boolean)});
    }
};
