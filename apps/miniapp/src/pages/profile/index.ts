import { ApiError, assertAccount, request } from '../../lib/request';
import { api } from '../../lib/api';
import { currentPersonId, currentPersonPath, currentPersonScope } from '../../lib/current-person';
import { getAccount } from '../../lib/auth';
import { action, owner, stillOwner, value, id, type Event } from '../../features/page';
import { confirm, toast } from '../../lib/ui';
import { fileUrl, uploadImage } from '../../lib/files';
import { updateAccount } from '../../lib/session';
import { openAvatarCrop, type AvatarCrop } from './avatar-crop';
import {
    measurementValues, emptyPreferences, dictionaries, cleanPreferences, preferenceErrors,
    count, normalizeTags, normalizedText, tagKey,
    type Profile, type Preferences, type PreferenceTag, type Account
} from '../../types/api';

const colorTagOptions = {
    dictionary: dictionaries.colors,
    featured: ['BLACK', 'WHITE', 'GRAY', 'BEIGE', 'BROWN', 'BLUE']
};
const colorSwatches: Record<keyof typeof dictionaries.colors, string> = {
    BLACK: '#242524', WHITE: '#ffffff', GRAY: '#85888a', BEIGE: '#ddceb1', BROWN: '#825b44',
    RED: '#b73c44', ORANGE: '#ee8b49', YELLOW: '#e5bc3d', GREEN: '#5c825a', BLUE: '#426b9d',
    PURPLE: '#8061a0', PINK: '#e294ad'
};
const tagFields = {
    interests: {
        label: '兴趣与活动', dictionary: dictionaries.interests,
        featured: ['HIKING', 'TRAVEL', 'PHOTOGRAPHY', 'FITNESS', 'CYCLING', 'READING']
    },
    styles: {
        label: '喜欢的风格', dictionary: dictionaries.styles,
        featured: ['MINIMAL', 'CASUAL', 'BUSINESS', 'SPORTY', 'OUTDOOR', 'RETRO']
    },
    preferredColors: { label: '喜欢的颜色', ...colorTagOptions },
    avoidedColors: { label: '避免的颜色', ...colorTagOptions }
};
type TagKey = keyof typeof tagFields;
const tagKeys = Object.keys(tagFields) as TagKey[];
const tagLimit = 20;
const customTagLimit = 20;
type CustomTag = Extract<PreferenceTag, { type: 'CUSTOM' }>;
const emptyTagEditor = { expanded: false, editing: false, draft: '', error: '', customTags: [] as CustomTag[] };
type TagEditor = typeof emptyTagEditor;
type TagOption = { key: string; label: string; checked: boolean; tag: PreferenceTag; swatch: string };
type TagRow = TagEditor & { key: TagKey; label: string; options: TagOption[]; hasMore: boolean };
const choiceFields = ['fits', 'hairLengths'] as const;
type ChoiceKey = typeof choiceFields[number];
type RestrictionCode = keyof typeof dictionaries.restrictions;
const commonRestrictionCodes: RestrictionCode[] = ['NO_TIGHT', 'NO_MIDRIFF', 'NO_SHORTENING', 'NO_LARGE_LOGOS'];
const maleRestrictionCodes: RestrictionCode[] = ['NO_SHORTS', 'NO_TANK_TOPS', 'NO_RIPPED_JEANS', 'NO_SLIPPERS', 'NO_SHAVED_SIDES'];
const femaleRestrictionCodes: RestrictionCode[] = ['NO_HIGH_HEELS', 'NO_SHORT_SKIRTS', 'NO_LOW_NECKLINES', 'NO_OPEN_BACK', 'NO_BANGS'];
const birthDateStart = '1000-01-01';
type CropSession = { accountId: string; editor?: AvatarCrop };
const cropSessions = new WeakMap<object, CropSession>();

function oppositeColor(key: TagKey) {
    if (key === 'preferredColors') return 'avoidedColors';
    if (key === 'avoidedColors') return 'preferredColors';
}

function buildTagRow(key: TagKey, tags: PreferenceTag[], editor: TagEditor = emptyTagEditor): TagRow {
    const { label, featured } = tagFields[key];
    const dictionary: Record<string, string> = tagFields[key].dictionary;
    const extraCodes = Object.keys(dictionary).filter(code => !featured.includes(code));
    const selected = new Set(tags.map(tagKey));
    const options: TagOption[] = [];
    let hasMore = editor.expanded;
    for (const code of [...featured, ...extraCodes]) {
        const tag: PreferenceTag = { type: 'PRESET', code };
        const tagId = tagKey(tag);
        const checked = selected.has(tagId);
        if (!editor.expanded && !checked && !featured.includes(code)) {
            hasMore = true;
            continue;
        }
        const swatch = oppositeColor(key) ? colorSwatches[code as keyof typeof colorSwatches] : '';
        options.push({ key: tagId, label: dictionary[code], checked, tag, swatch });
    }
    const customTags = [...editor.customTags];
    const knownCustomTags = new Set(customTags.map(tagKey));
    for (const tag of tags) {
        if (tag.type === 'CUSTOM' && !knownCustomTags.has(tagKey(tag))) customTags.push(tag);
    }
    for (const tag of customTags) {
        const tagId = tagKey(tag);
        options.push({ key: tagId, label: tag.text, checked: selected.has(tagId), tag, swatch: '' });
    }
    return { ...editor, key, label, options, hasMore, customTags };
}

function buildTagRows(preferences: Preferences, previous?: Record<TagKey, TagRow>) {
    return Object.fromEntries(tagKeys.map(key => [key, buildTagRow(key, preferences[key], {
        ...emptyTagEditor, expanded: previous?.[key].expanded ?? false,
        customTags: previous?.[key].customTags ?? []
    })])) as Record<TagKey, TagRow>;
}

function choiceOptions(key: ChoiceKey, selected: string[]) {
    return Object.entries(dictionaries[key]).map(([code, label]) => ({
        code, label, checked: selected.includes(code)
    }));
}

function restrictionOptions(gender: string, selected: string[], expanded: boolean) {
    const genderCodes = gender === 'MALE' ? maleRestrictionCodes : gender === 'FEMALE' ? femaleRestrictionCodes : [];
    const priority = new Set<RestrictionCode>([...commonRestrictionCodes, ...genderCodes]);
    const remaining = [...maleRestrictionCodes, ...femaleRestrictionCodes].filter(code => (
        !priority.has(code) && (expanded || selected.includes(code))
    ));
    return [...priority, ...remaining].map(code => ({
        code, label: dictionaries.restrictions[code], checked: selected.includes(code)
    }));
}

function profileFields(profile: Profile, previousTags?: Record<TagKey, TagRow>, restrictionsExpanded = false) {
    const preferences = cleanPreferences(profile.preferences || emptyPreferences());
    return {
        profile, displayName: profile.displayName || '', birthDate: profile.birthDate || '',
        gender: profile.gender || '', preferences, tagRows: buildTagRows(preferences, previousTags), restrictionsExpanded,
        choiceRows: {
            fits: choiceOptions('fits', preferences.fits),
            hairLengths: choiceOptions('hairLengths', preferences.hairLengths),
            restrictions: restrictionOptions(profile.gender || '', preferences.restrictions, restrictionsExpanded)
        }
    };
}

function birthDateEnd(): string {
    // The profile endpoint validates dates in Asia/Shanghai.
    return new Date(Date.now() + 8 * 60 * 60 * 1000).toISOString().slice(0, 10);
}

function isCancellation(error: unknown): boolean {
    return typeof error === 'object' && error !== null && 'errMsg' in error
        && /\bcancel(?:led|ed)?\b/i.test(String(error.errMsg));
}

async function chooseAvatarPhoto(): Promise<string | null> {
    const source = await new Promise<WechatMiniprogram.ChooseMediaSuccessCallbackResult>((resolve, reject) => {
        wx.chooseMedia({
            count: 1, mediaType: ['image'], sourceType: ['album', 'camera'], sizeType: ['original'],
            success: resolve, fail: reject
        });
    }).catch((error: unknown) => {
        if (isCancellation(error)) return null;
        throw new Error('无法选择照片，请检查相机或相册权限后重试');
    });
    return source?.tempFiles[0]?.tempFilePath || null;
}

Page({
    data: {
        profile: null as Profile | null, personScope: '',
        displayName: '',
        birthDate: '',
        birthDateStart,
        birthDateEnd: birthDateEnd(),
        gender: '',
        genderOptions: [{ code: 'FEMALE', label: '女' }, { code: 'MALE', label: '男' }],
        acceptanceOptions: [{ code: 'ACCEPT', label: '接受' }, { code: 'REJECT', label: '不接受' }],
        groomingOptions: [{ code: 'LOW', label: '少' }, { code: 'MEDIUM', label: '适中' }, { code: 'HIGH', label: '较多' }],
        preferences: emptyPreferences(),
        tagRows: buildTagRows(emptyPreferences()),
        choiceRows: { fits: choiceOptions('fits', []), hairLengths: choiceOptions('hairLengths', []), restrictions: restrictionOptions('', [], false) },
        restrictionsExpanded: false,
        avatar: '',
        avatarFileId: '',
        cropOpen: false,
        cropReady: false,
        cropZoom: 100,
        error: '',
        operation: 'load' as 'load' | 'avatar' | 'save',
        versionConflict: false,
        keyboardOpen: false,
        busy: false
    },
    onLoad() {
        return this.load();
    },
    onShow() {
        if (this.data.personScope && this.data.personScope !== currentPersonScope()) {
            this.setData({ profile: null, avatar: '', cropOpen: false });
            wx.reLaunch({ url: '/pages/home/index' });
            return;
        }
        this.setData({ birthDateEnd: birthDateEnd() });
    },
    onUnload() {
        cropSessions.delete(this);
    },
    async load() {
        if (this.data.busy || this.data.cropOpen) return;
        this.setData({ operation: 'load' });
        await action(this, async () => {
            const account = await owner();
            if (!account || !stillOwner(account)) return;
            const personScope = currentPersonScope();
            const profile = await api.profile();
            if (personScope !== currentPersonScope() || profile.id !== currentPersonId()) return;
            const avatarFileId = getAccount()?.avatarFileId || '';
            this.setData({
                personScope, ...profileFields(profile), avatarFileId, avatar: '', versionConflict: false
            });
            if (avatarFileId) {
                const avatar = await fileUrl(avatarFileId, 'THUMBNAIL').catch(() => '');
                if (personScope === currentPersonScope()) this.setData({ avatar });
            }
        });
        if (this.data.profile && this.data.error) this.setData({ operation: 'save' });
    },
    field(e: Event) {
        if (this.data.busy) return;
        const key = id(e);
        const text = value(e);
        const updates: Record<string, unknown> = { [key]: text };
        if (key === 'gender') {
            updates['choiceRows.restrictions'] = restrictionOptions(text, this.data.preferences.restrictions, this.data.restrictionsExpanded);
        }
        this.setData(updates);
    },
    clearRadio(e: Event) {
        if (this.data.busy) return;
        if (id(e) === 'gender') {
            this.setData({
                gender: '',
                'choiceRows.restrictions': restrictionOptions('', this.data.preferences.restrictions, this.data.restrictionsExpanded)
            });
        } else {
            this.setData({ ['preferences.' + id(e)]: null });
        }
    },
    clearBirthday() {
        if (!this.data.busy) this.setData({ birthDate: '' });
    },
    selectBirthday(e: Event) {
        if (this.data.busy) return;
        const date = value(e);
        const lastDay = birthDateEnd();
        const day = new Date(date + 'T00:00:00Z');
        if (date < birthDateStart || date > lastDay || Number.isNaN(day.getTime()) || day.toISOString().slice(0, 10) !== date) {
            toast('请选择 1000 年 1 月 1 日至今天之间的有效日期');
            return;
        }
        this.setData({ birthDate: date, birthDateEnd: lastDay });
    },
    toggleTagMore(e: Event) {
        const row = this.data.tagRows[id(e) as TagKey];
        if (this.data.busy || !row) return;
        this.setData({
            ['tagRows.' + row.key]: buildTagRow(row.key, this.data.preferences[row.key], { ...row, expanded: !row.expanded })
        });
    },
    toggleTag(e: Event) {
        const row = this.data.tagRows[id(e) as TagKey];
        const option = row?.options.find(item => item.key === e.currentTarget.dataset.tag);
        if (this.data.busy || !row || !option) return;
        if (option.checked) {
            this.applyTagSelection(row, this.data.preferences[row.key].filter(tag => tagKey(tag) !== option.key));
        } else {
            this.appendTag(row, option.tag);
        }
    },
    removeCustomTag(e: Event) {
        const row = this.data.tagRows[id(e) as TagKey];
        const tagId = e.currentTarget.dataset.tag;
        if (this.data.busy || !row || !row.customTags.some(tag => tagKey(tag) === tagId)) return;
        this.applyTagSelection(
            { ...row, customTags: row.customTags.filter(tag => tagKey(tag) !== tagId) },
            this.data.preferences[row.key].filter(tag => tagKey(tag) !== tagId)
        );
    },
    openTagEditor(e: Event) {
        const row = this.data.tagRows[id(e) as TagKey];
        if (this.data.busy || !row) return;
        this.setData({ ['tagRows.' + row.key]: { ...row, editing: true, error: '' } });
    },
    cancelTagEditor(e: Event) {
        const row = this.data.tagRows[id(e) as TagKey];
        if (this.data.busy || !row) return;
        this.setData({ ['tagRows.' + row.key]: { ...row, editing: false, draft: '', error: '' }, keyboardOpen: false });
    },
    editCustomTag(e: Event) {
        const row = this.data.tagRows[id(e) as TagKey];
        if (this.data.busy || !row?.editing) return;
        this.setData({ ['tagRows.' + row.key]: { ...row, draft: value(e), error: '' } });
    },
    addCustomTag(e: Event) {
        const row = this.data.tagRows[id(e) as TagKey];
        if (this.data.busy || !row?.editing) return;
        const candidate = e.detail?.value;
        const draft = typeof candidate === 'string' ? candidate : row.draft;
        const text = normalizedText(draft);
        if (!text || count(text) > customTagLimit) {
            this.setData({
                ['tagRows.' + row.key]: { ...row, draft, error: `请输入 1～${customTagLimit} 个字符的标签。` }
            });
            return;
        }
        this.appendTag({ ...row, draft }, { type: 'CUSTOM', text }, true);
    },
    appendTag(row: TagRow, candidate: PreferenceTag, finishEditing = false) {
        const { key } = row;
        const dictionary: Record<string, string> = tagFields[key].dictionary;
        const [tag] = normalizeTags([candidate], dictionary);
        const tagId = tagKey(tag);
        const selected = this.data.preferences[key];
        const opposite = oppositeColor(key);
        let error = '';
        if (selected.some(item => tagKey(item) === tagId)) {
            error = '这个标签已选中。';
        } else if (opposite && this.data.preferences[opposite].some(item => tagKey(item) === tagId)) {
            const label = tag.type === 'PRESET' ? dictionary[tag.code] : tag.text;
            const meaning = opposite === 'preferredColors' ? '喜欢' : '避免';
            error = `「${label}」已设为${meaning}，请先取消原选择。`;
        } else if (selected.length >= tagLimit) {
            error = `最多选择 ${tagLimit} 项，请先取消一项。`;
        }
        if (error) {
            this.setData({ ['tagRows.' + key]: { ...row, error } });
            return;
        }
        const editor = finishEditing ? { ...row, editing: false, draft: '' } : row;
        this.applyTagSelection(editor, [...selected, tag]);
        if (finishEditing) this.setData({ keyboardOpen: false });
    },
    applyTagSelection(row: TagRow, selected: PreferenceTag[]) {
        const { key } = row;
        const updates: Record<string, unknown> = {
            ['preferences.' + key]: selected,
            ['tagRows.' + key]: buildTagRow(key, selected, { ...row, error: '' })
        };
        const opposite = oppositeColor(key);
        if (opposite && this.data.tagRows[opposite].error) {
            updates['tagRows.' + opposite] = { ...this.data.tagRows[opposite], error: '' };
        }
        this.setData(updates);
    },
    choose(e: Event) {
        if (this.data.busy) return;
        const key = id(e) as ChoiceKey;
        const values = e.detail.value as string[];
        this.setData({
            ['preferences.' + key]: values,
            ['choiceRows.' + key]: choiceOptions(key, values)
        });
    },
    toggleRestriction(e: Event) {
        const code = e.currentTarget.dataset.code;
        if (this.data.busy || typeof code !== 'string' || !this.data.choiceRows.restrictions.some(option => option.code === code)) return;
        const selected = this.data.preferences.restrictions;
        const next = selected.includes(code) ? selected.filter(value => value !== code) : [...selected, code];
        this.setData({
            'preferences.restrictions': next,
            'choiceRows.restrictions': restrictionOptions(this.data.gender, next, this.data.restrictionsExpanded)
        });
    },
    toggleRestrictionMore() {
        if (this.data.busy) return;
        const restrictionsExpanded = !this.data.restrictionsExpanded;
        this.setData({
            restrictionsExpanded,
            'choiceRows.restrictions': restrictionOptions(this.data.gender, this.data.preferences.restrictions, restrictionsExpanded)
        });
    },
    pref(e: Event) {
        if (this.data.busy) return;
        this.setData({ ['preferences.' + id(e)]: value(e) || null });
    },
    keyboardHeightChanged(e: Event) {
        this.setData({ keyboardOpen: Number(e.detail.height) > 0 });
    },
    keyboardBlurred() {
        this.setData({ keyboardOpen: false });
    },
    avatarError() {
        this.setData({ avatar: '' });
    },
    async changeAvatar() {
        if (this.data.busy || this.data.cropOpen) return;
        this.setData({ operation: 'avatar' });
        await action(this, async () => {
            const accountId = getAccount()?.id;
            if (!accountId) return;
            const session: CropSession = { accountId };
            cropSessions.set(this, session);
            try {
                const path = await chooseAvatarPhoto();
                if (!path || cropSessions.get(this) !== session) return;
                assertAccount(accountId);
                this.setData({ cropOpen: true, cropReady: false, cropZoom: 100 });
                await new Promise<void>(resolve => wx.nextTick(resolve));
                if (cropSessions.get(this) !== session) return;
                const editor = await openAvatarCrop(path);
                if (cropSessions.get(this) !== session) return;
                assertAccount(accountId);
                session.editor = editor;
                this.setData({ cropReady: true });
            } catch (error) {
                if (cropSessions.get(this) !== session) return;
                this.setData({ cropOpen: false });
                throw error;
            } finally {
                if (!session.editor && cropSessions.get(this) === session) cropSessions.delete(this);
            }
        });
    },
    cancelAvatarCrop() {
        if (this.data.busy && this.data.cropReady) return;
        cropSessions.delete(this);
        this.setData({ cropOpen: false, cropReady: false, error: '' });
    },
    stopAvatarCropScroll() {},
    beginAvatarCropGesture(e: WechatMiniprogram.TouchEvent) {
        if (!this.data.busy) cropSessions.get(this)?.editor?.begin(e.touches);
    },
    moveAvatarCropGesture(e: WechatMiniprogram.TouchEvent) {
        const editor = cropSessions.get(this)?.editor;
        if (this.data.busy || !editor) return;
        editor.move(e.touches);
        const cropZoom = Math.round(editor.zoom * 100);
        if (cropZoom !== this.data.cropZoom) this.setData({ cropZoom });
    },
    setAvatarCropZoom(e: Event) {
        const editor = cropSessions.get(this)?.editor;
        const cropZoom = Number(e.detail.value);
        if (this.data.busy || !editor || !Number.isFinite(cropZoom)) return;
        editor.setZoom(cropZoom / 100);
        this.setData({ cropZoom: Math.round(editor.zoom * 100) });
    },
    async saveAvatarCrop() {
        const session = cropSessions.get(this);
        const editor = session?.editor;
        if (this.data.busy || !session || !editor) return;
        const { accountId } = session;
        await action(this, async () => {
            assertAccount(accountId);
            const path = await editor.exportImage();
            if (cropSessions.get(this) !== session) return;
            assertAccount(accountId);
            const size = await new Promise<number>((resolve, reject) => {
                wx.getFileSystemManager().getFileInfo({
                    filePath: path, success: result => resolve(result.size),
                    fail: () => reject(new Error('无法读取裁切后的照片，请重新选择'))
                });
            });
            if (cropSessions.get(this) !== session) return;
            assertAccount(accountId);
            const fileId = await uploadImage(path, size, 'AVATAR');
            if (cropSessions.get(this) !== session) return;
            assertAccount(accountId);
            const account = await request<Account>('/profile/avatar', { method: 'PUT', body: { fileId } });
            updateAccount(account);
            if (cropSessions.get(this) !== session) return;
            cropSessions.delete(this);
            this.setData({ avatar: path, avatarFileId: account.avatarFileId || fileId, cropOpen: false, cropReady: false });
            toast('账号头像已更新');
        });
    },
    async clearAvatar() {
        if (this.data.busy || this.data.cropOpen || !this.data.avatarFileId) return;
        this.setData({ operation: 'avatar' });
        await action(this, async () => {
            const account = await request<Account>('/profile/avatar', { method: 'PUT', body: { fileId: null } });
            updateAccount(account);
            this.setData({ avatar: '', avatarFileId: '' });
            toast('已恢复默认头像');
        });
    },
    async reloadVersion() {
        if (this.data.busy || !this.data.versionConflict) return;
        if (await confirm('重新加载会放弃本页未保存的修改。', '重新加载资料')) await this.load();
    },
    async save() {
        if (this.data.busy || this.data.cropOpen || !this.data.profile) return;
        const pendingTag = tagKeys.map(key => this.data.tagRows[key]).find(row => row.editing && normalizedText(row.draft));
        if (pendingTag) {
            this.setData({
                ['tagRows.' + pendingTag.key]: { ...pendingTag, error: pendingTag.error || '请添加或取消这条自定义标签。' }
            });
            toast(`「${pendingTag.label}」有一条自定义标签待添加`);
            return;
        }
        this.setData({ operation: 'save', versionConflict: false });
        await action(this, async () => {
            const profile = this.data.profile;
            const personScope = this.data.personScope;
            if (!profile || personScope !== currentPersonScope() || profile.id !== currentPersonId()) return;
            const displayName = this.data.displayName.trim();
            if (!displayName) throw new Error('请填写人物名称');
            const preferences = this.data.preferences;
            const errors = preferenceErrors(preferences);
            if (errors.length) throw new Error(errors[0]);
            const saved = await request<Profile>(currentPersonPath('/profile/form'), {
                method: 'PUT', body: {
                    version: profile.version, displayName,
                    gender: this.data.gender || null, birthDate: this.data.birthDate || null,
                    measurements: measurementValues(profile.currentMeasurement), preferences: cleanPreferences(preferences)
                }
            }).catch((error: unknown) => {
                if (personScope !== currentPersonScope()) return;
                if (error instanceof ApiError && error.detail.code === 'VERSION_CONFLICT') {
                    this.setData({ versionConflict: true });
                }
                throw error;
            });
            if (!saved || personScope !== currentPersonScope() || saved.id !== profile.id) return;
            this.setData(profileFields(saved, this.data.tagRows, this.data.restrictionsExpanded));
            toast('资料已保存');
        });
    }
});
