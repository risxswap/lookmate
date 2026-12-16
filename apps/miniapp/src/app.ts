import { cacheError, initializeCache } from './lib/startup-cache';

const ready = initializeCache();
if (ready) require('./lib/auth');

App({
    onLaunch() {
        if (!ready) wx.showModal({ title: '无法启动', content: cacheError, showCancel: false });
    }
});
