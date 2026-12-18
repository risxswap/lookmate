import { currentPersonId, currentPersonScope } from '../../lib/current-person';
import { galleryData, galleryMethods } from './gallery';

function sceneLabel(name?: string) {
    if (!name) return '当前场景';
    try { return decodeURIComponent(name); }
    catch { return name; }
}

Page({
    ...galleryMethods,
    data: galleryData(),
    onLoad(query: Record<string,string | undefined>) {
        const count = Number(query.participants);
        const kind = query.kind;
        if ((kind !== 'POSE' && kind !== 'SCENE') || ![1,2,3,4].includes(count)) {
            wx.navigateBack();
            return;
        }
        this.selectMode(kind,count);
        wx.setNavigationBarTitle({title: this.data.titles[kind] + '库'});
        this.setData({personScope:currentPersonScope(), pickerPerson:currentPersonId(), pickerCount:count,
            sceneKey:query.sceneKey || '', sceneName:sceneLabel(query.sceneName)});
    },
    onShow() {
        if (!this.data.pickerCount) return;
        if (this.data.personScope !== currentPersonScope()) {
            this.clearPerson();
            wx.navigateBack();
            return;
        }
        if (!this.data.detail) return this.load();
        this.resumeCovers();
    },
    async onPullDownRefresh() {
        try { if (!this.data.detail) await this.load(); }
        finally { wx.stopPullDownRefresh(); }
    },
    create() {
        const {detail, mode, busy, pickerCount, personScope} = this.data;
        if (!detail || !('key' in detail) || detail.kind !== mode || detail.availability !== 'AVAILABLE' ||
            busy || currentPersonScope() !== personScope) return;
        if (!detail.participants.includes(pickerCount)) {
            this.setData({error:'不适合当前人数，请重新选择。'});
            return;
        }
        const channel = this.getOpenerEventChannel();
        if (!channel.emit) {
            this.setData({error:'请从「形象设计」重新进入。'});
            return;
        }
        channel.emit('choose', {kind:detail.kind,key:detail.key,version:detail.version});
        wx.navigateBack();
    }
});
