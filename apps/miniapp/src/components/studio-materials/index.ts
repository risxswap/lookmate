import { PagedList } from '../../features/account-list';
import { catalogPage, type CatalogItem } from '../../features/catalog';
import { id, type Event } from '../../features/page';
import { poseCategories, poseStyles } from '../../features/pose';
import { scenePhotoCredit } from '../../features/scene-credits';
import { recentMaterials, type MaterialKind } from '../../features/studio-recent';
import { currentPersonScope } from '../../lib/current-person';
import { catalogThumbnail } from '../../lib/files';
import { dictionaries } from '../../types/api';

const scenes = {
    STREET_PHOTO:'城市街拍', DINING:'咖啡与餐饮', NATURE:'自然风光', COAST:'海边度假', HERITAGE:'中式古风',
    DAILY:'日常生活', ART:'文艺空间', TRAVEL:'旅行度假', NIGHT:'城市夜景', SEASON:'四季花海', SPORT:'运动休闲',
    STUDIO:'摄影棚', HIKING:'山野徒步', LANDMARK:'真实景点'
};
const occasions = {DAILY:'日常',COMMUTE:'通勤',DATE:'约会',PARTY:'聚会',TRAVEL:'出游'};
function filters(kind:MaterialKind,count:number) {
    const labels = kind==='HAIR'?dictionaries.hairLengths:kind==='OUTFIT'?occasions:kind==='POSE'?poseCategories(count):scenes;
    return [{key:'',label:'全部'},...Object.entries(labels).map(([key,label])=>({key,label})),
        ...(kind==='POSE'?Object.entries(poseStyles).map(([key,label])=>({key:'style:'+key,label})):[])];
}
async function tile(item:CatalogItem) {
    const url = item.image?.url ? await catalogThumbnail(item.image.url, item.thumbnail).catch(()=>'') : '';
    return {id:item.key,kind:item.kind,key:item.key,version:item.version,name:item.name,url,
        available:item.availability==='AVAILABLE', credit:scenePhotoCredit(item)};
}
type Tile = Awaited<ReturnType<typeof tile>>;
const lists = new WeakMap<object,{pager:PagedList<Tile>;scope:string;generation:number}>();

Component({
    options:{styleIsolation:'apply-shared'},
    properties:{kind:String,participants:Number,sceneKey:String,selectedKey:String,disabled:Boolean},
    data:{tabs:['推荐','收藏','最近使用'],tab:0,filter:0,options:[] as ReturnType<typeof filters>,
        loading:false,refreshing:false,error:'',items:[] as Tile[],more:false},
    lifetimes:{
        attached(){
            lists.set(this,{pager:new PagedList<Tile>(12),scope:currentPersonScope(),generation:0});
            this.reset();
        },
        detached(){lists.delete(this);}
    },
    observers:{
        'kind,participants,sceneKey'(){if(lists.has(this)) this.reset();}
    },
    methods:{
        reset(){
            this.setData({tab:0,filter:0,options:filters(this.data.kind as MaterialKind,this.data.participants)});
            return this.load(true);
        },
        switchTab(e:Event){
            this.setData({tab:Number(id(e)),filter:0});
            return this.load(true);
        },
        chooseFilter(e:Event){
            this.setData({filter:Number(e.detail.value)});
            return this.load(true);
        },
        refresh(){return this.load(true,true);},
        next(){if(this.data.more && !this.data.error)return this.load();},
        retry(){return this.load();},
        async load(refresh=false,refreshing=false){
            const state = lists.get(this);
            if(!state || state.scope!==currentPersonScope() || (!refresh && this.data.loading))return;
            const {pager}=state, generation=++state.generation;
            const {participants,sceneKey,tab,options,filter}=this.data, kind=this.data.kind as MaterialKind;
            const args:Record<string,string>={};
            const selected=options[filter]?.key;
            if(selected?.startsWith('style:')) args.style=selected.slice(6);
            else if(selected) args.category=selected;
            if(kind==='SCENE'||kind==='POSE') args.participants=String(participants);
            if(kind==='POSE' && sceneKey)args.sceneKey=sceneKey;
            const changed=pager.selectScope(JSON.stringify([kind,tab,args]));
            this.setData({loading:true,refreshing,error:'',...(changed?{items:[],more:false}:{})});
            const current=()=>lists.get(this)===state && state.scope===currentPersonScope() && state.generation===generation;
            try{
                await pager.load(async(page,pageSize)=>{
                    const result=tab===2 ? await recentMaterials(kind,participants)
                        .then(items=>({items,page,pageSize,total:items.length}))
                        : await catalogPage(kind,page,pageSize,args,tab===1);
                    return {...result,items:current()?await Promise.all(result.items.map(tile)):[]};
                },refresh);
            } catch {
                // The pager preserves existing results and remembers which page needs retrying.
            }
            if(current())this.setData({items:pager.items,more:pager.hasMore,error:pager.error,loading:false,refreshing:false});
        },
        choose(e:Event){
            if(this.data.disabled || lists.get(this)?.scope!==currentPersonScope())return;
            const item=this.data.items.find(row=>row.key===id(e));
            if(item?.available && item.kind===this.data.kind){
                const {kind,key,version,name,url}=item;
                this.triggerEvent('choose',{kind,key,version,name,url});
            }
        },
        credit(e:Event){
            const credit=this.data.items.find(row=>row.key===id(e))?.credit;
            if(!credit)return;
            const content=[credit.title,credit.author,credit.license,credit.url,credit.licenseUrl].join('\n');
            wx.showModal({title:'照片来源',content,confirmText:'复制来源',success:res=>{
                if(res.confirm)wx.setClipboardData({data:content});
            }});
        }
    }
});
