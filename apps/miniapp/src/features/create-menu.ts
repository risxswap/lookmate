import { switching, type personData } from '../components/person-selector/tab';
import { currentPersonId, currentPersonScope } from '../lib/current-person';
import { id, type Event } from './page';
import { studioPath } from './studio';

type MenuView = {
    data: ReturnType<typeof personData> & { createOpen: boolean };
    disposed?: boolean;
    setData(values: Record<string, unknown>): void;
    closeCreate(): void;
    chooseGalleryEntry?(event: Event): void | Promise<void>;
};

function verifiedPerson(view: MenuView) {
    const { person, switching, personScope } = view.data;
    if (!view.disposed && !switching && person && person.id === currentPersonId() && personScope === currentPersonScope()) {
        return person;
    }
}

export const createMenu = {
    switching(this: ThisParameterType<typeof switching> & MenuView, event: Parameters<typeof switching>[0]) {
        if (event.detail.active) this.closeCreate();
        switching.call(this, event);
    },
    openCreate(this: MenuView) {
        if (verifiedPerson(this)) this.setData({createOpen: true});
    },
    closeCreate(this: MenuView) {
        if (this.data.createOpen) this.setData({createOpen: false});
    },
    createVisibility(this: MenuView, event: WechatMiniprogram.CustomEvent<{visible: boolean}>) {
        if (!event.detail.visible) this.closeCreate();
    },
    chooseCreate(this: MenuView, event: Event) {
        if (!this.data.createOpen) return;
        this.closeCreate();
        const person = verifiedPerson(this);
        if (!person) return;
        const entry = id(event);
        if (entry !== 'free' && entry !== 'group' && entry !== 'reference') return this.chooseGalleryEntry?.(event);
        const option = entry === 'group' ? '&group=1' : entry === 'reference' ? '&origin=REFERENCE' : '';
        wx.navigateTo({url: studioPath('OVERALL', person.id) + option});
    }
};
