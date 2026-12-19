import { loadTab, personData, switching, cancelRead, type Change } from '../../components/person-selector/tab';
import { currentPersonScope, type Workspace } from '../../lib/current-person';
import { go } from '../../features/page';
import { channelNames, interests, type Interests } from '../../features/recommendation';
import { fileUrl } from '../../lib/files';
import type { Account } from '../../types/api';

function interestSummary(channels: string[]) {
    if (!channels.length) return '去选择';
    if (channels.length > 2) return channelNames[channels[0]] + '等 ' + channels.length + ' 项';
    return channels.map(code => channelNames[code]).join('、');
}

Page({
    switching,
    interestRevision: 0,
    data: {
        ...personData(),
        account: null as Account | null,
        avatar: '',
        interestSummary: '',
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
        this.setData({ account: null, avatar: '', interestSummary: '' });
    },
    changePerson(event: Change) {
        return this.load(event.detail);
    },
    onHide() { cancelRead(this); },
    onUnload() { cancelRead(this); },
    async load(verified?: Workspace) {
        await loadTab(this, async (account, workspace, current) => {
            this.setData({ account });
            const summary = this.loadInterestSummary(workspace.currentPerson.id, current);
            const avatar = account.avatarFileId ? await fileUrl(account.avatarFileId, 'THUMBNAIL') : '';
            if (current()) this.setData({ avatar });
            await summary;
        }, verified?.currentPerson ? verified : undefined);
    },
    async loadInterestSummary(personId: string, current: () => boolean) {
        const revision = this.interestRevision;
        const saved = await interests(personId).catch(() => null);
        if (saved && current() && revision === this.interestRevision) {
            this.setData({ interestSummary: interestSummary(saved.channels) });
        }
    },
    openInterests() {
        if (this.data.switching || this.data.personScope !== currentPersonScope()) return;
        this.selectComponent('#preferences')?.openEditor();
    },
    interestsSaved(event: WechatMiniprogram.CustomEvent<Interests & {personId: string}>) {
        const { personId, channels } = event.detail;
        if (personId !== this.data.person?.id || this.data.personScope !== currentPersonScope()) return;
        this.interestRevision++;
        this.setData({ interestSummary: interestSummary(channels) });
    },
    avatarError() {
        this.setData({ avatar: '' });
    }
});
