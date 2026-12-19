import { filterGroups, toggleFilter, type CatalogFilterChange } from '../../features/catalog-filter';
import { id, type Event } from '../../features/page';

type Scope = CatalogFilterChange['scope'];
const tabs = [
    {key:'featured', label:'为你精选', compact:'精选'},
    {key:'all', label:'全部图库', compact:'全部'},
    {key:'favorites', label:'我的收藏', compact:'收藏'},
    {key:'recent', label:'最近使用', compact:'最近使用'}
];

Component({
    properties: {
        kind: String, personId: String, scope: String, filters: {type:Object, value:{} as Record<string,string>},
        fixedCount: Number, favoritesOnly: Boolean, studio: Boolean, disabled: Boolean,
        categories: {type:Array, value:[] as string[]}
    },
    data: {
        tabs, opened:false, draft:{} as Record<string,string>,
        groups:[] as ReturnType<typeof filterGroups>, selected:[] as {id:string; label:string}[]
    },
    observers: {
        'personId,kind,fixedCount,scope,disabled'() { this.dismiss(); },
        'kind,fixedCount,categories,filters'() {
            const groups = filterGroups(this.data, this.data.filters);
            // Some names occur in more than one group, e.g. 通勤 as occasion and style.
            const selected = groups.flatMap(group => group.options.filter(option => option.selected).map(({id, label}) => {
                const ambiguous = groups.some(other => other !== group && other.options.some(item => item.label === label));
                return {id, label: ambiguous ? group.title + ' · ' + label : label};
            }));
            this.setData({selected});
            if (this.data.opened) this.setData({groups: filterGroups(this.data, this.data.draft)});
        }
    },
    pageLifetimes: {hide() { this.dismiss(); }},
    methods: {
        dismiss() {
            if (this.data.opened) this.setData({opened:false, draft:{}, groups:[]});
        },
        close(event: Event) {
            if (!event.detail?.visible) this.dismiss();
        },
        open() {
            if (this.data.disabled || this.data.scope === 'recent') return;
            const draft = {...this.data.filters};
            this.setData({opened:true, draft, groups:filterGroups(this.data, draft)});
        },
        reset() {
            this.setData({draft:{}, groups:filterGroups(this.data, {})});
        },
        toggle(event: Event) {
            const draft = toggleFilter(this.data.kind, this.data.draft, id(event));
            this.setData({draft, groups:filterGroups(this.data, draft)});
        },
        change(scope: Scope, filters: Record<string,string>) {
            if (this.data.disabled) return;
            if (this.data.favoritesOnly) scope = 'favorites';
            if (scope === 'featured' || scope === 'recent') filters = {};
            if (scope === this.data.scope && JSON.stringify(filters) === JSON.stringify(this.data.filters)) return;
            this.triggerEvent('change', {scope, filters});
        },
        switchScope(event: Event) {
            this.change(id(event) as Scope, this.data.filters);
        },
        apply() {
            if (!this.data.opened) return;
            const draft = this.data.draft;
            this.dismiss();
            const scope = this.data.scope === 'featured' && Object.keys(draft).length ? 'all' : this.data.scope as Scope;
            this.change(scope, draft);
        },
        remove(event: Event) {
            this.change(this.data.scope as Scope, toggleFilter(this.data.kind, this.data.filters, id(event)));
        }
    }
});
