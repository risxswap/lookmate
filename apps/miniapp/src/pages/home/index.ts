import { catalogPage, openCatalog, type CatalogItem } from '../../features/catalog';
import { shortcut } from '../design/shortcuts';
import { loadTab, personData, switching, resetIfChanged, cancelRead, type Change } from '../../components/person-selector/tab';
import { currentPersonScope, type Workspace } from '../../lib/current-person';
import { entryNames, studioPath } from '../../features/studio';
import { listDrafts } from '../../features/studio-drafts';
import { api } from '../../lib/api';
import { id, stillOwner, go, statusLabel, isActive, type Event } from '../../features/page';
import { outfitCoverEntries, outfitCoverId, withOutfitCovers } from '../../features/outfits';
import { coverUrls, displayUrl, forgetReferenceImage, forgetFileImage } from '../../lib/files';
import { errorMessage } from '../../lib/ui';

type ActiveGroup = NonNullable<Workspace['activeGroup']> & { participantNames?: string[] };
const groupLabels = { ...statusLabel, RUNNING: '正在生成', PARTIAL: '部分完成', AWAITING_RESUME: '待继续生成' };
function taskSummary(group: ActiveGroup | null) {
    return group ? { ...group, names: group.participantNames?.join('、') || '' } : null;
}

function draftEntries(account: string, personId: string) {
    return listDrafts(account, personId).map(({draftId, form, updatedAt}) => {
        const date = new Date(updatedAt);
        const time = [date.getHours(), date.getMinutes()].map(value => String(value).padStart(2,'0')).join(':');
        const note = (form.requirements.trim() || form.occasion || form.style).slice(0, 18);
        return {
            draftId, title: entryNames[form.designType] + (note ? ' · ' + note : ''),
            edited: (date.getMonth() + 1) + '/' + date.getDate() + ' ' + time,
            url: studioPath(form.designType, personId, undefined, draftId)
        };
    });
}

Page({
    switching,
    shortcut,
    data: {
        ...personData(),
        busy: false,
        loaded: false,
        error: '',
        templateWarning: '',
        templates: [] as (CatalogItem & {cover:string})[],
        outfitImageWarning: '',
        coverAccountId: '',
        outfits: [] as ReturnType<typeof withOutfitCovers>,
        active: null as ReturnType<typeof taskSummary>,
        drafts: [] as ReturnType<typeof draftEntries>,
        recentGroups: [] as (Workspace['recentGroups'][number] & { cover: string })[],
        statusLabel: groupLabels
    },
    visible: false,
    disposed: false,
    refreshOnReturn: false,
    pollVersion: 0,
    timer: 0,
    onShow() {
        this.visible = true;
        resetIfChanged(this);
        if (this.data.busy) this.refreshOnReturn = true;
        else void this.refresh();
    },
    onHide() {
        this.visible = false;
        this.refreshOnReturn = false;
        this.stopPoll();
    },
    onUnload() {
        this.disposed = true;
        cancelRead(this);
        this.visible = false;
        this.refreshOnReturn = false;
        this.stopPoll();
    },
    onPullDownRefresh() {
        void this.refresh().finally(() => wx.stopPullDownRefresh());
    },
    displayedCovers(account: string): [string, string][] {
        if (account !== this.data.coverAccountId) return [];
        return outfitCoverEntries(this.data.outfits);
    },
    clearPerson() {
        this.stopPoll();
        this.setData({ loaded: false, active: null, drafts: [], recentGroups: [], outfits: [], templates: [], templateWarning: '', outfitImageWarning: '', coverAccountId: '' });
    },
    changePerson(event: Change) {
        return this.refresh(event.detail);
    },
    async refresh(verified?: Workspace): Promise<void> {
        if (this.data.busy && !verified?.currentPerson) return;
        this.stopPoll();
        await loadTab(this, async ({ id: account }, workspace, current) => {
            this.setData({
                active: taskSummary(workspace.activeGroup), coverAccountId: account,
                drafts: draftEntries(account, workspace.currentPerson.id)
            });
            await Promise.all([this.loadTemplates(current), this.loadRecent(account, workspace.recentGroups, current)]);
        }, verified?.currentPerson ? verified : undefined);
        if (this.refreshOnReturn && this.data.personScope) await this.refreshAfterReturn();
        else this.schedulePoll();
    },
    async loadRecent(account: string, groups: Workspace['recentGroups'], current: () => boolean) {
        const outfits = await api.outfits(1, 4);
        if (!current()) return;
        const ids = [...outfits.items.map(outfitCoverId), ...groups.map(item => item.coverFileId || '')];
        const { urls } = await coverUrls(ids, account, this.displayedCovers(account));
        if (!current() || this.disposed) return;
        const cards = withOutfitCovers(outfits.items, urls);
        this.setData({
            loaded: true, coverAccountId: account, outfits: cards,
            recentGroups: groups.map(item => ({ ...item, cover: urls[item.coverFileId || ''] || '' })),
            outfitImageWarning: cards.some(card => outfitCoverId(card) && !card.cover) ? '部分搭配图片加载失败，下拉刷新重试' : ''
        });
    },
    async loadTemplates(current: () => boolean) {
        try {
            const result = await catalogPage('TEMPLATE', 1, 3);
            if (!current()) return;
            const templates = await Promise.all(result.items.filter(item => item.availability === 'AVAILABLE').map(async item => ({
                ...item, cover: item.image?.url ? await displayUrl(item.image.url).catch(() => '') : ''
            })));
            if (current()) this.setData({templates, templateWarning:templates.some(item => !item.cover) ? '示例图加载失败，下拉刷新重试' : ''});
        } catch {
            if (current()) this.setData({templateWarning:'写真模板加载失败，下拉刷新重试'});
        }
    },
    templateImageError(e: Event) {
        const {key, cover} = e.currentTarget.dataset;
        const item = this.data.templates.find(row => row.key === key && row.cover === cover);
        if (!item?.image || !this.canOpen()) return;
        forgetReferenceImage(item.image.url, cover);
        this.setData({
            templates: this.data.templates.map(row => row === item ? {...row, cover:''} : row),
            templateWarning:'示例图加载失败，下拉刷新重试'
        });
    },
    catalog(e: Event) {
        const kind = id(e);
        if (!this.canOpen() || (kind !== 'HAIR' && kind !== 'OUTFIT' && kind !== 'TEMPLATE')) return;
        openCatalog(kind, e.currentTarget.dataset.key);
    },
    async refreshAfterReturn() {
        if (!this.refreshOnReturn) return;
        this.refreshOnReturn = false;
        if (this.visible && !this.disposed && !this.data.busy) await this.refresh();
    },
    stopPoll() {
        clearTimeout(this.timer);
        this.pollVersion++;
    },
    schedulePoll() {
        this.stopPoll();
        if (this.data.personScope !== currentPersonScope() || !this.visible || !stillOwner(this.data.coverAccountId) || !isActive(this.data.active?.status)) return;
        const version = this.pollVersion;
        const account = this.data.coverAccountId;
        this.timer = setTimeout(() => void this.poll(account, version), 5000);
    },
    async poll(account: string, version: number) {
        if (this.data.personScope !== currentPersonScope() || !this.visible || version !== this.pollVersion || !stillOwner(account)) return;
        try {
            const { activeGroup, recentGroups } = await api.workspace();
            const current = () => this.data.personScope === currentPersonScope() && this.visible &&
                version === this.pollVersion && stillOwner(account);
            if (!current()) return;
            this.setData({ active: taskSummary(activeGroup) });
            const previous = this.data.recentGroups;
            if (previous.length !== recentGroups.length || recentGroups.some((group, index) =>
                group.groupId !== previous[index].groupId || group.coverFileId !== previous[index].coverFileId ||
                group.status !== previous[index].status)) {
                const { urls } = await coverUrls(recentGroups.map(item => item.coverFileId || ''), account, []);
                if (current()) this.setData({
                    recentGroups: recentGroups.map(item => ({...item, cover: urls[item.coverFileId || ''] || ''}))
                });
            }
        } catch (error) {
            if (this.data.personScope === currentPersonScope() && this.visible && version === this.pollVersion && stillOwner(account)) this.setData({ error: errorMessage(error) });
            return;
        }
        if (version === this.pollVersion && stillOwner(account)) this.schedulePoll();
    },
    canOpen() {
        return !this.data.switching && !this.disposed && this.data.personScope === currentPersonScope();
    },
    go(e: Event) {
        if (this.canOpen()) go(e);
    },
    task() {
        const group = this.data.active;
        if (group && this.canOpen()) wx.navigateTo({ url: '/pages/design-detail/index?id=' + encodeURIComponent(group.groupId) });
    },
    start() {
        const person = this.data.person;
        if (person && this.canOpen()) wx.navigateTo({ url: studioPath('OVERALL', person.id) });
    },
    design() {
        if (this.canOpen()) wx.switchTab({ url: '/pages/design/index' });
    },
    outfitImageError(e: Event) {
        const { id, fileId, cover } = e.currentTarget.dataset;
        const outfit = this.data.outfits.find(item => item.id === id && item.cover === cover);
        if (outfit && outfitCoverId(outfit) === fileId) this.clearCover(String(fileId), String(cover));
    },
    clearCover(fileId: string, cover: string) {
        if (!cover || !stillOwner(this.data.coverAccountId)) return;
        forgetFileImage(fileId, cover);
        const outfits = this.data.outfits.map(item => outfitCoverId(item) === fileId && item.cover === cover ? { ...item, cover: '' } : item);
        this.setData({
            outfits,
            outfitImageWarning: outfits.some(item => outfitCoverId(item) && !item.cover) ? '部分搭配图片加载失败，下拉刷新重试' : ''
        });
    }
});
