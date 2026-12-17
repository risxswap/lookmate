import { getAccount } from '../lib/auth';
import { currentPersonId, readStored, uuid, writeStored } from '../lib/storage';
import type { StudioForm, StudioInput } from './studio';

export interface StudioDraft {
    accountId: string;
    personId: string;
    draftId: string;
    updatedAt: number;
    revision: number;
    anchorId?: string;
    transient?: boolean;
    form: StudioForm;
}

type DraftKey = Pick<StudioDraft, 'accountId' | 'personId' | 'draftId' | 'revision'>;
export interface StudioPending extends DraftKey {
    key: string;
    input: StudioInput;
}

const draftKey = (personId: string) => 'studio-drafts:' + personId;
const pendingKey = (draft: DraftKey) => 'studio-pending:' + draft.personId + ':' + draft.draftId;

// Keep list order and the saved form in a single synchronous write. The owner
// is the person who opened the studio, independent of the participant list.
export function listDrafts(accountId: string, personId: string): StudioDraft[] {
    return readStored<StudioDraft[]>(draftKey(personId), accountId) ?? [];
}

export function openDraft(accountId: string, personId: string, draftId: string) {
    const draft = listDrafts(accountId, personId).find(item => item.draftId === draftId);
    if (!draft) throw new Error('找不到这份草稿，请返回首页查看其他草稿');
    return draft;
}

// A shot has one current local edit per account and initiating person. Never
// jump past an unresolved submission by opening another entry for that shot.
export function findSourceDraft(accountId:string, personId:string, entry:Record<string,string|undefined>) {
    if (!entry.sourceGroupId || !entry.sourceShotId) return;
    const matches = listDrafts(accountId,personId).filter(item => item.form.source?.groupId === entry.sourceGroupId
        && item.form.source?.shotId === entry.sourceShotId);
    return matches.find(pendingFor) || matches[0];
}

let lastId = 0;

// Browsing history and staying on the same image after acceptance must not
// create empty drafts. Commit on first edit, or before a submission key exists.
export function createEditingDraft(accountId:string, personId:string, form:StudioForm, anchorId:string):StudioDraft {
    const updatedAt = Math.max(Date.now(), lastId + 1);
    lastId = updatedAt;
    return {accountId,personId,form,anchorId,updatedAt,draftId:updatedAt.toString(36),revision:1,transient:true};
}

export function createDraft(accountId: string, personId: string, form: StudioForm): StudioDraft {
    if (form.source) return createEditingDraft(accountId,personId,form,form.source.groupId);
    const items = listDrafts(accountId, personId);
    const updatedAt = Math.max(Date.now(), lastId + 1, (items[0]?.updatedAt ?? 0) + 1);
    lastId = updatedAt;
    const draft = {accountId, personId, draftId: updatedAt.toString(36), updatedAt, revision: 1, form};
    writeStored(draftKey(personId), [draft, ...items], accountId);
    return draft;
}

function siblings(draft: DraftKey) {
    const all = listDrafts(draft.accountId, draft.personId);
    if (!all.some(item => item.draftId === draft.draftId && item.revision === draft.revision)) {
        throw new Error('草稿已更新或被删除，请返回首页重新打开');
    }
    return all.filter(item => item.draftId !== draft.draftId);
}

function commit(draft:StudioDraft, form:StudioForm) {
    const {accountId,personId,draftId}=draft;
    const all=listDrafts(accountId,personId);
    if (all.some(item=>item.draftId===draftId) || (form.source && findSourceDraft(accountId,personId,{
        sourceGroupId:form.source.groupId, sourceShotId:form.source.shotId
    }))) throw new Error('草稿已在其他页面更新，请返回首页重新打开');
    const next={...draft,transient:false,form,updatedAt:Math.max(Date.now(),(all[0]?.updatedAt??0)+1)};
    writeStored(draftKey(personId),[next,...all],accountId);
    return next;
}

export function updateDraft(draft: StudioDraft, form: StudioForm): StudioDraft {
    if (JSON.stringify(draft.form) === JSON.stringify(form)) return draft;
    if (draft.transient) return commit(draft, form);
    const others = siblings(draft);
    const updatedAt = Math.max(Date.now(), draft.updatedAt + 1, (others[0]?.updatedAt ?? 0) + 1);
    const next = {...draft, updatedAt, revision: draft.revision + 1, form};
    writeStored(draftKey(draft.personId), [next, ...others], draft.accountId);
    return next;
}

export function removeDraft(draft: StudioDraft) {
    if (pendingFor(draft)) throw new Error('请先确认这份草稿的提交结果');
    if (draft.transient) return;
    writeStored(draftKey(draft.personId), siblings(draft), draft.accountId);
}

export function pendingFor(draft: DraftKey) {
    return readStored<StudioPending>(pendingKey(draft), draft.accountId);
}

export async function beginSubmission(draft: StudioDraft, input: StudioInput): Promise<StudioPending> {
    const { accountId, personId, draftId, revision } = draft;
    const key = await uuid();
    if (getAccount()?.id !== accountId || currentPersonId() !== personId) throw new Error('人物已切换，请重新进入');
    if (draft.transient) Object.assign(draft,commit(draft,draft.form));
    else siblings(draft);
    if (pendingFor(draft)) throw new Error('请先确认上一次提交结果');
    const pending = {accountId, personId, draftId, revision, key, input};
    writeStored(pendingKey(draft), pending, accountId);
    return pending;
}

// Unknown responses leave both records untouched. Recovery must query the key.
export function finishSubmission(pending: StudioPending, accepted: boolean): boolean {
    if (pendingFor(pending)?.key !== pending.key) return false;
    const { accountId, personId, draftId, revision } = pending;
    const drafts = listDrafts(accountId, personId);
    const remove = accepted && drafts.some(item => item.draftId === draftId && item.revision === revision);
    if (remove) writeStored(draftKey(personId), drafts.filter(item => item.draftId !== draftId), accountId);
    writeStored(pendingKey(pending), null, accountId);
    return remove;
}
