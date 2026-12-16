import { getAccount } from '../lib/auth';
import { currentPersonPath } from '../lib/current-person';
import { request } from '../lib/request';
import { readStored, writeStored } from '../lib/storage';
import type { Outfit, Profile } from '../types/api';
import type { StudioInput } from './studio';

export type OutfitKind = 'OUTFIT_EVALUATION' | 'OUTFIT_TRY_ON';

export function outfitInput(kind: OutfitKind, outfit: Outfit, profile: Profile): StudioInput {
  return {
    kind, origin: 'FREE',
    participants: [{
      personId: profile.id, version: profile.version, roleKey: 'p1', photos: {mode: 'AUTO'},
      hair: {mode: 'KEEP'}, clothing: {mode: 'FIXED', outfitId: outfit.id, revision: outfit.revision},
      beauty: {mode: 'REAL'}
    }],
    references: [], frame: {composition: 'FULL_BODY', ratio: '3:4'},
    ...(kind === 'OUTFIT_TRY_ON' ? {output: {count: 1}} : {})
  };
}

// An unconfirmed receipt belongs to the original account, person and outfit even after edits.
export function outfitSubmission(scope: string, outfitId: string) {
  const storage = 'studio-outfit:' + outfitId;
  const read = () => readStored<string>(storage, scope);
  return {
    read,
    begin(key: string) {
      if (read()) throw new Error('请先查询上次提交的结果');
      writeStored(storage, key, scope);
    },
    finish(key: string) {
      if (read() !== key) return false;
      writeStored(storage, null, scope);
      return true;
    }
  };
}

export function outfitCoverId(outfit: Outfit) {
  return outfit.sourceOutputFileId || outfit.items[0]?.imageFileIds[0] || '';
}
export function outfitCoverEntries(items: (Outfit & { cover: string })[]): [string, string][] {
  return items.map(item => [outfitCoverId(item), item.cover]);
}
export function withOutfitCovers(items: Outfit[], urls: Record<string, string>) {
  return items.map(item => ({
    ...item, cover: urls[outfitCoverId(item)] || '', scenesText: (item.scenes || []).join(' · '),
    itemsText: item.items.map(dress => dress.dressName).join('、')
  }));
}
export async function outfitCards(items: Outfit[], resolveCovers: (ids: string[]) => Promise<Record<string,string>>) {
  return withOutfitCovers(items, await resolveCovers(items.map(outfitCoverId)));
}

export function assertAccount(account:string):void { if(!account || getAccount()?.id!==account)throw new Error('账号已变化，请重新打开页面后操作'); }

type OutfitForm = { name: string; note: string; dressIds: string[]; groupIds: string[]; pinned: boolean; scenes: string };
export function sceneNames(value: string): string[] {
  return [...new Set(value.split(/[、,，\n]/).map(scene => scene.trim()).filter(Boolean))];
}
export function sameMembers(left: string[], right: string[]): boolean {
  return left.length === right.length && left.every(id => right.includes(id));
}
function outfitChanges(form: OutfitForm, previous: Outfit | null) {
  const name = form.name.trim();
  const note = form.note.trim() || null;
  return {
    ...(!previous || name !== previous.name ? { name } : {}),
    ...(!previous || note !== previous.note ? { note } : {}),
    ...(!previous || form.pinned !== previous.pinned ? { pinned: form.pinned } : {}),
    ...(!previous || form.dressIds.length !== previous.items.length ||
      form.dressIds.some((id, index) => id !== previous.items[index].dressId) ? { dressIds: form.dressIds } : {}),
    ...(!previous || !sameMembers(form.groupIds, previous.groups.map(group => group.id)) ? { groupIds: form.groupIds } : {})
  };
}
export function saveOutfit(form: OutfitForm, previous: Outfit | null): Promise<Outfit> {
  const changes = outfitChanges(form, previous);
  if (!previous) return request<Outfit>(currentPersonPath('/outfits'), { method: 'POST', body: changes });
  if (!Object.keys(changes).length) return Promise.resolve(previous);
  return request<Outfit>(currentPersonPath(`/outfits/${previous.id}`), { method: 'PATCH', body: { ...changes, version: previous.version } });
}
export function outfitIsDirty(outfit: Outfit, form: OutfitForm): boolean {
  return Object.keys(outfitChanges(form, outfit)).length > 0 || !sameMembers(sceneNames(form.scenes), outfit.scenes || []);
}
