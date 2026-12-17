import { peopleApi, type Person } from '../../lib/people';
import { currentPersonScope, selectPerson } from '../../lib/current-person';
import { PagedList } from '../../features/account-list';
import { errorMessage } from '../../lib/ui';

const lists = new WeakMap<object, PagedList<Person>>();

function personChoices(items: Person[], current: Person | null) {
    // PagedList already deduplicates by ID. The current person may be on a later page.
    const counts = new Map<string, number>();
    for (const { name } of items) counts.set(name, (counts.get(name) ?? 0) + 1);
    if (current && !items.some(item => item.id === current.id)) {
        counts.set(current.name, (counts.get(current.name) ?? 0) + 1);
    }
    return items.map(({ id, name, relationship }) => {
        const number = (counts.get(name) ?? 0) > 1 ? '#' + id : '';
        const note = [relationship?.trim(), number].filter(Boolean).join(' · ');
        return { id, name, note, selected: id === current?.id };
    });
}

Component({
    options: { styleIsolation: 'apply-shared' },
    properties: {
        title: String,
        person: { type: Object, value: null as Person | null }
    },
    data: {
        open: false, loading: false, refreshing: false, choices: [] as ReturnType<typeof personChoices>, hasMore: false,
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
            this.setData({ loading: true, refreshing: refresh && !!this.data.choices.length, error: '' });
            try {
                await pager.load(peopleApi.list, refresh);
            } catch {
                // PagedList retains prior rows and the error for a page-specific retry.
            }
            if (pager !== lists.get(this) || scope !== currentPersonScope()) return;
            this.setData({
                choices: personChoices(pager.items, this.data.person),
                loading: false, refreshing: false, error: pager.error, hasMore: pager.hasMore
            });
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
