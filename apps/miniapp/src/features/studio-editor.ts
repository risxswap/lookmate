import { castOf, styleOptions, useLabels, type StudioForm } from './studio';
import { referenceState, type castLabels, type readLook } from './studio-cast';
import { type emptyCatalogs } from './studio-catalog';
import { type readSource } from './studio-source';
import { replaceReference } from './studio-style';
import type { Material, MaterialKind } from './studio-recent';

export const titles = {
    HAIR:'选择发型', OUTFIT:'选择穿搭', POSE:'选择动作', SCENE:'选择场景', more:'更多设置',
    person:'人物设置', reference:'参考图片', assets:'本次素材', output:'生成设置', template:'写真模板'
};
export type Tool = keyof typeof titles;
export const tools = [
    {id:'HAIR',label:'发型'}, {id:'OUTFIT',label:'穿搭'}, {id:'SCENE',label:'场景'},
    {id:'POSE',label:'动作'}, {id:'more',label:'更多'}
];
export type Looks = Record<string, Awaited<ReturnType<typeof readLook>>>;

export function materialPatch(form:StudioForm, item:Material): Partial<StudioForm> {
    const {kind,key,version} = item;
    if (kind==='HAIR') return {hairstyleId:key,hairstyleVersion:version,hair:{mode:'KEEP'},
        useReferenceHairColor:false,references:replaceReference(form.references,'HAIR')};
    if (kind==='OUTFIT') return {outfitInspirationId:key,outfitInspirationVersion:version,
        clothing:form.clothing.mode==='WARDROBE'?form.clothing:{mode:'WARDROBE'},
        references:replaceReference(form.references,'CLOTHING')};
    return {[kind==='SCENE'?'scene':'pose']:{mode:'CATALOG',key,version}};
}

export function selections(input:StudioForm,personId:string) {
    const items:{kind:MaterialKind;key:string;version:string;personId:string}[]=[];
    for(const {look,personId:wearer} of castOf(input,personId)){
        if(look.hairstyleId && look.hairstyleVersion)
            items.push({personId:wearer,kind:'HAIR',key:look.hairstyleId,version:look.hairstyleVersion});
        if(look.outfitInspirationId && look.outfitInspirationVersion)
            items.push({personId:wearer,kind:'OUTFIT',key:look.outfitInspirationId,version:look.outfitInspirationVersion});
    }
    if(input.pose?.mode==='CATALOG') items.push({personId,kind:'POSE',key:input.pose.key,version:input.pose.version});
    if(input.scene?.mode==='CATALOG') items.push({personId,kind:'SCENE',key:input.scene.key,version:input.scene.version});
    return items;
}

interface EditorData {
    input:StudioForm; originPerson:string; members:ReturnType<typeof castLabels>; catalogs:typeof emptyCatalogs;
    source:Awaited<ReturnType<typeof readSource>>['source']; commonUrl:string;
}
const inherited = {SOURCE:'沿用原图',TEMPLATE:'沿用模板'};
const hairLabels = {...styleOptions.hair,...inherited,CATALOG:'图库发型'};
const clothingLabels = {...styleOptions.clothing,...inherited};
export function summarize({input,originPerson,members,catalogs,source,commonUrl}:EditorData,looks:Looks) {
    const cast=castOf(input,originPerson);
    const uses=referenceState(input);
    const changes:string[]=[];
    const names=members.map(m=>m.name);
    if(source && (members.length!==source.members.length || members.some((m,i)=>m.roleKey!==source.members[i].roleKey)))
        changes.push('出镜人物 · '+names.join('、'));
    const groups=cast.map(({roleKey,look},index)=>{
        const name=names.filter(n=>n===names[index]).length>1 ? members[index].label : names[index];
        const detail=looks[roleKey];
        const hair=detail?.hairRef, outfit=detail?.outfitRef;
        const hairName=uses.HAIR?'共同参考图':hair?.name || hairLabels[look.hair.mode];
        const clothing=uses.CLOTHING?'共同参考图':outfit?.name || detail?.fixed?.name || clothingLabels[look.clothing.mode];
        if(!uses.HAIR && look.hair.mode!=='SOURCE' && look.hair.mode!=='TEMPLATE')changes.push(name+' · 发型 · '+hairName);
        if(!uses.CLOTHING && look.clothing.mode!=='SOURCE' && look.clothing.mode!=='TEMPLATE')changes.push(name+' · 穿搭 · '+clothing);
        if(look.expression && !uses.EXPRESSION)changes.push(name+' · 表情 · '+look.expression);
        const target=members.find(m=>m.roleKey===look.gazeTargetRoleKey);
        if(target || look.gaze)changes.push(name+' · 视线 · '+(target?'看向'+target.name:look.gaze));
        if(look.beauty.mode!=='REAL')changes.push(name+' · '+styleOptions.beauty[look.beauty.mode]);
        if(look.useMeasurements)changes.push(name+' · 使用当前尺寸');
        return {title:name+'的造型',roleKey,rows:[
            {id:'HAIR',label:'发型',value:hairName,url:uses.HAIR?commonUrl:hair?.url||detail?.uploads.HAIR?.url||''},
            {id:'OUTFIT',label:'穿搭',value:clothing,url:uses.CLOTHING?commonUrl:outfit?.url||detail?.uploads.CLOTHING?.url||detail?.selectedDresses[0]?.url||''}
        ]};
    });
    const rows = (['SCENE','POSE'] as const).map(id=>{
        const label=id==='SCENE'?'场景':'动作', value=input[id==='SCENE'?'scene':'pose'];
        const name=uses[id]?'共同参考图':catalogs[id]?.name || (value?.mode==='TEXT'?value.description:
            value?.mode==='KEEP'?'保留原样':value?'AI 设计':source?'沿用原图':input.template?'沿用模板':'AI 设计');
        if(!uses[id] && value)changes.push(label+' · '+name);
        return {id,label,value:name,url:uses[id]?commonUrl:catalogs[id]?.url||''};
    });
    groups.push({title:'共同画面',roleKey:'',rows});
    if(input.common)changes.push('参考图片 · '+input.common.uses.map(k=>useLabels[k]).join('、'));
    if(!uses.COMPOSITION && (input.composition==='PORTRAIT'||input.composition==='FULL_BODY'))
        changes.push('构图 · '+styleOptions.composition[input.composition]);
    return {groups,changes,names:names.join('、')};
}

// Only restore fields owned by the edit. Task progress and history continue
// updating independently while the bottom sheet is open.
export function panelSnapshot<T extends EditorData>(data:T){
    const fields=['input','profile','editing','order','members','photoCount','catalogs','catalogWarnings',
        'positions','options','frameOptions','customPreference','outputUnavailable','ownerId','categoryId',
        'uses','commonUrl','showCommon','selectedDresses','ownerNames','fixed','uploads','reference','hairRef','outfitRef',
        'notice','error','faces','summary','cover','preview','previewInput','previewFrame','previewPhotos','mappings','needsPreview'];
    return Object.fromEntries(Object.entries(data).filter(([key])=>fields.includes(key)));
}
