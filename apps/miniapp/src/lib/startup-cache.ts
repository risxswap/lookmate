import { DEVTOOLS_DEBUG, STORAGE_PREFIX } from '../config';

// One-time cutover to the studio database. This key stays fixed across builds.
const marker = STORAGE_PREFIX + 'reset:studio-20261215';
const cachedExamples = new Set(['overall-design-example.jpg', 'overall-design-example-male.jpg']);
export const cacheError = '本地缓存清理未完成，请关闭小程序后重新打开。';
let blocked = false;

export function cacheBlocked(): boolean { return blocked; }

export function assertCacheReady(): void {
    if (blocked) throw new Error(cacheError);
}

export function initializeCache(): boolean {
    // The separate debug namespace has no legacy data to reset.
    if (DEVTOOLS_DEBUG) return true;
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
