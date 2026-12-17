import { peopleApi } from '../lib/people';
import { displayUrl, fileUrl } from '../lib/files';
import { ApiError, request } from '../lib/request';
import type { Dress, Hairstyle, Outfit, OutfitInspiration } from '../types/api';
import type { Reference, RequiredItem, StudioForm } from './studio';

type Use = Reference['uses'][number];
export type Uploads = Partial<Record<Use, {url:string; fileId:string}>>;
export type DressChoice = RequiredItem & {id:string; name:string; url:string; coverFileId?:string; coverLoading?:boolean; warning?:string};
export type ReferenceChoice = {name:string; url:string; warning:string};
export type FixedChoice = {id:string; revision:string; name:string; description:string; warning:string};

export function replaceReference(references: Reference[], use: Use, fileId?: string) {
    const kept = references.map(ref => ({fileId:ref.fileId, uses:ref.uses.filter(item => item !== use)}))
        .filter(ref => ref.uses.length);
    if (fileId) {
        const same = kept.find(ref => ref.fileId === fileId);
        if (same) same.uses.push(use);
        else kept.push({fileId,uses:[use]});
    }
    return kept;
}

function checkAccount(error: unknown) {
    if (error instanceof ApiError && error.detail.code === 'ACCOUNT_CHANGED') throw error;
}

async function thumbnail(load: () => Promise<string>) {
    try { return await load(); }
    catch (error) { checkAccount(error); return ''; }
}

export const fileThumb = (fileId: string) => thumbnail(() => fileUrl(fileId, 'THUMBNAIL'));

export async function loadUploads(references: Reference[]): Promise<Uploads> {
    const result: Uploads = {};
    await Promise.all(references.map(async ref => {
        const image = {fileId:ref.fileId, url:await fileThumb(ref.fileId)};
        for (const use of ref.uses) result[use] = image;
    }));
    return result;
}

export async function lookupOwners(items: RequiredItem[], wearer: string) {
    const ids = [...new Set(items.map(item => item.ownerPersonId))].filter(id => id !== wearer);
    const names: Record<string,string> = {};
    await Promise.all(ids.map(async id => {
        try { names[id] = (await peopleApi.get(id)).name; }
        catch (error) { checkAccount(error); }
    }));
    return names;
}

export const wardrobePath = (owner: string) => '/people/' + encodeURIComponent(owner) + '/dresses';

export function dressChoice(dress: Dress): DressChoice {
    return {id:dress.id, dressId:dress.id, ownerPersonId:dress.personId, version:dress.version,
        name:dress.name, coverFileId:dress.images[0]?.fileId, url:''};
}

export async function savedDressChoice(item: RequiredItem): Promise<DressChoice> {
    try {
        const dress = await request<Dress>(wardrobePath(item.ownerPersonId) + '/' + encodeURIComponent(item.dressId));
        const choice = dressChoice(dress);
        if (choice.coverFileId) choice.url = await fileThumb(choice.coverFileId);
        if (dress.personId !== item.ownerPersonId || dress.version !== item.version)
            return {...choice, ...item, warning: '已更新，请重新选择'};
        return choice;
    } catch (error) {
        checkAccount(error);
        return {...item, id:item.dressId, name:'已选衣物', url:'', warning:'暂不可用，请刷新或移除'};
    }
}

export function fixedChoice(item: Outfit): FixedChoice {
    return {id:item.id, name:item.name, revision:item.revision, description:item.items.map(i => i.dressName).join(' · '),
        warning:item.items.some(i => i.missing) ? '搭配有缺失衣物，请重新选择' : ''};
}

export async function loadFixed(clothing: StudioForm['clothing'], personId:string): Promise<FixedChoice | null> {
    if (clothing.mode !== 'FIXED' || !clothing.outfitId) return null;
    try {
        const choice = fixedChoice(await request<Outfit>('/people/' + encodeURIComponent(personId) + '/outfits/' + encodeURIComponent(clothing.outfitId)));
        if (choice.revision !== clothing.revision) choice.warning = '搭配已更新，请重新选择';
        return choice;
    } catch (error) {
        checkAccount(error);
        return {id:clothing.outfitId, revision:clothing.revision, name:'已选搭配', description:'', warning:'暂不可用，请刷新或重选'};
    }
}

export async function loadReference(input: StudioForm): Promise<ReferenceChoice | null> {
    const hair = input.hairstyleId;
    const referenceId = hair || input.outfitInspirationId;
    if (!referenceId) return null;
    try {
        const base = hair ? '/hairstyles' : '/outfit-inspirations';
        const item = await request<Hairstyle | OutfitInspiration>(`${base}/${encodeURIComponent(referenceId)}`);
        const source = 'images' in item
            ? item.images.find(image => image.angle === 'FRONT')?.url || item.images[0]?.url
            : item.image?.url;
        const version = hair ? input.hairstyleVersion : input.outfitInspirationVersion;
        const warning = item.availability === 'UNAVAILABLE' ? '这份参考暂不可用，可移除或返回图库重选。'
            : item.version !== version ? '这份参考已更新，可移除或返回图库重选。' : '';
        return { name: item.name, url: source ? await thumbnail(() => displayUrl(source)) : '', warning };
    } catch (error) {
        checkAccount(error);
        return { name: hair ? '发型参考' : '穿搭参考', url: '', warning: '暂时无法查看这份参考。' };
    }
}
