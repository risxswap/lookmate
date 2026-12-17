import { getAccount } from '../lib/auth';
import { ApiError } from '../lib/request';
import { readStored, uuid, writeStored } from '../lib/storage';
import { studioApi, type StudioAction, type StudioGroup, type StudioSubmission } from './studio-api';

const labels: Record<string,string> = {
    CANCELLED:'已取消', WAITING_PLAN:'等待方案', READY:'排队中',
    GENERATING:'生成中', SAVING:'保存中', SUCCEEDED:'已出图', FAILED:'生成失败', UNKNOWN:'核实中', SKIPPED:'未执行'
};

export function shotProgress(group: StudioGroup, selected: string[] = []) {
    const retry = ['PARTIAL','FAILED'].includes(group.status) && !group.unknown && group.actions.includes('RETRY_FAILED');
    const shots = group.shots.map(shot => {
        const canRetry = retry && shot.status === 'FAILED' && !!shot.actions?.includes('RETRY');
        return {shotId:shot.shotId, position:shot.position, statusText:group.status === 'AWAITING_RESUME' && shot.status === 'READY' ? '等待继续' : labels[shot.status] || '待确认',
            canRetry, selected:canRetry && selected.includes(shot.shotId)};
    });
    return {
        shots, selectedCount:shots.filter(shot=>shot.selected).length,
        canRetryFailed:shots.some(shot=>shot.canRetry),
        canRetryFull:group.status === 'FAILED' && !group.succeeded && !group.unknown && group.actions.includes('RETRY_FULL'),
        canResume:group.status === 'AWAITING_RESUME' && !group.succeeded && group.actions.includes('RESUME')
    };
}

type Pending = {key:string; action:StudioAction};
const storageKey = (group:string) => 'studio-action:' + group;

export function pendingAction(account:string,group:string) {
    return readStored<Pending>(storageKey(group),account);
}

function clear(account:string,group:string,pending:Pending) {
    if (pendingAction(account,group)?.key === pending.key) writeStored(storageKey(group),null,account);
}

// Persist the intent before sending. Recovery only reads, and a confirmed repeat
// always carries the same key and the same selected shots.
export async function performAction(account:string,group:string,action:StudioAction,current:()=>boolean) {
    const stored = pendingAction(account,group);
    const pending = stored ?? {action,key:await uuid()};
    if (!current() || getAccount()?.id !== account) return;
    if (!stored && pendingAction(account,group)) throw new Error('请先查询上次操作');
    if (!stored) writeStored(storageKey(group),pending,account);
    try {
        const receipt = await studioApi.perform(group,pending.key,pending.action);
        return validateReceipt(group,pending,receipt);
    } catch (error) {
        if (!current()) return;
        if (error instanceof ApiError && error.detail.code !== 'INVALID_RESPONSE' &&
            ([400,403,404,409,422,429].includes(error.status) || error.detail.code === 'TASK_CAPACITY_EXCEEDED')) {
            clear(account,group,pending);
            throw error;
        }
        return lookupAction(group,pending);
    }
}

function validateReceipt(group:string,pending:Pending,receipt:StudioSubmission) {
    if (!receipt?.groupId || (pending.action.mode === 'RESUME') !== (receipt.groupId === group))
        throw new Error('设计编号不匹配，请重新查询');
    return {key:pending.key,receipt};
}

export async function lookupAction(group:string,pending:Pending) {
    return validateReceipt(group,pending,await studioApi.byRequest(pending.key));
}

export function finishAction(account:string,group:string,key:string) {
    const pending = pendingAction(account,group);
    if (pending?.key !== key) return false;
    clear(account,group,pending);
    return true;
}
