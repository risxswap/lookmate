import { request } from '../lib/request';
import type { PhotoAngle } from '../lib/person-photos';
import type { StudioInput, RoleSummary } from './studio';

export interface StudioCapabilities {
    maxParticipants: number;
    outputCounts: number[];
    ratios: string[];
    maxReferenceImages: number;
    angleLimits: Record<PhotoAngle, number>;
    configVersion: string;
}

export interface StudioPreview {
    source?: {groupId:string;shotId:string;outputFileId:string};
    template?: {key:string; version:string; name:string; light:string; adjusted:boolean};
    frame?: StudioInput['frame'] & {layout?:string};
    previewToken: string;
    expiresAt: string;
    participants: (Omit<StudioInput['participants'][number], 'photos'> & {
        name: string;
        photos: {fileId: string; angle: PhotoAngle}[];
        items: {dressId: string; ownerPersonId: string; name: string; required: boolean}[];
    })[];
    referenceSummary: RoleSummary[];
    warnings: string[];
    output: StudioInput['output'] | null;
}

// The server describes positions with stable role keys. Keep the raw preview
// intact while displaying names and the current order, even for namesakes.
export function displayFrame(preview:StudioPreview, request:StudioInput) {
    const frame = preview.frame;
    if (!frame?.layout) return frame ?? request.frame;
    const labels = new Map(preview.participants.map((person,index) =>
        [person.roleKey, (index + 1) + ' · ' + person.name]));
    return {...frame,layout:frame.layout.replace(/\bp\d+\b/g,key=>labels.get(key) ?? key)};
}

export const studioCapabilities = () => request<StudioCapabilities>('/studio/capabilities');
export function studioPreview(input:StudioInput) {
    const identify = input.participants.length > 1 && input.references.some(ref =>
        !ref.roleToken && ref.uses.some(use=>['HAIR','CLOTHING','EXPRESSION','POSE'].includes(use)));
    return request<StudioPreview>('/designs/preview', {method:'POST',body:input,...(identify && {timeout:60000})});
}
