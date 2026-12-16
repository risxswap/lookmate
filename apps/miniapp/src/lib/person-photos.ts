import { currentPersonPath } from './current-person';
import { request } from './request';
import type { Person } from './people';

export type PhotoAngle = 'PORTRAIT' | 'FULL_BODY' | 'LEFT_FACE' | 'RIGHT_FACE' | 'SIDE_BODY' | 'SUPPLEMENT';
export interface PhotoSlot { angle: PhotoAngle; position: number }
export interface PersonPhoto extends PhotoSlot { id: string; fileId: string }
export interface PersonPhotos {
    version: string;
    photoConsentAt: string | null;
    photos: PersonPhoto[];
}

export const personPhotos = {
    list: () => request<PersonPhotos>(currentPersonPath('/photos')),
    consent: (version: string) => request<Person>(currentPersonPath('/photo-consent'), {
        method: 'POST', body: {version, accepted: true}
    }),
    save: (version: string, fileId: string, slot: PhotoSlot, replacePhotoId?: string) =>
        request<PersonPhotos>(currentPersonPath('/photos'), {
            method: 'POST',
            body: {
                version, fileId, angle: slot.angle, position: slot.position,
                ...(replacePhotoId ? {replacePhotoId} : {})
            }
        }),
    remove: (version: string, photoId: string) => request<PersonPhotos>(
        currentPersonPath('/photos/' + encodeURIComponent(photoId) + '?version=' + encodeURIComponent(version)),
        {method: 'DELETE'}
    )
};
