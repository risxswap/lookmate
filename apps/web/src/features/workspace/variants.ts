import { request } from '../../api/client';
import type { Page } from '../designs/queries';
import type { TaskStatus } from './queries';

export type Dimension = 'scene' | 'pose';
export const presets = {
  scene: { CAFE: '咖啡馆', STREET: '城市街道', BEACH: '海边', PARK: '公园' },
  pose: { STAND: '自然站立', WALK: '行走', LOOK_BACK: '回眸', SIT: '坐姿' },
} as const;

export type Choice =
  | { mode: 'AUTO' | 'KEEP' }
  | { mode: 'TEXT' | 'PRESET'; value: string }
  | { mode: 'IMAGE'; fileId: string };
export interface VariantRequest { baseFileId: string; scene: Choice; pose: Choice }
export interface VariantSubmission { key: string; body: VariantRequest }
export interface VariantPage extends Page<{ fileId: string }> {
  coverFileId: string;
  coverPage: number;
  latest: { taskId: string; status: TaskStatus; errorMessage?: string | null } | null;
}

export function variantsApi(id: string) {
  const path = '/designs/' + encodeURIComponent(id);
  return {
    page: (page: number, signal: AbortSignal) =>
      request<VariantPage>(path + '/variants?page=' + page + '&pageSize=20', { signal }),
    submit: ({ key, body }: VariantSubmission) =>
      request<{ taskId: string }>(path + '/variants', {
        method: 'POST', headers: { 'Idempotency-Key': key }, body,
      }),
    cover: (fileId: string) =>
      request<void>(path + '/cover', { method: 'PUT', body: { fileId } }),
  };
}

// The existing generation session cleanup also clears this account-scoped recovery entry.
export function variantRecovery(accountId: string, id: string) {
  const storageKey = 'lookmate:generation:variant:' + accountId + ':' + id;
  function read(): VariantSubmission | null {
    try {
      const op = JSON.parse(sessionStorage.getItem(storageKey) || 'null');
      return typeof op?.key === 'string' && op.body?.baseFileId ? op : null;
    } catch { return null; }
  }
  return {
    read,
    save: (op: VariantSubmission) => sessionStorage.setItem(storageKey, JSON.stringify(op)),
    clear: (op: VariantSubmission) => {
      if (read()?.key === op.key) sessionStorage.removeItem(storageKey);
    },
  };
}
