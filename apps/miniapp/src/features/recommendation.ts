import { ApiError, request } from '../lib/request';
import type { PageResult } from '../lib/pagination';
import { currentPersonScope } from '../lib/current-person';
import { uuid } from '../lib/storage';
import { catalogPage, type CatalogItem, type CatalogKind, type CatalogBatch } from './catalog';
import type { PagedList } from './account-list';

export const channelNames: Record<string, string> = {
    HIKING: '户外徒步', STREET: '城市街拍', HERITAGE: '中式古风', DAILY: '文艺日常',
    NATURE: '自然四季', TRAVEL: '旅行打卡', COAST: '海边度假', SPORT: '运动休闲', STUDIO: '棚拍写真'
};
export const featuredSize = 6;
export interface Interests { channels: string[]; version: string }
const personPath = (personId:string) => '/people/' + encodeURIComponent(personId);

export function interests(personId:string, change?:Interests) {
    return request<Interests>(personPath(personId) + '/recommendation',
        change ? {method:'PUT',body:change} : {});
}
export function clearHistory(personId:string) {
    return request<{cleared:boolean}>(personPath(personId) + '/material-uses',{method:'DELETE'});
}
type Selection = Pick<CatalogItem,'key'|'kind'|'version'>;
export async function recordUse(personId:string, items:Selection[]) {
    if (!personId || !items.length) return;
    const scope = currentPersonScope();
    try {
        const eventId = await uuid();
        if (scope !== currentPersonScope()) return;
        await request(personPath(personId) + '/material-uses', {
            method:'POST', body:{eventId,items:items.map(({kind,key,version})=>({kind,key,version}))}
        });
    } catch {
        // Selection is complete. Do not replay writes on login or draft recovery.
    }
}

export function featuredPage(kind:CatalogKind, personId:string, page:number, pageSize:number,
    filters:Record<string,string>, snapshot?:CatalogBatch) {
    return catalogPage(kind,page,pageSize,{...filters,personId,scope:'recommended',...snapshot});
}

export function notReady(error:unknown) {
    return error instanceof ApiError && error.detail.code === 'CATALOG_NOT_READY';
}

// One instance per list, shared by the full gallery and the studio material panel.
export class FeaturedFeed {
    private snapshot?:CatalogBatch;
    private fallback = false;

    async load<T extends {id:string}>(pager:PagedList<T>,refresh:boolean,current:()=>boolean,
        kind:CatalogKind,personId:string,filters:Record<string,string>,map:(row:CatalogItem)=>T) {
        const {channel, range, ...ordinary} = filters;
        const fallbackPage = (page:number, size:number) =>
            catalogPage(kind, page, size, ordinary, range === 'favorites');
        const get = async (page:number, size:number) => {
            let result: PageResult<CatalogItem>;
            const previous = page > 1 ? this.snapshot : undefined;
            if (page > 1 && this.fallback) {
                result = await fallbackPage(page, size);
            } else {
                try {
                    const recommended = await featuredPage(kind,personId,page,size,filters,previous);
                    if (previous && (previous.batch !== recommended.batch || previous.release !== recommended.release)) {
                        throw new ApiError(409,{code:'RECOMMENDATION_EXPIRED',message:'精选已更新，请刷新'});
                    }
                    if (current()) {
                        this.snapshot = {batch:recommended.batch,release:recommended.release};
                        this.fallback = false;
                    }
                    result = recommended;
                } catch (e) {
                    if (!notReady(e) || !current() || page > 1) throw e;
                    result = await fallbackPage(page, size);
                    if (current()) this.fallback = true;
                }
            }
            return {...result,items:result.items.map(map)};
        };
        try {
            await pager.load(get,refresh);
        } catch(e) {
            if (!current() || refresh || !(e instanceof ApiError) ||
                (e.detail.code !== 'RECOMMENDATION_EXPIRED' && !notReady(e))) throw e;
            // Discard the stale batch before retrying so a failed restart can't append to it.
            pager.invalidate();
            pager.items=[];
            pager.page=0;
            pager.total=0;
            await pager.load(get,true);
        }
    }
}
