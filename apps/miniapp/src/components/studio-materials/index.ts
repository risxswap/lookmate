import { FeaturedFeed, featuredSize } from '../../features/recommendation';
import { PagedList } from '../../features/account-list';
import { catalogPage, type CatalogItem } from '../../features/catalog';
import { id, type Event } from '../../features/page';
import type { CatalogFilterChange } from '../../features/catalog-filter';
import { scenePhotoCredit } from '../../features/scene-credits';
import { recentMaterials, type MaterialKind } from '../../features/studio-recent';
import { currentPersonId, currentPersonScope } from '../../lib/current-person';
import { CatalogCovers, catalogPatch } from './covers';
import { forgetReferenceImage } from '../../lib/files';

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
    data:{scope:'featured' as CatalogFilterChange['scope'], filters:{} as CatalogFilterChange['filters'],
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
            this.setData({scope:'featured', filters:{}});
            return this.load(true);
        },
        changeFilters(e:WechatMiniprogram.CustomEvent<CatalogFilterChange>){
            if(this.data.disabled)return;
            this.setData({scope:e.detail.scope, filters:e.detail.filters});
            return this.load(true);
        },
        showAll(){
            this.setData({scope:'all', filters:{}});
            return this.load(true);
        },
        refresh(){return this.load(true,true);},
        next(){if(this.data.more && !this.data.error)return this.load();},
        retry(){return this.load();},
        async load(refresh=false,refreshing=false){
            const state = lists.get(this);
            if(!state || state.scope!==currentPersonScope() || (!refresh && this.data.loading))return;
            const {participants,sceneKey,scope,filters}=this.data, kind=this.data.kind as MaterialKind;
            const personId=this.data.personId || currentPersonId();
            const filtered = Object.keys(filters).length > 0;
            const ranked = scope === 'featured' || filtered;
            const pageSize = scope === 'favorites' ? 12 : featuredSize;
            if(state.pager.pageSize!==pageSize){
                state.pager.invalidate();
                state.pager=new PagedList<Material>(pageSize);
            }
            const {pager}=state, generation=++state.generation;
            const args = {...filters};
            if (filtered) args.range = scope;
            if (kind === 'SCENE' || kind === 'POSE') args.participants = String(participants);
            if (kind === 'POSE' && sceneKey && (ranked || scope === 'favorites')) args.sceneKey = sceneKey;
            const changed = pager.selectScope(JSON.stringify([personId,kind,scope,args]));
            if(changed){state.covers.clear();state.feed=new FeaturedFeed();}
            const previous=pager.items;
            this.setData({loading:true,refreshing,error:'',...(changed?{items:[],more:false}:{})});
            const current=()=>lists.get(this)===state && state.scope===currentPersonScope() && state.generation===generation;
            try{
                if(ranked){
                    await state.feed.load(pager,refresh,current,kind,personId,args,item=>({...item,id:item.key}));
                }else await pager.load(async(page,pageSize)=>{
                    const result=scope==='recent' ? await recentMaterials(kind,participants,personId)
                        .then(items=>({items,page,pageSize,total:items.length}))
                        : await catalogPage(kind,page,pageSize,args,scope==='favorites');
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
            this.setData({...status,...patch});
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
