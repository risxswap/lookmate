import { Alert, Button, Input, Modal, Radio } from 'antd';
import { ImageUpload, usableImage } from '../wardrobe/ImageUpload';
import { useVariantChoice } from './useVariantChoice';
import { presets, type Dimension, type VariantRequest } from './variants';

const labels = { scene: '场景', pose: '动作' };
const examples = { scene: '傍晚的巴黎街头', pose: '双手插兜自然行走' };
const options = [
  { value: 'AUTO', label: 'AI 推荐' },
  { value: 'KEEP', label: '沿用当前' },
  { value: 'PRESET', label: '示例图' },
  { value: 'TEXT', label: '自定义' },
  { value: 'IMAGE', label: '参考图' },
];
interface ChoiceProps {
  field: Dimension;
  accountId: string;
  state: ReturnType<typeof useVariantChoice>;
  disabled: boolean;
}
function ChoiceField({ field, accountId, state, disabled }: ChoiceProps) {
  const { mode, images, setImages } = state;
  const label = labels[field];
  return <fieldset className="variant-field" disabled={disabled}>
    <legend>{label}</legend>
    <Radio.Group aria-label={label + '来源'} value={mode} options={options}
      optionType="button" buttonStyle="solid" disabled={disabled}
      onChange={e => state.setMode(e.target.value)} />
    {mode === 'PRESET' && <div className="variant-presets">
      {Object.entries(presets[field]).map(([key, name]) =>
        <Button key={key} aria-pressed={state.preset === key} disabled={disabled}
          onClick={() => state.setPreset(key)}>
          <img src={'/variants/' + key + '.svg'} alt="" />
          {name}
        </Button>)}
    </div>}
    {mode === 'TEXT' && <Input.TextArea aria-label={label + '描述'} maxLength={200} showCount
      autoSize={{ minRows: 2, maxRows: 4 }} value={state.text} disabled={disabled}
      placeholder={'例如，' + examples[field]} onChange={e => state.setText(e.target.value)} />}
    <div hidden={mode !== 'IMAGE'} className="variant-upload">
      <p>{field === 'scene' ? '只参考照片中的环境。' : '只参考照片中人物的姿态。'}</p>
      <ImageUpload mode="photo" accountId={accountId} items={images} setItems={setImages}
        disabled={disabled} maxFiles={1} replaceSingle renderItem={(item, retry, remove, replace) => (
          <div className="variant-file">
            <img src={item.previewUrl} alt={label + '参考图'} />
            <span>{item.name}</span>
            {item.error ? <><span role="alert">{item.error}</span>
              <Button size="small" onClick={retry} disabled={disabled}>重试</Button></> :
              !usableImage(item) && <span role="status">上传中…</span>}
            <Button size="small" onClick={replace} disabled={disabled}>更换</Button>
            <Button size="small" onClick={remove} disabled={disabled}>移除</Button>
          </div>
        )} />
    </div>
  </fieldset>;
}

interface EditorProps {
  accountId: string;
  first: Dimension;
  baseFileId: string;
  busy: boolean;
  error?: string;
  submit: (body: VariantRequest) => void;
  close: () => void;
}

export function VariantEditor({ accountId, first, baseFileId, busy, error, submit, close }: EditorProps) {
  const state = { scene: useVariantChoice(), pose: useVariantChoice() };
  const scene = state.scene.choice, pose = state.pose.choice;
  const keepBoth = scene?.mode === 'KEEP' && pose?.mode === 'KEEP';
  const order: Dimension[] = first === 'scene' ? ['scene', 'pose'] : ['pose', 'scene'];
  return <Modal title={'换' + labels[first]} open width={550} onCancel={busy ? undefined : close}
    closable={!busy} cancelButtonProps={{ disabled: busy }} cancelText="取消"
    okText="生成一张" confirmLoading={busy} okButtonProps={{ disabled: !scene || !pose || keepBoth }}
    onOk={() => { if (scene && pose && !keepBoth) submit({ baseFileId, scene, pose }); }}>
    <div className="variant-editor">
      <p>保留当前图里的发型和穿搭。只换{labels[first]}时，{first === 'scene' ? '动作' : '场景'}选「沿用当前」。</p>
      {order.map(field => <ChoiceField key={field} field={field} accountId={accountId}
        state={state[field]} disabled={busy} />)}
      {keepBoth && <Alert type="info" title="请至少更换一项" />}
      {error && <Alert type="error" title={error} />}
    </div>
  </Modal>;
}
