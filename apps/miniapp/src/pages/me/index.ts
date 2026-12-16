import { loadTab, personData, switching, cancelRead, type Change } from '../../components/person-selector/tab';
import type { Workspace } from '../../lib/current-person';
import { go } from '../../features/page';
import { fileUrl } from '../../lib/files';
import type { Account } from '../../types/api';

Page({
    switching,
    data: {
        ...personData(),
        account: null as Account | null,
        avatar: '',
        error: '',
        busy: false
    },
    onShow() {
        void this.load();
    },
    async onPullDownRefresh() {
        await this.load();
        wx.stopPullDownRefresh();
    },
    go,
    clearPerson() {
        this.setData({ account: null, avatar: '' });
    },
    changePerson(event: Change) {
        return this.load(event.detail);
    },
    onHide() { cancelRead(this); },
    onUnload() { cancelRead(this); },
    async load(verified?: Workspace) {
        await loadTab(this, async (account, _, current) => {
            this.setData({ account });
            const avatar = account.avatarFileId ? await fileUrl(account.avatarFileId, 'THUMBNAIL') : '';
            if (current()) this.setData({ avatar });
        }, verified?.currentPerson ? verified : undefined);
    },
    avatarError() {
        this.setData({ avatar: '' });
    }
});
