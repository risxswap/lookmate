import { id, isActive, owner, stillOwner, type Event } from '../../features/page';
import { Series, works, savePhotos } from '../../features/studio-works';
import { currentPersonId } from '../../lib/current-person';
import { studioPath, variations } from '../../features/studio';
import { pendingAction, performAction, lookupAction, finishAction, shotProgress } from '../../features/studio-actions';
import { groupSummary, studioApi, type StudioGroup, type StudioAction } from '../../features/studio-api';
import { getAccount } from '../../lib/auth';
import { fileImageUrl, forgetFileImage, saveImage } from '../../lib/files';
import { ApiError } from '../../lib/request';
import { confirm, errorMessage, query, showError, toast } from '../../lib/ui';

type Photo = {position:number; shotId: string; fileId: string; path: string; failed: boolean};
const failureMessages: Record<string, string> = {
    PLAN_FAILED: '方案生成失败', IMAGE_FAILED: '效果图生成失败', RESULT_SAVE_FAILED: '效果图保存失败'
};

function detail(group: StudioGroup, previous: Photo[], selected:string[], focus:string) {
    const terminal = ['SUCCEEDED','PARTIAL','FAILED','CANCELLED'].includes(group.status);
    const { images, ...summary } = groupSummary(group);
    const photos = images.map(shot => {
        const prior = previous.find(photo => photo.shotId === shot.shotId && photo.fileId === shot.outputFileId);
        const actions = shot.actions || [];
        return {
            position:shot.position, shotId:shot.shotId, fileId:shot.outputFileId!, path:prior?.path || '', failed:!!prior?.failed,
            canFavorite:actions.includes('FAVORITE'), favorited:!!shot.favorited,
            canDelete:terminal && actions.includes('DELETE'), canContinue:actions.includes('CONTINUE'),
            canSave:(shot.actions || group.actions).includes('SAVE')
        };
    }).sort((a,b)=>Number(b.shotId===focus)-Number(a.shotId===focus));
    const names = group.participants.map(person => person.name);
    const labels = new Set(names).size === names.length ? names : names.map((name, index) => (index + 1) + ' · ' + name);
    const clothing = group.participants.map((person, index) => ({
        personId: person.personId, name: labels[index],
        real: (person.realItems || []).map(item => item.name + (item.ownerPersonId === person.personId ? '' : '（借用）')).join('、'),
        virtual: (person.virtualClothing || []).join('、')
    })).filter(person => person.real || person.virtual);
    const failure = group.status === 'UNKNOWN' ? '暂时无法确认结果，请稍后下拉刷新。'
        : group.status === 'FAILED' ? failureMessages[group.code || ''] || '生成失败' : '';
    return {
        cancelId:group.actions.includes('CANCEL')?group.groupId:'', waiting:group.status==='WAITING',
        ...summary, ...shotProgress(group,selected), variation:group.variation ? variations[group.variation]?.label : '',
        names: labels.join('、'), photos, clothing, failure, active: isActive(group.status), evaluation: group.kind === 'OUTFIT_EVALUATION',
        seriesId:photos.length ? group.seriesId : null, favorited:!!group.favorited, canFavorite:group.actions.includes('FAVORITE'),
        canDelete:terminal && group.actions.includes('DELETE'),
        canHide:group.status==='UNKNOWN' && !group.succeeded && !photos.length && group.actions.includes('HIDE'),
        canSave: group.actions.includes('SAVE'), text: group.summary || ''
    };
}

Page({
    series:null as Series|null,
    focus:'',
    data: {
        album:null as ReturnType<Series['view']>|null,
        unsaved:[] as string[],saveMessage:'',
        result: null as ReturnType<typeof detail> | null,
        pending:false, notFound:false, sending:false, acceptedId:'',
        busy: false, saving: false, saveTarget: '', submitting: false, error: ''
    },
    groupId: '',
    accountId: '',
    visible: false,
    generation: 0,
    timer: undefined as number | undefined,

    onLoad(q: Record<string, string | undefined>) {
        this.focus = q.shotId || '';
        this.groupId = q.id || '';
        this.accountId = getAccount()?.id || '';
    },
    onShow() {
        if (this.visible) return;
        this.visible = true;
        this.setData({busy: false, saving: false, saveTarget: '', sending:false, submitting:false});
        return this.load();
    },
    onHide() {
        this.closeSeries();
        this.visible = false;
        this.generation++;
        this.stop();
    },
    onUnload() { this.onHide(); },
    async onPullDownRefresh() {
        try { await this.load(); if (this.series) await this.showSeries(); }
        finally { wx.stopPullDownRefresh(); }
    },
    stop() {
        if (this.timer !== undefined) clearTimeout(this.timer);
        this.timer = undefined;
    },
    current(generation?: number) {
        return this.visible && (generation === undefined || generation === this.generation) && !!this.accountId && stillOwner(this.accountId);
    },
    async load() {
        if (!this.visible || this.data.busy || this.data.acceptedId) return;
        if (this.data.sending) {
            if (this.data.result?.active) {
                this.stop();
                this.timer = setTimeout(() => void this.load(),4000);
            }
            return;
        }
        this.stop();
        if (!this.groupId) {
            this.setData({ error: '缺少设计组编号' });
            return;
        }
        const generation = this.generation;
        this.setData({ busy: true, error: '' });
        try {
            if (!this.data.result) {
                const account = await owner();
                if (!account || generation !== this.generation) return;
                if (!this.accountId) this.accountId = account;
            }
            if (!this.current(generation)) return;
            const pending = pendingAction(this.accountId,this.groupId);
            this.setData({pending:!!pending,notFound:false});
            if (pending) {
                try {
                    const answer = await lookupAction(this.groupId,pending);
                    if (!this.current(generation) || this.acceptAction(answer)) return;
                } catch (error) {
                    if (!this.current(generation)) return;
                    this.pendingError(error);
                }
            }
            const group = await studioApi.detail(this.groupId);
            if (!this.current(generation)) return;
            this.displayGroup(group);
        } catch (error) {
            if (!this.visible || generation !== this.generation) return;
            if (error instanceof ApiError && [401, 403, 404].includes(error.status)) {
                this.closeSeries();
                this.setData({result:null,unsaved:[],saveMessage:''});
            }
            this.setData({ error: errorMessage(error) });
        } finally {
            if (this.visible && generation === this.generation) {
                this.setData({ busy: false });
                if (this.accountId && !stillOwner(this.accountId)) {
                    this.setData({ result: null, error: '账号已变化，请重新进入页面' });
                    if (getAccount()) wx.reLaunch({url: '/pages/home/index'});
                } else if (this.data.result?.active) {
                    this.timer = setTimeout(() => void this.load(), 4000);
                }
            }
        }
    },
    displayGroup(group: StudioGroup) {
        if (group.groupId !== this.groupId) throw new Error('设计组信息不匹配，请重新查询');
        const selected = this.data.result?.shots.filter(s=>s.selected).map(s=>s.shotId) ?? [];
        const result = detail(group, this.data.result?.photos || [],selected,this.focus);
        const unsaved = this.data.unsaved.filter(id=>result.photos.some(photo=>photo.shotId===id && photo.canSave));
        if (result.seriesId !== this.series?.id && this.series) this.closeSeries();
        this.setData({ result,unsaved });
        for (const photo of result.photos) {
            if (!photo.path && !photo.failed) void this.readPhoto(photo);
        }
    },
    toggleShot(e: Event) {
        const {result,busy,sending,pending} = this.data;
        if (!this.current() || busy || sending || pending || !result) return;
        const shots = result.shots.map(s=>s.canRetry && s.shotId === id(e) ? {...s,selected:!s.selected} : s);
        this.setData({result:{...result,shots,selectedCount:shots.filter(s=>s.selected).length}});
    },
    retryFailed() {
        const shotIds = this.data.result?.shots.filter(s=>s.canRetry && s.selected).map(s=>s.shotId);
        if (shotIds?.length && !this.data.pending) return this.send({mode:'FAILED_SHOTS',shotIds});
    },
    retryFull() {
        if (this.data.result?.canRetryFull && !this.data.pending) return this.send({mode:'FULL'});
    },
    resume() {
        if (this.data.result?.canResume && !this.data.pending) return this.send({mode:'RESUME'});
    },
    repeatAction() {
        if (!this.current() || !this.data.notFound) return;
        const prior = pendingAction(this.accountId,this.groupId);
        if (prior) return this.send(prior.action,prior.key);
    },
    async send(action:StudioAction, priorKey?:string) {
        if (this.data.sending || this.data.busy || !this.current()) return;
        const generation = this.generation;
        const message = action.mode === 'RESUME' ? '沿用已完成的方案，在当前记录中继续生成？'
            : action.mode === 'FULL' ? '使用原设计要求重新规划？这会创建一条新记录。'
            : '仅为选中的 ' + action.shotIds.length + ' 张失败图片新建补图记录？已生成的图片会保留。';
        this.setData({sending:true,submitting:true,error:''});
        let refresh = false;
        try {
            if (!await confirm(message) || !this.current(generation)) return;
            if (pendingAction(this.accountId,this.groupId)?.key !== priorKey)
                throw new Error('操作已变化，请重新查询');
            const answer = await performAction(this.accountId,this.groupId,action,()=>this.current(generation));
            if (!answer || !this.current(generation)) return;
            refresh = !this.acceptAction(answer);
        } catch (error) {
            if (this.current(generation)) this.pendingError(error);
        } finally {
            if (this.current(generation)) this.setData({sending:false,submitting:false});
        }
        if (refresh) await this.load();
    },
    pendingError(error:unknown) {
        const pending = !!pendingAction(this.accountId,this.groupId);
        const notFound = pending && error instanceof ApiError && error.status === 404 && error.detail.code === 'DESIGN_NOT_FOUND';
        this.setData({pending,notFound,error:notFound ? '暂未查到结果，请稍后查询或确认重试原请求。' : errorMessage(error)});
    },
    acceptAction({key,receipt}:Awaited<ReturnType<typeof lookupAction>>) {
        if (!finishAction(this.accountId,this.groupId,key)) throw new Error('操作已变化，请重新查询');
        this.setData({pending:false,notFound:false,result:null});
        if (receipt.groupId === this.groupId) return false;
        this.setData({acceptedId:receipt.groupId});
        this.openResult();
        return true;
    },
    openResult() {
        if (this.current() && this.data.acceptedId)
            wx.redirectTo({url:'/pages/design-detail/index?id='+encodeURIComponent(this.data.acceptedId)});
    },
    async readPhoto(photo: Photo) {
        const generation = this.generation;
        try {
            const path = await fileImageUrl(photo.fileId, 'DISPLAY');
            if (this.current(generation)) this.updatePhoto(photo, path);
        } catch {
            if (this.current(generation)) this.updatePhoto(photo, '', true);
        }
    },
    updatePhoto(photo: Photo, path: string, failed = false) {
        const result = this.data.result;
        if (!result) return;
        const photos = result.photos.map(item => item.shotId === photo.shotId && item.fileId === photo.fileId
            ? {...item, path, failed} : item);
        this.setData({result: {...result, photos}});
    },
    selected(e: Event) {
        if (this.current()) return this.data.result?.photos.find(photo => photo.shotId === id(e));
    },
    imageError(e: Event) {
        const photo = this.selected(e);
        if (!photo?.path || photo.path !== e.currentTarget.dataset.path) return;
        forgetFileImage(photo.fileId, photo.path, 'DISPLAY');
        this.updatePhoto(photo, '', true);
    },
    retryPhoto(e: Event) {
        const photo = this.selected(e);
        if (!photo?.failed) return;
        this.updatePhoto(photo, '');
        return this.readPhoto(photo);
    },
    preview(e: Event) {
        const photo = this.selected(e);
        if (photo?.path && this.data.result)
            wx.previewImage({current:photo.path,urls:this.data.result.photos.map(p=>p.path).filter(Boolean)});
    },
    continueShot(e: Event) {
        const shot = this.selected(e);
        if (shot?.canContinue && !this.data.sending)
            wx.navigateTo({url:studioPath('OVERALL',currentPersonId())+'&'+query({
                sourceGroupId:this.groupId,sourceShotId:shot.shotId
            })});
    },
    async showSeries() {
        const seriesId = this.data.result?.seriesId;
        if (!seriesId || !this.current() || this.data.sending) return;
        this.series = new Series(seriesId);
        await this.moreSeries();
    },
    closeSeries() {
        this.series = null;
        this.setData({album:null});
    },
    syncSeries(series:Series) {
        if (this.current() && this.series === series) this.setData({album:series.view()});
    },
    async moreSeries() {
        const series = this.series;
        if (!this.current() || !series || this.data.album?.loading || this.data.sending) return;
        const read = series.load();
        this.syncSeries(series);
        await read;
        if (!this.current() || series !== this.series) return;
        this.syncSeries(series);
        await series.select(series.index,()=>this.syncSeries(series));
    },
    async swipeSeries(e:Event) {
        const series = this.series;
        if (!this.current() || !series || this.data.sending) return;
        await series.select(e.detail.current,()=>this.syncSeries(series));
        const album = this.data.album;
        if (series === this.series && album?.hasMore && series.index >= album.slides.length-2)
            await this.moreSeries();
    },
    seriesError(e:Event) {
        const series = this.series;
        if (!series || !this.current()) return;
        series.invalidate(id(e),e.currentTarget.dataset.path);
        this.syncSeries(series);
    },
    retrySlide() {
        const series = this.series;
        if (!this.current() || !series?.current?.failed) return;
        series.current.failed = false;
        return series.select(series.index,()=>this.syncSeries(series));
    },
    openSlide() {
        const photo = this.series?.current;
        if (this.current() && photo)
            wx.navigateTo({url:works.detailPath(photo.groupId,photo.shotId)});
    },
    async setCover() {
        const series = this.series;
        if (!series?.current || !this.current() || this.data.sending || this.data.album?.loading) return;
        const generation = this.generation;
        this.setData({sending:true});
        try {
            await series.setCover();
            this.syncSeries(series);
        } catch (error) {
            if (!this.current(generation) || this.series !== series) return;
            if (error instanceof ApiError && [404,409].includes(error.status)) {
                toast('系列已变化，正在刷新');
                this.setData({sending:false});
                return this.showSeries();
            }
            showError(error);
        } finally { if (this.current(generation)) this.setData({sending:false}); }
    },
    canWrite() {
        const {sending,busy,pending,saving} = this.data;
        return this.current() && !sending && !busy && !pending && !saving;
    },
    async favorite(e:Event) {
        const shotId = id(e);
        const target = shotId ? this.selected(e) : this.data.result;
        if (!this.canWrite() || !target?.canFavorite) return;
        const generation = this.generation;
        this.setData({sending:true});
        try {
            const {favorited} = await works.favorite(this.groupId,shotId,!target.favorited);
            const result = this.data.result;
            if (!this.current(generation) || !result) return;
            this.setData({result:shotId ? {...result,photos:result.photos.map(photo=>
                photo.shotId===shotId ? {...photo,favorited} : photo)} : {...result,favorited}});
        } catch (error) {
            if (this.current(generation)) showError(error);
        } finally { if (this.current(generation)) this.setData({sending:false}); }
    },
    async saveOutfit(e:Event) {
        const photo = this.selected(e);
        const person = this.data.result?.clothing.find(row=>row.personId===e.currentTarget.dataset.person);
        if (!this.canWrite() || !photo || !person?.real) return;
        const generation = this.generation;
        this.setData({sending:true,saveTarget:photo.shotId + ':' + person.personId});
        try {
            if (!await confirm('把第 '+photo.position+' 张中'+person.name+'的实物单品存为常用搭配？虚拟服装不会保存。')
                || !this.current(generation)) return;
            await works.saveOutfit(this.groupId,photo.shotId,person.personId);
            if (this.current(generation)) toast('已存为常用搭配');
        } catch (error) {
            if (this.current(generation)) showError(error);
        } finally { if (this.current(generation)) this.setData({sending:false,saveTarget:''}); }
    },
    async remove(e:Event) {
        const shotId = id(e);
        const result = this.data.result;
        const photo = this.selected(e);
        if (!result || !this.canWrite() || (shotId ? !photo?.canDelete : !(result.canDelete || result.canHide))) return;
        const generation = this.generation;
        const message = photo ? '删除第 '+photo.position+' 张和对应收藏？'+
            (result.photos.length===1 ? '这是最后一张成功图，整组收藏也会移除。' : '')+'若为系列封面将自动补位。'
            : result.canHide ? '隐藏此记录？结果仍未确认，隐藏后无法从历史中找回。'
            : '删除整组设计及相关收藏？已保存的搭配和基于这组图片完成的新设计会保留。';
        this.setData({sending:true});
        try {
            if (!await confirm(message) || !this.current(generation)) return;
            const response = result.canHide
                ? await works.hide(this.groupId)
                : await works.remove(this.groupId,shotId);
            if (!this.current(generation)) return;
            this.closeSeries();
            if (!shotId || (response && 'groupDeleted' in response && response.groupDeleted)) {
                this.setData({result:null});
                wx.navigateBack({fail:()=>wx.switchTab({url:'/pages/home/index'})});
                return;
            }
            if (response && 'groupId' in response) {
                this.displayGroup(response);
                return;
            }
        } catch (error) {
            if (this.current(generation)) showError(error);
        } finally { if (this.current(generation)) this.setData({sending:false}); }
        if (this.current(generation)) await this.load();
    },
    async saveAll(e?:Event) {
        const {result,unsaved} = this.data;
        if (!this.canWrite() || !result?.canSave) return;
        const retry = e && id(e)==='retry';
        const photos = result.photos.filter(p=>p.canSave && (!retry || unsaved.includes(p.shotId)));
        if (!photos.length) return;
        const generation = this.generation;
        this.setData({saving:true,saveTarget:retry ? 'retry' : 'all'});
        try {
            const {failed,denied} = await savePhotos(photos,()=>this.current(generation));
            if (!this.current(generation)) return;
            const message = denied ? '请开启相册权限后重试' : '本次已保存 '+(photos.length-failed.length)+' 张';
            this.setData({unsaved:failed,saveMessage:message});
        } finally { if (this.current(generation)) this.setData({saving:false,saveTarget:''}); }
    },
    async save(e: Event) {
        const photo = this.selected(e);
        if (!photo?.path || !photo.canSave || !this.canWrite()) return;
        const generation = this.generation;
        this.setData({ saving: true, saveTarget: photo.shotId });
        try { await saveImage(photo.path); }
        catch (error) { if (this.current()) showError(error); }
        finally { if (this.current(generation)) this.setData({ saving: false, saveTarget: '' }); }
    }
});
