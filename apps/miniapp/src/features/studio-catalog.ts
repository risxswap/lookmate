import { displayUrl } from '../lib/files';
import { query } from '../lib/ui';
import { poseDetails } from './pose';
import type { castLabels } from './studio-cast';
import { catalogDetail, isTextScene, type CatalogItem } from './catalog';
import { castOf, editLook, initial, templateDefaults, type Catalog, type StudioForm } from './studio';

type Kind = 'SCENE' | 'POSE' | 'TEMPLATE';
export type StudioSource = Catalog & {kind:Kind};

export function applyCatalog(form:StudioForm, query:Record<string,string|undefined>):StudioForm {
    const {catalogKind:kind, catalogKey:key, catalogVersion:version} = query;
    if (!kind && !key && !version) return form;
    if (!key || !version || !['SCENE','POSE','TEMPLATE'].includes(kind || ''))
        throw new Error('素材信息不完整，请返回图库重新选择');
    if (kind === 'TEMPLATE') return {...form, template:{key,version}, ...templateDefaults};
    return {...form, [kind === 'SCENE' ? 'scene' : 'pose']:{mode:'CATALOG',key,version}};
}

function sourcesOf(form: StudioForm) {
    return {
        TEMPLATE: form.template,
        SCENE: form.scene?.mode === 'CATALOG' ? form.scene : null,
        POSE: form.pose?.mode === 'CATALOG' ? form.pose : null
    };
}

async function readCatalog(kind: Kind, source: Catalog) {
    const {key, version} = source;
    const empty = {key, version, name:'图库素材', url:'', textScene:false, textPose:false, poseSource:'', roles:[] as CatalogItem['roles'],
        participants:[] as number[], presets:{} as Record<string,string>};
    try {
        const item = await catalogDetail(kind,key);
        if (item.kind !== kind || item.key !== key || item.version !== version || item.availability !== 'AVAILABLE')
            return {...empty, warning:'素材已更新或下架，请移除或重选。'};
        const url = item.image ? await displayUrl(item.image.url,'DISPLAY').catch(()=>'') : '';
        const {textPose, poseSource} = poseDetails(item);
        return {key, version, name:item.name, participants:item.participants, presets:item.presets, roles:item.roles ?? [],
            warning:'', url, textScene:isTextScene(item), textPose, poseSource};
    } catch {
        return {...empty, warning:'素材暂不可用，请下拉刷新、移除或重选。'};
    }
}

type Catalogs = Record<Kind,Awaited<ReturnType<typeof readCatalog>> | null>;
export const emptyCatalogs: Catalogs = {TEMPLATE:null,SCENE:null,POSE:null};
const kinds = Object.keys(emptyCatalogs) as Kind[];

export async function readCatalogs(form: StudioForm): Promise<Catalogs> {
    const sources = sourcesOf(form);
    const catalogs = {...emptyCatalogs};
    await Promise.all(kinds.map(async kind=>{
        const source = sources[kind];
        if (source) catalogs[kind] = await readCatalog(kind,source);
    }));
    return catalogs;
}

// Retain only metadata that still belongs to this selection, never store signed URLs in a draft.
export function selectedCatalogs(form: StudioForm, previous: Catalogs) {
    const sources = sourcesOf(form);
    const catalogs = {...emptyCatalogs};
    for (const kind of kinds) {
        const source = sources[kind], item = previous[kind];
        if (source && item && source.key === item.key && source.version === item.version) catalogs[kind] = item;
    }
    return catalogs;
}

export function catalogWarnings(catalogs:Catalogs,count:number) {
    const warnings = {SCENE:'',POSE:'',TEMPLATE:''};
    for (const kind of kinds) {
        const item = catalogs[kind];
        if (!item) continue;
        if (item.warning) warnings[kind] = item.warning;
        else if (kind !== 'TEMPLATE' && !item.participants.includes(count))
            warnings[kind] = '所选' + (kind === 'POSE' ? '动作' : '场景') + '不适用于当前人数，请调整出镜人物或更换素材';
        else if (kind === 'POSE' && count > 1 && item.roles.length !== count)
            warnings.POSE = '动作位置不完整，请重新选择';
    }
    return warnings;
}

export function validateCatalogs(form: StudioForm, catalogs: Catalogs, count: number) {
    const warnings = catalogWarnings(catalogs,count);
    const sources = sourcesOf(form);
    for (const kind of kinds) {
        if (!sources[kind]) continue;
        const item = catalogs[kind];
        if (!item || item.key !== sources[kind].key || item.version !== sources[kind].version)
            throw new Error('请下拉刷新图库素材');
        if (warnings[kind]) throw new Error(warnings[kind]);
    }
}

export function pickerPath(kind: 'POSE'|'SCENE', count:number, scene:Catalogs['SCENE']) {
    const suggest = kind === 'POSE' && scene && !scene.warning && scene.participants.includes(count);
    return '/pages/design/picker?' + query({kind, participants:count,
        sceneKey:suggest ? scene.key : undefined, sceneName:suggest ? scene.name : undefined});
}

// Mirror the server's default assignment. Keep surviving roles in their slots when replacing a person.
export function posePositions(form: StudioForm, item:Catalogs['POSE'], members:ReturnType<typeof castLabels>) {
    if (!item || item.warning || form.pose?.mode !== 'CATALOG' || item.roles.length !== members.length || members.length < 2) return [];
    const preferred = form.pose.roleOrder ?? item.roles.map(role=>role.key);
    const available = new Set(members.map(member=>member.roleKey));
    const order = item.roles.map((_,index)=>available.delete(preferred[index]) ? preferred[index] : '');
    for (const key of available) order[order.indexOf('')] = key;
    return item.roles.map(({key,label},i)=>({key, label, roleKey:order[i], index:members.findIndex(m=>m.roleKey === order[i])}));
}

// Keep explicit overrides on every role, including inactive editors in a restored draft.
export function detachCatalog(form:StudioForm, personId:string, kind:Kind):StudioForm {
    if (kind === 'SCENE') return {...form,scene:null};
    if (kind === 'POSE') return {...form,pose:null};
    const defaults = initial(form.designType);
    const members = castOf(form,personId).map(member => {
        const {look} = member;
        return {...member,look:{...look,
            hair:look.hair.mode === 'TEMPLATE' ? defaults.hair : look.hair,
            clothing:look.clothing.mode === 'TEMPLATE' ? defaults.clothing : look.clothing}};
    });
    return editLook({...form, template:null,
        composition:form.composition === 'TEMPLATE' ? defaults.composition : form.composition},
        members,form.editing || 'p1');
}
