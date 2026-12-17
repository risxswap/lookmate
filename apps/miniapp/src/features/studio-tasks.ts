import { fileImageUrl } from '../lib/files';
import { groupSummary, type StudioGroup } from './studio-api';
import { isActive } from './page';
import { shotProgress } from './studio-actions';
import { variations } from './studio';

export const roundName = (number?: number) => number ? '第' + number + '轮' : '设计';
export function sourceLabel(group: StudioGroup) {
    if (!group.sourceRoundNumber) return '';
    return '来自' + roundName(group.sourceRoundNumber) + (group.sourcePosition ? ' · 第 ' + group.sourcePosition + ' 张' : '');
}

export function taskProgress(group?: StudioGroup) {
    const current = !!group && isActive(group.status);
    const waiting = group?.waitingCount ?? 0;
    return {
        ahead: waiting + Number(current && group.status !== 'WAITING'),
        groupId: group?.groupId || '', status: group?.status || '', succeeded: group?.succeeded || 0
    };
}

export function taskItem(group: StudioGroup) {
    const {status,kind,groupId,roundNumber,requirements,waitingCount,total,succeeded} = group;
    const {names,statusText,typeText}=groupSummary(group);
    const title = kind==='STUDIO' ? roundName(roundNumber) : typeText;
    const labels = shotProgress(group).shots;
    const waiting = status === 'WAITING';
    const active = !waiting && isActive(status);
    const shots = group.shots.map((shot,i)=>({
        shotId:shot.shotId, position:shot.position, fileId:shot.outputFileId || '',
        pending:shot.status==='READY' || shot.status==='WAITING_PLAN',
        statusText:shot.status==='READY' || shot.status==='WAITING_PLAN' ? '待生成' : labels[i].statusText,
        sending:shot.status==='GENERATING' || shot.status==='SAVING',
        cancelled:shot.status==='CANCELLED',
        canContinue:!!shot.outputFileId && shot.status==='SUCCEEDED' && !!shot.actions?.includes('CONTINUE'),
        url:''
    }));
    const note = requirements?.trim() || group.summary?.trim() || '';
    const label = status === 'CANCELLING' ? '取消中' : waiting ? '排队中' : active && total ? '生成中' : statusText;
    return {
        id:groupId, status, statusText, title, note, names, waiting, active, total, succeeded, label,
        source:sourceLabel(group), waitingCount:waitingCount || 0, shots,
        canCancel:group.actions.includes('CANCEL') && status !== 'CANCELLING' && (active || waiting),
        first:shots.find(item=>item.canContinue)||null, cover:'',
        settings:(group.settings||[]).map((item,index)=>({...item,key:groupId+'-'+index})),
        percent:total ? Math.floor(succeeded/total*100) : 0,
        variation:group.variation ? variations[group.variation]?.label : '',
        subtitle:status === 'CANCELLED' ? '已保留 '+succeeded+' / '+total+' 张' :
            waiting ? [sourceLabel(group),total+' 张'].filter(Boolean).join(' · ') :
            statusText + (total?' · '+succeeded+' / '+total+' 张':'')
    };
}

export type TaskItem=ReturnType<typeof taskItem>;

// A list needs covers, not every photo in the entire queue.
export async function taskImages(task:TaskItem, all=false) {
    const shots = all || task.active ? task.shots : task.first ? [task.first] : [];
    await Promise.all(shots.map(async shot=>{
        if (shot.fileId) shot.url=await fileImageUrl(shot.fileId).catch(()=>'');
    }));
    task.cover=task.first?.url || '';
    return task;
}

export function cancellation(task:TaskItem) {
    const sent=task.shots.filter(s=>s.sending);
    const stops=task.shots.filter(s=>s.pending).length;
    return {
        task, expected:task.waiting?'WAITING' as const:'ACTIVE' as const, stops,
        sent:sent.length?'第 '+sent.map(s=>s.position).join('、')+' 张可能已发给模型，仍可能出图并计费。':'已发给模型的请求仍可能出图并计费。'
    };
}
