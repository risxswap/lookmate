import type { Account } from '../lib/auth';

export type Registration = Pick<Account, 'id' | 'defaultPersonId'>;

// A launch URL or an empty list of interests cannot establish that this is a new account.
let pending: Registration | undefined;

export function launchHome(registered?: Account) {
    const next = registered && { id: registered.id, defaultPersonId: registered.defaultPersonId };
    pending = next;
    wx.reLaunch({
        url: '/pages/home/index',
        fail: () => { if (pending === next) pending = undefined; }
    });
}

export function takeRegistration() {
    const registration = pending;
    pending = undefined;
    return registration;
}
