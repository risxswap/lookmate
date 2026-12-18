import { recordUse } from '../../features/recommendation';
import { roundData, roundMethods } from '../../features/studio-rounds';
import { createEditingDraft, findSourceDraft } from '../../features/studio-drafts';
import { titles,tools,materialPatch,selections,summarize,panelSnapshot,type Looks,type Tool } from '../../features/studio-editor';
import { rememberMaterial, type Material } from '../../features/studio-recent';
import { readSource } from '../../features/studio-source';
import { openCatalog } from '../../features/catalog';
import { applyCatalog, detachCatalog, readCatalogs, emptyCatalogs, selectedCatalogs, validateCatalogs, catalogWarnings,
    pickerPath, posePositions, type StudioSource } from '../../features/studio-catalog';
import { ApiError } from '../../lib/request';
import { currentPersonId, currentPersonScope } from '../../lib/current-person';
import { type PhotoAngle } from '../../lib/person-photos';
import { action, owner, samePerson, value, id, type Event } from '../../features/page';
import { confirm, errorMessage } from '../../lib/ui';
import { api, list } from '../../lib/api';
import { PagedList } from '../../features/account-list';
import { chooseAndUpload, loadCovers, forgetFileImage } from '../../lib/files';
import { beginSubmission, createDraft, finishSubmission, openDraft, pendingFor, removeDraft, updateDraft, type StudioDraft, type StudioPending } from '../../features/studio-drafts';
import { studioApi, type StudioSubmission } from '../../features/studio-api';
import { dictionaries, presetScenes } from '../../types/api';
import { initial, variations, type Variation, validateOutput, studioInput, entryNames, styleOptions, castOf, editLook, type Use, type StudioForm, type StudioInput, type StyleKey } from '../../features/studio';
import type { DesignType, Profile, Dress, Category, Outfit } from '../../types/api';
import { peopleApi, type Person } from '../../lib/people';
import { displayFrame, studioCapabilities, studioPreview, type StudioCapabilities, type StudioPreview } from '../../features/studio-preview';
import { addMember, removeMember, assignmentRows, castLabels, exchange, frameOptions, gazeOptions,
    readLook, readPerson, referenceOptions, referenceState, toggleUse, type Profiles } from '../../features/studio-cast';
import { dressChoice, fileThumb, fixedChoice, replaceReference, wardrobePath,
    type DressChoice, type FixedChoice, type ReferenceChoice, type Uploads } from '../../features/studio-style';

const photoAngles: Record<PhotoAngle, string> = {
    PORTRAIT: '正面头像照', FULL_BODY: '正面全身照', LEFT_FACE: '左侧脸', RIGHT_FACE: '右侧脸',
    SIDE_BODY: '侧面全身', SUPPLEMENT: '补充照片'
};

type PreferenceField = 'occasion' | 'style';
const designPreferences: { key: PreferenceField; label: string; options: string[]; placeholder: string }[] = [
    { key: 'occasion', label: '穿着场合', options: presetScenes.slice(0, 3), placeholder: '输入穿着场合' },
    { key: 'style', label: '风格', options: [dictionaries.styles.MINIMAL, dictionaries.styles.CASUAL, dictionaries.styles.RETRO], placeholder: '输入你想尝试的风格' }
];

function markDresses(choices: DressChoice[], picked: DressChoice[]) {
    const ids = new Set(picked.map(item => item.id));
    return choices.map(item => ({ ...item, selected: ids.has(item.id) }));
}

const noPreview = {previewFrame:null as StudioPreview['frame'] | null,preview:null as StudioPreview | null, previewInput:null as StudioInput | null,
    previewPhotos:[] as {label:string; url:string; roleKey:string; fileId:string}[],
    mappings:[] as ReturnType<typeof assignmentRows>, needsPreview:false};
const inherit = {id:'TEMPLATE',label:'沿用模板'};
const options = Object.fromEntries(Object.entries(styleOptions).map(([key, group]) =>
    [key, Object.entries(group).map(([id, label]) => ({id, label}))]));

const inheritSource = {id:'SOURCE',label:'沿用原图'};
function inheritedOptions(choice:typeof inherit, includeLook = true) {
    return Object.fromEntries(Object.entries(options).map(([key,group]) =>
        [key, key === 'composition' || (includeLook && ['hair','clothing'].includes(key)) ? [choice,...group] : group]));
}
const templateOptions = inheritedOptions(inherit);

Page({
    ...roundMethods,
    panelStart:null as Record<string,unknown>|null,
    looks:{} as Looks,
    savedLooks:{} as Looks,
    reloadReceipt:false,
    scope: '',
    disposed: false,
    visible: true,
    dressList: null as PagedList<Dress> | null,
    ownerList: null as PagedList<Person> | null,
    outfitList: null as PagedList<Outfit> | null,
    draft: null as StudioDraft | null,
    resumeId: '',
    pickerRead: 0,
    profiles:{} as Profiles,
    counts:{} as Record<string,number>,
    entryReference: {} as Record<string, string | undefined>,
    data: {
        ...roundData,
        tools,titles,tool:'' as Tool|'',ahead:0,detailsOpen:false,taskOpen:false,
        cover:{url:'',label:'',name:''},faces:{} as Record<string,string>,
        summary:{groups:[],changes:[],names:''} as ReturnType<typeof summarize>,
        hairRef:null as ReferenceChoice|null,outfitRef:null as ReferenceChoice|null,
        entryNames, mode: 'OVERALL' as DesignType, input: initial('OVERALL'), profile: null as Profile | null,
        variations, variationOptions:Object.entries(variations).map(([id,item])=>({id,label:item.label})), outputUnavailable:false,
        ...noPreview, options, styleOptions, frameOptions, gazeOptions, referenceOptions,
        source:null as Awaited<ReturnType<typeof readSource>>['source'],
        catalogs:emptyCatalogs, catalogWarnings:catalogWarnings(emptyCatalogs,1),
        positions:[] as ReturnType<typeof posePositions>,
        directions:[{id:'scene',label:'场景',use:'SCENE',placeholder:'如 靠窗的咖啡店，午后阳光'},
            {id:'pose',label:'动作',use:'POSE',placeholder:'如 一人坐在窗前，另一人靠在桌旁'}],
        members:[] as ReturnType<typeof castLabels>, editing:'p1', order:0, adding:false, memberRefreshing:false,
        available:[] as Person[], ownerError:'', notice:'', commonUrl:'', uses:{} as Record<string,boolean>,
        originPerson:'', originName:'', showCommon:false,
        capabilities: null as StudioCapabilities | null, photoCount:0, uploads:{} as Uploads,
        fixed:null as FixedChoice | null, outfits:[] as FixedChoice[], outfitMore:false, outfitsOpen:false, outfitError:'',
        owners:[] as Person[], ownerNames:{} as Record<string,string>, ownerId:'', ownerMore:false, categories:[] as Category[], categoryId:'',
        designPreferences, customPreference: { occasion: false, style: false }, focusPreference: '',
        reference: null as ReferenceChoice | null,
        dresses: [] as (DressChoice & { selected: boolean })[], selectedDresses: [] as DressChoice[], dressMore: false, dressLoaded: false,
        stagedDresses: null as DressChoice[] | null, dressRefreshing: false, dressError: '', dressRetryRefresh: false, keyboardOpen: false,
        busy: false, error: '', ready: false, pending: false, notFound: false, acceptedId: ''
    },
    taskVisibility(e:Event){this.setData({taskOpen:!!e.detail.visible});},
    taskProgress(e:WechatMiniprogram.CustomEvent<{ahead:number}>) {
        if (!samePerson(this)) return;
        this.setData({ahead:e.detail.ahead});
        if (this.data.ready) this.syncRounds();
    },
    refreshEditor() {
        const data=this.data;
        const {input,editing,catalogs,commonUrl,faces,profile}=data;
        if(!data.ready || !profile)return;
        this.looks[editing]={hairRef:data.hairRef,outfitRef:data.outfitRef,reference:data.reference,
            uploads:data.uploads,ownerNames:data.ownerNames,fixed:data.fixed,selectedDresses:data.selectedDresses};
        const visual=catalogs.TEMPLATE?.url ? {url:catalogs.TEMPLATE.url,label:'模板示例',name:catalogs.TEMPLATE.name}
            : commonUrl?{url:commonUrl,label:'参考图片',name:'已上传参考图'}
            : data.reference?.url?{url:data.reference.url,label:'造型参考',name:data.reference.name}
            : catalogs.SCENE?.url?{url:catalogs.SCENE.url,label:'场景参考',name:catalogs.SCENE.name}
            : catalogs.POSE?.url?{url:catalogs.POSE.url,label:'动作参考',name:catalogs.POSE.name}
            : {url:faces[profile.id]||'',label:'人物照片',name:profile.displayName||data.members[data.order]?.name||'当前人物'};
        this.setData({summary:summarize(data,this.looks),cover:visual});
    },
    showCover(){
        const url=this.data.cover.url;
        if(url && samePerson(this))wx.previewImage({urls:[url],current:url});
    },
    async openPanel(e:Event){
        const key=e.currentTarget.dataset.role;
        const tool=id(e) as Tool;
        if(!samePerson(this)||!this.data.ready||this.data.busy||this.data.pending||(this.data.preview && tool!=='output')||!titles[tool])return;
        if(!this.panelStart){
            this.panelStart=panelSnapshot(this.data);
            this.savedLooks={...this.looks};
        }
        if(key && this.data.members.some(m=>m.roleKey===key) && key!==this.data.editing){
            const {input}=this.data;
            await action(this,()=>this.displayPerson(editLook(input,castOf(input,currentPersonId()),key)));
            if(!samePerson(this))return;
            if(key!==this.data.editing){
                if(!this.data.tool)this.panelStart=null;
                return;
            }
        }
        this.refreshEditor();
        this.setData({tool,focusPreference:'',error:'',...(this.data.preview?noPreview:{})});
    },
    cancelPanel(e?:Event){
        if(e?.detail?.visible || this.data.busy || !this.panelStart || !samePerson(this))return;
        this.pickerRead++;
        const before=this.panelStart;
        this.panelStart=null;
        this.looks=this.savedLooks;
        this.setData({...before,tool:'',stagedDresses:null,outfitsOpen:false,dressLoaded:false,keyboardOpen:false});
        this.refreshEditor();
    },
    applyPanel(){
        const {input,originPerson}=this.data;
        if(!this.panelStart || this.data.busy || !samePerson(this) || !this.draft)return;
        if(this.data.tool==='reference' && input.common && !input.common.uses.length){
            this.setData({error:'请选择至少一项参考用途或移除参考图'});return;
        }
        if(this.data.tool==='reference' && !input.common && input.referenceMode)this.change({referenceMode:false});
        const fromPreview=!!this.panelStart.preview;
        const previous=this.panelStart.input as StudioForm;
        if(fromPreview && input.output.count===previous.output.count && input.output.variation===previous.output.variation)
            return this.cancelPanel();
        const start=selections(previous,originPerson);
        try {
            this.draft=updateDraft(this.draft,this.data.input);
        }catch(error){
            this.setData({error:'草稿未保存。'+errorMessage(error)});return;
        }
        this.pickerRead++;
        this.panelStart=null;
        this.refreshEditor();
        this.setData({tool:'',error:'',keyboardOpen:false});
        const changed=selections(input,originPerson).filter(({kind,key,version,personId})=>
            !start.some(s=>s.personId===personId && s.kind===kind && s.key===key && s.version===version));
        for(const personId of new Set(changed.map(item=>item.personId))) {
            void recordUse(personId,changed.filter(item=>item.personId===personId));
        }
        for(const {kind,key,version,personId} of changed){
            try {rememberMaterial(kind,key,version,personId);}
            catch {this.setData({notice:'设置已保留，最近使用未能更新。'});}
        }
        if(fromPreview)return this.previewDesign();
    },
    async chooseMaterial(e:WechatMiniprogram.CustomEvent<Material>){
        const item=e.detail;
        const {input,tool,uses}=this.data;
        if(!samePerson(this) || this.data.busy || !this.panelStart || tool!==item.kind || !item.key || !item.version)return;
        const use=item.kind==='OUTFIT'?'CLOTHING':item.kind;
        if(uses[use] && (use==='CLOTHING'||use==='HAIR'))return;
        if(item.kind==='SCENE'||item.kind==='POSE'){
            const field=item.kind==='SCENE'?'scene':'pose';
            if(input[field]?.mode==='CATALOG' && input[field].key===item.key && input[field].version===item.version && !uses[use])return;
            await action(this,async()=>{
                const next={...input,...materialPatch(input,item)};
                const catalog=await readCatalogs({...initial('OVERALL'),[field]:next[field]});
                if(!samePerson(this))return;
                const kind=field==='scene'?'SCENE':'POSE';
                const warning=catalogWarnings(catalog,this.data.members.length)[kind];
                if(warning)throw new Error(warning);
                const patch=uses[use] ? input.common?.uses.length===1
                    ? {common:null,referenceMode:false} : toggleUse(input,use) : {};
                this.setData({catalogs:{...this.data.catalogs,[kind]:catalog[kind]},...(patch.common===null?{commonUrl:'',showCommon:false}:{})});
                this.updateInput({...patch,[field]:next[field]});
            });
        } else {
            const ref={url:item.url,name:item.name,warning:''};
            const {uploads,hairRef}=this.data;
            if(!this.change(materialPatch(input,item)))return;
            if(item.kind==='HAIR')this.setData({reference:ref,hairRef:ref,uploads:uploads.CLOTHING?{CLOTHING:uploads.CLOTHING}:{}});
            else this.setData({reference:hairRef||ref,outfitRef:ref,fixed:null,uploads:uploads.HAIR?{HAIR:uploads.HAIR}:{}});
            if(!item.url)void this.fillMaterialCover(e);
        }
    },
    async fillMaterialCover(e:WechatMiniprogram.CustomEvent<Pick<Material,'key'|'version'|'kind'>>){
        const item=e.detail;
        // Capture the tile's download before applying the selection unmounts the panel.
        const {editing,profile}=this.data;
        const url=await this.selectComponent?.('#materials')?.pendingCover(item.key);
        if(!url || !samePerson(this) || editing!==this.data.editing || profile?.id!==this.data.profile?.id)return;
        const {input,hairRef,outfitRef}=this.data;
        const hair=item.kind==='HAIR';
        const selected=hair?hairRef:outfitRef;
        if(!selected || selected.url || (hair?input.hairstyleId:input.outfitInspirationId)!==item.key
            || (hair?input.hairstyleVersion:input.outfitInspirationVersion)!==item.version)return;
        const ref={...selected,url};
        this.setData(hair?{hairRef:ref,reference:ref}:{outfitRef:ref,reference:hairRef||ref});
        if(!this.panelStart)this.refreshEditor();
    },
    toggleDetails(){this.setData({detailsOpen:!this.data.detailsOpen});},
    onLoad(q: Record<string, string | undefined>) {
        this.panelStart=null;
        this.setData({ready:false,tool:'',acceptedId:'',pending:false,notice:''});
        this.scope = currentPersonScope();
        if (q.personId && q.personId !== currentPersonId()) {
            wx.reLaunch({ url: '/pages/design/index' });
            return;
        }
        const mode = q.mode === 'HAIRSTYLE' || q.mode === 'OUTFIT' ? q.mode : 'OVERALL';
        this.dressList = new PagedList<Dress>();
        this.ownerList = new PagedList<Person>();
        this.outfitList = new PagedList<Outfit>();
        this.resumeId = q.draftId || '';
        this.draft = null;
        const {referenceId,referenceVersion,catalogKind,catalogKey,catalogVersion,preview} = q;
        this.entryReference = {sourceGroupId:q.sourceGroupId,sourceShotId:q.sourceShotId,referenceId,referenceVersion,catalogKind,catalogKey,catalogVersion,preview};
        this.profiles = {};
        this.counts = {};
        this.setData({ mode, ownerId: currentPersonId(), originPerson:currentPersonId(),
            adding:!q.draftId && q.group === '1', showCommon:!q.draftId && q.origin === 'REFERENCE' });
        wx.setNavigationBarTitle({ title: '形象设计' });
        return this.load();
    },
    onShow() {
        this.visible = true;
        this.pickerRead++;
        if (!samePerson(this)) {
            this.setData({ ready: false, stagedDresses: null, ...noPreview });
            wx.reLaunch({ url: '/pages/design/index' });
        } else if(this.panelStart){
            // Photo management is persisted separately from local design changes.
            if(!this.data.busy && this.data.tool==='person' && this.data.profile?.id===currentPersonId()){
                return action(this,async()=>{
                    const {profile,count,coverId}=await readPerson(currentPersonId());
                    const url=coverId?await fileThumb(coverId):'';
                    if(!samePerson(this)||!this.panelStart)return;
                    this.profiles[profile.id]=profile;
                    this.counts[profile.id]=count;
                    const faces={...this.data.faces,[profile.id]:url};
                    this.setData({profile,photoCount:count,faces});
                    this.panelStart.faces=faces;
                    if((this.panelStart.profile as Profile).id===profile.id)
                        Object.assign(this.panelStart,{profile,photoCount:count});
                    this.refreshEditor();
                });
            }
            // Full gallery and media picker return into a still-uncommitted edit.
            if(!this.data.busy && this.data.tool && ['POSE','SCENE'].includes(this.data.tool)){
                return action(this,async()=>{
                    const catalogs=await readCatalogs(this.data.input);
                    if(samePerson(this))this.setData({catalogs,catalogWarnings:catalogWarnings(catalogs,this.data.members.length),
                        positions:posePositions(this.data.input,catalogs.POSE,this.data.members)});
                });
            }
        }
        else if (this.data.ready || this.data.pending) return this.load();
    },
    async onPullDownRefresh() {
        try {
            if (this.data.adding && this.data.ready) await this.refreshMembers();
            else if (!this.panelStart && this.data.stagedDresses === null) await this.load();
        } finally {
            wx.stopPullDownRefresh();
        }
    },
    onHide() {
        this.visible = false;
        this.persist();
    },
    onUnload() {
        this.persist();
        this.disposed = true;
    },
    async load() {
        if (this.panelStart) return;
        let direct = false;
        await action(this, async () => {
            if (!samePerson(this)) return;
            this.setData(noPreview);
            const account = await owner();
            if (!account || !samePerson(this)) return;
            const draft = this.draft ?? (this.resumeId ? openDraft(account, currentPersonId(), this.resumeId) : findSourceDraft(account,currentPersonId(),this.entryReference));
            const pending = draft && pendingFor(draft);
            if (draft && pending) {
                this.draft = draft;
                this.setData({ready:false, pending:true});
                await this.lookupSubmission(pending);
                return;
            }
            const mode = draft?.form.designType ?? this.data.mode;
            let input = { ...initial(mode), ...(!this.data.roundSwitching && this.data.ready && this.draft ? this.data.input : draft?.form) };
            if (!draft) input = applyCatalog(input,this.entryReference);
            const {input:prepared,source} = await readSource(input,this.entryReference).catch(error=>{
                if (samePerson(this) && !this.data.roundSwitching) this.setData({ready:false,source:null});
                throw error;
            });
            if (!samePerson(this)) return;
            input = prepared;
            let members = castOf(input,currentPersonId());
            const [results, capabilities, catalogs] = await Promise.all([
                Promise.all(members.map(person => readPerson(person.personId).catch(error=>{
                    if ((draft || source) && error instanceof ApiError && ['PERSON_NOT_FOUND','ACTION_NOT_ALLOWED'].includes(error.detail.code)) return null;
                    throw error;
                }))), studioCapabilities(), readCatalogs(input)
            ]);
            if (!samePerson(this)) return;
            const libraries = results.filter(item=>item !== null);
            const missing = members.filter((_,index)=>!results[index]);
            if (missing.length) {
                if(!this.data.roundSwitching)this.setData({ready:false});
                const positions = missing.map(member=>members.indexOf(member) + 1).join('、');
                if (!libraries.length || !await confirm('第' + positions + '位人物不可用。移除后会保留其他人物与共同画面。', '移除失效人物？'))
                    throw new Error('草稿已保留，请先在「我的」中恢复不可用的人物后重新加载。');
                if (!samePerson(this)) return;
                for (const member of missing) {
                    input = removeMember(input,members,member.roleKey).form;
                    members = castOf(input,currentPersonId());
                }
            }
            capabilities.outputCounts = [1,2,4,6].filter(n=>capabilities.outputCounts.includes(n));
            if (!capabilities.outputCounts.includes(1) || !capabilities.ratios.includes('3:4') || capabilities.maxParticipants < 1)
                throw new Error('当前暂不支持 3:4 设计，请稍后重试');
            if (!samePerson(this)) return;
            this.profiles = Object.fromEntries(libraries.map(item=>[item.profile.id,item.profile]));
            this.counts = Object.fromEntries(libraries.map(item=>[item.profile.id,item.count]));
            const { referenceId, referenceVersion } = this.entryReference;
            if (!draft && referenceId && mode === 'HAIRSTYLE') {
                Object.assign(input, { hairstyleId: referenceId, hairstyleVersion: referenceVersion, useReferenceHairColor: false });
            } else if (!draft && referenceId && mode === 'OUTFIT') {
                Object.assign(input, { clothing:{mode:'WARDROBE'}, outfitInspirationId: referenceId, outfitInspirationVersion: referenceVersion });
            }
            const [commonUrl,faces,otherLooks]=await Promise.all([
                input.common ? fileThumb(input.common.fileId) : '',
                Promise.all(libraries.map(async item=>[item.profile.id,item.coverId?await fileThumb(item.coverId):''] as const)),
                Promise.all(members.filter(m=>m.roleKey!==(input.editing||'p1')).map(async m=>
                    [m.roleKey,await readLook({...input,...m.look},m.personId)] as const))
            ]);
            if (!samePerson(this)) return;
            this.looks=Object.fromEntries(otherLooks);
            this.setData({faces:Object.fromEntries(faces)});
            this.draft = draft ?? createDraft(account, currentPersonId(), input);
            // Opening the reference picker is navigation. Only a confirmed photo
            // and its uses belong in the draft.
            const openReference=!draft && this.data.showCommon;
            const autoPreview = !draft && input.template && this.entryReference.preview === '1';
            this.entryReference = {};
            const customPreference = { occasion: false, style: false };
            for (const { key, options } of designPreferences) {
                customPreference[key] = !!input[key] && !options.includes(input[key]);
            }
            this.setData({mode, source, capabilities, outputUnavailable:!capabilities.outputCounts.includes(input.output.count), catalogs, options:input.template ? templateOptions : options,
                frameOptions:source ? [inheritSource,...frameOptions] : input.template ? [inherit,...frameOptions] : frameOptions, customPreference, focusPreference:'', pending:false, notFound:false,
                commonUrl, showCommon:!!input.referenceMode || !!input.common || this.data.showCommon});
            await this.displayPerson(input);
            if (!samePerson(this)) return;
            this.syncRounds();
            if(openReference){
                this.panelStart=panelSnapshot(this.data);
                this.savedLooks={...this.looks};
                this.setData({tool:'reference'});
            }
            if (missing.length) this.setData({notice:'已移除不可用的人物，请核对视线与参考图分配。'});
            if (this.data.adding && capabilities.maxParticipants > members.length) await this.fetchMembers(true);
            else this.setData({adding:false});
            if (autoPreview && !catalogs.TEMPLATE?.warning && !this.data.adding) {
                if (!this.data.photoCount) this.setData({notice:'请先给出镜人物添加照片，再预览模板。'});
                else direct = true;
            }
        });
        if(this.reloadReceipt && samePerson(this)){
            this.reloadReceipt=false;
            await this.load();
            return;
        }
        if (direct && samePerson(this) && this.visible) await this.previewDesign();
    },
    async displayPerson(input:StudioForm) {
        const members = castOf(input,currentPersonId());
        const editing = input.editing || 'p1';
        const order = members.findIndex(member=>member.roleKey === editing);
        const profile = this.profiles[members[order].personId];
        if (!profile.currentMeasurementId && input.useMeasurements) input={...input,useMeasurements:false};
        const look = await readLook(input,profile.id);
        if (!samePerson(this)) return;
        const original = this.data.source?.members.some(m=>m.roleKey === editing && m.personId === profile.id);
        const labels = castLabels(members,this.profiles);
        const positions = posePositions(input,this.data.catalogs.POSE,labels);
        if (positions.length && input.pose?.mode === 'CATALOG')
            input = {...input,pose:{...input.pose,roleOrder:positions.map(row=>row.roleKey)}};
        this.setData({...noPreview,...look,input,profile,editing,order,ready:true,
            positions,catalogWarnings:catalogWarnings(this.data.catalogs,labels.length),
            ...(input.source && {options:inheritedOptions(inheritSource,original)}),
            members:labels,photoCount:this.counts[profile.id],originName:this.profiles[this.data.originPerson]?.displayName || '',
            uses:referenceState(input),stagedDresses:null,
            ...(profile.id !== this.data.profile?.id ? {ownerId:profile.id,categoryId:''} : {}),
            dressLoaded:false,dresses:[],dressError:'',outfits:[],outfitsOpen:false,outfitError:'',notice:''});
        this.refreshEditor();
        this.persist();
    },
    async openMembers() {
        if (!samePerson(this) || this.data.busy || this.data.members.length >= (this.data.capabilities?.maxParticipants ?? 1)) return;
        this.setData({adding:true});
        await this.refreshMembers();
    },
    closeMembers(e?:Event) {
        if (!e?.detail.visible && !this.data.busy) this.setData({adding:false});
    },
    refreshMembers() {
        return action(this,async()=>{
            this.setData({memberRefreshing:true});
            try { await this.fetchMembers(true); }
            finally { if (samePerson(this)) this.setData({memberRefreshing:false}); }
        });
    },
    nextMembers() {
        if (this.data.ownerMore) return action(this,()=>this.fetchMembers(false), 'moreMembers');
    },
    async fetchMembers(refresh:boolean) {
        this.setData({ownerError:''});
        try {
            await this.fetchOwners(refresh);
            if (!samePerson(this)) return;
            const selected = new Set(this.data.members.map(m=>m.personId));
            this.setData({available:this.data.owners.filter(person=>!selected.has(person.id))});
        } catch (error) {
            if (samePerson(this)) this.setData({ownerError:errorMessage(error)});
        }
    },
    async includePerson(e:Event) {
        const personId = id(e);
        if (!this.data.adding || !samePerson(this) || !this.data.available.some(p=>p.id === personId)) return;
        await action(this,async()=>{
            const {input,capabilities} = this.data;
            const members = castOf(input,currentPersonId());
            if (!capabilities || members.length >= capabilities.maxParticipants || members.some(m=>m.personId === personId)) return;
            const {profile,count,coverId} = await readPerson(personId);
            if (!samePerson(this)) return;
            const avatar=coverId?await fileThumb(coverId):'';
            if(samePerson(this))this.setData({faces:{...this.data.faces,[personId]:avatar}});
            if (!samePerson(this)) return;
            this.profiles[personId] = profile;
            this.counts[personId] = count;
            await this.displayPerson(addMember(input,members,personId));
            if (samePerson(this)) this.setData({adding:false, notice:input.assignments?.length ? '请再次预览并核对新增人物的参考分配。' : ''});
        });
    },
    async selectPerson(e:Event) {
        const key = id(e);
        if (!samePerson(this) || key === this.data.editing || !this.data.members.some(m=>m.roleKey===key)) return;
        this.refreshEditor();
        const input = this.data.input;
        await action(this,()=>this.displayPerson(editLook(input,castOf(input,currentPersonId()),key)));
    },
    movePerson(e:Event) {
        const {input,order} = this.data;
        const members = castOf(input,currentPersonId());
        const next = order + (id(e) === 'left' ? -1 : 1);
        if (!members[next]) return;
        [members[next],members[order]] = [members[order],members[next]];
        const labels = castLabels(members,this.profiles);
        if (this.change(editLook(input,members,this.data.editing)))
            this.setData({members:labels, order:next, positions:posePositions(input,this.data.catalogs.POSE,labels)});
    },
    async excludePerson() {
        const {input,editing} = this.data;
        const members = castOf(input,currentPersonId());
        if (!samePerson(this) || members.length <= 1) return;
        await action(this,async()=>{
            const {form,reset} = removeMember(input,members,editing);
            await this.displayPerson(form);
            if (samePerson(this)) this.setData({notice:(reset ? '看向已移除人物的视线已恢复为自然。' : '') +
                (input.assignments?.length ? '请重新预览，核对参考图的对应关系。' : '')});
        });
    },
    clearCatalog(e:Event) {
        const kind = id(e);
        if (kind !== 'SCENE' && kind !== 'POSE' && kind !== 'TEMPLATE') return;
        if (!samePerson(this) || this.data.busy || !this.data.catalogs[kind]) return;
        if (this.change(detachCatalog(this.data.input,currentPersonId(),kind)) && kind === 'TEMPLATE')
            this.setData({options,frameOptions});
    },
    reselectCatalog() {
        if (!samePerson(this) || this.data.busy || !this.data.catalogs.TEMPLATE) return;
        this.persist();
        openCatalog('TEMPLATE');
    },
    pickCatalog(e:Event) {
        const kind = id(e);
        if ((kind !== 'SCENE' && kind !== 'POSE') || !samePerson(this) || !this.data.ready || this.data.busy || !this.draft) return;
        const {members, catalogs, uses} = this.data;
        const read = ++this.pickerRead;
        const draft = this.draft;
        wx.navigateTo({
            url:pickerPath(kind,members.length,uses.SCENE ? null : catalogs.SCENE),
            events:{choose:(choice:StudioSource)=>{
                if (read !== this.pickerRead || !samePerson(this) || this.draft !== draft || choice.kind !== kind ||
                    !choice.key || !choice.version) return;
                this.pickerRead++;
                const field = kind === 'SCENE' ? 'scene' : 'pose';
                const current = this.data.input[field];
                if (current?.mode === 'CATALOG' && current.key === choice.key && current.version === choice.version) return;
                this.change({[field]:{mode:'CATALOG',key:choice.key,version:choice.version}});
            }},
            fail:()=>{ if (samePerson(this) && this.pickerRead === read) this.setData({error:'图库打开失败，请重试。'}); }
        });
    },
    assignPosition(e:Event) {
        const {positions, members, input, catalogs, preview} = this.data;
        const from = Number(id(e));
        const role = members[Number(value(e))]?.roleKey;
        const to = positions.findIndex(row=>row.roleKey === role);
        if (!samePerson(this) || this.data.busy || !positions[from] || to < 0 || to === from || input.pose?.mode !== 'CATALOG') return;
        const roleOrder = positions.map(row=>row.roleKey);
        [roleOrder[from],roleOrder[to]] = [roleOrder[to],roleOrder[from]];
        const pose = {...input.pose,roleOrder};
        if (!preview) return this.change({pose});
        const next = {...input,pose};
        this.setData({input:next,positions:posePositions(next,catalogs.POSE,members),needsPreview:true});
        this.persist();
    },
    buildInput() {
        const { input, profile, ready } = this.data;
        if (!profile || !ready || !samePerson(this)) throw new Error('请重新加载人物资料');
        validateCatalogs(input,this.data.catalogs,this.data.members.length);
        if (this.data.hairRef?.warning && !this.data.uses.HAIR) throw new Error(this.data.hairRef.warning);
        if (this.data.outfitRef?.warning && !this.data.uses.CLOTHING) throw new Error(this.data.outfitRef.warning);
        if (!this.data.uses.CLOTHING && this.data.fixed?.warning) throw new Error(this.data.fixed.warning);
        if (!this.data.uses.CLOTHING && this.data.selectedDresses.some(d => d.warning)) throw new Error('必穿衣物已变化，请重新选择');
        if (this.data.members.length > (this.data.capabilities?.maxParticipants ?? 1)) throw new Error('人数超过当前上限，请减少出镜人物');
        validateOutput(input.output,this.data.capabilities?.outputCounts ?? []);
        return studioInput(input, profile, this.profiles);
    },
    persist() {
        if (this.panelStart || this.data.pending || this.data.roundSwitching || !this.data.ready || !samePerson(this) || !this.draft) return;
        try {
            this.draft = updateDraft(this.draft, this.data.input);
        } catch (error) {
            this.setData({error: '草稿未保存。' + errorMessage(error)});
        }
    },
    change(patch: Partial<StudioForm>) {
        if (this.data.busy) return false;
        return this.updateInput(patch);
    },
    updateInput(patch: Partial<StudioForm>) {
        if (!this.data.ready || !samePerson(this)) return false;
        const input = {...this.data.input,...patch};
        const {catalogs, members} = this.data;
        const selected = selectedCatalogs(input,catalogs);
        this.setData({input,uses:referenceState(input),error:'',notice:'',...noPreview,
            ...(('template' in patch || 'pose' in patch || 'scene' in patch) && {catalogs:selected,
                catalogWarnings:catalogWarnings(selected,members.length),positions:posePositions(input,selected.POSE,members)})});
        this.persist();
        return true;
    },
    field(e: Event) {
        this.change({ [id(e)]: value(e) });
    },
    chooseCount(e: Event) {
        const count = Number(id(e));
        if (!this.data.capabilities?.outputCounts.includes(count)) return;
        const output = count === 1 ? {count} : {count, variation:this.data.input.output.variation ?? 'SAME_PLAN' as const};
        if (this.change({output})) this.setData({outputUnavailable:false});
    },
    chooseVariation(e: Event) {
        const variation = id(e) as Variation;
        const count = this.data.input.output.count;
        if (count > 1 && Object.prototype.hasOwnProperty.call(variations, variation)) this.change({output:{count,variation}});
    },
    choosePreference(e: Event) {
        const { key, choice } = e.currentTarget.dataset;
        const group = designPreferences.find(item => item.key === key);
        if (!group || this.data.mode !== 'OVERALL') return;
        const field = group.key;
        const custom = choice === 'custom';
        if (!custom && !group.options.includes(choice)) return;
        const wasCustom = this.data.customPreference[field];
        const openCustom = custom && !wasCustom;
        const current = this.data.input[field] || '';
        let next = current;
        if (!openCustom) next = custom || (!wasCustom && choice === current) ? '' : choice;
        if (!this.change({ [field]: next })) return;
        this.setData({
            customPreference: { ...this.data.customPreference, [field]: openCustom },
            focusPreference: openCustom ? field : ''
        });
    },
    addPhoto() {
        if (!this.data.ready || !samePerson(this)) return;
        if (this.data.profile?.id === currentPersonId()) wx.navigateTo({ url: '/pages/photos/index' });
        else this.setData({notice:'请从首页切换到这位人物后管理照片，本次草稿会保留。'});
    },
    keyboardHeightChanged(e: Event) {
        this.setData({ keyboardOpen: Number(e.detail.height) > 0 });
    },
    keyboardBlurred(e?: Event) {
        const field = e && id(e);
        this.setData({ keyboardOpen: false, ...(field === this.data.focusPreference ? { focusPreference: '' } : {}) });
    },
    measurement(e: Event) {
        const useMeasurements = !!e.detail.value;
        this.change({ useMeasurements: useMeasurements && !!this.data.profile?.currentMeasurementId });
    },
    hairColor(e: Event) {
        this.change({ useReferenceHairColor: !!e.detail.value });
    },
    clearReference(e?:Event) {
        const hair=e?id(e)==='HAIR':!!this.data.input.hairstyleId;
        if(hair){
            if(this.change({hairstyleId:null,hairstyleVersion:null,useReferenceHairColor:false}))
                this.setData({hairRef:null,reference:this.data.outfitRef});
        }else if(this.change({outfitInspirationId:null,outfitInspirationVersion:null}))
            this.setData({outfitRef:null,reference:this.data.hairRef});
    },
    referenceImageError() {
        const {tool,hairRef,outfitRef}=this.data;
        if(tool==='HAIR' && hairRef)this.setData({hairRef:{...hairRef,url:''}, reference:{...hairRef,url:''}});
        if(tool==='OUTFIT' && outfitRef)this.setData({outfitRef:{...outfitRef,url:''},reference:hairRef||{...outfitRef,url:''}});
    },
    async chooseStyle(e: Event) {
        const key = e.currentTarget.dataset.key as StyleKey;
        const mode = id(e);
        if (!this.data.ready || this.data.busy || !samePerson(this) || !styleOptions[key] ||
            !this.data.options[key]?.some(choice=>choice.id === mode)) return;
        const {input, uploads} = this.data;
        if (key === 'composition') {
            this.change({composition: mode as StudioForm['composition']});
        } else if (key === 'beauty') {
            if (input.beauty.mode !== mode) this.change({beauty:mode === 'CUSTOM'
                ? {mode,description:''} : {mode:mode as 'REAL'|'NATURAL'|'RETOUCH'}});
        } else if (key === 'fill') {
            if (input.clothing.mode === 'WARDROBE') this.change({clothing:{...input.clothing,fillMode:mode as 'AI'|'WARDROBE'}});
        } else if (key === 'hair') {
            if (!input.hairstyleId && input.hair.mode === mode) return;
            this.change({hair:{mode:mode as 'SOURCE'|'TEMPLATE'|'KEEP'|'REFERENCE'|'AI'}, hairstyleId:null, hairstyleVersion:null,
                useReferenceHairColor:false, references:replaceReference(input.references,'HAIR')});
            this.setData({uploads:uploads.CLOTHING ? {CLOTHING:uploads.CLOTHING} : {},
                ...(input.hairstyleId ? {hairRef:null,reference:this.data.outfitRef} : {})});
        } else if (key === 'clothing' && input.clothing.mode !== mode) {
            const clothing: StudioForm['clothing'] = mode === 'FIXED' ? {mode,outfitId:'',revision:''}
                : {mode:mode as 'SOURCE'|'TEMPLATE'|'KEEP'|'REFERENCE'|'AI'|'WARDROBE'};
            this.change({clothing, outfitInspirationId:null, outfitInspirationVersion:null,
                references:replaceReference(input.references,'CLOTHING')});
            this.setData({uploads:uploads.HAIR ? {HAIR:uploads.HAIR} : {}, fixed:null, selectedDresses:[],
                ...(input.outfitInspirationId ? {outfitRef:null,reference:this.data.hairRef} : {})});
            if (mode === 'FIXED') await this.openOutfits();
        }
    },
    describe(e: Event) {
        const key = id(e);
        const description = value(e);
        if (key === 'beauty' && this.data.input.beauty.mode === 'CUSTOM') this.change({beauty:{mode:'CUSTOM',description}});
        if ((key === 'hair' || key === 'clothing') && this.data.input[key].mode === 'AI')
            this.change({[key]:{mode:'AI',description}});
    },
    async uploadReference(e: Event) {
        const use = id(e);
        if (use !== 'HAIR' && use !== 'CLOTHING') return;
        const input = this.data.input;
        if (!samePerson(this) || (use === 'HAIR' ? input.hair : input.clothing).mode !== 'REFERENCE') return;
        await action(this, async () => {
            const [fileId] = await chooseAndUpload(1, 'REFERENCE');
            if (!fileId || !samePerson(this)) return;
            const url = await fileThumb(fileId);
            if (this.updateInput({references:replaceReference(input.references,use,fileId)}))
                this.setData({uploads:{...this.data.uploads, [use]:{fileId,url}}});
        });
    },
    async openOutfits() {
        if (!samePerson(this) || this.data.busy) return;
        this.setData({outfitsOpen:true});
        await action(this, () => this.fetchOutfits(true), 'refreshOutfits');
    },
    closeOutfits(e?: Event) {
        if (!e?.detail.visible) this.setData({outfitsOpen:false});
    },
    async moreOutfits() {
        await action(this, () => this.fetchOutfits(false), 'moreOutfits');
    },
    async nextOutfits() {
        if (this.data.outfitMore && !this.data.outfitError) await this.moreOutfits();
    },
    async fetchOutfits(refresh: boolean) {
        if (!this.outfitList || !samePerson(this)) return;
        try {
            const personId = this.data.profile!.id;
            this.outfitList.selectScope(personId);
            await this.outfitList.load((page:number,size:number)=>list<Outfit>('/people/'+encodeURIComponent(personId)+'/outfits',page,size),refresh);
            if (samePerson(this)) this.setData({outfits:this.outfitList.items.map(fixedChoice),
                outfitMore:this.outfitList.hasMore, outfitError:''});
        } catch (error) {
            if (samePerson(this)) this.setData({outfitError:errorMessage(error)});
        }
    },
    chooseOutfit(e: Event) {
        const fixed = this.data.outfits.find(o => o.id === id(e));
        if (!fixed || fixed.warning || this.data.input.clothing.mode !== 'FIXED') return;
        if (this.change({clothing:{mode:'FIXED',outfitId:fixed.id,revision:fixed.revision}}))
            this.setData({fixed,outfitsOpen:false});
    },
    chooseGaze(e:Event) {
        const key = id(e);
        if (gazeOptions.includes(key)) this.change({gaze:key === '自然' ? '' : key,gazeTargetRoleKey:''});
        else if (this.data.members.some(m=>m.roleKey === key) && key !== this.data.editing)
            this.change({gaze:'',gazeTargetRoleKey:key});
    },
    async uploadCommon() {
        if (!samePerson(this)) return;
        await action(this,async()=>{
            const [fileId] = await chooseAndUpload(1,'REFERENCE');
            if (!fileId || !samePerson(this)) return;
            const commonUrl = await fileThumb(fileId);
            const {common,assignments} = this.data.input;
            if (this.updateInput({common:{...(common ?? {uses:[]}),fileId},
                    assignments:assignments?.filter(ref=>ref.fileId !== common?.fileId) ?? []}))
                this.setData({commonUrl,showCommon:true});
        });
    },
    removeCommon() {
        const {common,assignments} = this.data.input;
        if (this.change({common:null,referenceMode:false,assignments:assignments?.filter(ref=>ref.fileId !== common?.fileId) ?? []}))
            this.setData({commonUrl:'',showCommon:false});
    },
    chooseUse(e:Event) {
        this.change(toggleUse(this.data.input,id(e) as Use));
    },
    sceneMode(e:Event) {
        const sceneMode = id(e);
        const common = this.data.input.common;
        if (common?.uses.includes('SCENE') && (sceneMode === 'PRESERVE' || sceneMode === 'RECREATE'))
            this.change({common:{...common,sceneMode}});
    },
    chooseDirection(e:Event) {
        const key = e.currentTarget.dataset.key;
        const mode = id(e);
        if ((key !== 'scene' && key !== 'pose') || !this.data.frameOptions.some(option=>option.id === mode)) return;
        const use = key === 'scene' ? 'SCENE' : 'POSE';
        const input = this.data.input;
        const patch = !this.data.uses[use] ? {} : input.common?.uses.length === 1
            ? {common:null, referenceMode:false} : toggleUse(input,use);
        if (mode === 'TEXT' && input[key as 'scene'|'pose']?.mode === 'TEXT' && !this.data.uses[use]) return;
        if (this.change({...patch,[key]: mode === 'SOURCE' || mode === 'TEMPLATE' ? null : mode === 'TEXT' ? {mode,description:''} : {mode}}) && patch.common === null)
            this.setData({commonUrl:'',showCommon:false});
    },
    describeDirection(e:Event) {
        const key = id(e);
        if (key === 'scene' || key === 'pose') this.change({[key]:{mode:'TEXT',description:value(e)}});
    },
    assignRole(e:Event) {
        if (!samePerson(this) || this.data.busy || !this.data.preview) return;
        const row = this.data.mappings[Number(id(e))];
        const target = row?.options[Number(value(e))];
        if (!target || row.index === Number(value(e))) return;
        const assignments = exchange(this.data.input.assignments ?? [],row.fileId,row.roleKey,row.use,target.referenceRole);
        this.setData({input:{...this.data.input,assignments},
            mappings:assignmentRows(assignments,this.data.members),needsPreview:true});
        this.persist();
    },
    async previewDesign() {
        if(this.panelStart || !this.data.ready || this.data.pending || !samePerson(this))return;
        this.refreshEditor();
        await action(this, async () => {
            this.setData(noPreview);
            const request:StudioInput = this.buildInput();
            const preview = await studioPreview(request).catch(error => {
                if (samePerson(this) && error instanceof ApiError &&
                    ['VERSION_CONFLICT','PREVIEW_STALE','DRESS_NOT_FOUND','WARDROBE_INCOMPLETE'].includes(error.detail.code)) {
                    this.setData({dressLoaded:false, dresses:[], dressError:''});
                    if (error.detail.code === 'PREVIEW_STALE') this.updateInput({assignments:[]});
                }
                throw error;
            });
            if (!samePerson(this)) return;
            if (!preview.previewToken || preview.participants.length !== request.participants.length ||
                request.participants.some((p,i)=>p.personId !== preview.participants[i].personId || p.roleKey !== preview.participants[i].roleKey))
                throw new Error('预览信息有误，请重新加载');
            if (!preview.output || preview.output.count !== request.output?.count ||
                    preview.output.variation !== request.output.variation)
                throw new Error('预览张数或组图方式不一致，请重新加载');
            if (request.source && (preview.source?.groupId !== request.source.groupId ||
                preview.source.shotId !== request.source.shotId || preview.source.outputFileId !== this.data.source?.fileId))
                throw new Error('原图已变化，请重新加载');
            if (request.template && (preview.template?.key !== request.template.key ||
                    preview.template.version !== request.template.version || !preview.frame ||
                    (!preview.frame.composition && !this.data.uses.COMPOSITION)))
                throw new Error('模板预览有误，请重新加载');
            const assignments = preview.referenceSummary.filter(ref=>ref.roleToken && ref.bindings);
            if (assignments.length || this.data.input.assignments?.length) this.updateInput({assignments});
            const previewInput = this.buildInput();
            const previewPhotos = await Promise.all(preview.participants.flatMap(person=>person.photos.map(async photo =>
                ({roleKey:person.roleKey,fileId:photo.fileId,label:photoAngles[photo.angle],url:await fileThumb(photo.fileId)}))));
            if (samePerson(this)) this.setData({preview,previewInput,previewPhotos,detailsOpen:false,previewFrame:displayFrame(preview,request),
                mappings:assignmentRows(assignments,this.data.members)});
        }, 'preview');
    },
    closePreview(e?: Event) {
        if (!e?.detail.visible && !this.data.busy) this.setData(noPreview);
    },
    async openDressPicker() {
        if (!this.data.ready || this.data.busy ||
            this.data.stagedDresses !== null || !samePerson(this)) return;
        const stagedDresses = this.data.selectedDresses.slice();
        this.setData({ stagedDresses, dresses: markDresses(this.data.dresses, stagedDresses) });
        if (!this.data.dressLoaded && !this.data.dressError) await this.refreshDressPicker();
    },
    closeDressPicker(e?: Event) {
        if (e?.detail?.visible !== true) this.setData({ stagedDresses: null });
    },
    applyDressPicker() {
        const selectedDresses = this.data.stagedDresses;
        if (!selectedDresses) return;
        const current = this.data.input.clothing;
        const fillMode = current.mode === 'WARDROBE' ? current.fillMode ?? 'WARDROBE' : 'WARDROBE';
        const requiredItems = selectedDresses.map(({ownerPersonId,dressId,version}) => ({ownerPersonId,dressId,version}));
        if (!this.change({clothing:{mode:'WARDROBE',fillMode,requiredItems}})) return;
        this.setData({ selectedDresses, stagedDresses: null });
    },
    async refreshDressPicker() {
        if (this.data.stagedDresses === null || this.data.busy) return;
        await action(this, async () => {
            this.setData({ dressRefreshing: true });
            try {
                const results = await Promise.allSettled([this.fetchDresses(true), this.fetchOwners(true),
                    api.categories().then(categories => { if (samePerson(this)) this.setData({categories}); })]);
                for (const result of results) if (result.status === 'rejected') throw result.reason;
            } finally {
                this.setData({ dressRefreshing: false });
            }
        });
    },
    async nextDressPage() {
        if (this.data.stagedDresses !== null && this.data.dressMore && !this.data.dressError) await this.moreDresses();
    },
    async moreOwners() {
        await action(this, () => this.fetchOwners(false));
    },
    async fetchOwners(refresh: boolean) {
        if (!this.ownerList || !samePerson(this)) return;
        await this.ownerList.load(peopleApi.list, refresh);
        if (!samePerson(this)) return;
        const owners: Person[] = this.ownerList.items;
        const ownerNames = {...this.data.ownerNames, ...Object.fromEntries(owners.map(p => [p.id,p.name]))};
        this.setData({owners, ownerNames, ownerMore:this.ownerList.hasMore});
    },
    async filterDresses(e: Event) {
        if (this.data.busy || !samePerson(this)) return;
        const owner = e.currentTarget.dataset.key === 'owner';
        const key = id(e);
        if (owner && key !== this.data.profile?.id && !this.data.owners.some(p => p.id === key)) return;
        if (!owner && key && !this.data.categories.some(c => c.id === key)) return;
        this.setData({...(owner ? {ownerId:key} : {categoryId:key}), dresses:[], dressMore:false, dressLoaded:false});
        await action(this, () => this.fetchDresses(true));
    },
    async fetchDresses(refresh: boolean) {
        const dressList: PagedList<Dress> | null = this.dressList;
        if (!dressList || !samePerson(this)) return;
        this.setData({ dressError: '' });
        try {
            const {ownerId, categoryId} = this.data;
            dressList.selectScope(ownerId + ':' + categoryId);
            await dressList.load((page,size) => list<Dress>(wardrobePath(ownerId), page, size, {categoryId}), refresh);
            if (!samePerson(this)) return;
            const previous = new Map(this.data.dresses.map(dress => [dress.coverFileId, dress.url]));
            const choices = dressList.items.map(dress => {
                const row = dressChoice(dress);
                const url = previous.get(row.coverFileId) || '';
                return { ...row, url, coverLoading: !!row.coverFileId && !url };
            });
            this.setData({
                dresses: markDresses(choices, this.data.stagedDresses ?? this.data.selectedDresses),
                dressMore: dressList.hasMore, dressLoaded: true, dressRetryRefresh: false
            });
            const ids = choices.filter(row => row.coverLoading).map(row => row.coverFileId!);
            void loadCovers(ids, () => samePerson(this) && dressList === this.dressList,
                (fileId, url) => this.updateDressCover(fileId, url));
        } catch (error) {
            if (error instanceof ApiError && error.detail.code === 'ACCOUNT_CHANGED') throw error;
            if (!samePerson(this)) return;
            this.setData({ dressError: errorMessage(error), dressRetryRefresh: refresh });
        }
    },
    updateDressCover(fileId: string, url: string, failedPath?: string) {
        const patch: Record<string, unknown> = {};
        for (const key of ['dresses', 'selectedDresses', 'stagedDresses'] as const) {
            this.data[key]?.forEach((row, index) => {
                if (row.coverFileId !== fileId || (failedPath ? row.url !== failedPath : !row.coverLoading)) return;
                patch[key + '[' + index + '].url'] = url;
                patch[key + '[' + index + '].coverLoading'] = false;
            });
        }
        if (Object.keys(patch).length) this.setData(patch);
    },
    dressImageError(e: Event) {
        const url = String(e.currentTarget.dataset.url || '');
        if (!samePerson(this) || !url) return;
        forgetFileImage(id(e), url);
        this.updateDressCover(id(e), '', url);
    },
    async moreDresses() {
        await action(this, () => this.fetchDresses(this.data.dressRetryRefresh), 'moreDresses');
    },
    dress(e: Event) {
        const choice = this.data.dresses.find(dress => dress.id === id(e));
        if (!choice) return;
        if (choice.selected) this.removeDress(e);
        else this.selectDresses([...(this.data.stagedDresses ?? this.data.selectedDresses), choice]);
    },
    removeDress(e: Event) {
        const key = id(e);
        this.selectDresses((this.data.stagedDresses ?? this.data.selectedDresses).filter(dress => dress.id !== key));
    },
    selectDresses(picked: DressChoice[]) {
        if (this.data.stagedDresses === null || this.data.busy || !samePerson(this)) return;
        this.setData({ stagedDresses: picked, dresses: markDresses(this.data.dresses, picked) });
    },
    async submitDesign() {
        const {preview, previewInput} = this.data;
        if (this.data.busy || !preview || !previewInput || this.data.needsPreview || !this.draft || !samePerson(this)) return;
        await action(this, async () => {
            const draft = this.draft;
            if (!draft) return;
            if (!(Date.parse(preview.expiresAt) > Date.now())) {
                if (this.data.input.assignments?.length) this.updateInput({assignments:[]});
                throw new Error('预览已过期，请重新预览');
            }
            if (JSON.stringify(this.buildInput()) !== JSON.stringify(previewInput)) throw new Error('设计已修改，请重新预览');
            // A failed autosave must not let acceptance remove an earlier draft.
            this.draft = updateDraft(draft, this.data.input);
            const pending = await beginSubmission(this.draft, previewInput);
            if (!samePerson(this)) {
                finishSubmission(pending, false);
                return;
            }
            this.setData({pending:true, notFound:false});
            let receipt: StudioSubmission;
            try {
                receipt = await studioApi.submit(pending.key, pending.input, preview.previewToken);
            } catch (error) {
                if (!samePerson(this)) return;
                if (error instanceof ApiError && (error.detail.code === 'TASK_CAPACITY_EXCEEDED'
                    || ([400,403,404,409,422,429].includes(error.status) && error.detail.code !== 'INVALID_RESPONSE'))) {
                    finishSubmission(pending, false);
                    const stale = ['VERSION_CONFLICT','PREVIEW_STALE'].includes(error.detail.code);
                    if (error.detail.code === 'PREVIEW_STALE') this.updateInput({assignments:[]});
                    this.setData({pending:false, ready:!stale, dressLoaded:false, dresses:[]});
                    throw error;
                }
                // An interrupted write may already have reached the server.
                this.setData({...noPreview, ready:false});
                await this.lookupSubmission(pending);
                return;
            }
            this.acceptSubmission(pending, receipt);
        }, 'submit');
        if (samePerson(this) && this.data.preview === preview) this.setData(noPreview);
        if(this.reloadReceipt && samePerson(this)){
            this.reloadReceipt=false;
            await this.load();
        }
    },
    async lookupSubmission(pending: StudioPending) {
        this.setData({notFound:false});
        try {
            const receipt = await studioApi.byRequest(pending.key);
            this.acceptSubmission(pending, receipt);
        } catch (error) {
            if (!samePerson(this)) return;
            if (error instanceof ApiError && error.status === 404 && error.detail.code === 'DESIGN_NOT_FOUND') {
                this.setData({notFound:true, error:'暂未查到记录，请稍后再次查询。'});
                return;
            }
            throw error;
        }
    },
    acceptSubmission(pending: StudioPending, receipt: StudioSubmission) {
        if (!samePerson(this) || pendingFor(pending)?.key !== pending.key) return;
        if (!receipt?.groupId) throw new Error('没有收到设计编号，请重新查询。');
        const current=this.draft!;
        const removed=finishSubmission(pending,true);
        this.draft=removed ? createEditingDraft(current.accountId,current.personId,current.form,receipt.groupId)
            : openDraft(current.accountId,current.personId,current.draftId);
        this.resumeId='';
        // Restored submissions have no loaded profiles yet. Load those only
        // after the lookup action has released its busy guard.
        const wasReady=this.data.ready;
        const ready=!!this.data.profile && removed && JSON.stringify(this.data.input)===JSON.stringify(current.form);
        this.reloadReceipt=!ready;
        this.setData({acceptedId:receipt.groupId,pending:false,notFound:false,ready,error:''});
        if(ready)this.syncRounds(receipt.groupId);
        // A remounted task bar loads on attach, an existing one needs a refresh.
        if(wasReady && ready)wx.nextTick(()=>{if(samePerson(this)&&this.visible)this.selectComponent?.('#tasks')?.refresh();});
    },
    async abandonLookup() {
        if (this.data.busy || !this.draft || !samePerson(this) || !this.data.notFound) return;
        const pending = pendingFor(this.draft);
        if (!pending || !await confirm('原请求仍可能受理。停止查询会保留草稿，再次提交可能重复生成。', '停止查询并继续编辑？')) return;
        if (!samePerson(this) || this.data.busy || !this.data.notFound || pendingFor(pending)?.key !== pending.key) return;
        finishSubmission(pending, false);
        this.setData({pending:false, notFound:false});
        await this.load();
    },
    async clearDraft() {
        if (this.data.busy || !this.data.ready) return;
        if (!this.draft || !samePerson(this) || !await confirm('清除这份本地草稿？')) return;
        if (this.data.busy || !samePerson(this)) return;
        try {
            removeDraft(this.draft);
            this.draft = null;
            this.setData({ready: false});
            wx.navigateBack();
        } catch (error) {
            this.setData({error: errorMessage(error)});
        }
    }
});
