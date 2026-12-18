import { channelNames, FeaturedFeed, featuredSize } from '../../features/recommendation';
import { PagedList } from '../../features/account-list';
import { catalogPage, type CatalogItem } from '../../features/catalog';
import { id, type Event } from '../../features/page';
import { poseCategories, poseStyles } from '../../features/pose';
import { scenePhotoCredit } from '../../features/scene-credits';
import { recentMaterials, type MaterialKind } from '../../features/studio-recent';
import { currentPersonId, currentPersonScope } from '../../lib/current-person';
import { CatalogCovers, catalogPatch } from './covers';
import { forgetReferenceImage } from '../../lib/files';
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
type Material = CatalogItem & {id:string};
function tile(item:Material,url:string) {
    return {id:item.key,kind:item.kind,key:item.key,version:item.version,name:item.name,url,
        coverLoading:!!item.image?.url && !url,coverFailed:false,
        available:item.availability==='AVAILABLE', credit:scenePhotoCredit(item)};
}
type Tile = ReturnType<typeof tile>;
const lists = new WeakMap<object,{pager:PagedList<Material>;feed:FeaturedFeed;covers:CatalogCovers;scope:string;context?:string;generation:number}>();

Component({
    options:{styleIsolation:'apply-shared'},
    properties:{kind:String,personId:String,personName:String,participants:Number,sceneKey:String,selectedKey:String,disabled:Boolean},
    data:{selection:'featured',feedNotice:'',labels:{...channelNames,featured:'精选',all:'全部'},tabs:['精选','收藏','最近使用'],tab:0,filter:0,options:[] as ReturnType<typeof filters>,
        loading:false,refreshing:false,error:'',items:[] as Tile[],more:false},
    lifetimes:{
        attached(){
            lists.set(this,{pager:new PagedList<Material>(featuredSize),feed:new FeaturedFeed(),covers:new CatalogCovers(),scope:currentPersonScope(),generation:0});
            this.syncContext();
        },
        detached(){lists.get(this)?.covers.clear();lists.delete(this);}
    },
    observers:{
        'kind,participants,sceneKey,personId'(){this.syncContext();}
    },
    methods:{
        syncContext(){
            const state=lists.get(this);
            if(!state)return;
            const {kind,personId,participants,sceneKey}=this.data;
            // The selected scene changes the pose query, never the scene list itself.
            const context=JSON.stringify([kind,personId || currentPersonId(),
                kind==='POSE' || kind==='SCENE' ? participants : null,kind==='POSE' ? sceneKey : null]);
            if(state.context===context)return;
            state.context=context;
            this.setData({tab:0,filter:0,selection:'featured',options:filters(kind as MaterialKind,participants)});
            return this.load(true);
        },
        chooseChannel(e:WechatMiniprogram.CustomEvent<{selection:string}>){
            this.setData({selection:e.detail.selection,tab:0,filter:0});
            return this.load(true);
        },
        showAll(){
            this.setData({selection:'all',tab:0,filter:0});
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
            const {participants,sceneKey,tab,options,filter,selection}=this.data, kind=this.data.kind as MaterialKind;
            const personId=this.data.personId || currentPersonId();
            const featured=tab===0 && selection!=='all';
            const pageSize=tab===1?12:featuredSize;
            if(state.pager.pageSize!==pageSize){
                state.pager.invalidate();
                state.pager=new PagedList<Material>(pageSize);
            }
            const {pager}=state, generation=++state.generation;
            const args:Record<string,string>={};
            const selected=options[filter]?.key;
            if(selected?.startsWith('style:')) args.style=selected.slice(6);
            else if(selected) args.category=selected;
            if(kind==='SCENE'||kind==='POSE') args.participants=String(participants);
            if(kind==='POSE' && sceneKey && (featured || tab===1))args.sceneKey=sceneKey;
            if(featured && selection!=='featured')args.channel=selection;
            const changed=pager.selectScope(JSON.stringify([personId,kind,tab,args,selection]));
            if(changed){state.covers.clear();state.feed=new FeaturedFeed();}
            const previous=pager.items;
            this.setData({loading:true,refreshing,error:'',...(changed?{items:[],more:false,feedNotice:''}:{})});
            const current=()=>lists.get(this)===state && state.scope===currentPersonScope() && state.generation===generation;
            let feedNotice='';
            try{
                if(featured){
                    feedNotice=await state.feed.load(pager,refresh,current,kind,personId,args,item=>({...item,id:item.key}));
                }else await pager.load(async(page,pageSize)=>{
                    const result=tab===2 ? await recentMaterials(kind,participants,personId)
                        .then(items=>({items,page,pageSize,total:items.length}))
                        : await catalogPage(kind,page,pageSize,args,tab===1);
                    return {...result,items:result.items.map(item=>({...item,id:item.key}))};
                },refresh);
            } catch {
                // The pager preserves existing results and remembers which page needs retrying.
            }
            if(!current())return;
            const status={more:pager.hasMore,error:pager.error,loading:false,refreshing:false};
            if(pager.error){
                this.setData({...status,...(!pager.page?{items:[]}: {})});
                return;
            }
            const urls=new Map(previous.map((row,i)=>[row.image?.url,this.data.items[i]?.url]));
            const missing:Material[]=[];
            const patch=catalogPatch(pager.items,pager.page===1?[]:previous,item=>{
                const row=tile(item,urls.get(item.image?.url)||'');
                if(row.coverLoading)missing.push(item);
                return row;
            });
            this.setData({...status,...patch,feedNotice});
            for(const item of missing)void this.loadCover(item);
        },
        loadCover(item:Material){
            const state=lists.get(this);
            const source=item.image?.url;
            if(!state || state.scope!==currentPersonScope() || !source)return;
            return state.covers.load(item.key,source,item.thumbnail,url=>{
                const index=state.pager.items.findIndex(row=>row.key===item.key && row.image?.url===source);
                if(index<0)return;
                this.setData({[`items[${index}].url`]:url,[`items[${index}].coverLoading`]:false,
                    [`items[${index}].coverFailed`]:!url});
            });
        },
        pendingCover(key:string){
            const state=lists.get(this);
            if(state?.scope===currentPersonScope())return state.covers.pendingCover(key);
        },
        imageError(e:Event){
            const state=lists.get(this);
            if(!state || state.scope!==currentPersonScope())return;
            const index=this.data.items.findIndex(row=>row.key===id(e) && row.url===e.currentTarget.dataset.url);
            const source=state.pager.items[index]?.image?.url;
            if(!source)return;
            forgetReferenceImage(source,this.data.items[index].url);
            this.setData({[`items[${index}].url`]:'',[`items[${index}].coverFailed`]:true});
        },
        retryImage(e:Event){
            const state=lists.get(this);
            if(!state || state.scope!==currentPersonScope())return;
            const index=this.data.items.findIndex(row=>row.key===id(e) && row.coverFailed);
            if(index<0)return;
            this.setData({[`items[${index}].coverLoading`]:true,[`items[${index}].coverFailed`]:false});
            const item=state.pager.items[index];
            const retry=this.loadCover(item);
            if(this.data.selectedKey===item.key && (item.kind==='HAIR' || item.kind==='OUTFIT')){
                this.triggerEvent('coverretry',{kind:item.kind,key:item.key,version:item.version});
            }
            return retry;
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
