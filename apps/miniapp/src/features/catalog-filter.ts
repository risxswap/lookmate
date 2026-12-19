import type { CatalogKind } from './catalog';
import { channelNames } from './recommendation';
import { poseCategories, poseStyles } from './pose';
import { dictionaries } from '../types/api';

export type CatalogFilterChange = {
    scope: 'featured' | 'all' | 'favorites' | 'recent';
    filters: Record<string, string>;
};

const categories: Record<string,string> = {
    INDOOR: '室内', OUTDOOR: '户外', STANDING: '站姿', MOVING: '动态', SEATED: '坐姿',
    PORTRAIT: '个人写真', COUPLE: '双人写真', FAMILY: '家庭', FRIENDS: '朋友', GROUP: '多人合照', STUDIO: '影棚'
};
const sceneCategories: Record<string,string> = {
    STREET_PHOTO:'城市街拍', DINING:'咖啡与餐饮', NATURE:'自然风光', COAST:'海边度假', HERITAGE:'中式古风',
    DAILY:'日常生活', ART:'文艺空间', TRAVEL:'旅行度假', NIGHT:'城市夜景', SEASON:'四季花海', SPORT:'运动休闲',
    STUDIO:'摄影棚', HIKING:'山野徒步', LANDMARK:'真实景点'
};
export function categoryLabel(kind: CatalogKind, code: string) {
    return (kind === 'SCENE' && sceneCategories[code]) || categories[code] || code;
}

export const textureLabels = { STRAIGHT: '直发', WAVY: '波浪', CURLY: '卷发' };
export const bangsLabels = { NONE: '无刘海', LIGHT: '轻薄', FULL: '厚刘海' };
export const occasionLabels: Record<string, string> = { DAILY: '日常', COMMUTE: '通勤', DATE: '约会', PARTY: '聚会', TRAVEL: '出游' };
export const styleLabels: Record<string, string> = { MINIMAL: '简约', CASUAL: '休闲', COMMUTE: '通勤', RETRO: '复古', SPORT_CASUAL: '运动休闲', SOFT: '温柔' };

type FilterContext = { kind: string; fixedCount: number; categories: string[] };
type Filters = CatalogFilterChange['filters'];

function poseOptions(counts: string) {
    if (!counts.includes(',')) return poseCategories(Number(counts));
    const valid = counts.split(',').map(count => poseCategories(Number(count)));
    return Object.fromEntries(Object.entries(poseCategories()).filter(([code]) => valid.some(row => code in row)));
}

function included(values?: string) {
    return values ? values.split(',') : [];
}

function choices(key: string, labels: Record<string, string>, filters: Filters) {
    const values = included(filters[key]);
    return Object.entries(labels).map(([code, label]) => ({
        id: key + ':' + code, label, selected: values.includes(code)
    }));
}

export function filterGroups({kind, fixedCount, categories}: FilterContext, filters: Filters) {
    const options = choices('channel', channelNames, filters);
    const groups = [{ title: kind === 'SCENE' ? '场景与频道' : '兴趣频道', options }];
    function group(key: string, title: string, labels: Record<string, string>) {
        groups.push({ title, options: choices(key, labels, filters) });
    }
    if (kind === 'HAIR') {
        group('length', '发长', dictionaries.hairLengths);
        group('bangs', '刘海', bangsLabels);
        group('texture', '质感', textureLabels);
    } else if (kind === 'OUTFIT') {
        group('occasion', '穿着场合', occasionLabels);
        group('style', '穿搭风格', styleLabels);
    } else {
        if (!fixedCount) group('participants', '出镜人数', {1:'单人', 2:'双人', 3:'三人', 4:'四人'});
        if (kind === 'POSE') {
            group('category', '动作类别', poseOptions(fixedCount ? String(fixedCount) : filters.participants || ''));
            group('style', '动作风格', poseStyles);
        } else if (kind === 'SCENE') {
            // Channels already cover matching categories. Keep more specific places in this same OR group.
            const codes = categories.length ? categories : Object.keys(sceneCategories);
            const extra = codes.filter(code => !['STREET_PHOTO','HIKING','HERITAGE','COAST','SPORT','STUDIO'].includes(code));
            options.push(...choices('category', Object.fromEntries(extra.map(code => [code, categoryLabel(kind, code)])), filters));
        } else if (kind === 'TEMPLATE' && categories.length) {
            group('category', '写真类别', Object.fromEntries(categories.map(code => [code, categoryLabel(kind, code)])));
        }
    }
    return groups;
}

export function toggleFilter(kind: string, filters: Filters, id: string) {
    const [key, code] = id.split(':');
    const values = new Set(included(filters[key]));
    if (!values.delete(code)) values.add(code);
    const next = {...filters};
    if (values.size) next[key] = [...values].join(',');
    else delete next[key];
    if (kind === 'POSE' && key === 'participants' && next.category) {
        const valid = poseOptions(next.participants || '');
        const categories = included(next.category).filter(value => value in valid);
        if (categories.length) next.category = categories.join(',');
        else delete next.category;
    }
    return next;
}
