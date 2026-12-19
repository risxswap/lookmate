import { currentPersonScope } from '../../lib/current-person';
import { ApiError } from '../../lib/request';
import { confirm, errorMessage, toast } from '../../lib/ui';
import { id, type Event } from '../../features/page';
import { channelNames, interests, clearHistory } from '../../features/recommendation';
import { interestCards } from '../../features/interest-cards';

const reads = new WeakMap<object, object>();
function choices(channels:string[]) {
    return interestCards.map(card=>({...card,on:channels.includes(card.code)}))
        .sort((a,b)=>Number(b.on)-Number(a.on));
}

Component({
    properties:{ personId:String, personName:String, selection:String, detailed:Boolean, disabled:Boolean, manageOnly:Boolean },
    data:{
        labels:{...channelNames, featured:'精选', all:'全部'}, opened:false, editing:false, saving:false,
        loading:false, error:'', conflict:false, loaded:false, count:0, options:choices([]), version:''
    },
    observers:{ personId(){this.dismiss();} },
    pageLifetimes:{hide(){this.dismiss();}},
    lifetimes:{detached(){reads.delete(this);}},
    methods:{
        dismiss(){
            reads.delete(this);
            if(this.data.opened)this.setData({opened:false,editing:false,saving:false,loading:false});
        },
        close(e?: Event){
            if(!this.data.saving && !e?.detail?.visible)this.dismiss();
        },
        currentRequest(){
            const scope=currentPersonScope(), ticket={};
            reads.set(this,ticket);
            return ()=>reads.get(this)===ticket && scope===currentPersonScope();
        },
        open(){
            return this.loadPreferences(this.data.manageOnly);
        },
        openEditor(){
            return this.loadPreferences(true);
        },
        retry(){
            return this.loadPreferences(this.data.editing);
        },
        async loadPreferences(editing:boolean){
            if(this.data.disabled || !this.data.personId || this.data.saving)return;
            const current=this.currentRequest();
            this.setData({opened:true,loading:true,loaded:false,count:0,options:choices([]),error:'',editing,conflict:false});
            try {
                const saved=await interests(this.data.personId);
                if(current())this.setData({loaded:true,version:saved.version,count:saved.channels.length,options:choices(saved.channels)});
            } catch(e) {
                if(current())this.setData({error:errorMessage(e)});
            } finally {
                if(current())this.setData({loading:false});
            }
        },
        edit(){
            if(this.data.loaded && !this.data.saving)this.setData({editing:true,error:''});
        },
        filter(){
            this.dismiss();
            this.triggerEvent('filter');
        },
        select(e:Event){
            const code=id(e);
            if(this.data.saving)return;
            if(this.data.editing){
                if(!this.data.loaded || this.data.conflict)return;
                const options=this.data.options.map(row=>row.code===code?{...row,on:!row.on}:row);
                this.setData({options,count:options.filter(row=>row.on).length});
                return;
            }
            this.dismiss();
            this.triggerEvent('choose',{selection:code});
        },
        async save(){
            if(!this.data.editing || this.data.saving || !this.data.loaded || this.data.conflict)return;
            const current=this.currentRequest();
            const channels=this.data.options.filter(row=>row.on).map(row=>row.code);
            this.setData({saving:true,error:''});
            try {
                const personId=this.data.personId;
                const saved=await interests(personId,{channels,version:this.data.version});
                if(!current())return;
                this.dismiss();
                if(this.data.manageOnly)this.triggerEvent('saved',{personId,channels:saved.channels,version:saved.version});
                else this.triggerEvent('choose',{selection:'featured',updated:true});
                toast('已保存，精选稍后更新');
            } catch(e) {
                if(!current())return;
                const conflict=e instanceof ApiError && e.status===409;
                this.setData({saving:false,conflict,error:conflict?'拍摄偏好已在其他地方更新，请重新加载。':errorMessage(e)});
            }
        },
        async clear(){
            if(this.data.saving || !this.data.loaded)return;
            const current=this.currentRequest();
            const ok=await confirm('只清除该人物用于推荐的选用记录。关注频道、收藏和本机最近使用会保留。','清除推荐历史？');
            if(!current() || !ok)return;
            this.setData({saving:true,error:''});
            try{
                await clearHistory(this.data.personId);
                if(!current())return;
                this.dismiss();
                this.triggerEvent('choose',{selection:'featured',updated:true});
                toast('已清除推荐历史');
            }catch(e){
                if(current())this.setData({saving:false,error:errorMessage(e)});
            }
        }
    }
});
