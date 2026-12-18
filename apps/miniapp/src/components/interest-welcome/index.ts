import { id, type Event } from '../../features/page';
import { channelNames } from '../../features/recommendation';

// Bundled thumbnails use CC0 photos from the v2 scene catalog, named by scene key.
const covers: Record<string, string> = {
    HIKING: 'ALPINE_MEADOW', STREET: 'NEON', HERITAGE: 'CANAL_TOWN',
    DAILY: 'VINTAGE_CAFE', NATURE: 'GINKGO', TRAVEL: 'OBSERVATION',
    COAST: 'PALM_COVE', SPORT: 'BASKET', STUDIO: 'WHITE_STUDIO'
};

Component({
    properties: { saving: Boolean, error: String },
    data: {
        options: Object.entries(channelNames).map(([code, label]) => ({
            code, label, selected:false, cover:'/assets/interest-welcome/' + covers[code] + '.jpg'
        })),
        count: 0
    },
    methods: {
        toggle(event: Event) {
            if (this.data.saving) return;
            const code = id(event);
            const options = this.data.options.map(option =>
                option.code === code ? { ...option, selected:!option.selected } : option);
            this.setData({ options, count:options.filter(item => item.selected).length });
        },
        confirm() {
            if (this.data.saving || !this.data.count) return;
            const channels = this.data.options.filter(item => item.selected).map(item => item.code);
            this.triggerEvent('confirm', { channels });
        },
        skip() {
            if (!this.data.saving) this.triggerEvent('skip');
        },
        close(event: WechatMiniprogram.CustomEvent<{visible:boolean}>) {
            if (!event.detail.visible) this.skip();
        }
    }
});
