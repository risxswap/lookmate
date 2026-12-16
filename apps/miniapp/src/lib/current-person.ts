import { getAccount } from './auth';
import type { Person } from './people';
import { ApiError, request } from './request';
import { currentPersonId, rememberPersonId, validPersonId } from './storage';
import { toast } from './ui';

export { currentPersonId };

export function currentPersonPath(resource: string): string {
    const personId = currentPersonId();
    if (!personId) throw new Error('请先选择人物');
    return '/people/' + personId + resource;
}

export function currentPersonScope(): string {
    return (getAccount()?.id || '') + ':' + currentPersonId();
}

interface GroupSummary {
    groupId: string;
    kind: string;
    status: string;
    createdAt: string;
    coverFileId: string | null;
}

export interface Workspace {
    currentPerson: Person;
    defaultPersonId: string;
    activeGroup: GroupSummary | null;
    recentGroups: GroupSummary[];
}

export async function workspace(personId = currentPersonId()): Promise<Workspace> {
    const result = await request<Workspace>('/workspace' + (personId ? '?personId=' + encodeURIComponent(personId) : ''));
    if (!validPersonId(result.currentPerson?.id) || result.currentPerson.status !== 'ACTIVE'
        || result.currentPerson.id !== (personId || result.defaultPersonId)) {
        throw new Error('人物信息已变化，请重新加载');
    }
    return result;
}

// Only a validated workspace can change the local selection. An obsolete tab or
// superseded tap must not commit even if it eventually receives a valid result.
export async function selectPerson(personId: string, current: () => boolean): Promise<Workspace | undefined> {
    const accountId = getAccount()?.id;
    if (!accountId) throw new Error('请先登录');
    const scope = currentPersonScope();
    const valid = () => current() && scope === currentPersonScope();
    let result: Workspace;
    let fallback = false;
    try {
        result = await workspace(personId);
    } catch (error) {
        if (!valid()) return;
        if (!personId || !(error instanceof ApiError) || error.status !== 404) throw error;
        fallback = true;
        result = await workspace('');
    }
    if (!valid()) return;
    rememberPersonId(accountId, result.currentPerson.id);
    if (fallback) toast('人物已不可用，已切回默认人物');
    return result;
}
