import { list } from './api';
import { assertAccount, request } from './request';
import { readStored, uuid, writeStored } from './storage';

export type PersonStatus = 'ACTIVE' | 'ARCHIVED';
export interface Person {
    id: string;
    name: string;
    relationship: string | null;
    version: string;
    status: PersonStatus;
    isDefault: boolean;
    photoConsentAt: string | null;
}
interface Creation {
    name: string;
    relationship?: string;
    clientRequestId: string;
}
const pendingKey = 'pending-person';
export const pendingPerson = (accountId: string) => readStored<Creation>(pendingKey, accountId);
const path = (id: string) => '/people/' + encodeURIComponent(id);

export const peopleApi = {
    list: (page = 1, pageSize = 20, status: PersonStatus = 'ACTIVE') =>
        list<Person>('/people', page, pageSize, {status}),
    get: (id: string) => request<Person>(path(id)),
    async create(accountId: string, name: string, relationship?: string) {
        const prior = pendingPerson(accountId);
        const body = prior && prior.name === name && prior.relationship === relationship
            ? prior
            : {name, ...(relationship ? {relationship} : {}), clientRequestId: await uuid()};
        assertAccount(accountId);
        // A lost response can be retried explicitly, including after the page is reopened.
        writeStored(pendingKey, body, accountId);
        const person = await request<Person>('/people', {method:'POST', body});
        if (pendingPerson(accountId)?.clientRequestId === body.clientRequestId) writeStored(pendingKey, null, accountId);
        return person;
    },
    update: (person: Person, name: string, relationship: string | null) =>
        request<Person>(path(person.id), {method:'PATCH', body:{version:person.version, name, relationship}}),
    archive: (person: Person, replacementPersonId?: string) =>
        request<Person>(path(person.id) + '/archive', {method:'POST',
            body:{version:person.version, ...(replacementPersonId ? {replacementPersonId} : {})}}),
    restore: (person: Person) =>
        request<Person>(path(person.id) + '/restore', {method:'POST', body:{version:person.version}})
};
