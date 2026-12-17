import { request } from '../lib/request';
import type { PersonPhotos } from '../lib/person-photos';
import type { Profile } from '../types/api';
import { castOf, editLook, initial, lookOf, templateDefaults, useLabels, type RoleSummary, type StudioForm, type Use } from './studio';
import { loadFixed, loadReference, loadUploads, lookupOwners, savedDressChoice } from './studio-style';

export type Cast = ReturnType<typeof castOf>;
export type Profiles = Record<string,Profile>;

export async function readPerson(personId:string) {
    const path = '/people/' + encodeURIComponent(personId);
    const [profile, library] = await Promise.all([
        request<Profile>(path + '/profile'), request<PersonPhotos>(path + '/photos')
    ]);
    if (profile.id !== personId) throw new Error('人物资料已变化，请重新加载');
    const cover = library.photos.find(p=>p.angle==='PORTRAIT') || library.photos.find(p=>p.angle==='FULL_BODY') || library.photos[0];
    return {profile, count:library.photos.length, coverId:cover?.fileId};
}

export async function readLook(input:StudioForm, personId:string) {
    const required = input.clothing.mode === 'WARDROBE' ? input.clothing.requiredItems ?? [] : [];
    const [hairRef, outfitRef, selectedDresses, fixed, uploads, ownerNames] = await Promise.all([
        input.hairstyleId ? loadReference(input) : null,
        input.outfitInspirationId ? loadReference({...input,hairstyleId:null}) : null, Promise.all(required.map(savedDressChoice)), loadFixed(input.clothing,personId),
        loadUploads(input.references), lookupOwners(required,personId)
    ]);
    return {hairRef, outfitRef, reference:hairRef || outfitRef, selectedDresses, fixed, uploads, ownerNames};
}

export function castLabels(members:Cast, profiles:Profiles) {
    return members.map(({personId,roleKey},i)=>({personId, roleKey,
        name:profiles[personId]?.displayName || '人物 ' + (i + 1),
        label:(i + 1) + ' · ' + (profiles[personId]?.displayName || '出镜人物')}));
}

export function addMember(input:StudioForm, members:Cast, personId:string) {
    const ordinal = input.nextRole || 2;
    const roleKey = 'p' + ordinal;
    const member = {personId,roleKey,look:lookOf({...initial(input.designType),...(input.template && templateDefaults)})};
    return editLook({...input,nextRole:ordinal + 1},[...members,member],roleKey);
}

export function removeMember(input:StudioForm, members:Cast, key:string) {
    let reset = false;
    const remaining = members.filter(item => item.roleKey !== key).map(item=>{
        if (item.look.gazeTargetRoleKey !== key) return item;
        reset = true;
        return {...item,look:{...item.look,gaze:'',gazeTargetRoleKey:''}};
    });
    const assignments = remaining.length < 2 ? [] : (input.assignments ?? [])
        .map(ref=>({...ref,bindings:ref.bindings?.filter(b=>b.roleKey !== key)}))
        .filter(ref=>ref.bindings?.length);
    return {reset, form:editLook({...input,assignments},remaining,remaining[0].roleKey)};
}

export const referenceOptions = Object.entries(useLabels).map(([id,label])=>({id,label}));
export const frameOptions = [{id:'AI',label:'AI 设计'},{id:'TEXT',label:'自己描述'},{id:'KEEP',label:'保留原样'}];
export const gazeOptions = ['自然','看向镜头','看向远处'];

export function referenceState(input:StudioForm) {
    return Object.fromEntries((input.common?.uses ?? []).map(use=>[use,true]));
}

export function toggleUse(input:StudioForm, use:Use) {
    const common = input.common;
    if (!common || !Object.prototype.hasOwnProperty.call(useLabels,use)) return {};
    const uses = common.uses.includes(use) ? common.uses.filter(u => u !== use) : [...common.uses,use];
    return {common:{fileId:common.fileId, uses,
        ...(uses.includes('SCENE') ? {sceneMode:common.sceneMode ?? 'PRESERVE'} : {})}};
}

export function assignmentRows(refs:RoleSummary[], members:ReturnType<typeof castLabels>) {
    return refs.flatMap(({bindings,roles,fileId,uses})=>{
        if (!bindings || !roles) return [];
        return uses.flatMap(use=> {
            const sources = bindings.filter(row=>row.uses.includes(use));
            const options = roles.filter(role=>sources.some(row=>row.referenceRole === role.referenceRole));
            return members.flatMap(member=>{
                const source = sources.find(row=>row.roleKey === member.roleKey);
                if (!source) return [];
                const index = options.findIndex(r=>r.referenceRole === source.referenceRole);
                return [{key:[fileId,member.roleKey,use].join('-'),fileId,roleKey:member.roleKey,name:member.label,use,label:useLabels[use],
                    index, description:options[index]?.label, options}];
            });
        });
    });
}

// Split combined bindings by use before exchanging only the chosen feature.
export function exchange(refs:RoleSummary[], fileId:string, key:string, use:Use, target:string) {
    return refs.map(ref=>{
        if (ref.fileId !== fileId || !ref.bindings) return ref;
        const source = ref.bindings.find(row=>row.roleKey === key && row.uses.includes(use))?.referenceRole;
        if (!source || source === target) return ref;
        const bindings = ref.bindings.flatMap(row=>row.uses.map(feature=>({
            roleKey:row.roleKey, uses:[feature],
            referenceRole:feature !== use ? row.referenceRole :
                row.referenceRole === source ? target : row.referenceRole === target ? source : row.referenceRole
        })));
        return {...ref,bindings};
    });
}
