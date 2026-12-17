import { action, owner, stillOwner, id, type Event } from '../../features/page';
import { groupSummary, studioApi, type StudioGroup, type StudioKind } from '../../features/studio-api';
import { currentPersonId } from '../../lib/current-person';
import { coverUrls, forgetFileImage } from '../../lib/files';
import { PagedList } from '../../features/account-list';

const types = [
    { id: '', name: '全部' }, { id: 'STUDIO', name: '设计' },
    { id: 'OUTFIT_EVALUATION', name: '评价' }, { id: 'OUTFIT_TRY_ON', name: '上身图' }
] as const;
const defaults = { currentOnly: false, kind: '' as StudioKind | '' };
type RecordItem = StudioGroup & {id: string};

function dateLabel(date: Date, now: Date, yesterday: Date) {
    if (date.toDateString() === now.toDateString()) return '今天';
    if (date.toDateString() === yesterday.toDateString()) return '昨天';
    const year = date.getFullYear() === now.getFullYear() ? '' : date.getFullYear() + '年';
    return year + (date.getMonth() + 1) + '月' + date.getDate() + '日';
}

function recordRows(records: RecordItem[], displayed: Map<string, string>) {
    const now = new Date();
    const yesterday = new Date(now);
    yesterday.setDate(now.getDate() - 1);
    let previousDate = '';
    return records.map(group => {
        const date = new Date(group.createdAt || NaN);
        const validDate = Number.isFinite(date.getTime());
        const day = validDate ? dateLabel(date, now, yesterday) : '日期未知';
        const dateHeading = day === previousDate ? '' : day;
        previousDate = day;
        const timeText = validDate ? [date.getHours(), date.getMinutes()].map(part => String(part).padStart(2, '0')).join(':') : '';
        const { typeText, names, statusText, progress, images } = groupSummary(group);
        const outputFileId = images[0]?.outputFileId || '';
        const tone = group.status === 'FAILED' ? 'failed' : ['UNKNOWN','PARTIAL','AWAITING_RESUME','CANCELLED'].includes(group.status) ? 'unknown'
            : group.status === 'SUCCEEDED' ? 'success' : 'active';
        return {
            id: group.groupId, dateHeading, timeText, titleText: names || typeText, progress, statusText, tone,
            typeText: group.participants.length > 1 ? group.participants.length + ' 人合影' : typeText,
            description: group.summary?.trim() || '', outputFileId, cover: displayed.get(outputFileId) || ''
        };
    });
}

Page({
    pager: new PagedList<RecordItem>(),
    disposed: false,
    coverRead: 0,
    loadedAccount: '',
    retryRefresh: true,
    onLoad() {
        this.pager = new PagedList<RecordItem>();
    },
    onUnload() { this.disposed = true; },
    data: {
        ...defaults, types, hasFilters: false,
        items: [] as ReturnType<typeof recordRows>, listLoaded: false,
        total: 0, hasMore: false, busy: false, error: ''
    },
    onShow() { void this.load(); },
    async onPullDownRefresh() {
        try {
            await this.load();
        } finally {
            wx.stopPullDownRefresh();
        }
    },
    onReachBottom() {
        if (!this.data.error && this.data.hasMore) void this.more();
    },
    async load(refresh = true) {
        if (this.data.busy || this.disposed) return;
        const { kind, currentOnly } = this.data;
        const personId = currentOnly ? currentPersonId() : undefined;
        if (this.pager.selectScope(JSON.stringify([personId, kind]))) {
            this.coverRead++;
            this.setData({ items: [], total: 0, hasMore: false, listLoaded: false });
        }
        await action(this, async () => {
            this.retryRefresh = refresh;
            const account = await owner();
            if (!account || this.disposed) return;
            if (currentOnly && !personId) throw new Error('请先选择人物');
            await this.pager.load(async (page, size) => {
                const result = await studioApi.list(page, size, {personId, kind: kind || undefined});
                return {...result, items: result.items.map(group => ({...group, id: group.groupId}))};
            }, refresh);
            if (!stillOwner(account) || this.disposed || (currentOnly && currentPersonId() !== personId)) return;
            const previous = this.data.items;
            const displayed = new Map(previous.filter(row => row.cover).map(row => [row.outputFileId, row.cover]));
            const items = recordRows(this.pager.items, displayed);
            this.loadedAccount = account;
            this.setData({ items, total: this.pager.total, hasMore: this.pager.hasMore, listLoaded: true });
            if (this.pager.page === 1) this.coverRead++;
            const priorIds = new Set(previous.map(row => row.id));
            const ids = items.filter(row => row.outputFileId && !row.cover && (this.pager.page === 1 || !priorIds.has(row.id)))
                .map(row => row.outputFileId);
            if (ids.length) void this.loadCovers(ids, account, this.coverRead);
        });
    },
    async loadCovers(ids: string[], account: string, read: number) {
        try {
            const { urls } = await coverUrls(ids, account, []);
            if (this.disposed || this.coverRead !== read || !stillOwner(account)) return;
            this.setData({ items: this.data.items.map(row => urls[row.outputFileId] ? { ...row, cover: urls[row.outputFileId] } : row) });
        } catch {
            // The text row stays available when its private image cannot be read.
        }
    },
    imageError(e: Event) {
        const row = this.data.items.find(item => item.id === id(e));
        const { cover: path, fileId } = e.currentTarget.dataset;
        if (!row?.cover || row.cover !== path || (fileId && fileId !== row.outputFileId) || !stillOwner(this.loadedAccount)) return;
        forgetFileImage(row.outputFileId, row.cover);
        this.setData({ items: this.data.items.map(item => item.outputFileId === row.outputFileId && item.cover === path ? { ...item, cover: '' } : item) });
    },
    more() {
        if (!this.data.busy && (this.data.hasMore || this.data.error)) return this.load(Boolean(this.data.error) && this.retryRefresh);
    },
    retry() { return this.more(); },
    changeFilters(filters: typeof defaults) {
        if (this.data.busy || (filters.kind === this.data.kind && filters.currentOnly === this.data.currentOnly)) return;
        this.setData({ ...filters, hasFilters: filters.currentOnly || !!filters.kind });
        return this.load();
    },
    filter(e: Event) {
        const type = types.find(option => option.id === id(e));
        if (type) return this.changeFilters({ kind: type.id, currentOnly: this.data.currentOnly });
    },
    togglePerson() {
        return this.changeFilters({ kind: this.data.kind, currentOnly: !this.data.currentOnly });
    },
    resetFilters() { return this.changeFilters(defaults); },
    startDesign() { wx.switchTab({ url: '/pages/design/index' }); },
    open(e: Event) {
        const row = this.data.items.find(item => item.id === id(e));
        if (row && stillOwner(this.loadedAccount)) wx.navigateTo({ url: '/pages/design-detail/index?id=' + encodeURIComponent(row.id) });
    }
});
