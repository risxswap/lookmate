/** 只在开发者工具调试开发版时使用 frp，真机预览与发布版本沿用生产地址。 */
export const DEVTOOLS_DEBUG = typeof wx !== 'undefined'
    && wx.getDeviceInfo?.().platform === 'devtools'
    && wx.getAccountInfoSync?.().miniProgram.envVersion === 'develop';
export const API_BASE = DEVTOOLS_DEBUG ? 'https://lookmate-dev.labno3.com/api' : 'https://lookmate.labno3.com/api';
export const STORAGE_PREFIX = DEVTOOLS_DEBUG ? 'lookmate:mini-dev:' : 'lookmate:mini:';
export const REQUEST_TIMEOUT = 20000;
