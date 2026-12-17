import { list } from '../lib/api';
import { request } from '../lib/request';
import type { StudioInput, Variation } from './studio';

export type StudioKind = StudioInput['kind'];
export interface StudioSubmission { groupId: string; status: string }
export interface StudioGroup extends StudioSubmission {
    kind: StudioKind;
    createdAt: string;
    variation?: Variation | null;
    roundNumber?: number;
    sourcePosition?: number | null;
    sourceRoundNumber?: number | null;
    settings?: {label:string;value:string}[];
    waitingCount?: number;
    requirements?: string | null;
    sourceGroupId?: string | null;
    sourceShotId?: string | null;
    seriesId?: string | null;
    favorited?: boolean;
    total: number;
    succeeded: number;
    failed: number;
    unknown: number;
    participants: {
        personId: string; name: string; roleKey: string;
        realItems?: {dressId: string; ownerPersonId: string; name: string}[];
        virtualClothing?: string[];
    }[];
    shots: {
        shotId: string; position: number; status: string; outputFileId: string | null;
        code?: string | null; sourceShotId?: string | null; actions?: string[]; favorited?: boolean;
    }[];
    summary: string | null;
    actions: string[];
    code?: string | null;
}

export type StudioAction = {mode:'RESUME'} | {mode:'FULL'} | {mode:'FAILED_SHOTS'; shotIds:string[]};

export const studioApi = {
    perform: (groupId: string, key: string, action: StudioAction) =>
        request<StudioSubmission>('/designs/' + encodeURIComponent(groupId) + (action.mode === 'RESUME' ? '/resume' : '/retry'), {
            method:'POST', headers:{'Idempotency-Key':key}, ...(action.mode !== 'RESUME' && {body:action})
        }),
    submit: (key: string, input: StudioInput, previewToken: string) =>
        request<StudioSubmission>('/designs', {
            method: 'POST', headers: {'Idempotency-Key': key}, body: {input, previewToken}
        }),
    byRequest: (key: string) =>
        request<StudioSubmission>('/designs/by-request/' + encodeURIComponent(key)),
    detail: (groupId: string) =>
        request<StudioGroup>('/designs/' + encodeURIComponent(groupId)),
    tasks: (page: number, pageSize: number) =>
        list<StudioGroup>('/designs/tasks', page, pageSize),
    rounds: (groupId: string, page: number, pageSize: number) =>
        list<StudioGroup>('/designs/' + encodeURIComponent(groupId) + '/rounds', page, pageSize),
    cancel: (groupId: string, expected: 'WAITING' | 'ACTIVE') =>
        request<StudioGroup>('/designs/' + encodeURIComponent(groupId) + '/cancel?expected=' + expected, {method:'POST'}),
    list: (page: number, pageSize: number, filters: {personId?: string; kind?: StudioKind}) =>
        list<StudioGroup>('/designs', page, pageSize, filters)
};

export const kindLabels: Record<StudioKind, string> = {
    STUDIO: '形象设计', OUTFIT_EVALUATION: '搭配评价', OUTFIT_TRY_ON: '搭配上身图'
};
const statusLabels: Record<string, string> = {
    WAITING:'排队中', CANCELLING:'取消中', CANCELLED:'已取消',
    QUEUED: '等待处理', PLANNING: '正在规划', RUNNING: '正在生成', SAVING: '正在保存',
    AWAITING_RESUME: '方案已就绪，待继续生成',
    SUCCEEDED: '已完成', FAILED: '生成失败', UNKNOWN: '结果待确认', PARTIAL: '部分完成'
};
export function groupSummary(group: StudioGroup) {
    const evaluation = group.kind === 'OUTFIT_EVALUATION';
    const saving = group.status === 'RUNNING' && group.shots.some(shot => shot.status === 'SAVING');
    const statusText = evaluation && ['PLANNING', 'RUNNING'].includes(group.status)
        ? '正在评价' : saving ? statusLabels.SAVING : statusLabels[group.status] || '状态未知';
    return {
        statusText, typeText: kindLabels[group.kind],
        names: group.participants.map(person => person.name).join('、'),
        progress: evaluation || !group.total ? '' : '已出图 ' + group.succeeded + '/' + group.total,
        images: evaluation ? [] : group.shots.filter(shot => shot.status === 'SUCCEEDED' && shot.outputFileId)
    };
}
