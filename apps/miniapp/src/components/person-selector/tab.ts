import { getAccount, requireAccount, type Account } from '../../lib/auth';
import { currentPersonId, currentPersonScope, selectPerson, type Workspace } from '../../lib/current-person';
import type { Person } from '../../lib/people';
import { errorMessage } from '../../lib/ui';

export const personData = () => ({ person: null as Person | null, personScope: '', switching: false });
export type Change = WechatMiniprogram.CustomEvent<Workspace>;
type Tab = {
    data: ReturnType<typeof personData> & { busy: boolean };
    setData(data: Record<string, unknown>): void;
    clearPerson(): void;
};
const reads = new WeakMap<Tab, object>();

export function resetIfChanged(view: Tab) {
    if (view.data.personScope && view.data.personScope !== currentPersonScope()) {
        reads.delete(view);
        view.clearPerson();
        view.setData({ ...personData(), busy: false, error: '' });
    }
}

export function switching(this: Tab, event: WechatMiniprogram.CustomEvent<{active: boolean}>) {
    this.setData({ switching: event.detail.active });
}

export function cancelRead(view: Tab) {
    if (reads.delete(view)) view.setData({ busy: false });
}

// Each tab keeps only one person’s data. Reset before showing a previously hidden
// tab and again after verification, since a missing person can change the scope.
export async function loadTab(view: Tab, load: (account: Account, result: Workspace, current: () => boolean) => Promise<void>, verified?: Workspace) {
    resetIfChanged(view);
    const ticket = {};
    reads.set(view, ticket);
    const owner = getAccount()?.id;
    let scope = currentPersonScope();
    const current = () => reads.get(view) === ticket && scope === currentPersonScope();
    view.setData({ busy: true, error: '' });
    try {
        const account = verified ? getAccount() : await requireAccount();
        if (!account || reads.get(view) !== ticket || (owner && owner !== account.id)) return;
        scope = currentPersonScope();
        const result = verified || await selectPerson(currentPersonId(), current);
        if (!result || reads.get(view) !== ticket || result.currentPerson.id !== currentPersonId()) return;
        scope = currentPersonScope();
        if (view.data.personScope && scope !== view.data.personScope) view.clearPerson();
        view.setData({ person: result.currentPerson, personScope: scope });
        await load(account, result, current);
    } catch (error) {
        if (current()) view.setData({ error: errorMessage(error) });
    } finally {
        if (reads.get(view) === ticket) {
            reads.delete(view);
            resetIfChanged(view);
            view.setData({ busy: false });
            if (owner && getAccount() && owner !== getAccount()?.id) wx.reLaunch({ url: '/pages/home/index' });
        }
    }
}
