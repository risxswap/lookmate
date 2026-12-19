import { completeWelcome, needsWelcome, takeRegistration, type Registration } from '../../features/registration-interests';
import { ApiError } from '../../lib/request';
import { channelNames, interests, featuredPage, notReady } from '../../features/recommendation';
import { catalogPage, openCatalog } from '../../features/catalog';
import { createMenu } from '../../features/create-menu';
import { loadTab, personData, resetIfChanged, cancelRead, type Change } from '../../components/person-selector/tab';
import { currentPersonId, currentPersonScope, type Workspace } from '../../lib/current-person';
import { entryNames, studioPath } from '../../features/studio';
import { listDrafts } from '../../features/studio-drafts';
import { api } from '../../lib/api';
import { id, stillOwner, go, statusLabel, isActive, type Event } from '../../features/page';
import { loadCovers, catalogThumbnail, forgetReferenceImage, forgetFileImage } from '../../lib/files';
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
            draftId, title: entryNames[form.designType] + (note ? ' · ' + note : '')
                + '  ' + (date.getMonth() + 1) + '/' + date.getDate() + ' ' + time,
            url: studioPath(form.designType, personId, undefined, draftId)
        };
    });
}

type FeaturedKind = 'TEMPLATE' | 'HAIR' | 'OUTFIT';
const recentLimit = 3;
const countLabels = ['', '单人', '双人', '三人', '四人'];
const recentWarning = '部分设计封面加载失败，下拉刷新重试';
const templateWarning = '写真模板加载失败，下拉刷新重试';
const inspirationWarning = '部分灵感加载失败，下拉刷新重试';

async function featuredCards(kind: FeaturedKind, current: () => boolean) {
    const size = kind === 'TEMPLATE' ? 3 : 2;
    const result = await featuredPage(kind, currentPersonId(), 1, size, {}).catch(error => {
        if (!current() || !notReady(error)) throw error;
        return catalogPage(kind, 1, size);
    });
    if (!current()) return null;
    return result.items.filter(item => item.availability === 'AVAILABLE').map(item => {
        const source = item.image?.url || '';
        const people = item.participants?.map(n => countLabels[n] || n + '人').join(' / ');
        return {
            kind, key: item.key, uid: kind + ':' + item.key, name: item.name,
            peopleLabel: people ? people + '写真' : '写真',
            source, thumbnail: item.thumbnail, cover: '', coverLoading: !!source
        };
    });
}

type FeaturedRows = NonNullable<Awaited<ReturnType<typeof featuredCards>>>;
type FeaturedCards = Omit<FeaturedRows[number], 'thumbnail'>[];

function templateState(cards: FeaturedCards) {
    return {
        templates: cards.some(item => item.cover || item.coverLoading) ? cards : [],
        templateWarning: cards.some(item => !item.cover && !item.coverLoading) ? templateWarning : ''
    };
}

Page({
    ...createMenu,
    data: {
        ...personData(),
        welcomeOpen: false,
        welcomeSaving: false,
        welcomeError: '',
        welcomeChannels: [] as {code:string; label:string}[],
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
        recentGroups: [] as (Workspace['recentGroups'][number] & { cover: string; coverLoading: boolean })[],
        statusLabel: groupLabels
    },
    visible: false,
    disposed: false,
    refreshOnReturn: false,
    pollVersion: 0,
    coverReads: { recentGroups: 0, templates: 0, inspirations: 0 },
    timer: 0,
    checkWelcomeOnShow: false,
    registration: undefined as Registration | undefined,
    welcomeOwner: undefined as Registration | undefined,
    onLoad() {
        this.registration = takeRegistration();
    },
    onShow() {
        this.visible = true;
        this.checkWelcomeOnShow = !this.welcomeOwner;
        resetIfChanged(this);
        if (this.data.busy) this.refreshOnReturn = true;
        else void this.refresh();
    },
    onHide() {
        this.endWelcome();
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
        this.endWelcome();
        this.stopPoll();
        this.coverReads.recentGroups++;
        this.coverReads.templates++;
        this.coverReads.inspirations++;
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
            if (this.checkWelcomeOnShow && !verified?.currentPerson && !this.refreshOnReturn) {
                this.checkWelcomeOnShow = false;
                void this.offerWelcome(account, workspace);
            }
            this.loadRecent(workspace.recentGroups.slice(0, recentLimit));
            await Promise.all([this.loadTemplates(current), this.loadInspirations(current)]);
        }, verified?.currentPerson ? verified : undefined);
        if (this.refreshOnReturn && this.data.personScope) await this.refreshAfterReturn();
        else this.schedulePoll();
    },
    async offerWelcome(id: string, {defaultPersonId, currentPerson}: Workspace) {
        const registered = this.registration;
        this.registration = undefined;
        if (!this.visible || !this.canOpen() || currentPerson.id !== defaultPersonId ||
            (registered && (registered.id !== id || registered.defaultPersonId !== defaultPersonId))) {
            return this.endWelcome();
        }
        const owner = { id, defaultPersonId };
        this.welcomeOwner = owner;
        const eligible = !!registered || await needsWelcome(owner);
        if (this.welcomeOwner !== owner) return;
        if (!eligible || !this.visible || !this.canOpen() || this.data.createOpen ||
            !stillOwner(id) || currentPersonId() !== defaultPersonId) return this.endWelcome();
        this.setData({welcomeOpen:true});
        completeWelcome(id);
    },
    endWelcome() {
        this.registration = undefined;
        this.welcomeOwner = undefined;
        if (this.data.welcomeOpen || this.data.welcomeChannels.length) {
            this.setData({welcomeOpen:false, welcomeError:'', welcomeSaving:false, welcomeChannels:[]});
        }
    },
    skipWelcome() {
        if (!this.data.welcomeSaving) this.endWelcome();
    },
    async confirmWelcome(e: WechatMiniprogram.CustomEvent<{channels:string[]}>) {
        const owner = this.welcomeOwner;
        const {channels} = e.detail;
        if (!owner || !this.data.welcomeOpen || this.data.welcomeSaving || !channels.length) return;
        const current = () => {
            if (this.welcomeOwner !== owner || !this.visible || this.disposed) return false;
            if (this.canOpen() && stillOwner(owner.id) && currentPersonId() === owner.defaultPersonId) return true;
            this.endWelcome();
            return false;
        };
        if (!current()) return;
        this.setData({welcomeSaving:true, welcomeError:''});
        try {
            // A fresh profile starts at version zero. Never overwrite another device's later choices.
            const saved = await interests(owner.defaultPersonId, {channels, version:'0'});
            if (!current()) return;
            this.welcomeOwner = undefined;
            this.setData({
                welcomeOpen:false, welcomeSaving:false,
                welcomeChannels:saved.channels.map(code => ({code, label:channelNames[code]}))
            });
        } catch (error) {
            if (!current()) return;
            const message = error instanceof ApiError && error.detail.code === 'VERSION_CONFLICT'
                ? '拍摄偏好已更新，请在「我的 → 拍摄偏好」核对。'
                : errorMessage(error);
            this.setData({welcomeSaving:false, welcomeError:message});
        }
    },
    openWelcomeChannel(e: Event) {
        const code = id(e);
        if (this.canOpen() && this.data.welcomeChannels.some(item => item.code === code)) {
            openCatalog('SCENE', undefined, code);
        }
    },
    // Polls update recent works independently. A failed refresh keeps the visible section's downloads alive.
    coverGuard(section: 'recentGroups' | 'templates' | 'inspirations') {
        const read = ++this.coverReads[section];
        const { personScope, coverAccountId } = this.data;
        return () => {
            if (this.disposed || read !== this.coverReads[section] || personScope !== this.data.personScope) return false;
            if (personScope === currentPersonScope()) return true;
            resetIfChanged(this);
            if (!stillOwner(coverAccountId)) wx.reLaunch({ url: '/pages/home/index' });
            return false;
        };
    },
    loadRecent(groups: Workspace['recentGroups']) {
        const displayed = new Map(this.data.recentGroups.map(item => [item.coverFileId, item.cover]));
        const recentGroups = groups.map(item => {
            const cover = displayed.get(item.coverFileId) || '';
            return { ...item, cover, coverLoading: !!item.coverFileId && !cover };
        });
        this.setData({ recentWarning: '', recentGroups });
        const pending = recentGroups.filter(item => item.coverLoading).map(item => item.coverFileId!);
        void loadCovers(pending, this.coverGuard('recentGroups'), (fileId, cover) => {
            const updates: Record<string, string | boolean> = {};
            if (!cover) updates.recentWarning = recentWarning;
            recentGroups.forEach((item, index) => {
                if (item.coverFileId !== fileId) return;
                updates[`recentGroups[${index}].cover`] = cover;
                updates[`recentGroups[${index}].coverLoading`] = false;
            });
            this.setData(updates);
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
        if (!templates) return this.setData({ loaded: true, templateWarning });
        this.showFeatured('templates', templates);
    },
    async loadInspirations(current: () => boolean) {
        const [hair, outfits] = await Promise.all([
            featuredCards('HAIR', current).catch(() => null),
            featuredCards('OUTFIT', current).catch(() => null)
        ]);
        if (!current()) return;
        const previous = (kind: FeaturedKind) => this.data.inspirations.filter(item => item.kind === kind)
            .map(item => ({ ...item, thumbnail: undefined }));
        const left = hair ?? previous('HAIR');
        const right = outfits ?? previous('OUTFIT');
        const inspirations: FeaturedRows = [];
        for (let i = 0; i < Math.max(left.length, right.length); ++i) {
            if (left[i]) inspirations.push(left[i]);
            if (right[i]) inspirations.push(right[i]);
        }
        this.showFeatured('inspirations', inspirations, !hair || !outfits);
    },
    showFeatured(list: 'templates' | 'inspirations', rows: FeaturedRows, failed = false) {
        const current = this.coverGuard(list);
        const displayed = new Map(this.data[list].map(item => [item.source, item.cover]));
        const cards = rows.map(({ thumbnail, ...item }) => {
            const cover = displayed.get(item.source) || '';
            return { ...item, cover, coverLoading: item.coverLoading && !cover };
        });
        this.setData(list === 'templates' ? { loaded: true, ...templateState(cards) } : {
            inspirations: cards,
            inspirationWarning: failed || cards.some(item => !item.cover && !item.coverLoading) ? inspirationWarning : ''
        });
        cards.forEach(async (card, index) => {
            if (!card.coverLoading) return;
            const cover = await catalogThumbnail(card.source, rows[index].thumbnail).catch(() => '');
            if (!current()) return;
            const key = `${list}[${index}]`;
            if (!cover && list === 'templates' && !this.data.templates.some((item, i) => i !== index && (item.cover || item.coverLoading))) {
                this.setData({ templates: [], templateWarning });
                return;
            }
            this.setData({
                [key + '.cover']: cover, [key + '.coverLoading']: false,
                ...(!cover ? (list === 'templates' ? { templateWarning } : { inspirationWarning }) : {})
            });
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
                this.loadRecent(recentGroups);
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
    chooseDraft(e: WechatMiniprogram.CustomEvent<{value: string}>) {
        if (!this.data.createOpen || !this.canOpen()) return;
        const draft = this.data.drafts[Number(e.detail.value)];
        if (!draft) return;
        this.closeCreate();
        wx.navigateTo({url: draft.url});
    },
    go(e: Event) {
        if (this.canOpen()) go(e);
    },
    task() {
        const group = this.data.active;
        if (group && this.canOpen()) wx.navigateTo({ url: '/pages/design-detail/index?id=' + encodeURIComponent(group.groupId) });
    }
});
