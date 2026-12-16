import { owner, id, type Event } from '../../features/page';
import { confirm, errorMessage, toast } from '../../lib/ui';
import { chooseAndUpload, fileUrl } from '../../lib/files';
import { currentPersonId, currentPersonScope } from '../../lib/current-person';
import { personPhotos, type PersonPhoto, type PersonPhotos, type PhotoSlot } from '../../lib/person-photos';

interface Slot extends PhotoSlot { key: string; name: string }
interface Row extends Slot { photo: PersonPhoto | null; url: string }

const definitions: Slot[] = [
    {key: 'PORTRAIT', angle: 'PORTRAIT', name: '正面头像照', position: 1},
    {key: 'FULL_BODY', angle: 'FULL_BODY', name: '正面全身照', position: 1},
    {key: 'LEFT_FACE', angle: 'LEFT_FACE', name: '左侧脸', position: 1},
    {key: 'RIGHT_FACE', angle: 'RIGHT_FACE', name: '右侧脸', position: 1},
    {key: 'SIDE_BODY', angle: 'SIDE_BODY', name: '侧面全身照', position: 1},
    ...Array.from({length: 5}, (_, i): Slot => ({
        key: 'SUPPLEMENT-' + (i + 1), angle: 'SUPPLEMENT', name: '补充照片 ' + (i + 1), position: i + 1
    }))
];

Page({
    data: {
        scope: '', rows: [] as Row[], version: '', authorized: false, error: '', busy: false
    },
    sequence: 0,
    onShow() {
        void this.load();
    },
    onUnload() {
        this.sequence++;
    },
    async onPullDownRefresh() {
        try { await this.load(); }
        finally { wx.stopPullDownRefresh(); }
    },
    async run(task: (current: () => boolean) => Promise<void>) {
        const scope = this.data.scope;
        if (this.data.busy || scope !== currentPersonScope()) return;
        const sequence = ++this.sequence;
        const current = () => this.sequence === sequence && scope === currentPersonScope();
        this.setData({busy: true, error: ''});
        try {
            await task(current);
        } catch (error) {
            if (current()) this.setData({error: errorMessage(error)});
        } finally {
            if (this.sequence === sequence) this.setData({busy: false});
        }
    },
    async load() {
        const scope = currentPersonScope();
        if (this.data.scope !== scope) {
            this.setData({scope, rows: [], version: '', authorized: false, busy: false, error: ''});
        }
        await this.run(async current => {
            if (!await owner()) return;
            if (!current()) {
                if (this.data.scope === scope) await this.load();
                return;
            }
            await this.applyPhotos(await personPhotos.list(), current);
        });
    },
    async applyPhotos(result: PersonPhotos, current: () => boolean) {
        if (!current()) return;
        const rows = await Promise.all(definitions.map(async slot => {
            const photo = result.photos.find(p => p.angle === slot.angle && p.position === slot.position) || null;
            const prior = photo && this.data.rows.find(row => row.photo?.fileId === photo.fileId);
            const url = photo ? (prior && prior.url) || await fileUrl(photo.fileId, 'THUMBNAIL').catch(() => '') : '';
            return {...slot, photo, url};
        }));
        if (current()) this.setData({version: result.version, authorized: !!result.photoConsentAt, rows});
    },
    thumbnailError(e: Event) {
        const index = this.data.rows.findIndex(row => row.key === id(e) && row.url === e.currentTarget.dataset.url);
        if (index >= 0) this.setData({[`rows[${index}].url`]: ''});
    },
    async photoMenu(e: Event) {
        const row = this.data.rows.find(item => item.key === id(e));
        if (!row?.photo) return;
        const photoId = row.photo.id;
        await this.run(async current => {
            const selection = await new Promise<number | null>(resolve => wx.showActionSheet({
                itemList: ['更换照片', '删除照片'],
                success: result => resolve(result.tapIndex),
                fail: () => resolve(null)
            }));
            if (!current()) return;
            if (selection === 0) await this.uploadPhoto(row, current);
            if (selection === 1 && await confirm('删除这张人物照片？历史设计仍保留原有图片。') && current()) {
                await this.applyPhotos(await personPhotos.remove(this.data.version, photoId), current);
                if (current()) toast('照片已删除');
            }
        });
    },
    async upload(e: Event) {
        const row = this.data.rows.find(item => item.key === id(e));
        if (row && !row.photo) await this.run(current => this.uploadPhoto(row, current));
    },
    async uploadPhoto(row: Row, current: () => boolean) {
        const personId = currentPersonId();
        if (!this.data.authorized) {
            if (!await confirm('这是我的照片，或我已获本人授权', '确认照片使用授权') || !current()) return;
            const person = await personPhotos.consent(this.data.version);
            if (!current()) return;
            if (person.id !== personId || !person.photoConsentAt) throw new Error('未能确认照片使用授权，请重试');
            this.setData({version: person.version, authorized: true});
        }
        const [fileId] = await chooseAndUpload(1, 'PERSON_PHOTO', personId);
        if (!fileId || !current()) return;
        const saved = await personPhotos.save(this.data.version, fileId, row, row.photo?.id);
        await this.applyPhotos(saved, current);
        if (current()) toast('照片已保存');
    },
    async preview(e: Event) {
        const row = this.data.rows.find(row => row.key === id(e));
        if (!row?.photo) return;
        const fileId = row.photo.fileId;
        await this.run(async current => {
            const url = await fileUrl(fileId);
            if (current()) wx.previewImage({urls: [url]});
        });
    }
});
