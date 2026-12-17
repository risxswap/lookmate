import { DEVICE_TEST } from './build-target';
import { cacheError, initializeCache } from './lib/startup-cache';

const ready = initializeCache();
if (ready) require('./lib/auth');

App({
    onLaunch() {
        if (!ready) wx.showModal({ title: '无法启动', content: cacheError, showCancel: false });
        else if (DEVICE_TEST) wx.showToast({ title: '真机测试 · 开发环境', icon: 'none', duration: 2500 });
    }
});
