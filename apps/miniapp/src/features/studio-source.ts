import { studioApi, type StudioGroup } from './studio-api';
import { editLook, initial, lookOf, type StudioForm } from './studio';
import { fileThumb } from './studio-style';

export function selectableShots(group:StudioGroup) {
    return group.shots.flatMap(shot => shot.outputFileId && shot.status === 'SUCCEEDED' && shot.actions?.includes('CONTINUE')
        ? [{shotId:shot.shotId,position:shot.position,fileId:shot.outputFileId}] : []);
}

const inherited = {mode:'SOURCE'} as const;

// Resolve only the selected shot. Persist identifiers, never temporary URLs.
export async function readSource(input:StudioForm, entry:Record<string,string|undefined>) {
    const groupId = input.source?.groupId ?? entry.sourceGroupId;
    const shotId = input.source?.shotId ?? entry.sourceShotId;
    if (!groupId && !shotId) return {input,source:null};
    if (!groupId || !shotId || input.template) throw new Error('请回到原设计重新选择图片');
    const group = await studioApi.detail(groupId);
    const slides = selectableShots(group);
    const shot = slides.find(item=>item.shotId === shotId);
    if (group.groupId !== groupId || !shot || !group.participants.length) throw new Error('所选原图不可用，请重新选择');
    const source = {
        slides, roundNumber:group.roundNumber||0, position:shot.position, fileId:shot.fileId, url:await fileThumb(shot.fileId),
        members:group.participants.map(({personId,roleKey})=>({personId,roleKey}))
    };
    // Restored drafts keep edits and membership changes, including removed people.
    if (input.source) return {input,source};
    const members = source.members.map(person=>({...person,look:lookOf({
        ...initial('OVERALL'),hair:inherited,clothing:inherited
    })}));
    const nextRole = 1 + Math.max(1,...members.map(member=>Number(/^p(\d+)$/.exec(member.roleKey)?.[1] || 0)));
    const form = editLook({...input,source:{groupId,shotId},composition:'SOURCE',nextRole},members,members[0].roleKey);
    return {input:form,source};
}
