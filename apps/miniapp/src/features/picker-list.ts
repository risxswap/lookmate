import { loadCovers, forgetFileImage } from '../lib/files';
import { type PagedList, type PageResult } from '../lib/pagination';
import { errorMessage } from '../lib/ui';

export type PickerCover = { coverFileId: string; cover: string; coverLoading: boolean };

export async function loadPickerPage<T extends { id: string }>(
    list: PagedList<T>, fetchPage: (page: number, size: number) => Promise<PageResult<T>>,
    refresh: boolean, showError: (message: string) => void, showCovers: () => Promise<void>
) {
    try {
        await list.load(fetchPage, refresh);
    } catch (error) {
        showError(errorMessage(error));
        return;
    }
    showError('');
    await showCovers();
}

/** Publish the page first. Appending fetches only newly seen covers, explicit retry fills gaps. */
export function showPickerCovers<T>(
    items: T[], fileId: (item: T) => string, displayed: PickerCover[], retryMissing: boolean,
    show: (rows: (T & PickerCover)[], failed: boolean) => void,
    current: () => boolean, update: (fileId: string, cover: string) => void
) {
    const previous = new Map(displayed.map(row => [row.coverFileId, row]));
    const rows = items.map(item => {
        const id = fileId(item);
        const prior = previous.get(id);
        const cover = prior?.cover || '';
        const coverLoading = !!id && !cover && (!prior || prior.coverLoading || retryMissing);
        return { ...item, coverFileId: id, cover, coverLoading };
    });
    show(rows, rows.some(row => !!row.coverFileId && !row.cover && !row.coverLoading));
    return loadCovers(rows.filter(row => row.coverLoading).map(row => row.coverFileId), current, update);
}

export function coverPatch(field: string, rows: PickerCover[], id: string, cover: string) {
    const patch: Record<string, unknown> = {};
    rows.forEach((row, index) => {
        if (row.coverFileId !== id || !row.coverLoading) return;
        patch[field + '[' + index + '].cover'] = cover;
        patch[field + '[' + index + '].coverLoading'] = false;
    });
    return patch;
}

export function clearPickerCover<T extends PickerCover>(rows: T[], fileId: string, path: string) {
    if (!path || !rows.some(row => row.coverFileId === fileId && row.cover === path)) return;
    forgetFileImage(fileId, path);
    return rows.map(row => row.coverFileId === fileId && row.cover === path ? { ...row, cover: '' } : row);
}
