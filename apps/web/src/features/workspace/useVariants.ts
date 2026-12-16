import { useEffect, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError } from '../../api/client';
import { isActive, useVisible } from './queries';
import { variantRecovery, variantsApi, type Dimension, type VariantRequest, type VariantSubmission } from './variants';

type Cursor = { page: number; position: 'cover' | 'newest' | 'oldest' | { fileId: string } };
type Editor = { first: Dimension; baseFileId: string };

export function useVariants(accountId: string, id: string, initialFileId: string) {
  const client = useQueryClient();
  const visible = useVisible();
  const api = variantsApi(id);
  const recovery = variantRecovery(accountId, id);
  const [pending, setPending] = useState(recovery.read);
  const [editor, setEditor] = useState<Editor>();
  const [cursor, setCursor] = useState<Cursor>({ page: 1, position: 'cover' });
  const [watching, setWatching] = useState<string>();
  const groupKey = ['design-variants', accountId, id];
  const gallery = useQuery({
    queryKey: [...groupKey, cursor.page],
    queryFn: ({ signal }) => api.page(cursor.page, signal),
    enabled: visible,
    placeholderData: keepPreviousData,
    // Each addition can move every page boundary, including the page containing the cover.
    gcTime: 0,
    staleTime: 0,
    refetchInterval: q => visible && !q.state.error && isActive(q.state.data?.latest?.status) ? 3000 : false,
  });

  const data = gallery.data;
  const latest = data?.latest;
  const active = isActive(latest?.status);
  const ready = !!data && !gallery.isPlaceholderData && !gallery.isError;
  const items = data?.items ?? [];
  const targetId = typeof cursor.position === 'object' ? cursor.position.fileId : data?.coverFileId;
  const index = cursor.position === 'oldest' ? items.length - 1 : cursor.position === 'newest' ? 0 :
    items.findIndex(item => item.fileId === targetId);
  const current = items[index]?.fileId ?? data?.coverFileId ?? initialFileId;
  // The API orders newest first. Both clients show the original as image 1.
  const total = data?.total ?? 0;
  const number = data && index >= 0 ? total - (data.page - 1) * data.pageSize - index : 0;

  useEffect(() => {
    if (!ready || gallery.isFetching) return;
    if (active) {
      setWatching(latest?.taskId);
    } else if (watching && latest?.taskId === watching) {
      setWatching(undefined);
      if (latest.status === 'SUCCEEDED') {
        setCursor({ page: 1, position: 'newest' });
        return;
      }
    }
    // Another client may have pushed our selected image off the page.
    if (index < 0 && total && (cursor.position !== 'cover' || cursor.page !== data.coverPage)) {
      setCursor({ page: data.coverPage, position: 'cover' });
    }
  }, [active, latest, watching, ready, gallery.isFetching, cursor, data, index, total]);

  const cover = useMutation({
    mutationFn: api.cover,
    retry: false,
    onSuccess: async () => {
      const keys = [groupKey, ['design', accountId, id], ['design-source', accountId, id],
        ['designs', accountId], ['favorites', accountId], ['workspace', accountId]];
      await Promise.all(keys.map(queryKey => client.invalidateQueries({ queryKey })));
    },
  });
  const submission = useMutation({
    retry: false,
    mutationFn: async (op: VariantSubmission) => {
      recovery.save(op);
      return api.submit(op);
    },
    onSuccess: ({ taskId }, op) => {
      recovery.clear(op);
      setPending(null);
      setEditor(undefined);
      setWatching(taskId);
    },
    onError: (error, op) => {
      if (error instanceof ApiError && error.status < 500) recovery.clear(op);
      const saved = recovery.read();
      setPending(saved);
      if (saved) setEditor(undefined);
    },
    onSettled: () => client.invalidateQueries({ queryKey: groupKey }),
  });

  function submit(body: VariantRequest) {
    if (submission.isPending || active || pending) return;
    submission.mutate({ key: crypto.randomUUID(), body });
  }
  function open(first: Dimension) {
    submission.reset();
    setEditor({ first, baseFileId: current });
  }
  function dismissPending() {
    if (!pending || submission.isPending) return;
    recovery.clear(pending);
    setPending(null);
    submission.reset();
  }
  function move(offset: -1 | 1) {
    if (!ready || !number || cover.isPending || number + offset < 1 || number + offset > total) return;
    cover.reset();
    const next = items[index - offset];
    setCursor(next ? { page: data.page, position: next } :
      { page: data.page - offset, position: offset === 1 ? 'oldest' : 'newest' });
  }

  return {
    current, number, total, move, gallery, ready: ready && number > 0,
    isCover: current === data?.coverFileId, cover, latest, active,
    editor, open, close: () => { setEditor(undefined); submission.reset(); }, submit, submission,
    pending, replay: () => { if (pending && !submission.isPending) submission.mutate(pending); }, dismissPending,
  };
}
