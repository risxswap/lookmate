import {currentPersonPath} from '../../lib/current-person';
import {api} from '../../lib/api';
import {request} from '../../lib/request';
import {coverUrls,forgetFileImage} from '../../lib/files';
import {PagedList} from '../../features/account-list';
import {owner,stillOwner,personAction as action,samePerson,Event,value,id,go} from '../../features/page';
import {confirm,toast} from '../../lib/ui';
import {outfitCards,outfitCoverEntries,assertAccount} from '../../features/outfits';
import type {Outfit,OutfitGroup} from '../../types/api';
Page({
 data:{busy:false,error:'',imageWarning:'',coverAccountId:'',items:[] as Awaited<ReturnType<typeof outfitCards>>,groups:[] as OutfitGroup[],groupId:'',scene:'',sceneInput:'',total:0,more:false,groupMore:false,groupName:'',editGroupId:'',editGroupVersion:''},
 scope:'',disposed:false,onUnload(){this.disposed=true;},
 account:'',retryFirst:false,rows:new PagedList<Outfit>(),groupRows:new PagedList<OutfitGroup>(),
 onShow(){void this.refresh();},onPullDownRefresh(){void this.refresh().finally(()=>wx.stopPullDownRefresh());},onReachBottom(){void this.load(false);},
 async refresh(){await this.load(true);if(!this.data.error)await this.groups(true);},
 async load(refresh=false) {
  await action(this,async()=>{
   refresh=refresh||this.retryFirst;
   if(!refresh&&!this.rows.hasMore)return;
   const account=await owner();
   if(!account||!samePerson(this))return;
   this.account=account;
   this.rows.selectScope(JSON.stringify([this.scope,this.data.groupId,this.data.scene]));
   this.retryFirst=refresh;
   await this.rows.load((page,pageSize)=>api.outfits(page,pageSize,{groupId:this.data.groupId,scene:this.data.scene}),refresh);
   if(!samePerson(this))return;
   this.retryFirst=false;
   assertAccount(account);
   const items=await outfitCards(this.rows.items,ids=>this.coverUrls(ids,account));
   if(stillOwner(account))this.setData({items,total:this.rows.total,more:this.rows.hasMore});
  });
 },
 async coverUrls(ids:string[],account:string):Promise<Record<string,string>> {
  const displayed=this.data.coverAccountId===account?outfitCoverEntries(this.data.items):[];
  const {urls,failed}=await coverUrls(ids,account,displayed);
  this.setData({coverAccountId:account,imageWarning:failed?'部分图片加载失败，下拉刷新重试':''});
  return urls;
 },
 imageError(e:Event) {
  const cover=String(e.currentTarget.dataset.cover||'');
  if(!this.data.items.some(item=>item.id===id(e)&&item.cover===cover))return;
  forgetFileImage(String(e.currentTarget.dataset.fileId),cover);
  this.setData({items:this.data.items.map(item=>item.cover===cover?{...item,cover:''}:item),imageWarning:'部分图片加载失败，下拉刷新重试'});
 },
 async groups(refresh=false) {
  await action(this,async()=>{
   const account=await owner();
   if(!account||!samePerson(this))return;
   this.account=account;
   this.groupRows.selectScope(this.scope);
   await this.groupRows.load(api.outfitGroups,refresh);
   if(stillOwner(account))this.setData({groups:this.groupRows.items,groupMore:this.groupRows.hasMore});
  });
 },
 moreGroups(){void this.groups();},more(){void this.load();},go,
 filter(e:Event){if(this.data.busy)return;this.setData({groupId:id(e)});void this.load(true);},scene(e:Event){if(this.data.busy)return;this.setData({sceneInput:value(e)});},applyScene(){if(this.data.busy)return;this.setData({scene:this.data.sceneInput.trim()});return this.load(true);},
 groupName(e:Event){this.setData({groupName:value(e)});},
 editGroup(e:Event){const group=this.data.groups.find(g=>g.id===id(e));if(group)this.setData({editGroupId:group.id,editGroupVersion:group.version,groupName:group.name});},
 cancelGroup(){this.setData({editGroupId:'',editGroupVersion:'',groupName:''});},
 async saveGroup() {
  let saved=false;
  await action(this,async()=>{
   assertAccount(this.account);
   const {editGroupId,editGroupVersion}=this.data;
   const name=this.data.groupName.trim();
   if(!name)throw new Error('请输入分组名称');
   const path=editGroupId?`/outfit-groups/${editGroupId}`:'/outfit-groups';
   await request(currentPersonPath(path),{
    method:editGroupId?'PATCH':'POST',
    body:{name,...(editGroupId?{version:editGroupVersion}:{})}
   });
   if(!samePerson(this))return;
   this.cancelGroup();
   toast('分组已保存');
   saved=true;
  });
  if(saved)await this.groups(true);
 },
 async deleteGroup(e:Event) {
  const group=this.data.groups.find(g=>g.id===id(e));
  if(!group||!await confirm(`删除分组“${group.name}”？组内搭配会保留。`))return;
  let saved=false;
  await action(this,async()=>{
   assertAccount(this.account);
   await request(currentPersonPath(`/outfit-groups/${group.id}?version=${group.version}`),{method:'DELETE'});
   if(!samePerson(this))return;
   if(this.data.groupId===group.id)this.setData({groupId:''});
   saved=true;
  });
  if(saved)await this.refresh();
 }
});
