import type { Account } from '../lib/auth';
import { readStored, writeStored } from '../lib/storage';
import { interests } from './recommendation';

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

// Once a channel choice was saved, even clearing it will leave a nonzero version.
const completedKey = 'interest-welcome-completed';
const sessionOnly = new Set<string>();

export async function needsWelcome({id, defaultPersonId}: Registration) {
    try {
        if (sessionOnly.has(id) || readStored<boolean>(completedKey, id)) return false;
        const saved = await interests(defaultPersonId);
        if (!saved.version || !Array.isArray(saved.channels)) return false;
        if (saved.version === '0' && !saved.channels.length) return true;
        completeWelcome(id);
    } catch {
        // An optional prompt must not interrupt the home page. Retry on a future visit.
    }
    return false;
}

export function completeWelcome(account: string) {
    try {
        writeStored(completedKey, true, account);
    } catch {
        sessionOnly.add(account);
    }
}
