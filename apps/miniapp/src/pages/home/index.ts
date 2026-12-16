import { catalogPage, openCatalog } from '../../features/catalog';
import { shortcut } from '../design/shortcuts';
import { loadTab, personData, switching, resetIfChanged, cancelRead, type Change } from '../../components/person-selector/tab';
import { currentPersonScope, type Workspace } from '../../lib/current-person';
import { entryNames, studioPath } from '../../features/studio';
import { listDrafts } from '../../features/studio-drafts';
import { api } from '../../lib/api';
import { id, stillOwner, go, statusLabel, isActive, type Event } from '../../features/page';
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

type FeaturedKind = 'TEMPLATE' | 'HAIR' | 'OUTFIT';
const recentLimit = 3;
const countLabels = ['', '单人', '双人', '三人', '四人'];
const recentWarning = '部分作品封面加载失败，下拉刷新重试';
const templateWarning = '写真模板加载失败，下拉刷新重试';
const inspirationWarning = '部分灵感加载失败，下拉刷新重试';

async function featuredCards(kind: FeaturedKind, current: () => boolean) {
    const result = await catalogPage(kind, 1, kind === 'TEMPLATE' ? 3 : 2);
    if (!current()) return [];
    return Promise.all(result.items.filter(item => item.availability === 'AVAILABLE').map(async item => {
        const source = item.image?.url || '';
        const people = item.participants?.map(n => countLabels[n] || n + '人').join(' / ');
        return {
            kind, key: item.key, uid: kind + ':' + item.key, name: item.name,
            peopleLabel: people ? people + '写真' : '写真',
            source, cover: source ? await displayUrl(source).catch(() => '') : ''
        };
    }));
}

type FeaturedCards = Awaited<ReturnType<typeof featuredCards>>;

function templateState(cards: FeaturedCards) {
    return {
        templates: cards.some(item => item.cover) ? cards : [],
        templateWarning: cards.some(item => !item.cover) ? templateWarning : ''
    };
}

Page({
    switching,
    data: {
        ...personData(),
        busy: false,
        loaded: false,
        error: '',
        createOpen: false,
        templateWarning: '',
        templates: [] as FeaturedCards,
        inspirationWarning: '',
        inspirations: [] as FeaturedCards,
        recentWarning: '',
        coverAccountId: '',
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
        this.closeCreate();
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
    clearPerson() {
        this.stopPoll();
        this.setData({
            loaded: false, createOpen: false, active: null, drafts: [], recentGroups: [], templates: [], inspirations: [],
            templateWarning: '', inspirationWarning: '', recentWarning: '', coverAccountId: ''
        });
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
            await Promise.all([
                this.loadTemplates(current), this.loadInspirations(current),
                this.loadRecent(account, workspace.recentGroups.slice(0, recentLimit), current)
            ]);
        }, verified?.currentPerson ? verified : undefined);
        if (this.refreshOnReturn && this.data.personScope) await this.refreshAfterReturn();
        else this.schedulePoll();
    },
    async loadRecent(account: string, groups: Workspace['recentGroups'], current: () => boolean) {
        const displayed: [string, string][] = this.data.recentGroups.map(item => [item.coverFileId || '', item.cover]);
        const { urls, failed } = await coverUrls(groups.map(item => item.coverFileId || ''), account, displayed);
        if (!current() || this.disposed) return;
        this.setData({
            recentWarning: failed ? recentWarning : '',
            recentGroups: groups.map(item => ({ ...item, cover: urls[item.coverFileId || ''] || '' }))
        });
    },
    recentImageError(e: Event) {
        const { cover } = e.currentTarget.dataset;
        const group = this.data.recentGroups.find(item => item.groupId === id(e) && item.cover === cover);
        if (!group?.coverFileId || !cover || !this.canOpen()) return;
        forgetFileImage(group.coverFileId, cover);
        this.setData({
            recentGroups: this.data.recentGroups.map(item => item.coverFileId === group.coverFileId ? { ...item, cover: '' } : item),
            recentWarning
        });
    },
    async loadTemplates(current: () => boolean) {
        const templates = await featuredCards('TEMPLATE', current).catch(() => null);
        if (!current()) return;
        this.setData({ loaded: true, ...(templates ? templateState(templates) : { templateWarning }) });
    },
    async loadInspirations(current: () => boolean) {
        const [hair, outfits] = await Promise.all([
            featuredCards('HAIR', current).catch(() => null),
            featuredCards('OUTFIT', current).catch(() => null)
        ]);
        if (!current()) return;
        const left = hair ?? this.data.inspirations.filter(item => item.kind === 'HAIR');
        const right = outfits ?? this.data.inspirations.filter(item => item.kind === 'OUTFIT');
        const inspirations: FeaturedCards = [];
        for (let i = 0; i < Math.max(left.length, right.length); ++i) {
            if (left[i]) inspirations.push(left[i]);
            if (right[i]) inspirations.push(right[i]);
        }
        this.setData({
            inspirations,
            inspirationWarning: !hair || !outfits || inspirations.some(item => !item.cover) ? inspirationWarning : ''
        });
    },
    catalogImageError(e: Event) {
        const kind = id(e);
        const { key, cover } = e.currentTarget.dataset;
        const cards = kind === 'TEMPLATE' ? this.data.templates : this.data.inspirations;
        const item = cards.find(row => row.kind === kind && row.key === key && row.cover === cover);
        if (!item || !cover || !this.canOpen()) return;
        forgetReferenceImage(item.source, cover);
        const updated = cards.map(row => row === item ? { ...row, cover: '' } : row);
        this.setData(kind === 'TEMPLATE'
            ? templateState(updated)
            : { inspirations: updated, inspirationWarning });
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
            const { activeGroup, recentGroups: groups } = await api.workspace();
            const recentGroups = groups.slice(0, recentLimit);
            const current = () => this.data.personScope === currentPersonScope() && this.visible &&
                version === this.pollVersion && stillOwner(account);
            if (!current()) return;
            this.setData({ active: taskSummary(activeGroup) });
            const previous = this.data.recentGroups;
            if (previous.length !== recentGroups.length || recentGroups.some((group, index) =>
                group.groupId !== previous[index].groupId || group.coverFileId !== previous[index].coverFileId ||
                group.status !== previous[index].status)) {
                await this.loadRecent(account, recentGroups, current);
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
    openCreate() {
        if (this.data.person && this.canOpen()) this.setData({ createOpen: true });
    },
    closeCreate() {
        if (this.data.createOpen) this.setData({ createOpen: false });
    },
    createVisibility(event: WechatMiniprogram.CustomEvent<{ visible: boolean }>) {
        if (!event.detail.visible) this.closeCreate();
    },
    chooseCreate(e: Event) {
        if (!this.data.createOpen) return;
        this.closeCreate();
        const person = this.data.person;
        if (!person || !this.canOpen()) return;
        if (id(e) === 'free') wx.navigateTo({ url: studioPath('OVERALL', person.id) });
        else shortcut.call(this, e);
    }
});
