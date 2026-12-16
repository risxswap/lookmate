import { id, type Event } from '../../features/page';
import { studioPath } from '../../features/studio';
import { currentPersonScope } from '../../lib/current-person';
import type { personData } from '../../components/person-selector/tab';

export function shortcut(this: {data: ReturnType<typeof personData>}, event: Event) {
    const {person, personScope, switching} = this.data;
    if (!person || switching || personScope !== currentPersonScope()) return;
    const entry = id(event);
    if (entry !== 'group' && entry !== 'reference') return;
    const option = entry === 'group' ? '&group=1' : '&origin=REFERENCE';
    wx.navigateTo({url: studioPath('OVERALL', person.id) + option});
}
