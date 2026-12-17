import { DEVICE_TEST } from './build-target';

function isDevelopmentVersion(): boolean {
    try {
        return wx.getAccountInfoSync?.().miniProgram.envVersion === 'develop';
    } catch (error) {
        // Preserve the normal project's failure instead of switching a broken simulator to production.
        if (!DEVICE_TEST) throw error;
        return false;
    }
}

// The dedicated project must never use production data, even if its version is unreadable.
export const DEVICE_TEST_BLOCKED = DEVICE_TEST && !isDevelopmentVersion();
export const USE_DEV_API = DEVICE_TEST || (typeof wx !== 'undefined'
    && wx.getDeviceInfo?.().platform === 'devtools' && isDevelopmentVersion());
export const API_BASE = USE_DEV_API ? 'https://lookmate-dev.labno3.com/api' : 'https://lookmate.labno3.com/api';
export const STORAGE_PREFIX = DEVICE_TEST ? 'lookmate:mini-device:' : USE_DEV_API ? 'lookmate:mini-dev:' : 'lookmate:mini:';
export const REQUEST_TIMEOUT = 20000;
