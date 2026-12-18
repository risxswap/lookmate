import { currentPersonId, readStored, writeStored } from '../lib/storage';
import { ApiError } from '../lib/request';
import { catalogDetail, type CatalogKind } from './catalog';
import type { Catalog } from './studio';

export type MaterialKind = Exclude<CatalogKind,'TEMPLATE'>;
export type Material = Catalog & {kind:MaterialKind; name:string; url:string};
const keyFor = (kind:MaterialKind,personId:string) => 'studio-recent:' + personId + ':' + kind;

export function rememberMaterial(kind:MaterialKind, key:string, version:string,personId=currentPersonId()) {
    const storage = keyFor(kind,personId);
    const previous = readStored<Catalog[]>(storage) ?? [];
    writeStored(storage,[{key,version},...previous.filter(item=>item.key!==key)].slice(0,6));
}

// A small local shortlist, never a cached signed URL or an unvalidated version.
export async function recentMaterials(kind:MaterialKind, count:number,personId=currentPersonId()) {
    const saved = readStored<Catalog[]>(keyFor(kind,personId)) ?? [];
    const items = await Promise.all(saved.map(async ({key,version})=>{
        const item = await catalogDetail(kind,key).catch(error=>{
            if (error instanceof ApiError && error.status===404) return null;
            throw error;
        });
        return item && item.kind===kind && item.key===key && item.version===version && item.availability==='AVAILABLE'
            && (kind==='HAIR' || kind==='OUTFIT' || item.participants.includes(count)) ? item : null;
    }));
    return items.filter(item=>item!==null);
}
