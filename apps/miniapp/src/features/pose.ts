import type { CatalogItem } from './catalog';

export const poseStyles: Record<string,string> = {
    GUFENG:'古风', HK:'港风', KOREAN:'韩系', STREET:'街头酷飒', RELAXED:'松弛感', CINEMATIC:'电影感'
};

const solo = {
    STANDING:'自然站姿', MOVING:'行走抓拍', TURN:'回眸转身', SEATED:'坐姿写真', LEAN:'倚靠姿势', HANDS:'手部动作',
    DAILY:'生活抓拍', TRAVEL:'旅行打卡', HIKING:'山野徒步', SPORT:'运动活力', FASHION:'时尚大片', MOOD:'情绪写真'
};
const pair = {
    PAIR:'自然合影', COUPLE:'情侣互动', FRIENDS:'朋友闺蜜', FAMILY:'亲子互动',
    TRAVEL:'旅行打卡', HIKING:'户外徒步', CREATIVE:'创意写真'
};
const group = {FAMILY:'家庭合影', FRIENDS:'朋友聚会', TRAVEL:'旅行打卡', HIKING:'户外徒步', CREATIVE:'创意合影'};

export function poseCategories(count?: number): Record<string,string> {
    if (count === 1) return solo;
    if (count === 2) return pair;
    if (count) return group;
    return {...solo,...pair,...group, FRIENDS:'朋友', FAMILY:'家庭与亲子', CREATIVE:'创意写真'};
}

export function poseDetails(item: CatalogItem) {
    const textPose = item.kind === 'POSE' && item.availability === 'AVAILABLE' && item.image === null && !!item.presets.pose;
    const source = item.presets?.source;
    const poseSource = textPose ? '文字示范' : source === 'AI' ? 'AI 生成示范' : source === 'PHOTO' ? '实拍示范' : '';
    const poseStylesLabel = (item.presets?.styles || '').split(',').map(code=>poseStyles[code.trim()]).filter(Boolean).join(' · ');
    return {textPose, poseSource, poseStylesLabel};
}
