import { peopleApi, type Person } from '../../lib/people';
import { currentPersonScope, selectPerson } from '../../lib/current-person';
import { PagedList } from '../../features/account-list';
import { errorMessage } from '../../lib/ui';

const lists = new WeakMap<object, PagedList<Person>>();

Component({
    options: { styleIsolation: 'apply-shared' },
    properties: {
        person: { type: Object, value: null as Person | null }
    },
    data: {
        open: false, loading: false, choices: [] as Person[], hasMore: false,
        error: '', pending: '', selectionError: '', read: 0
    },
    pageLifetimes: {
        hide() { this.close(); }
    },
    lifetimes: {
        detached() { lists.delete(this); }
    },
    methods: {
        async showPicker() {
            lists.set(this, new PagedList<Person>());
            this.setData({ open: true, choices: [], selectionError: '' });
            await this.load(true);
        },
        async load(refresh = false) {
            const pager = lists.get(this);
            if (!pager || pager.loading) return;
            const scope = currentPersonScope();
            this.setData({ loading: true, error: '' });
            try {
                await pager.load(peopleApi.list, refresh);
            } catch {
                // PagedList retains prior rows and the error for a page-specific retry.
            }
            if (pager !== lists.get(this) || scope !== currentPersonScope()) return;
            this.setData({ choices: pager.items, loading: false, error: pager.error, hasMore: pager.hasMore });
        },
        more() { return this.load(); },
        refresh() { return this.load(true); },
        close() {
            lists.delete(this);
            if (this.data.pending) this.triggerEvent('switching', { active: false });
            this.setData({ open: false, pending: '', choices: [], read: this.data.read + 1 });
        },
        visibility(event: WechatMiniprogram.CustomEvent<{visible: boolean}>) {
            if (!event.detail.visible) this.close();
        },
        async choose(event: WechatMiniprogram.CustomEvent) {
            const target = String(event.currentTarget.dataset.id);
            if (target === this.data.pending) return;
            const read = this.data.read + 1;
            const current = () => lists.has(this) && read === this.data.read;
            this.setData({ pending: target, read, selectionError: '' });
            this.triggerEvent('switching', { active: true });
            try {
                const result = await selectPerson(target, current);
                if (!current()) return;
                if (result) this.triggerEvent('change', result);
                this.close();
            } catch (error) {
                if (!current()) return;
                this.setData({ pending: '', selectionError: errorMessage(error) });
                this.triggerEvent('switching', { active: false });
            }
        },
        manage() {
            this.close();
            wx.navigateTo({ url: '/pages/people/index' });
        }
    }
});
