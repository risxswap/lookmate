import { currentPersonId, currentPersonPath } from '../../lib/current-person';
import { studioPreview } from '../../features/studio-preview';
import { studioApi, type StudioSubmission } from '../../features/studio-api';
import { api } from '../../lib/api';
import { ApiError, request } from '../../lib/request';
import { PagedList } from '../../lib/pagination';
import { fileUrl, fileImageUrl, forgetFileImage, saveImage } from '../../lib/files';
import { loadPickerPage, showPickerCovers, coverPatch, clearPickerCover, type PickerCover } from '../../features/picker-list';
import { uuid } from '../../lib/storage';
import { confirm, toast, errorMessage } from '../../lib/ui';
import { owner, stillOwner, personAction as action, samePerson, type Event, value, id, go } from '../../features/page';
import { outfitInput, outfitSubmission, assertAccount, saveOutfit, outfitIsDirty, sameMembers, sceneNames, type OutfitKind } from '../../features/outfits';
import { dressMetaLabel } from '../../features/dresses';
import type { Outfit, OutfitGroup, Dress } from '../../types/api';

type Item = { id: string; name: string; metaLabel: string; missing: boolean; cover: string };

function lists() {
    return { dresses: new PagedList<Dress>(), groups: new PagedList<OutfitGroup>() };
}

function outfitItems(outfit: Outfit, covers?: ReadonlyMap<string, string>): Item[] {
    return outfit.items.map(item => ({
        id: item.dressId, name: item.dressName, metaLabel: dressMetaLabel(item.dressName, item.color, item.categoryName),
        missing: item.missing, cover: covers?.get(item.imageFileIds[0]) || ''
    }));
}

function form(outfit: Outfit, items: Item[]) {
    return {
        name: outfit.name, note: outfit.note || '', pinned: outfit.pinned,
        scenes: (outfit.scenes || []).join('、'), groupIds: outfit.groups.map(group => group.id),
        dressIds: items.map(item => item.id), selectedItems: items,
        collageItems: items.slice(0, 4), hasMissing: items.some(item => item.missing)
    };
}

const closedPickers = { showGroups: false, showDresses: false };

Page({
    data: {
        busy: false, error: '', editing: false, outfitId: '', outfit: null as Outfit | null,
        name: '', note: '', pinned: false, scenes: '', dressIds: [] as string[], groupIds: [] as string[],
        selectedItems: [] as Item[], collageItems: [] as Item[], hasMissing: false,
        heroFileId: '', heroImage: '', imageError: '',
        dresses: [] as (Dress & PickerCover & { selected: boolean })[], dressMore: false, dressCoverError: false, dressPageError: '',
        groups: [] as (OutfitGroup & { selected: boolean })[], groupMore: false,
        ...closedPickers, pending: false, notFound: false
    },
    scope: '', lists: {} as ReturnType<typeof lists>, savedItems: [] as Item[], visible: false, disposed: false, visibilityVersion: 0, account: '',
    onLoad(query: Record<string, string>) {
        this.lists = lists();
        this.savedItems = [];
        this.setData({ outfitId: query.id || '', editing: !query.id });
    },
    onShow() {
        this.visible = true;
        void this.refresh();
    },
    onHide() {
        this.visibilityVersion++;
        this.visible = false;
    },
    onUnload() {
        this.disposed = true;
        this.visible = false;
    },
    onPullDownRefresh() {
        void this.refresh().finally(() => wx.stopPullDownRefresh());
    },
    go,
    async refresh() {
        await action(this, async () => {
            const account = await owner();
            if (!account || !samePerson(this)) return;
            this.account = account;
            if (!this.data.outfitId || (this.data.editing && this.data.outfit)) return;
            const pending = !!this.submission().read();
            this.setData({pending});
            if (pending) return this.findPending();
            if (samePerson(this) && this.visible) await this.readOutfit();
        });
    },
    async readOutfit() {
        const outfit = await api.outfit(this.data.outfitId);
        assertAccount(this.account);
        if (!samePerson(this)) return;
        const unchanged = !this.data.editing && JSON.stringify(this.data.outfit) === JSON.stringify(outfit);
        const missingCover = outfit.items.some((item, index) => item.imageFileIds.length && !this.savedItems[index]?.cover);
        if (!unchanged || missingCover) await this.fill(outfit);
    },
    async itemImageUrls(outfit: Outfit, variant: 'THUMBNAIL' | 'DISPLAY') {
        const fileIds = [...new Set(outfit.items.flatMap(item => item.imageFileIds.slice(0, 1)))];
        const urls = new Map<string, string>();
        const visibility = this.visibilityVersion;
        // Leave request capacity for other images in larger outfits.
        for (let offset = 0; offset < fileIds.length; offset += 4) {
            assertAccount(this.account);
            if (!samePerson(this) || (variant === 'DISPLAY' && visibility !== this.visibilityVersion)) break;
            await Promise.all(fileIds.slice(offset, offset + 4).map(async fileId => {
                const image = variant === 'THUMBNAIL' ? fileImageUrl(fileId) : fileUrl(fileId, variant);
                const url = await image.catch(() => '');
                urls.set(fileId, url);
            }));
        }
        return urls;
    },
    async fill(outfit: Outfit) {
        const covers = await this.itemImageUrls(outfit, 'THUMBNAIL');
        assertAccount(this.account);
        if (!samePerson(this)) return;
        const items = outfitItems(outfit, covers);
        this.savedItems = items;
        const heroFileId = outfit.revision === '0' ? outfit.sourceOutputFileId || '' : '';
        const changed = heroFileId !== this.data.heroFileId;
        this.setData({
            outfit, outfitId: outfit.id, ...form(outfit, items),
            ...(changed ? {heroFileId, heroImage: '', imageError: ''} : {})
        });
        if (changed && heroFileId) await this.loadHero(heroFileId);
    },
    itemCoverFailed(e: Event) {
        const cover = e.currentTarget.dataset.src;
        const itemId = id(e);
        const saved = this.savedItems.find(item => item.id === itemId);
        const fileId = this.data.outfit?.items.find(item => item.dressId === itemId)?.imageFileIds[0];
        if (!stillOwner(this.account) || !fileId || !saved || !cover || saved.cover !== cover) return;
        forgetFileImage(fileId, cover);
        const withoutCover = (item: Item) => item.id === itemId && item.cover === cover ? { ...item, cover: '' } : item;
        this.savedItems = this.savedItems.map(withoutCover);
        this.setData({
            selectedItems: this.data.selectedItems.map(withoutCover),
            collageItems: this.data.collageItems.map(withoutCover)
        });
    },
    startEdit() {
        if (this.data.busy || this.data.pending || !this.data.outfit) return;
        this.setData({ editing: true, error: '', ...closedPickers });
        wx.pageScrollTo?.({ scrollTop: 0, duration: 0 });
    },
    async cancelEdit() {
        const outfit = this.data.outfit;
        if (this.data.busy || !this.data.editing) return;
        if (outfit && outfitIsDirty(outfit, this.data) && !await confirm('放弃这次修改？')) return;
        if (!outfit) {
            if (samePerson(this)) wx.navigateBack();
            return;
        }
        this.setData({ ...form(outfit, this.savedItems), ...closedPickers, editing: false, error: '' });
        wx.pageScrollTo?.({ scrollTop: 0, duration: 0 });
        await this.refresh();
    },
    async reloadEditor() {
        if (this.data.busy || !this.data.outfitId || !await confirm('重新载入搭配并放弃未保存的修改？')) return;
        await action(this, async () => {
            await this.readOutfit();
            this.setData({ ...closedPickers });
        });
    },
    field(e: Event) { this.setData({ [String(e.currentTarget.dataset.field)]: value(e) }); },
    pin(e: Event) { this.setData({ pinned: !!e.detail.value }); },
    async chooseDresses() {
        if (this.data.busy) return;
        this.setData({ showDresses: !this.data.showDresses });
        if (this.data.showDresses) await this.loadDresses(true);
    },
    async loadDresses(refresh = false) {
        await action(this, () => loadPickerPage(this.lists.dresses, api.dresses, refresh,
            message => { if (!this.disposed) this.setData({ dressPageError: message }); },
            () => this.showDressCovers(refresh)), 'dresses');
    },
    async showDressCovers(retry: boolean) {
        await showPickerCovers(this.lists.dresses.items, dress => dress.images[0]?.fileId || '',
            this.data.dresses, retry, (rows, failed) => {
                if (!this.disposed) this.setData({
                    dresses: rows.map(row => ({ ...row, selected: this.data.dressIds.includes(row.id) })),
                    dressCoverError: failed, dressMore: this.lists.dresses.hasMore
                });
            }, () => stillOwner(this.account) && samePerson(this), (fileId, cover) => {
                this.setData({ ...coverPatch('dresses', this.data.dresses, fileId, cover), ...(!cover && { dressCoverError: true }) });
            });
    },
    retryDressCovers() { return action(this, () => this.showDressCovers(true)); },
    dressCoverFailed(e: Event) {
        if (!stillOwner(this.account)) return;
        const rows = clearPickerCover(this.data.dresses, id(e), String(e.currentTarget.dataset.cover));
        if (rows) this.setData({ dresses: rows, dressCoverError: true });
    },
    moreDresses() { return this.loadDresses(); },
    toggleDress(e: Event) {
        if (this.data.busy) return;
        const key = id(e);
        let items = this.data.selectedItems.filter(item => item.id !== key);
        if (items.length === this.data.selectedItems.length) {
            if (items.length >= 32) { toast('一套搭配最多 32 件单品'); return; }
            const dress = this.data.dresses.find(item => item.id === key);
            if (!dress) return;
            items = [...items, { id: key, name: dress.name, metaLabel: dress.color || '', missing: false, cover: dress.cover }];
        }
        const ids = items.map(item => item.id);
        this.setData({ dressIds: ids, selectedItems: items, dresses: this.data.dresses.map(dress => ({ ...dress, selected: ids.includes(dress.id) })) });
    },
    async chooseGroups() {
        if (this.data.busy) return;
        this.setData({ showGroups: !this.data.showGroups });
        if (this.data.showGroups) await this.loadGroups(true);
    },
    async loadGroups(refresh = false) {
        await action(this, async () => {
            const groups = this.lists.groups;
            await groups.load(api.outfitGroups, refresh);
            this.setData({ groups: groups.items.map(group => ({ ...group, selected: this.data.groupIds.includes(group.id) })), groupMore: groups.hasMore });
        }, 'groups');
    },
    moreGroups() { return this.loadGroups(); },
    toggleGroup(e: Event) {
        if (this.data.busy) return;
        const key = id(e);
        const ids = this.data.groupIds.includes(key) ? this.data.groupIds.filter(v => v !== key) : [...this.data.groupIds, key];
        if (ids.length > 20) { toast('最多选择 20 个分组'); return; }
        this.setData({ groupIds: ids, groups: this.data.groups.map(group => ({ ...group, selected: ids.includes(group.id) })) });
    },
    async save() {
        await action(this, async () => {
            assertAccount(this.account);
            const name = this.data.name.trim();
            if (!name || !this.data.dressIds.length) throw new Error('请填写名称并选择至少一件衣物');
            const scenes = sceneNames(this.data.scenes);
            if (scenes.length > 20 || scenes.some(scene => Array.from(scene).length > 20)) throw new Error('最多 20 个场景，每个不超过 20 字');
            let saved = await saveOutfit(this.data, this.data.outfit);
            assertAccount(this.account);
            if (!samePerson(this)) return;
            // The base write may succeed even when the subsequent scene write fails.
            await this.fill(saved);
            if (!samePerson(this)) return;
            this.setData({ scenes: scenes.join('、') });
            if (!sameMembers(scenes, saved.scenes || [])) {
                saved = await request<Outfit>(currentPersonPath(`/outfits/${saved.id}/scenes`), { method: 'PUT', body: { version: saved.version, scenes } });
                assertAccount(this.account);
                this.setData({ outfit: saved, scenes: (saved.scenes || []).join('、') });
            }
            if (!samePerson(this)) return;
            this.setData({ ...closedPickers, editing: false });
            wx.pageScrollTo?.({ scrollTop: 0, duration: 0 });
            toast('搭配已保存');
        }, 'save');
    },
    async remove() {
        const outfit = this.data.outfit;
        if (!outfit || this.data.busy || !await confirm('删除这套常用搭配？')) return;
        await action(this, async () => {
            assertAccount(this.account);
            await request(currentPersonPath(`/outfits/${outfit.id}?version=${outfit.version}`), { method: 'DELETE' });
            if (samePerson(this)) wx.navigateBack();
        });
    },
    submission() { return outfitSubmission(this.scope, this.data.outfitId); },
    async generate(e: Event) {
        if (this.data.pending) return;
        const kind = e.currentTarget.dataset.kind as OutfitKind;
        const image = kind === 'OUTFIT_TRY_ON';
        if (!image && kind !== 'OUTFIT_EVALUATION') return;
        const visibility = this.visibilityVersion;
        const current = () => this.visible && samePerson(this) && visibility === this.visibilityVersion;
        await action(this, async () => {
            assertAccount(this.account);
            const outfit = this.data.outfit;
            if (!outfit) throw new Error('请先保存搭配');
            if (outfitIsDirty(outfit, this.data)) throw new Error('搭配有未保存的修改，请先保存再提交');
            if (!current() || this.data.editing) return;
            if (image && this.data.hasMissing) throw new Error('请先替换已删除的衣物');
            const profile = await api.profile();
            if (!current() || currentPersonId() !== profile.id) return;
            const input = outfitInput(kind, outfit, profile);
            const preview = await studioPreview(input);
            if (!current()) return;
            const person = preview.participants[0];
            if (person.personId !== profile.id) throw new Error('预览人物已变化，请刷新');
            const description = [
                person.name + ' · ' + outfit.name + '（' + person.items.length + ' 件）',
                image ? '自动选择 ' + person.photos.length + ' 张人物照片，生成 1 张全身图。' : '只生成文字评价，无需人物照片。',
                ...preview.warnings
            ].join('\n');
            if (!await confirm(description, image ? '确认生成上身图' : '确认评价搭配') || !current()) return;
            const key = await uuid();
            if (!current()) return;
            if (!(Date.parse(preview.expiresAt) > Date.now())) throw new Error('预览已过期，请重新预览');
            this.submission().begin(key);
            this.setData({pending: true, notFound: false});
            let result: StudioSubmission;
            try {
                result = await studioApi.submit(key, input, preview.previewToken);
            } catch (error) {
                if (!current()) return;
                if (error instanceof ApiError && (error.detail.code === 'TASK_CAPACITY_EXCEEDED'
                        || ([400,403,404,409,422,429].includes(error.status)
                            && !['INVALID_RESPONSE', 'IDEMPOTENCY_CONFLICT'].includes(error.detail.code)))) {
                    this.clearPending(key);
                    throw error;
                }
                return this.findPending();
            }
            if (current()) this.openResult(key, result);
        }, kind);
    },
    clearPending(key: string) {
        if (!this.submission().finish(key)) return false;
        this.setData({pending: false, notFound: false});
        return true;
    },
    openResult(key: string, result: StudioSubmission) {
        if (!result?.groupId) throw new Error('没有收到设计编号，请重新查询。');
        if (!this.clearPending(key)) return;
        wx.navigateTo({url: '/pages/design-detail/index?id=' + encodeURIComponent(result.groupId),
            fail: () => toast('已提交，请到设计记录查看')});
    },
    async findPending() {
        const key = this.submission().read();
        if (!key) return;
        const visibility = this.visibilityVersion;
        this.setData({notFound: false});
        try {
            const group = await studioApi.byRequest(key);
            if (samePerson(this) && this.visible && visibility === this.visibilityVersion) this.openResult(key, group);
        } catch (error) {
            if (!samePerson(this) || !this.visible || visibility !== this.visibilityVersion || this.submission().read() !== key) return;
            if (error instanceof ApiError && error.status === 404 && error.detail.code === 'DESIGN_NOT_FOUND') {
                this.setData({notFound: true});
                throw new Error('暂未找到这次提交，可以稍后再查询。');
            }
            throw error;
        }
    },
    recover() { return action(this, () => this.findPending()); },
    discardPending() {
        return action(this, async () => {
            const key = this.submission().read();
            if (!key || !this.data.notFound || !await confirm('原请求仍可能被受理，再次提交可能重复生成。可到设计记录核对结果。', '停止查询？')) return;
            if (samePerson(this) && this.clearPending(key)) await this.readOutfit();
        });
    },
    async loadHero(fileId: string) {
        try {
            const image = await fileUrl(fileId);
            if (samePerson(this) && this.data.heroFileId === fileId) this.setData({ heroImage: image, imageError: '' });
        } catch (error) {
            if (samePerson(this) && this.data.heroFileId === fileId) this.setData({ heroImage: '', imageError: errorMessage(error) });
        }
    },
    heroFailed(e: Event) {
        if (e.currentTarget.dataset.fileId === this.data.heroFileId && e.currentTarget.dataset.src === this.data.heroImage) {
            this.setData({ heroImage: '', imageError: '上身效果图加载失败' });
        }
    },
    async retryHero() {
        await action(this, async () => {
            this.setData({ imageError: '' });
            if (this.data.heroFileId) await this.loadHero(this.data.heroFileId);
        });
    },
    previewSource() {
        return action(this, async () => {
            const fileId = this.data.outfit?.sourceOutputFileId;
            if (!fileId) return;
            const url = await fileUrl(fileId);
            if (samePerson(this) && this.visible) wx.previewImage({urls: [url]});
        });
    },
    async previewItem(e: Event) {
        const outfit = this.data.outfit;
        const selected = outfit?.items.find(item => item.dressId === id(e));
        const fileId = selected?.imageFileIds[0];
        if (!outfit || !fileId || this.data.editing || !this.visible) return;
        const visibility = this.visibilityVersion;
        await action(this, async () => {
            const images = await this.itemImageUrls(outfit, 'DISPLAY');
            assertAccount(this.account);
            if (!samePerson(this) || visibility !== this.visibilityVersion || this.data.outfit?.revision !== outfit.revision) return;
            const current = images.get(fileId);
            if (!current) { toast('单品大图加载失败，请重试'); return; }
            const urls = outfit.items.map(item => images.get(item.imageFileIds[0])).filter((url): url is string => !!url);
            wx.previewImage({ current, urls, fail: () => toast('单品大图打开失败，请重试') });
        });
    },
    previewHero() { if (this.data.heroImage) wx.previewImage({ urls: [this.data.heroImage] }); },
    async saveImage() {
        const url = this.data.heroImage;
        if (url) await action(this, () => saveImage(url), 'saveImage');
    }
});
