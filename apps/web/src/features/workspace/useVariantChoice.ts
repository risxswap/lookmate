import { useState } from 'react';
import { usableImage, type ImageDraft } from '../wardrobe/ImageUpload';
import type { Choice } from './variants';

export function useVariantChoice() {
  const [mode, setMode] = useState<Choice['mode']>('AUTO');
  const [preset, setPreset] = useState('');
  const [text, setText] = useState('');
  const [images, setImages] = useState<ImageDraft[]>([]);

  function selected(): Choice | null {
    switch (mode) {
      case 'AUTO':
      case 'KEEP': return { mode };
      case 'TEXT': return text.trim() ? { mode, value: text.trim() } : null;
      case 'PRESET': return preset ? { mode, value: preset } : null;
      case 'IMAGE': {
        const image = images[0];
        return image?.fileId && usableImage(image) ? { mode, fileId: image.fileId } : null;
      }
    }
  }
  return { mode, setMode, preset, setPreset, text, setText, images, setImages, choice: selected() };
}
