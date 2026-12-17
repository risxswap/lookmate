import { query } from '../lib/ui';
import type { DesignType, Profile } from '../types/api';

export const entryNames: Record<DesignType, string> = {
    OVERALL: '自由设计', HAIRSTYLE: '发型设计', OUTFIT: '穿搭设计'
};

export function studioPath(mode: DesignType, personId: string, reference?: {id: string; version: string}, draftId?: string) {
    return '/pages/design-create/index?' + query({
        mode, personId, draftId, referenceId: reference?.id, referenceVersion: reference?.version
    });
}

export type RequiredItem = {ownerPersonId: string; dressId: string; version: string};
export type Catalog = { key: string; version: string };
type Inherited = {mode:'TEMPLATE'} | {mode:'SOURCE'};
type Source = {groupId:string;shotId:string};
type Hair = { mode: 'KEEP' | 'REFERENCE' } | { mode: 'AI'; description?: string } | ({ mode: 'CATALOG' } & Catalog);
type Clothing = { mode: 'KEEP' | 'REFERENCE' } | { mode: 'AI'; description?: string }
    | { mode: 'FIXED'; outfitId: string; revision: string }
    | {
        mode: 'WARDROBE'; inspiration?: Catalog;
        requiredItems?: RequiredItem[];
        fillMode?: 'WARDROBE' | 'AI';
    };
type Beauty = {mode: 'NATURAL' | 'REAL' | 'RETOUCH'} | {mode: 'CUSTOM'; description: string};
export const useLabels = {SCENE:'场景背景', COMPOSITION:'镜头构图', LIGHT:'光线氛围',
    POSE:'动作', CLOTHING:'穿搭', HAIR:'发型', EXPRESSION:'表情'};
export type Use = keyof typeof useLabels;
export type RoleBinding = {roleKey:string; referenceRole:string; uses:Use[]};
export interface Reference {
    fileId:string;
    uses:Use[];
    sceneMode?:'PRESERVE'|'RECREATE';
    targetRoleKeys?:string[];
    bindings?:RoleBinding[];
    roleToken?:string;
}
export type RoleSummary = Reference & {roles?: {referenceRole:string; label:string}[]};
type FreeDirection = {mode:'TEXT'; description:string} | {mode:'REFERENCE'|'KEEP'|'AI'};
export type Direction = FreeDirection | ({mode:'CATALOG'} & Catalog);
type PoseDirection = FreeDirection | ({mode:'CATALOG'; roleOrder?:string[]} & Catalog);

export const styleOptions = {
    hair: {KEEP:'保留原发型', AI:'AI 设计', REFERENCE:'参考图'},
    clothing: {KEEP:'保留原穿搭', WARDROBE:'衣橱搭配', FIXED:'常用搭配', REFERENCE:'参考图', AI:'AI 自由设计'},
    fill: {WARDROBE:'本人衣橱补齐', AI:'AI 补齐'},
    beauty: {REAL:'真实还原', NATURAL:'自然美化', RETOUCH:'写真精修', CUSTOM:'自定义'},
    composition: {PORTRAIT:'发型特写', FULL_BODY:'全身'}
};
export type StyleKey = keyof typeof styleOptions;
export interface Look {
    expression?: string;
    gaze?: string;
    gazeTargetRoleKey?: string;
    useMeasurements: boolean;
    hairstyleId?: string | null;
    hairstyleVersion?: string | null;
    useReferenceHairColor?: boolean;
    outfitInspirationId?: string | null;
    outfitInspirationVersion?: string | null;
    hair: Hair | Inherited;
    clothing: Clothing | Inherited;
    beauty: Beauty;
    references: Reference[];
}

export const variations = {
    SAME_PLAN: {label:'相同方案', hint:'用同一套设计生成多个候选结果。'},
    POSE_VARIANTS: {label:'不同动作', hint:'保留造型、场景和摄影风格，变化动作、表情和构图。'},
    FREE_SERIES: {label:'自由组图', hint:'保留人物、主题和指定要求，由 AI 安排不同场景、动作和构图。'}
};
export type Variation = keyof typeof variations;
type Output = {count:number; variation?:Variation};

export function validateOutput(output: Output, counts:number[]) {
    if (!counts.includes(output.count)) throw new Error('生成张数已超出当前可选范围，请重新选择');
    if (output.count > 1 && !Object.prototype.hasOwnProperty.call(variations,  output.variation ?? '')) throw new Error('请选择组图方式');
}

export interface StudioForm extends Look {
    output: Output;
    designType: DesignType;
    requirements: string;
    occasion: string;
    style: string;
    weatherNote: string;
    source?: Source;
    template?: Catalog | null;
    composition: 'PORTRAIT' | 'FULL_BODY' | 'TEMPLATE' | 'SOURCE';
    scene?: Direction | null;
    pose?: PoseDirection | null;
    referenceMode?: boolean;
    common?: Reference | null;
    assignments?: RoleSummary[];
    // The selected look is edited directly, other looks live with their role.
    cast?: {roleKey:string; personId:string; look?:Look}[];
    editing?: string;
    nextRole?: number;
}

export const initial = (mode: DesignType): StudioForm => ({
    designType: mode, output:{count:1}, requirements: '', occasion: '', style: '', weatherNote: '', useMeasurements: false,
    hair:{mode: mode === 'HAIRSTYLE' ? 'AI' : 'KEEP'},
    clothing:{mode: mode === 'HAIRSTYLE' ? 'KEEP' : 'AI'},
    composition:mode === 'HAIRSTYLE' ? 'PORTRAIT' : 'FULL_BODY', beauty:{mode:'REAL'}, references:[]
});

// Inheritance belongs to the editor. Only explicit choices travel with the request.
export const templateDefaults = {
    hair:{mode:'TEMPLATE'}, clothing:{mode:'TEMPLATE'}, composition:'TEMPLATE'
} as const;

export interface StudioInput {
    kind: 'STUDIO' | 'OUTFIT_EVALUATION' | 'OUTFIT_TRY_ON';
    origin: 'FREE' | 'REFERENCE' | 'TEMPLATE' | 'CONTINUE';
    source?: Source;
    template?: Catalog;
    participants: {
        personId: string; version: string; roleKey: string; photos: {mode:'AUTO'};
        hair?: Hair; clothing?: Clothing; beauty: Beauty; useMeasurements?: boolean;
        expression?:string; gaze?:string; gazeTargetRoleKey?:string;
    }[];
    references: Reference[];
    frame: {composition?: 'PORTRAIT' | 'FULL_BODY'; ratio: '3:4'; scene?:Direction; pose?:PoseDirection};
    output?: Output;
    requirements?: string;
}

export function lookOf(form:StudioForm): Look {
    const {hair, clothing, beauty, useMeasurements, hairstyleId = null, hairstyleVersion = null,
        useReferenceHairColor = false, outfitInspirationId = null, outfitInspirationVersion = null,
        references, expression = '', gaze = '', gazeTargetRoleKey = ''} = form;
    return {hair, clothing, beauty, useMeasurements, hairstyleId, hairstyleVersion,
        useReferenceHairColor, outfitInspirationId, outfitInspirationVersion, references, expression, gaze, gazeTargetRoleKey};
}

export function castOf(form:StudioForm, personId:string) {
    return (form.cast ?? [{roleKey:'p1',personId}]).map(member => ({
        roleKey:member.roleKey, personId:member.personId, look:member.look ?? lookOf(form)
    }));
}

export function editLook(form:StudioForm, members:ReturnType<typeof castOf>, key:string): StudioForm {
    const selected = members.find(member => member.roleKey === key);
    if (!selected) throw new Error('请重新选择出镜人物');
    return {...form, ...selected.look, editing:key, cast:members.map(member =>
        member.roleKey === key ? {roleKey:key,personId:member.personId} : member)};
}

function participant(form: Look, profile: Profile, roleKey:string, uses: Use[]): StudioInput['participants'][number] {
    const hair: Look['hair'] = uses.includes('HAIR') ? {mode:'REFERENCE'} : form.hairstyleId && form.hairstyleVersion
        ? {mode:'CATALOG', key: form.hairstyleId, version: form.hairstyleVersion} : form.hair;
    const clothing: Look['clothing'] = uses.includes('CLOTHING') ? {mode:'REFERENCE'} :
        form.clothing.mode === 'WARDROBE' && form.outfitInspirationId && form.outfitInspirationVersion
        ? {...form.clothing, inspiration:{key:form.outfitInspirationId,version:form.outfitInspirationVersion}} : form.clothing;
    if (clothing.mode === 'FIXED' && !clothing.outfitId) throw new Error('请选择一套常用搭配');
    if (clothing.mode === 'WARDROBE' && clothing.fillMode === 'AI' && !clothing.requiredItems?.length)
        throw new Error('由 AI 补齐时请先指定必穿单品');
    if (form.beauty.mode === 'CUSTOM' && !form.beauty.description.trim()) throw new Error('请填写自定义美化要求');
    for (const use of ['HAIR','CLOTHING'] as const) {
        if ((use === 'HAIR' ? hair : clothing).mode === 'REFERENCE' && !uses.includes(use) &&
            !form.references.some(ref => ref.uses.includes(use))) throw new Error('请上传' + useLabels[use] + '参考图');
    }
    return {
        personId: profile.id, version: profile.version, roleKey, photos:{mode:'AUTO'},
        ...(hair.mode !== 'SOURCE' && hair.mode !== 'TEMPLATE' && {hair}), ...(clothing.mode !== 'SOURCE' && clothing.mode !== 'TEMPLATE' && {clothing}), beauty: form.beauty,
        ...(form.useMeasurements && profile.currentMeasurementId ? {useMeasurements:true} : {}),
        ...(form.expression?.trim() && !uses.includes('EXPRESSION') ? {expression:form.expression.trim()} : {}),
        ...(form.gazeTargetRoleKey ? {gazeTargetRoleKey:form.gazeTargetRoleKey} : form.gaze ? {gaze:form.gaze} : {})
    };
}

function direction<T extends Direction>(source:T|null|undefined, label:string) {
    if (source?.mode === 'TEXT' && !source.description.trim()) throw new Error('请填写' + label + '描述');
    return source;
}

// A role may refer to different people in the source for pose and styling.
export function resolvedReference(ref:Reference, saved:RoleSummary[], roles:string[]): Reference {
    const previous = saved.find(item => item.fileId === ref.fileId);
    if (roles.length < 2 || !previous?.bindings || !previous.roleToken) return ref;
    const local = ref.uses.filter(use => ['HAIR','CLOTHING','POSE','EXPRESSION'].includes(use));
    if (!local.length) return ref;
    const targets = ref.targetRoleKeys ?? roles;
    const bindings = previous.bindings.map(binding => ({
        ...binding, uses:binding.uses.filter(use => local.includes(use))
    })).filter(binding => binding.uses.length && targets.includes(binding.roleKey));
    if (targets.some(key => local.some(use =>
        !bindings.some(row => row.roleKey === key && row.uses.includes(use))))) return ref;
    return {...ref, roleToken:previous.roleToken, bindings};
}

export function studioInput(form: StudioForm, profile: Profile, profiles:Record<string,Profile> = {}): StudioInput {
    const cast = castOf(form, profile.id);
    const common = form.common;
    const uses = common?.uses ?? [];
    if (uses.includes('POSE') && form.pose?.mode === 'CATALOG')
        throw new Error('动作来源重复。请取消参考图的「动作」用途，或移除图库动作。');
    if (uses.includes('SCENE') && form.scene?.mode === 'CATALOG')
        throw new Error('场景来源重复。请取消参考图的「场景背景」用途，或移除图库场景。');
    if (common && !uses.length) throw new Error('请勾选要参考的内容或移除参考图');
    if (form.referenceMode && !common) throw new Error('请先上传参考图');
    const references:Reference[] = [];
    if (common) references.push(common);
    const participants = cast.map(({look, personId, roleKey}) => {
        const person = personId === profile.id ? profile : profiles[personId];
        if (!person) throw new Error('出镜档案不可用，请重载或移除');
        for (const ref of look.references) {
            const active = ref.uses.filter(use => !uses.includes(use));
            if (active.length) references.push({fileId:ref.fileId, uses:active,
                ...(cast.length > 1 ? {targetRoleKeys:[roleKey]} : {})});
        }
        try { return participant(look,person,roleKey,uses); }
        catch (error) { throw new Error((person.displayName || '出镜人物') + ' · ' + (error as Error).message); }
    });
    const requirements = [
        form.requirements.trim(), form.occasion && '场合：' + form.occasion, form.style && '风格：' + form.style,
        form.weatherNote && '天气：' + form.weatherNote,
        ...cast.map(({look,roleKey},i) => participants[i].hair?.mode === 'CATALOG' && look.useReferenceHairColor &&
            (cast.length > 1 ? roleKey + ' ' : '') + '参考示例发色')
    ].filter(Boolean).join('\n');
    if (Array.from(requirements).length > 2000) throw new Error('请将场景、风格、天气和补充要求合计控制在 2000 字内');
    const scene = uses.includes('SCENE') ? {mode:'REFERENCE' as const} : direction(form.scene,'场景');
    const pose = uses.includes('POSE') ? {mode:'REFERENCE' as const} : direction(form.pose,'动作');
    if (cast.length > 1 && scene?.mode === 'KEEP') throw new Error('多人同框请指定共同场景或交给 AI 设计');
    return {
        kind:'STUDIO', origin:form.source ? 'CONTINUE' : form.template ? 'TEMPLATE' : common ? 'REFERENCE' : 'FREE',
        ...(form.source && {source:form.source}), ...(form.template && {template:form.template}), participants,
        references:references.map(ref => resolvedReference(ref,form.assignments ?? [],cast.map(c=>c.roleKey))),
        frame:{...(form.composition !== 'SOURCE' && form.composition !== 'TEMPLATE' && {composition:form.composition}), ratio:'3:4', ...(scene && {scene}), ...(pose && {pose})},
        output:form.output.count === 1 ? {count:1} : form.output, ...(requirements ? {requirements} : {})
    };
}
