import { useRef, type PointerEvent } from 'react';
import { Alert, Button, Popconfirm, Space, Spin } from 'antd';
import { PrivateImage } from '../wardrobe/PrivateImage';
import { VariantEditor } from './VariantEditor';
import { useVariants } from './useVariants';
import './variants.css';

interface Props {
  id: string;
  accountId: string;
  fileId: string;
  originalId?: string | null;
}

export function VariantGallery({ id, accountId, fileId, originalId }: Props) {
  const vm = useVariants(accountId, id, fileId);
  const { active, current, latest, cover, submission, editor, gallery, ready, move, pending } = vm;
  const drag = useRef<{ id: number; x: number; y: number } | null>(null);
  const swiped = useRef(false);
  const disabled = !ready || cover.isPending;
  const generating = active || submission.isPending;
  function start(event: PointerEvent) {
    swiped.current = false;
    drag.current = event.isPrimary && event.button === 0 ?
      { x: event.clientX, y: event.clientY, id: event.pointerId } : null;
  }
  function end(event: PointerEvent) {
    const from = drag.current;
    drag.current = null;
    if (!from || from.id !== event.pointerId) return;
    const dx = event.clientX - from.x;
    if (Math.abs(dx) > 40 && Math.abs(dx) > Math.abs(event.clientY - from.y)) {
      swiped.current = true;
      move(dx < 0 ? 1 : -1);
    }
  }
  if (originalId) return <div className="studio-detail-image-stage">
    <PrivateImage key={originalId} fileId={originalId} alt="本次设计使用的原照片" accountId={accountId} hideRefresh />
  </div>;
  return <>
    <div className="variant-stage" onPointerDown={start} onPointerUp={end}
      onPointerCancel={() => { drag.current = null; }}
      onDragStart={event => event.preventDefault()}
      onClickCapture={event => {
        if (swiped.current && event.detail) { event.stopPropagation(); swiped.current = false; }
      }}>
      <div className="studio-detail-image-stage">
        <PrivateImage key={current} accountId={accountId} fileId={current} alt="本次设计效果图" hideRefresh />
      </div>
      {vm.total > 1 && <>
        <Button shape="circle" className="variant-previous" aria-label="上一张效果图"
          disabled={disabled || vm.number <= 1} onClick={() => move(-1)}>‹</Button>
        <Button shape="circle" className="variant-next" aria-label="下一张效果图"
          disabled={disabled || vm.number >= vm.total} onClick={() => move(1)}>›</Button>
      </>}
    </div>
    <div className="variant-actions">
      <Space size={6}>
        <Button onClick={() => vm.open('scene')} disabled={disabled || generating || !!pending}>换场景</Button>
        <Button onClick={() => vm.open('pose')} disabled={disabled || generating || !!pending}>换动作</Button>
      </Space>
      <Space size={6}>
        {vm.total > 1 && ready && <span aria-live="polite">{vm.number} / {vm.total}</span>}
        {!ready && gallery.isFetching ? <Spin size="small" /> : vm.isCover ?
          <span className="variant-cover">封面</span> :
          <Button size="small" type="link" disabled={disabled} loading={cover.isPending}
            onClick={() => cover.mutate(current)}>设为封面</Button>}
      </Space>
    </div>
    <div className="variant-notices">
      {gallery.isError && <Alert type="warning" title="效果图列表暂时无法刷新"
        action={<Button size="small" loading={gallery.isFetching} onClick={() => void gallery.refetch()}>重试</Button>} />}
      {cover.error && <Alert type="error" title={cover.error.message} />}
      {pending && <Alert type="warning" title="上次提交结果待确认"
        description={<>
          {submission.error && <div>{submission.error.message}</div>}
          请先核对新图和任务进度。用原编号重提不会重复创建同一任务。
        </>}
        action={<Space orientation="vertical">
          <Button size="small" loading={submission.isPending} disabled={active} onClick={vm.replay}>原编号重提</Button>
          <Popconfirm title="放弃这次提交的本地恢复记录？" onConfirm={vm.dismissPending}>
            <Button size="small" disabled={submission.isPending}>放弃恢复</Button>
          </Popconfirm>
        </Space>} />}
      {!editor && !pending && submission.error && <Alert type="error" title={submission.error.message} />}
      {active && <span role="status"><Spin size="small" /> 正在生成新图，完成后会自动显示。</span>}
      {latest?.status === 'FAILED' && <Alert type="warning" title={latest.errorMessage || '上次生成失败，原图已保留'} />}
      {latest?.status === 'UNKNOWN' && <Alert type="warning" title="上次生成结果待确认"
        action={<Button size="small" loading={gallery.isFetching} onClick={() => void gallery.refetch()}>刷新</Button>} />}
    </div>
    {editor && !pending && <VariantEditor {...editor} accountId={accountId}
      busy={submission.isPending} error={submission.error?.message} submit={vm.submit}
      close={vm.close} />}
  </>;
}
