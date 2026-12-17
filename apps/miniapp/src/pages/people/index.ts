import { PagedList } from '../../features/account-list';
import { action, id, owner, stillOwner, value, type Event } from '../../features/page';
import { peopleApi, pendingPerson, type Person, type PersonStatus } from '../../lib/people';
import { confirm, toast } from '../../lib/ui';

function rows(items: Person[]) {
    const names = new Set<string>();
    const duplicates = new Set<string>();
    for (const item of items) {
        if (names.has(item.name)) duplicates.add(item.name);
        names.add(item.name);
    }
    return items.map(item => ({...item, initial: Array.from(item.name)[0], showId: duplicates.has(item.name)}));
}

Page({
    data: {
        status: 'ACTIVE' as PersonStatus, items: [] as ReturnType<typeof rows>,
        loaded: false, total: 0, hasMore: false, busy: false, error: '',
        editing: false, target: null as Person | null, name: '', relationship: '', pending: false,
        replacing: null as Person | null
    },
    pager: null as PagedList<Person> | null,
    accountId: '',
    onLoad() {
        this.pager = new PagedList<Person>();
        return this.refresh();
    },
    onShow() {
        if (!this.accountId && !this.data.busy) return this.refresh();
        if (this.accountId && !stillOwner(this.accountId)) {
            this.setData({items: [], editing: false, replacing: null, target: null, name: '', relationship: ''});
            wx.reLaunch({url:'/pages/home/index'});
        }
    },
    onUnload() {
        this.pager?.invalidate();
        this.pager = null;
    },
    async onPullDownRefresh() {
        try {
            if (!this.data.editing) await this.refresh();
        } finally {
            wx.stopPullDownRefresh();
        }
    },
    onReachBottom() {
        if (this.data.hasMore && !this.data.error && !this.data.editing) return this.retry();
    },
    refresh() {
        return action(this, async () => {
            const account = await owner();
            if (!account || !this.pager || !stillOwner(account)) return;
            this.accountId = account;
            this.setData({replacing:null});
            await this.loadList(true);
        });
    },
    retry() {
        if (!this.accountId || (this.data.error && !this.pager?.error)) return this.refresh();
        return action(this, () => this.loadList(false), 'more');
    },
    switchStatus(e: Event) {
        const status = id(e);
        if ((status !== 'ACTIVE' && status !== 'ARCHIVED') || this.data.status === status) return;
        return action(this, async () => {
            this.setData({status, items:[], loaded:false, hasMore:false, total:0, replacing:null});
            await this.loadList(true);
        });
    },
    async loadList(refresh: boolean) {
        const pager: PagedList<Person> | null = this.pager;
        const status = this.data.status;
        if (!pager || !this.accountId || !stillOwner(this.accountId)) return;
        pager.selectScope(status);
        await pager.load((page, size) => peopleApi.list(page, size, status), refresh);
        if (pager === this.pager && stillOwner(this.accountId)) this.syncList(pager);
    },
    syncList(pager: PagedList<Person>) {
        this.setData({items: rows(pager.items), total:pager.total, hasMore:pager.hasMore, loaded:true});
    },
    person(e: Event): Person | undefined {
        if (!this.accountId || !stillOwner(this.accountId)) return;
        return this.pager?.items.find((item: Person) => item.id === id(e));
    },
    add() {
        if (this.data.busy || !this.accountId || !stillOwner(this.accountId)) return;
        const pending = pendingPerson(this.accountId);
        this.setData({editing:true, target:null, error:'', pending:!!pending,
            name:pending?.name ?? '', relationship:pending?.relationship ?? ''});
    },
    edit(e: Event) {
        const target = this.person(e);
        if (!target || target.status !== 'ACTIVE' || this.data.busy) return;
        this.setData({editing:true, target, error:'', pending:false, name:target.name, relationship:target.relationship ?? ''});
    },
    input(e: Event) {
        const field = id(e);
        if (field === 'name' || field === 'relationship') this.setData({[field]:value(e)});
    },
    close() {
        if (!this.data.busy) this.setData({editing:false, target:null, name:'', relationship:'', error:''});
    },
    visibility(e: Event) {
        if (!e.detail.visible) this.close();
    },
    save() {
        return action(this, async () => {
            const {editing, target} = this.data;
            if (!editing || !stillOwner(this.accountId)) return;
            const name = this.data.name.trim();
            const relationship = this.data.relationship.trim();
            if (!name || Array.from(name).length > 64) throw new Error('请填写 1 至 64 字的称呼');
            if (Array.from(relationship).length > 32) throw new Error('关系不能超过 32 字');
            const person = target
                ? await peopleApi.update(target, name, relationship || null)
                : await peopleApi.create(this.accountId, name, relationship || undefined);
            if (!this.pager || !stillOwner(this.accountId)) return;
            this.setData({editing:false, target:null, name:'', relationship:''});
            toast(target ? '已保存' : '已添加人物');
            if (target) {
                this.pager.items = this.pager.items.map((p: Person) => p.id === person.id ? person : p);
                this.syncList(this.pager);
            } else {
                await this.loadList(true);
            }
        });
    },
    archive(e: Event) {
        const person = this.person(e);
        if (!person || this.data.busy || person.status !== 'ACTIVE') return;
        if (!person.isDefault) return this.changeStatus(person);
        if (this.data.total <= 1) {
            toast('请先添加或恢复另一位人物');
            return;
        }
        this.setData({replacing:person, error:''});
        wx.pageScrollTo({scrollTop:0, duration:0});
    },
    cancelReplace() {
        this.setData({replacing:null, error:''});
    },
    replace(e: Event) {
        const replacement = this.person(e);
        const person = this.data.replacing;
        if (!person || !replacement || replacement.id === person.id || replacement.status !== 'ACTIVE') return;
        return this.changeStatus(person, replacement);
    },
    restore(e: Event) {
        const person = this.person(e);
        if (person?.status === 'ARCHIVED') return this.changeStatus(person);
    },
    changeStatus(person: Person, replacement?: Person) {
        return action(this, async () => {
            const archive = person.status === 'ACTIVE';
            const label = (p: Person) => {
                const duplicate = this.data.items.some(row => row.id === p.id && row.showId);
                return '「' + p.name + '」' + (duplicate ? '（编号 ' + p.id + '）' : '');
            };
            const detail = archive
                ? '归档' + label(person) + '后不能用于新设计，仍可查看以往的设计。'
                    + (replacement ? label(replacement) + '将成为默认人物。' : '')
                : '恢复' + label(person) + '后，可以重新选择这位人物参与设计。';
            if (!await confirm(detail, archive ? '归档人物？' : '恢复人物？')) return;
            if (!this.pager || !stillOwner(this.accountId)) return;
            if (archive) await peopleApi.archive(person, replacement?.id);
            else await peopleApi.restore(person);
            if (!this.pager || !stillOwner(this.accountId)) return;
            this.pager.items = this.pager.items.filter((item: Person) => item.id !== person.id)
                .map((item: Person) => item.id === replacement?.id ? {...item, isDefault:true} : item);
            this.pager.total--;
            this.syncList(this.pager);
            this.setData({replacing:null});
            toast(archive ? '已归档' : '已恢复');
            await this.loadList(true);
        });
    }
});
