import { FeaturedFeed, featuredSize, recordUse } from '../../features/recommendation';
import { createMenu } from '../../features/create-menu';
import { categoryLabel, occasionLabels, styleLabels, textureLabels, bangsLabels, type CatalogFilterChange } from '../../features/catalog-filter';
import { poseCategories, poseDetails } from '../../features/pose';
import { scenePhotoCredit } from '../../features/scene-credits';
import { loadTab, personData, resetIfChanged, cancelRead, type Change } from '../../components/person-selector/tab';
import { currentPersonId, currentPersonScope, type Workspace } from '../../lib/current-person';
import { request } from '../../lib/request';
import { action, owner, id, type Event } from '../../features/page';
import { studioPath } from '../../features/studio';
import { errorMessage, toast } from '../../lib/ui';
import { api } from '../../lib/api';
import { getAccount } from '../../lib/auth';
import { PagedList } from '../../features/account-list';
import { CatalogCovers, catalogPatch } from '../../components/studio-materials/covers';
import { displayUrl, forgetReferenceImage } from '../../lib/files';
import { dictionaries, type Hairstyle, type OutfitInspiration, type DesignType, type Profile } from '../../types/api';

import { catalogCategories, catalogDetail, catalogPage, catalogStudioPath, isTextScene, setCatalogFavorite, takeCatalogEntry,
    type CatalogItem, type CatalogKind } from '../../features/catalog';

type NewKind = Exclude<CatalogKind, 'HAIR' | 'OUTFIT'>;
type Mode = DesignType | NewKind;
type Reference = Hairstyle | OutfitInspiration | ReturnType<typeof galleryItem>;
function galleryItem(item: CatalogItem) {
    return {...item, id:item.key, textScene:isTextScene(item), ...poseDetails(item)};
}
const titles = {HAIRSTYLE: '发型参考', OUTFIT: '穿搭灵感', OVERALL: '自由设计', TEMPLATE: '写真模板', SCENE: '场景', POSE: '动作'};
const presetLabels = {scene:'场景', pose:'动作', clothing:'穿搭', hair:'发型', composition:'构图', light:'光线'};
const newKind = (mode: Mode): mode is NewKind => mode === 'TEMPLATE' || mode === 'SCENE' || mode === 'POSE';
function catalogMeta(item: CatalogItem, detail = false) {
    const count = item.participants?.length === 4 ? '1–4 人' : item.participants?.length ? item.participants.join(' / ') + ' 人' : '';
    if (item.kind === 'POSE') return joinAttributeLabels([poseCategories(item.participants?.[0])[item.category] || item.category, count]);
    const roles = detail ? item.roles?.map(role => role.label).join('、') : '';
    return joinAttributeLabels([categoryLabel(item.kind, item.category), count, roles]);
}
function presetRows(item: Reference) {
    if (!('key' in item) || item.textScene) return [];
    if (item.kind === 'POSE') {
        return [
            ...(!item.textPose && item.presets.pose ? [{label:'动作',value:item.presets.pose}] : []),
            ...(item.presets.requires ? [{label:'场地与道具',value:item.presets.requires}] : []),
            ...(item.poseStylesLabel ? [{label:'适合风格',value:item.poseStylesLabel}] : [])
        ];
    }
    return Object.entries(presetLabels).flatMap(([key, label]) => {
        const text = item.presets?.[key];
        const value = key === 'composition' ? (text === 'PORTRAIT' ? '人像' : '全身') : text;
        return text ? [{label, value}] : [];
    });
}
type DetailImage = { id: string; label: string; url: string };
type ExampleGender = NonNullable<Profile['gender']>;
const overallExamples = {
    FEMALE: { label: '女款', src: '/assets/overall-design-example.jpg' },
    MALE: { label: '男款', src: '/assets/overall-design-example-male.jpg' }
};
class GalleryState {
    feed = new FeaturedFeed();
    pager = new PagedList<Reference>();
    covers = new CatalogCovers();
    detailRead = 0;
    examplePreviewRead = 0;
    listRead = 0;
    retryMore = false;
    reading = false;
}
const views = new WeakMap<object, GalleryState>();
function state(view: object) {
    if (!views.has(view)) views.set(view, new GalleryState());
    return views.get(view)!;
}
const hairAngles = { FRONT: { label: '正面', order: 0 }, SIDE: { label: '侧面', order: 1 }, BACK: { label: '背面', order: 2 } };
function joinAttributeLabels(labels: (string | undefined)[]) {
    return [...new Set(labels.filter(label => typeof label === 'string' && label.length > 0))].join(' · ');
}

function referenceMeta(item: Reference) {
    if ('key' in item && item.kind !== 'HAIR' && item.kind !== 'OUTFIT') return catalogMeta(item);
    if (!('images' in item) && !('primaryOccasion' in item)) return '';
    const labels = 'images' in item
        ? [dictionaries.hairLengths[item.length], textureLabels[item.texture]]
        : [occasionLabels[item.primaryOccasion], item.styles?.map(style => styleLabels[style]).find(Boolean)];
    return joinAttributeLabels(labels);
}

function detailAttributes(item: Reference) {
    if ('key' in item) return catalogMeta(item, true);
    if ('images' in item) {
        const bangs = item.bangs === 'LIGHT' ? '轻薄刘海' : bangsLabels[item.bangs];
        return joinAttributeLabels([dictionaries.hairLengths[item.length], bangs, textureLabels[item.texture]]);
    }
    const occasions = [item.primaryOccasion, ...(item.occasions ?? [])];
    return joinAttributeLabels([
        ...occasions.map(code => occasionLabels[code]),
        ...(item.styles ?? []).map(code => styleLabels[code])
    ]);
}

function referenceCover(item: Reference) {
    return 'images' in item ? item.images[0]?.url || '' : item.image?.url || '';
}

function detailSources(item: Reference): DetailImage[] {
    if (!('images' in item)) {
        return item.image?.url ? [{ id: 'key' in item ? item.key : item.image.id, label: 'key' in item ? item.name : '穿搭参考', url: item.image.url }] : [];
    }
    return item.images.filter(image => image.url)
        .sort((a, b) => (hairAngles[a.angle]?.order ?? 3) - (hairAngles[b.angle]?.order ?? 3))
        .map(image => ({ id: image.id, label: hairAngles[image.angle]?.label || '参考图', url: image.url }));
}

const coverWarning = '部分参考图片加载失败，可以重试。';

export function galleryData(favoritesOnly = false) {
    const mode: Mode = favoritesOnly ? 'TEMPLATE' : 'HAIRSTYLE';
    return {
        titles, favoritesOnly, createOpen: false,
        pickerPerson:'', fourPersonTemplate:false,
        pickerCount: 0, sceneKey: '', sceneName: '',
        modes: [{id:'TEMPLATE',label:'写真'}, {id:'HAIRSTYLE',label:'发型'}, {id:'OUTFIT',label:'穿搭'},
            {id:'SCENE',label:'场景'}, {id:'POSE',label:'动作'}],
        presets: [] as ReturnType<typeof presetRows>,
        ...personData(),
        mode: mode as Mode,
        items: [] as (Reference & { cover: string; coverLoading: boolean; metaLabel: string })[],
        total: 0,
        hasMore: false,
        busy: false,
        loadingMore: false,
        error: '',
        imageWarning: '',
        detailImageWarning: '',
        scope: favoritesOnly ? 'favorites' : 'featured',
        filters: {} as Record<string,string>,
        hasFilters: false,
        categories: [] as string[],
        detail: null as Reference | null,
        photoCredit: null as ReturnType<typeof scenePhotoCredit>,
        detailImages: [] as DetailImage[],
        detailImageIndex: 0,
        detailImagesLoading: false,
        detailAttributes: '',
        overallExamples: [] as ExampleGender[],
        overallExampleGender: 'FEMALE' as ExampleGender,
        overallExampleImages: overallExamples
    };
}

function methods<M>(values: M & ThisType<M & {data: ReturnType<typeof galleryData>; setData(patch: Record<string, unknown>): void}>) {
    return values;
}
export const galleryMethods = methods({
    ...createMenu,
    openCreate() {
        if (!this.data.favoritesOnly && this.canFilter()) createMenu.openCreate.call(this);
    },
    chooseGalleryEntry(event: Event) {
        if (!this.canFilter() || this.data.favoritesOnly) return;
        const entry = id(event);
        if (entry === 'OVERALL') return this.mode(event);
        if (entry === this.data.mode && (entry === 'HAIRSTYLE' || entry === 'OUTFIT')) this.create(event);
    },
    clearPerson() {
        this.closeCreate();
        this.close();
        state(this).examplePreviewRead++;
        state(this).pager.invalidate();
        state(this).covers.clear();
        this.setData({ scope:this.data.favoritesOnly?'favorites':'featured', filters:{}, hasFilters:false, fourPersonTemplate:false,
            items: [], total: 0, hasMore: false, imageWarning: '', overallExamples: [], overallExampleGender: 'FEMALE' });
    },
    changePerson(event: Change) {
        return this.refreshPerson(event.detail);
    },
    async refreshPerson(verified?: Workspace) {
        const view = state(this);
        const read = ++view.listRead;
        view.retryMore = false;
        if (this.data.loadingMore) this.setData({loadingMore:false});
        view.reading = true;
        await loadTab(this, (_, __, current) => this.fetch(true, current), verified);
        if (read !== view.listRead) return;
        view.reading = false;
        if (this.data.error) this.resumeCovers();
        if (this.data.error && this.data.mode === 'OVERALL' && getAccount()) this.showOverallExamples(null);
    },
    async onShow() {
        resetIfChanged(this);
        const entry = this.data.favoritesOnly ? undefined : takeCatalogEntry();
        const mode = entry?.kind === 'HAIR' ? 'HAIRSTYLE' : entry?.kind;
        if (mode) {
            this.selectMode(mode);
            this.setData({
                scope: entry?.key ? 'featured' : 'all',
                filters: entry?.channel ? {channel:entry.channel} : {},
                hasFilters: !!entry?.channel
            });
        }
        await this.refreshPerson();
        if (entry?.key && entry.scope === currentPersonScope() && !this.data.error &&
            this.data.mode === mode) {
            await this.openDetail(entry.key);
        }
    },
    onHide() {
        this.closeCreate();
        state(this).listRead++;
        state(this).reading = false;
        state(this).pager.invalidate();
        state(this).covers.clear();
        cancelRead(this);
        state(this).examplePreviewRead++;
    },
    onUnload() {
        this.closeCreate();
        state(this).listRead++;
        state(this).reading = false;
        state(this).pager.invalidate();
        state(this).covers.clear();
        cancelRead(this);
        state(this).detailRead++;
        state(this).examplePreviewRead++;
    },
    async onPullDownRefresh() {
        await this.refreshPerson();
        wx.stopPullDownRefresh();
    },
    onReachBottom() {
        if (!this.data.createOpen && !this.data.detail && !this.data.error && this.data.hasMore) void this.more();
    },
    selectMode(mode: Mode) {
        this.closeCreate();
        this.close();
        this.setData({
            mode, fourPersonTemplate:false, items: [], total: 0, hasMore: false, imageWarning: '', error: '',
            categories: [], filters: {}, hasFilters: false
        });
    },
    canFilter() {
        return !this.data.detail && !this.data.switching && (!this.data.busy || state(this).reading);
    },
    async mode(e: Event) {
        const mode = id(e) as Mode;
        if (mode === this.data.mode || !(mode in titles) || !this.canFilter()) return;
        this.selectMode(mode);
        await this.load();
    },
    changeFilters(event: WechatMiniprogram.CustomEvent<CatalogFilterChange>) {
        const { scope, filters } = event.detail;
        if (!this.canFilter() || scope === 'recent' || (this.data.favoritesOnly && scope !== 'favorites')) return;
        const hasFilters = Object.keys(filters).length > 0;
        this.setData({ scope, filters, hasFilters });
        return this.load();
    },
    freeDesign(){
        const personId=currentPersonId();
        if(!personId || currentPersonScope()!==this.data.personScope || !this.canFilter())return;
        wx.navigateTo({url:studioPath('OVERALL',personId)+'&group=1'});
    },
    async load() {
        if (!this.data.person && !this.data.pickerCount && this.data.busy) return this.refreshPerson();
        await this.readList(true);
    },
    async more() {
        if (!this.data.busy && this.data.mode !== 'OVERALL') await this.readList(false);
    },
    async retryList() {
        if (state(this).retryMore) await this.more();
        else if (this.data.person || this.data.pickerCount) await this.load();
        else await this.refreshPerson();
    },
    async readList(refresh: boolean) {
        cancelRead(this);
        const view = state(this);
        const read = ++view.listRead;
        view.reading = true;
        view.retryMore = false;
        const scope = currentPersonScope();
        const current = () => view.listRead === read && scope === currentPersonScope();
        this.setData({busy:true, loadingMore:!refresh && !!view.pager.page, error:''});
        try {
            if (!this.data.person && refresh && !(await owner())) return;
            if (current()) await this.fetch(refresh || !view.pager.page, current);
        } catch (error) {
            if (!current()) return;
            view.retryMore = !refresh;
            this.resumeCovers();
            if (this.data.mode === 'OVERALL' && getAccount()) this.showOverallExamples(null);
            this.setData({error:errorMessage(error)});
        } finally {
            if (current()) {
                view.reading = false;
                this.setData({busy:false,loadingMore:false});
            }
        }
    },
    async fetch(refresh: boolean, current: () => boolean) {
        const view=state(this);
        const { mode, scope, favoritesOnly, hasFilters, pickerCount, sceneKey } = this.data;
        if (mode === 'OVERALL') {
            const gender = (await api.profile()).gender;
            if (current()) this.showOverallExamples(gender);
            return;
        }
        const filters = { ...this.data.filters };
        if (pickerCount) filters.participants = String(pickerCount);
        if (mode === 'POSE' && sceneKey && (scope !== 'all' || hasFilters)) filters.sceneKey = sceneKey;
        // Only user-selected conditions lift the featured limit. A studio's cast is fixed context.
        if (hasFilters) filters.range = scope === 'favorites' ? 'favorites' : 'all';
        const size = scope === 'featured' ? featuredSize : 20;
        if(view.pager.pageSize!==size){
            view.pager.invalidate();
            view.pager=new PagedList<Reference>(size);
        }
        const pager=view.pager;
        this.setData({fourPersonTemplate:mode==='TEMPLATE' && filters.participants==='4'});
        if (pager.selectScope(JSON.stringify([currentPersonScope(), mode, scope, filters]))) {
            view.feed=new FeaturedFeed();
            state(this).covers.clear();
            this.setData({ items: [], total: 0, hasMore: false, imageWarning: '' });
        }
        if ((mode === 'SCENE' || mode === 'TEMPLATE') && !this.data.categories.length) {
            const categories = await catalogCategories(mode);
            if (!current()) return;
            this.setData({categories});
        }
        const previous = pager.items;
        const kind = mode === 'HAIRSTYLE' ? 'HAIR' : mode;
        if (scope === 'featured' || hasFilters) {
            try {
                await view.feed.load(pager,refresh,current,kind,currentPersonId(),filters,galleryItem);
            } catch(e) {
                if(current() && !pager.page)this.setData({items:[],total:0,hasMore:false});
                throw e;
            }
        } else if (newKind(mode) || favoritesOnly) {
            await pager.load(async (page, pageSize) => {
                const result = await catalogPage(kind, page, pageSize, filters, scope === 'favorites');
                return {...result, items: result.items.map(galleryItem)};
            }, refresh);
        } else {
            const list = mode === 'HAIRSTYLE' ? api.hairstyles : api.inspirations;
            await pager.load((page, pageSize) => list(page, pageSize, { scope, ...filters }), refresh);
        }
        if (!current()) return;
        const covers = new Map(this.data.items.filter(item => item.cover).map(item => [referenceCover(item), item.cover]));
        const missing: Reference[] = [];
        const patch = catalogPatch(pager.items, pager.page === 1 ? [] : previous, reference => {
            const {thumbnail, ...item} = reference;
            const source = referenceCover(item);
            const cover = covers.get(source) || '';
            const coverLoading = !!source && !cover;
            if (coverLoading) missing.push(reference);
            return {...item, cover, coverLoading, metaLabel:referenceMeta(item)};
        });
        this.setData({
            ...patch, total:pager.total, hasMore:pager.hasMore, error:pager.error,
            ...(pager.page === 1 ? {imageWarning:''} : {})
        });
        for (const item of missing) void this.loadCover(item);
    },
    resumeCovers() {
        // onHide cancels the callbacks. A failed refresh keeps those rows visible.
        if (this.data.personScope !== currentPersonScope()) return;
        state(this).pager.items.forEach((item,index) => {
            if (this.data.items[index]?.coverLoading) void this.loadCover(item);
        });
    },
    loadCover(item: Reference) {
        const source = referenceCover(item);
        return state(this).covers.load(item.id, source, item.thumbnail, cover => {
            const index = this.data.items.findIndex(row => row.id === item.id && referenceCover(row) === source);
            if (index < 0) return;
            this.setData({
                [`items[${index}].cover`]:cover, [`items[${index}].coverLoading`]:false,
                ...(!cover ? {imageWarning:coverWarning} : {})
            });
        });
    },
    async retryImages() {
        if (this.data.detail) return this.loadDetailImages(this.data.detail);
        if (this.data.personScope && this.data.personScope !== currentPersonScope()) return;
        const patch: Record<string,unknown> = {imageWarning:''};
        const failed = state(this).pager.items.filter((item, index) => {
            const row = this.data.items[index];
            if (!row || row.cover || row.coverLoading || !referenceCover(item)) return false;
            patch[`items[${index}].coverLoading`] = true;
            return true;
        });
        this.setData(patch);
        await Promise.all(failed.map(item => this.loadCover(item)));
    },
    imageError(e: Event) {
        if (e.currentTarget.dataset.mode !== this.data.mode) return;
        const index = this.data.items.findIndex(item => item.id === id(e) && item.cover === e.currentTarget.dataset.cover);
        const failed = this.data.items[index];
        if (!failed?.cover) return;
        forgetReferenceImage(referenceCover(failed), failed.cover);
        this.setData({[`items[${index}].cover`]:'', imageWarning:coverWarning});
    },
    async detail(e: Event) {
        await this.openDetail(id(e));
    },
    async openDetail(key: string) {
        this.closeCreate();
        let imagesReady: Promise<void> | undefined;
        await action(this, async () => {
            const read = ++state(this).detailRead;
            const {mode} = this.data;
            const scope = currentPersonScope();
            const item: Reference = newKind(mode)
                ? galleryItem(await catalogDetail(mode, key))
                : await request<Hairstyle | OutfitInspiration>(`/${mode === 'HAIRSTYLE' ? 'hairstyles' : 'outfit-inspirations'}/${encodeURIComponent(key)}`);
            if (state(this).detailRead !== read || scope !== currentPersonScope()) return;
            this.setData({
                detail: item, detailImages: [], detailImageIndex: 0, detailImageWarning: '',
                photoCredit: 'key' in item ? scenePhotoCredit(item) : null,
                detailImagesLoading: false, detailAttributes: detailAttributes(item), presets:presetRows(item)
            });
            imagesReady = this.loadDetailImages(item);
        });
        await imagesReady;
    },
    async loadDetailImages(item: Reference) {
        if (this.data.detailImagesLoading || this.data.detail?.id !== item.id) return;
        const read = state(this).detailRead;
        const account = getAccount()?.id;
        const sources = detailSources(item);
        const loadedIds = new Set(this.data.detailImages.map(image => image.id));
        const missing = sources.filter(image => !loadedIds.has(image.id));
        if (!missing.length) return;
        this.setData({ detailImagesLoading: true });
        const results = await Promise.allSettled(missing.map(async image => ({ ...image, url: await displayUrl(image.url, 'DISPLAY') })));
        if (read !== state(this).detailRead || getAccount()?.id !== account) return;
        const ready = new Map(this.data.detailImages.map(image => [image.id, image]));
        for (const result of results) {
            if (result.status === 'fulfilled' && result.value.url) ready.set(result.value.id, result.value);
        }
        const images = sources.flatMap(image => ready.get(image.id) ?? []);
        this.showDetailImages(images, images.length < sources.length);
        this.setData({ detailImagesLoading: false });
    },
    showDetailImages(images: DetailImage[], failed: boolean) {
        const selectedId = this.data.detailImages[this.data.detailImageIndex]?.id;
        this.setData({
            detailImages: images,
            detailImageIndex: Math.max(0, images.findIndex(image => image.id === selectedId)),
            detailImageWarning: failed ? '参考图片加载失败，可以重试。' : ''
        });
    },
    selectDetailImage(e: Event) {
        const index = this.data.detailImages.findIndex(image => image.id === id(e));
        if (index >= 0 && index !== this.data.detailImageIndex) this.setData({ detailImageIndex: index });
    },
    detailImageError(e: Event) {
        const item = this.data.detail;
        if (!item) return;
        const { url } = e.currentTarget.dataset;
        const failed = this.data.detailImages.find(image => image.id === id(e) && image.url === url);
        const source = failed && detailSources(item).find(image => image.id === failed.id);
        if (!source) return;
        forgetReferenceImage(source.url, url, 'DISPLAY');
        this.showDetailImages(this.data.detailImages.filter(image => image.id !== source.id), true);
    },
    copyPhotoLink(e: Event) {
        const credit = this.data.photoCredit;
        const link = id(e);
        if (!credit || (link !== 'source' && link !== 'license')) return;
        wx.setClipboardData({
            data: link === 'source' ? credit.url : credit.licenseUrl,
            fail: () => toast('链接复制失败，请重试')
        });
    },
    close() {
        state(this).detailRead++;
        this.setData({ detail: null, photoCredit: null, presets:[], detailImages: [], detailImageIndex: 0, detailImagesLoading: false, detailImageWarning: '', detailAttributes: '' });
    },
    async favorite() {
        const item = this.data.detail;
        if (!item || (!item.favorited && item.availability !== 'AVAILABLE')) return;
        const {pager} = state(this);
        const read = state(this).detailRead;
        await action(this, async () => {
            const list = state(this).listRead;
            const scope = currentPersonScope();
            const current = () => list === state(this).listRead && scope === currentPersonScope();
            if ('key' in item) await setCatalogFavorite(item.kind, item.key, !item.favorited);
            else await request(`/${this.data.mode === 'HAIRSTYLE' ? 'hairstyles' : 'outfit-inspirations'}/${encodeURIComponent(item.id)}/favorite`, {
                method: item.favorited ? 'DELETE' : 'PUT'
            });
            if (!current()) return;
            const favorited = !item.favorited;
            pager.items = pager.items.map(reference => reference.id === item.id ? { ...reference, favorited } : reference);
            this.setData({
                ...(read === state(this).detailRead && this.data.detail?.id === item.id ? { detail: { ...item, favorited } } : {}),
                items: this.data.items.map(reference => reference.id === item.id ? { ...reference, favorited } : reference)
            });
            if (this.data.scope === 'favorites') {
                if (!favorited) {
                    pager.items = pager.items.filter(reference => reference.id !== item.id);
                    pager.total = Math.max(0, pager.total - 1);
                    pager.page = 0;
                    this.setData({
                        items: this.data.items.filter(reference => reference.id !== item.id),
                        total: pager.total,
                        hasMore: pager.hasMore
                    });
                }
                await this.fetch(true, current);
            }
        });
    },
    showOverallExamples(gender: Profile['gender']) {
        const matched = gender === 'FEMALE' || gender === 'MALE';
        this.setData({
            overallExamples: matched ? [gender] : ['FEMALE', 'MALE'],
            overallExampleGender: matched ? gender : this.data.overallExampleGender
        });
    },
    selectOverallExample(e: Event) {
        const gender = id(e) as ExampleGender;
        if (this.data.overallExamples.includes(gender)) this.setData({ overallExampleGender: gender });
    },
    previewOverallExample() {
        const gender = this.data.overallExampleGender;
        if (this.data.mode !== 'OVERALL' || !this.data.overallExamples.includes(gender)) return;
        const read = ++state(this).examplePreviewRead;
        const src = overallExamples[gender].src;
        const local = wx.env.USER_DATA_PATH + src.slice(src.lastIndexOf('/'));
        const current = () => read === state(this).examplePreviewRead && this.data.mode === 'OVERALL' && this.data.overallExampleGender === gender;
        const fail = () => { if (current()) toast('示例大图打开失败，请再试一次'); };
        const files = wx.getFileSystemManager();
        // Native preview accepts user-data files. Refresh the local copy from this build's bundled JPEG.
        files.readFile({
            filePath: src, fail,
            success: ({ data }) => {
                if (!current()) return;
                files.writeFile({
                    filePath: local, data, fail,
                    success: () => { if (current()) wx.previewImage({ current: local, urls: [local], fail }); }
                });
            }
        });
    },
    create(e: Event) {
        const selected = e.currentTarget.dataset.reference && this.data.detail;
        const personId = currentPersonId();
        if (!personId || this.data.switching || (this.data.person && this.data.person.id !== personId)) return;
        const {mode, personScope} = this.data;
        if (personScope && currentPersonScope() !== personScope) return;
        if (e.currentTarget.dataset.reference && selected?.availability !== 'AVAILABLE') return;
        const url = selected && 'key' in selected
            ? catalogStudioPath(selected, personId, !!e.currentTarget.dataset.preview)
            : studioPath(newKind(mode) ? 'OVERALL' : mode, personId, selected || undefined);
        wx.navigateTo({url,success:()=>{
            if(!selected || (personScope && currentPersonScope()!==personScope))return;
            const kind='key' in selected?selected.kind:mode==='HAIRSTYLE'?'HAIR':'OUTFIT';
            void recordUse(personId,[{kind,key:selected.id,version:selected.version}]);
        }});
    },
    preview(e: Event) {
        const current = String(e.currentTarget.dataset.url);
        const urls = this.data.detailImages.map(image => image.url);
        if (urls.includes(current)) wx.previewImage({ urls, current });
    }
});
