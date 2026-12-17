import { loadTab, personData, switching, cancelRead, resetIfChanged, type Change } from '../../components/person-selector/tab';
import { currentPersonScope, type Workspace } from '../../lib/current-person';
import { action, id, go, type Event } from '../../features/page';
import { api } from '../../lib/api';
import { PagedList } from '../../features/account-list';
import { dressMetaLabel } from '../../features/dresses';
import { loadCovers, forgetFileImage } from '../../lib/files';
import { getAccount } from '../../lib/auth';
import { assertAccount } from '../../lib/request';
import type { Dress, Category, Outfit } from '../../types/api';

const imageWarning = '部分图片加载失败，下拉刷新重试';
const pager = new PagedList<Dress>();
const outfitPager = new PagedList<Outfit>();
type CoverPart = { fileId: string; url: string };

function outfitCoverIds(outfit: Outfit): string[] {
    if (outfit.sourceOutputFileId) return [outfit.sourceOutputFileId];
    const firstPhotos = outfit.items.map(dress => dress.imageFileIds[0]).filter(Boolean);
    return [...new Set(firstPhotos)].slice(0, 2);
}

Page({
    switching,
    data: {
        ...personData(),
        section: 'clothes',
        outfits: [] as (Outfit & { coverParts: CoverPart[]; scenesText: string })[],
        items: [] as (Dress & { cover: string; coverLoading: boolean; metaLabel: string })[],
        categories: [] as Category[],
        categoryId: '',
        total: 0,
        listLoaded: false,
        hasMore: false,
        error: '',
        imageWarning: '',
        coverAccountId: '',
        busyAction: '',
        busy: false
    },
    coverRead: 0,
    categoriesLoaded: false,
    retryAppend: false,
    go,
    onShow() {
        void this.load();
    },
    async onPullDownRefresh() {
        this.categoriesLoaded = false;
        await this.load();
        wx.stopPullDownRefresh();
    },
    onReachBottom() {
        if (!this.data.error && this.data.hasMore) void this.more();
    },
    clearPerson() {
        this.coverRead++;
        pager.invalidate();
        outfitPager.invalidate();
        this.retryAppend = false;
        this.setData({
            categoryId: '', items: [], outfits: [], total: 0, listLoaded: false,
            hasMore: false, imageWarning: '', coverAccountId: ''
        });
    },
    changePerson(event: Change) {
        return this.load(false, event.detail);
    },
    onHide() { cancelRead(this); },
    onUnload() { this.coverRead++; cancelRead(this); },
    async load(fromSelection = false, verified?: Workspace) {
        this.retryAppend = false;
        if (fromSelection) this.coverRead++;
        const read = async (current: () => boolean) => {
            if (this.data.section === 'clothes' && !this.categoriesLoaded) {
                const categories = await api.categories();
                if (!current()) return;
                this.setData({ categories });
                this.categoriesLoaded = true;
            }
            await this.fetch(true, current);
        };
        const scope = this.data.personScope;
        if (fromSelection && scope === currentPersonScope()) {
            return action(this, () => read(() => scope === currentPersonScope()));
        }
        await loadTab(this, (_, __, current) => read(current), verified);
    },
    retry() {
        return this.retryAppend ? this.more() : this.load();
    },
    async more() {
        const current = this.data.section === 'outfits' ? outfitPager : pager;
        if (!current.hasMore) return;
        if (!current.page) return this.load();
        await action(this, async () => {
            this.retryAppend = true;
            const scope = this.data.personScope;
            if (scope === currentPersonScope()) await this.fetch(false, () => scope === currentPersonScope());
        }, 'more');
    },
    displayedCovers() {
        const covers = new Map<string, string>();
        if (this.data.coverAccountId === getAccount()?.id) {
            for (const item of this.data.items) if (item.cover) covers.set(item.images[0].fileId, item.cover);
            for (const outfit of this.data.outfits) {
                for (const part of outfit.coverParts) if (part.url) covers.set(part.fileId, part.url);
            }
        }
        return covers;
    },
    async fetch(refresh: boolean, current: () => boolean) {
        const account = getAccount()?.id;
        const scope = this.data.personScope;
        const outfits = this.data.section === 'outfits';
        if (outfits) {
            outfitPager.selectScope(scope);
            await outfitPager.load(api.outfits, refresh);
        } else {
            pager.selectScope(scope + '/' + this.data.categoryId);
            await pager.load((page, pageSize) => api.dresses(page, pageSize, this.data.categoryId), refresh);
        }
        if (!current()) return;
        assertAccount(account);
        const read = ++this.coverRead;
        const displayed = this.displayedCovers();
        const list = outfits ? outfitPager : pager;
        const state = {
            total: list.total, listLoaded: true, hasMore: list.hasMore, error: list.error,
            coverAccountId: account, imageWarning: ''
        };
        const pending: string[] = [];
        const coverFor = (fileId: string) => {
            const cover = displayed.get(fileId) || '';
            if (fileId && !cover) pending.push(fileId);
            return cover;
        };
        if (outfits) {
            this.setData({
                ...state,
                outfits: outfitPager.items.map(outfit => ({
                    ...outfit,
                    coverParts: outfitCoverIds(outfit).map(fileId => ({ fileId, url: coverFor(fileId) })),
                    scenesText: (outfit.scenes || []).join(' · ')
                }))
            });
        } else {
            const categories = new Map(this.data.categories.map(category => [category.id, category.name]));
            this.setData({
                ...state,
                items: pager.items.map(dress => {
                    const fileId = dress.images[0]?.fileId;
                    const cover = coverFor(fileId);
                    return {
                        ...dress, cover, coverLoading: !!fileId && !cover,
                        metaLabel: dressMetaLabel(dress.name, dress.color, categories.get(dress.categoryId))
                    };
                })
            });
        }
        const valid = () => {
            if (this.coverRead !== read) return false;
            if (scope === currentPersonScope()) return true;
            resetIfChanged(this);
            if (getAccount() && account !== getAccount()?.id) wx.reLaunch({ url: '/pages/home/index' });
            return false;
        };
        void loadCovers(pending, valid, (fileId, cover) => {
            const updates: Record<string, unknown> = {};
            if (!cover) updates.imageWarning = imageWarning;
            if (outfits) {
                this.data.outfits.forEach(({ coverParts }, index) => {
                    if (!coverParts.some(part => part.fileId === fileId)) return;
                    updates[`outfits[${index}].coverParts`] = cover
                        ? coverParts.map(part => part.fileId === fileId ? { fileId, url: cover } : part)
                        : coverParts.filter(part => part.fileId !== fileId);
                });
            } else {
                this.data.items.forEach((item, index) => {
                    if (item.images[0]?.fileId !== fileId) return;
                    updates[`items[${index}].cover`] = cover;
                    updates[`items[${index}].coverLoading`] = false;
                });
            }
            this.setData(updates);
        });
    },
    imageError(e: Event) {
        const { kind, cover, fileId } = e.currentTarget.dataset;
        if (!cover || !fileId || this.data.coverAccountId !== getAccount()?.id) return;
        const failedPart = (part: CoverPart) => part.fileId === fileId && part.url === cover;
        const failedDress = (item: Dress & { cover: string }) => item.images[0]?.fileId === fileId && item.cover === cover;
        const current = kind === 'outfits'
            ? this.data.outfits.some(item => item.id === id(e) && item.coverParts.some(failedPart))
            : this.data.items.some(item => item.id === id(e) && failedDress(item));
        if (!current) return;
        forgetFileImage(fileId, cover);
        this.setData({
            items: this.data.items.map(item => failedDress(item) ? { ...item, cover: '' } : item),
            outfits: this.data.outfits.map(item => ({
                ...item, coverParts: item.coverParts.filter(part => !failedPart(part))
            })),
            imageWarning
        });
    },
    async chooseCategory(e: Event) {
        const categoryId = id(e);
        if (this.data.busy || this.data.categoryId === categoryId) return;
        this.setData({ categoryId, items: [], total: 0, listLoaded: false, hasMore: false, imageWarning: '' });
        await this.load(true);
    },
    newDress() {
        wx.navigateTo({ url: '/pages/dress-edit/index' });
    },
    async outfits() {
        if (this.data.busy || this.data.section === 'outfits') return;
        this.setData({ section: 'outfits', outfits: [], total: 0, listLoaded: false, hasMore: false, imageWarning: '' });
        await this.load(true);
    },
    async clothes() {
        if (this.data.busy || this.data.section === 'clothes') return;
        this.setData({ section: 'clothes', items: [], total: 0, listLoaded: false, hasMore: false, imageWarning: '' });
        await this.load(true);
    }
});
