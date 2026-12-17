import { DEVICE_TEST_BLOCKED, STORAGE_PREFIX, USE_DEV_API } from '../config';

// One-time cutover to the studio database. This key stays fixed across builds.
const marker = STORAGE_PREFIX + 'reset:studio-20261215';
const cachedExamples = new Set(['overall-design-example.jpg', 'overall-design-example-male.jpg']);
export const cacheError = DEVICE_TEST_BLOCKED
    ? '真机测试包仅限开发版预览，请从微信开发者工具重新扫码。'
    : '本地缓存清理未完成，请关闭小程序后重新打开。';
let blocked = DEVICE_TEST_BLOCKED;

export function cacheBlocked(): boolean { return blocked; }

export function assertCacheReady(): void {
    if (blocked) throw new Error(cacheError);
}

export function initializeCache(): boolean {
    // Both debug namespaces have no legacy data to reset.
    if (USE_DEV_API) return !blocked;
    try {
        if (wx.getStorageSync(marker) !== true) {
            for (const key of wx.getStorageInfoSync().keys) {
                if (key.startsWith(STORAGE_PREFIX)) wx.removeStorageSync(key);
            }
            // Private images use temporary downloads. Only the two bundled
            // previews are copied into the persistent user-data directory.
            const files = wx.getFileSystemManager();
            const root = wx.env.USER_DATA_PATH;
            for (const name of files.readdirSync(root)) {
                if (cachedExamples.has(name)) files.unlinkSync(root + '/' + name);
            }
            wx.setStorageSync(marker, true);
        }
        blocked = false;
        return true;
    } catch {
        blocked = true;
        return false;
    }
}
