import { displayUrl } from '../lib/files';
import { catalogDetail } from './catalog';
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

export function sourceOf(form:StudioForm):StudioSource | null {
    if (form.template) return {kind:'TEMPLATE',...form.template};
    if (form.scene?.mode === 'CATALOG') return {kind:'SCENE',key:form.scene.key,version:form.scene.version};
    if (form.pose?.mode === 'CATALOG') return {kind:'POSE',key:form.pose.key,version:form.pose.version};
    return null;
}

export async function readCatalog(form:StudioForm) {
    const source = sourceOf(form);
    if (!source) return null;
    const empty = {kind:source.kind, name:'图库素材', url:'', participants:[] as number[], presets:{} as Record<string,string>};
    try {
        const item = await catalogDetail(source.kind,source.key);
        if (item.kind !== source.kind || item.key !== source.key || item.version !== source.version || item.availability !== 'AVAILABLE')
            return {...empty, warning:'素材已更新或下架，请移除或回图库重选。'};
        const url = item.image ? await displayUrl(item.image.url,'DISPLAY').catch(()=>'') : '';
        return {kind:item.kind, name:item.name, participants:item.participants, presets:item.presets, warning:'', url};
    } catch {
        return {...empty, warning:'素材暂不可用，请下拉刷新、移除或回图库重选。'};
    }
}

// Keep explicit overrides on every role, including inactive editors in a restored draft.
export function detachCatalog(form:StudioForm, personId:string):StudioForm {
    if (!form.template) return {...form,
        ...(form.scene?.mode === 'CATALOG' && {scene:null}),
        ...(form.pose?.mode === 'CATALOG' && {pose:null})};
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
