import { galleryData, galleryMethods } from '../design/gallery';

Component({
    options: {styleIsolation: 'apply-shared'},
    data: galleryData(true),
    methods: {...galleryMethods},
    lifetimes: {
        attached() { void this.refreshPerson(); },
        detached() { this.onUnload(); }
    }
});
