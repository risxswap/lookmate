import { currentPersonScope } from '../lib/current-person';
import { getAccount, requireAccount } from '../lib/auth';
import { errorMessage } from '../lib/ui';
export type Event = WechatMiniprogram.CustomEvent;
export const value = (e: Event): string => String(e.detail.value ?? '');
export const id = (e: Event): string => String(e.currentTarget.dataset.id ?? '');
export const go = (e: Event): void => {
    wx.navigateTo({
        url: String(e.currentTarget.dataset.url)
    });
};
export interface View {
    data: {
        busy?: boolean;
    };
    setData(data: Record<string, unknown>): void;
}
interface PersonView extends View {
    scope?: string;
    disposed?: boolean;
}
export function samePerson(view: PersonView): boolean {
    return !view.disposed && view.scope === currentPersonScope();
}
/** Editors belong to the account and person that opened them. */
export async function personAction(view: PersonView, task: () => Promise<void>, busyAction?: string): Promise<void> {
    if (view.disposed) return;
    if (!view.scope) view.scope = currentPersonScope();
    if (!samePerson(view)) {
        wx.reLaunch({url: '/pages/wardrobe/index'});
        return;
    }
    return runAction(view, task, true, busyAction);
}
const owners = new WeakMap<object, string>();
/** A loaded page belongs to one account. Never apply late reads or writes to another account. */
export function action(view: View, task: () => Promise<void>, busyAction?: string): Promise<void> {
    return runAction(view, task, false, busyAction);
}
async function runAction(view: PersonView, task: () => Promise<void>, personScoped: boolean, busyAction?: string): Promise<void> {
    if (view.data.busy)
        return;
    const account = getAccount()?.id;
    const bound = owners.get(view);
    if (bound && account && bound !== account) {
        wx.reLaunch({
            url: '/pages/home/index'
        });
        return;
    }
    if (account)
        owners.set(view, account);
    const original = view.setData.bind(view);
    const expected = account || bound;
    const valid = () => !expected || getAccount()?.id === expected;
    view.setData = (data: Record<string, unknown>) => {
        if (valid() && (!personScoped || samePerson(view)))
            original(data);
        else if (!getAccount())
            original(Object.fromEntries(Object.entries(data).filter(([key]) => key === 'error' || key === 'busy')));
    };
    view.setData({
        busy: true, error: '', ...(busyAction && {busyAction})
    });
    try {
        await task();
        if (!account && getAccount()?.id)
            owners.set(view, getAccount()!.id);
    }
    catch (error) {
        view.setData({
            error: errorMessage(error)
        });
    }
    finally {
        view.setData = original;
        if (personScoped && view.disposed) return;
        if (personScoped && !samePerson(view) && valid()) {
            wx.reLaunch({url: '/pages/wardrobe/index'});
        } else if (valid() || !getAccount())
            original({
                busy: false, ...(busyAction && {busyAction: ''})
            });
        else
            wx.reLaunch({
                url: '/pages/home/index'
            });
    }
}
export async function owner(): Promise<string | null> {
    return (await requireAccount())?.id || null;
}
export const stillOwner = (account: string): boolean => getAccount()?.id === account;
export const statusLabel: Record<string, string> = {
    WAITING: '排队中', CANCELLING: '取消中', CANCELLED: '已取消', QUEUED: '等待处理', PLANNING: '正在规划', GENERATING: '正在生成', SAVING: '正在保存', SUCCEEDED: '已完成', FAILED: '失败', UNKNOWN: '结果待确认', PENDING: '等待识别', RUNNING: '正在识别'
};
export const isActive = (status?: string): boolean => !!status && [
    'WAITING', 'CANCELLING', 'QUEUED', 'PLANNING', 'GENERATING', 'SAVING', 'PENDING', 'RUNNING'
].includes(status);
