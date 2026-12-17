import { studioApi } from '../../features/studio-api';
import { cancellation, taskImages, taskItem, taskProgress, type TaskItem } from '../../features/studio-tasks';
import { studioPath } from '../../features/studio';
import { id, type Event } from '../../features/page';
import { currentPersonId, currentPersonScope } from '../../lib/current-person';
import { ApiError } from '../../lib/request';
import { errorMessage, query, toast } from '../../lib/ui';
import { PagedList } from '../../features/account-list';

class Session {
    scope=currentPersonScope();
    timer=0;
    generation=0;
    progress='';
    list=new PagedList<TaskItem>(8);
    stop() {
        clearTimeout(this.timer);
        this.generation++;
        this.list.invalidate();
    }
}
const sessions=new WeakMap<object,Session>();
function valid(view:object,session:Session,version=session.generation) {
    return sessions.get(view)===session && session.scope===currentPersonScope() && version===session.generation;
}
function sections(items:TaskItem[]) {
    const waiting=items.filter(item=>item.waiting);
    const cancelled=items.filter(item=>item.status==='CANCELLED');
    const rest=items.filter(item=>!item.active&&!item.waiting&&item.status!=='CANCELLED');
    return [
        {label:'按提交顺序排队',items:waiting},
        {label:'已结束',items:rest},
        {label:'已取消',items:cancelled}
    ].filter(group=>group.items.length);
}
const blank={
    head:null as TaskItem|null, visible:false, busy:false, loading:false, pulling:false, more:false,
    groups:[] as ReturnType<typeof sections>, detail:null as TaskItem|null,
    confirm:null as ReturnType<typeof cancellation>|null, error:''
};

Component({
    properties:{editor:Boolean,target:String,waiting:Boolean},
    data:{...blank},
    lifetimes:{
        attached(){ this.start(); },
        detached(){ this.stop(); }
    },
    pageLifetimes:{
        hide(){
            if(this.data.visible)this.triggerEvent('visibility',{visible:false});
            this.stop();
        },
        show(){ this.start(); }
    },
    methods:{
        start(){
            if (sessions.has(this)) return;
            sessions.set(this,new Session());
            this.setData(blank);
            if (!this.data.target) void this.refresh();
        },
        stop(){
            sessions.get(this)?.stop();
            sessions.delete(this);
        },
        // Closed bars read a single group, not the user's task history or covers.
        refresh(){ return this.read(true); },
        pullTasks(){
            if(this.data.pulling||this.data.busy||this.data.detail||this.data.confirm||this.data.target)return;
            this.setData({pulling:true});
            return this.refresh();
        },
        moreTasks(){ if(!this.data.detail && !this.data.confirm && this.data.more && !this.data.loading)return this.read(false); },
        retry(){
            if(this.data.target)return this.showTarget();
            if(this.data.detail)return this.showTask(this.data.detail.id);
            return this.refresh();
        },
        async read(refresh:boolean, poll=false){
            const state=sessions.get(this);
            if(!state||!valid(this,state)||this.data.busy||this.data.target)return;
            if(!refresh)clearTimeout(state.timer);
            if(refresh)state.stop();
            const version=state.generation;
            const expanded=this.data.visible;
            let retry=false;
            if(!poll)this.setData({loading:true,error:''});
            try {
                const result=refresh ? await studioApi.tasks(1,expanded?state.list.pageSize:1) : null;
                if(!valid(this,state,version))return;
                if(result){
                    const group=result.items[0];
                    const progress=taskProgress(group);
                    if(!expanded)this.setData({head:group?taskItem(group):null});
                    if(state.progress!==JSON.stringify(progress)){
                        state.progress=JSON.stringify(progress);
                        this.triggerEvent('progress',progress);
                    }
                }
                if(expanded){
                    const list=state.list;
                    const tail=poll ? list.items.slice(list.pageSize) : [];
                    const previousPage=list.page;
                    const previousTotal=list.total;
                    await list.load(async(page,size)=>{
                        const response=result || await studioApi.tasks(page,size);
                        if(!valid(this,state,version))throw new Error('页面已更新');
                        return {...response,items:await Promise.all(response.items.map(group=>taskImages(taskItem(group))))};
                    },refresh);
                    if(!valid(this,state,version))return;
                    // Keep loaded older pages while nothing has moved between pages.
                    if(tail.length && previousTotal===list.total && !tail.some(t=>t.waiting||t.active)
                        && !list.items.some(t=>tail.some(item=>item.id===t.id))){
                        list.items.push(...tail);
                        list.page=previousPage;
                    }
                    this.setData({head:list.items[0]||null,groups:sections(list.items),more:list.hasMore});
                    const detail=this.data.detail;
                    if(detail&&(detail.active||detail.waiting))await this.readDetail(detail.id,state,version);
                }
                if(!valid(this,state,version))return;
                const ask=this.data.confirm;
                if(ask){
                    const latest=this.data.detail?.id===ask.task.id ? this.data.detail : state.list.items.find(item=>item.id===ask.task.id);
                    if(latest&&(!latest.canCancel||latest.waiting!==ask.task.waiting)){
                        this.setData({confirm:null});
                        toast('任务状态已变化，请重新确认');
                    }else if(latest)this.setData({confirm:cancellation(latest)});
                }
                this.setData({error:''});
            }catch(error){
                if(valid(this,state,version)){
                    this.setData({error:errorMessage(error)});
                    retry=true;
                }
            }finally{
                if(valid(this,state,version)){
                    this.setData({loading:false,pulling:false});
                    clearTimeout(state.timer);
                    const head=this.data.head;
                    if(retry||head?.active||head?.waiting)
                        state.timer=setTimeout(()=>void this.read(true,true),retry?10000:4000);
                }
            }
        },
        open(groupId?:string){
            const state=sessions.get(this);
            if(!state||!valid(this,state)||this.data.busy)return;
            this.triggerEvent('visibility',{visible:true});
            this.setData({visible:true,error:'',confirm:null,detail:null});
            if(this.data.target)return this.showTarget();
            if(typeof groupId==='string'&&groupId)return this.showTask(groupId);
            return this.refresh();
        },
        async showTarget(){
            const item=await this.showTask(this.data.target);
            if(!item)return;
            if(item.canCancel && item.waiting===this.data.waiting)this.setData({confirm:cancellation(item)});
            else {this.close();this.triggerEvent('changed');toast('任务状态已变化');}
        },
        async readDetail(groupId:string,state:Session,version:number){
            const group=await studioApi.detail(groupId);
            if(group.groupId!==groupId)throw new Error('任务信息已变化');
            if(!valid(this,state,version))return;
            const item=await taskImages(taskItem(group),true);
            if(!valid(this,state,version))return;
            this.setData({detail:item});
            return item;
        },
        async showTask(target:string|Event){
            const state=sessions.get(this);
            if(!state||!valid(this,state)||this.data.busy)return;
            const groupId=typeof target==='string'?target:id(target);
            state.stop();
            const version=state.generation;
            this.setData({loading:true,pulling:false,error:''});
            try{
                const item=await this.readDetail(groupId,state,version);
                if(!valid(this,state,version))return;
                if(!this.data.target&&(item?.active||item?.waiting||this.data.head?.active))
                    state.timer=setTimeout(()=>void this.read(true,true),4000);
                return item;
            }catch(error){
                if(valid(this,state,version))this.setData({error:errorMessage(error)});
            }finally{
                if(valid(this,state,version))this.setData({loading:false});
            }
        },
        close(){
            if(this.data.busy||!this.data.visible)return;
            this.triggerEvent('visibility',{visible:false});
            this.setData({visible:false,detail:null,confirm:null,pulling:false,error:''});
            sessions.get(this)?.stop();
            if(!this.data.target)void this.refresh();
        },
        back(){
            if(this.data.busy)return;
            if(this.data.target)return this.close();
            if(this.data.confirm)this.setData({confirm:null});
            else if(this.data.detail){
                this.setData({detail:null});
                return this.refresh();
            }else this.close();
        },
        visibility(e:Event){ if(!e.detail.visible)this.close(); },
        select(e:Event){
            const state=sessions.get(this);
            if(!state||!valid(this,state)||this.data.busy)return;
            const task=this.data.detail||this.data.head;
            const shot=task?.shots.find(row=>row.shotId===id(e)&&row.canContinue);
            if(!task||!shot)return;
            const detail={groupId:task.id,shotId:shot.shotId};
            this.close();
            if(this.data.editor)this.triggerEvent('choose',detail);
            else wx.navigateTo({url:studioPath('OVERALL',currentPersonId())+'&'+query({
                sourceGroupId:task.id,sourceShotId:shot.shotId
            })});
        },
        record(){
            const state=sessions.get(this);
            if(!state||!valid(this,state)||this.data.busy||!this.data.detail)return;
            const groupId=this.data.detail.id;
            this.close();
            wx.navigateTo({url:'/pages/design-detail/index?id='+encodeURIComponent(groupId)});
        },
        ask(e:Event){
            const state=sessions.get(this);
            if(!state||!valid(this,state)||this.data.busy)return;
            const task=this.data.detail||state.list.items.find(row=>row.id===id(e));
            if(task?.canCancel)this.setData({confirm:cancellation(task),pulling:false,error:''});
        },
        async cancel(){
            const state=sessions.get(this),ask=this.data.confirm;
            if(!state||!valid(this,state)||this.data.busy||!ask)return;
            state.stop();
            const version=state.generation;
            this.setData({busy:true,error:''});
            try{
                const group=await studioApi.cancel(ask.task.id,ask.expected);
                if(!valid(this,state,version))return;
                if(group.groupId!==ask.task.id)throw new Error('取消结果待确认');
                toast(group.status==='CANCELLED'?'任务已取消':group.status==='CANCELLING'?'正在取消':'任务状态已更新');
            }catch(error){
                if(!valid(this,state,version))return;
                toast(error instanceof ApiError&&error.status===409?'任务状态已变化，请重新确认':errorMessage(error));
            }
            if(!valid(this,state,version))return;
            this.setData({busy:false,loading:false,detail:null,confirm:null});
            if(this.data.target){
                this.close();
                this.triggerEvent('changed');
            }else await this.refresh();
        }
    }
});
