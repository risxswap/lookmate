import { currentPersonScope } from '../lib/current-person';
import { request } from '../lib/request';
import { query } from '../lib/ui';
import type { Page, SignedImage } from '../types/api';
import { studioPath } from './studio';

export type CatalogKind = 'HAIR' | 'OUTFIT' | 'SCENE' | 'POSE' | 'TEMPLATE';
export interface CatalogItem {
    kind: CatalogKind;
    key: string;
    version: string;
    name: string;
    category: string;
    participants: number[];
    roles: {key: string; label: string}[];
    presets: Record<string, string>;
    image: {url: string} | null;
    thumbnail?: SignedImage;
    availability: 'AVAILABLE' | 'UNAVAILABLE';
    recommended?: boolean;
    favorited: boolean;
    favoritedAt: string | null;
}

// Only an explicit null on a selectable scene means the description is the reference.
export function isTextScene(item: CatalogItem) {
    return item.kind === 'SCENE' && item.availability === 'AVAILABLE' && item.image === null && !!item.presets.scene;
}

export type CatalogBatch = {batch:string; release:string};
type RecommendedFilters = Record<string,string> & {scope:'recommended';personId:string};

export function catalogPage(kind:CatalogKind, page:number, pageSize:number, filters:RecommendedFilters):Promise<Page<CatalogItem> & CatalogBatch>;
export function catalogPage(kind:CatalogKind, page:number, pageSize:number, filters?:Record<string,string>, favorites?:boolean):Promise<Page<CatalogItem>>;
export function catalogPage(kind: CatalogKind, page: number, pageSize: number, filters: Record<string,string> = {}, favorites = false) {
    const path = favorites ? '/catalog-favorites' : '/catalogs/' + kind;
    return request<Page<CatalogItem>>(path + '?' + query({kind: favorites ? kind : undefined, page, pageSize, ...filters}));
}

export function catalogCategories(kind: CatalogKind) {
    return request<string[]>(`/catalogs/${kind}/categories`);
}

export function catalogDetail(kind: CatalogKind, key: string): Promise<CatalogItem> {
    return request(`/catalogs/${kind}/${encodeURIComponent(key)}`);
}

export function setCatalogFavorite(kind: CatalogKind, key: string, favorited: boolean) {
    return request(`/catalog-favorites/${kind}/${encodeURIComponent(key)}`, {method: favorited ? 'PUT' : 'DELETE'});
}

export function catalogStudioPath(item: CatalogItem, personId: string, preview = false) {
    if (item.availability !== 'AVAILABLE') throw new Error('这份素材已下架');
    if (item.kind === 'HAIR' || item.kind === 'OUTFIT') {
        return studioPath(item.kind === 'HAIR' ? 'HAIRSTYLE' : 'OUTFIT', personId, {id: item.key, version: item.version});
    }
    return studioPath('OVERALL', personId) + '&' + query({
        catalogKind: item.kind, catalogKey: item.key, catalogVersion: item.version,
        preview: item.kind === 'TEMPLATE' && preview ? 1 : undefined
    });
}

// switchTab does not carry query parameters. Consume the destination once for this person.
let pending: {scope: string; kind: CatalogKind; key?: string; channel?: string} | undefined;
export function openCatalog(kind: CatalogKind, key?: string, channel?: string) {
    const next = {scope: currentPersonScope(), kind, key, channel};
    pending = next;
    wx.switchTab({url: '/pages/design/index', fail: () => { if (pending === next) pending = undefined; }});
}
export function takeCatalogEntry() {
    const next = pending;
    pending = undefined;
    return next?.scope === currentPersonScope() ? next : undefined;
}
