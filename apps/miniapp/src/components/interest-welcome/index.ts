import { id, type Event } from '../../features/page';
import { interestCards } from '../../features/interest-cards';

Component({
    properties: { saving: Boolean, error: String },
    data: {
        options: interestCards.map(card => ({ ...card, selected:false })),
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
