#!/usr/bin/env node
import fs from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { fileURLToPath, pathToFileURL } from 'node:url';

const directory = fileURLToPath(new URL('../apps/server/src/main/resources/studio-catalog/v3/', import.meta.url));

// Read the encoded canvas size. Do not crop, rescale or rewrite the reviewed file.
export function posePhotoExtension(bytes) {
  function check(ext, width, height) {
    if (!width || !height || width * 4 !== height * 3) throw new Error('动作示范图必须为 3:4 竖图');
    return ext;
  }
  if (bytes.length >= 57 && bytes.subarray(0, 16).equals(Buffer.from('89504e470d0a1a0a0000000d49484452', 'hex'))
      && bytes.includes('IDAT') && bytes.subarray(-12).equals(Buffer.from('0000000049454e44ae426082', 'hex'))) {
    return check('png', bytes.readUInt32BE(16), bytes.readUInt32BE(20));
  }
  if (bytes.length >= 30 && bytes.toString('latin1', 0, 4) === 'RIFF' && bytes.readUInt32LE(4) + 8 === bytes.length
      && bytes.toString('latin1', 8, 12) === 'WEBP') {
    const chunk = bytes.toString('latin1', 12, 16);
    if (chunk === 'VP8X' && !(bytes[20] & 2) && (bytes.includes('VP8 ', 30) || bytes.includes('VP8L', 30))) {
      return check('webp', bytes.readUIntLE(24, 3) + 1, bytes.readUIntLE(27, 3) + 1);
    }
    if (chunk === 'VP8 ' && bytes.readUIntLE(23, 3) === 0x2a019d) {
      return check('webp', bytes.readUInt16LE(26) & 0x3fff, bytes.readUInt16LE(28) & 0x3fff);
    }
    if (chunk === 'VP8L' && bytes[20] === 0x2f) {
      const size = bytes.readUInt32LE(21);
      return check('webp', (size & 0x3fff) + 1, ((size >>> 14) & 0x3fff) + 1);
    }
  }
  if (bytes.length >= 12 && bytes.readUInt16BE(0) === 0xffd8 && bytes.readUInt16BE(bytes.length - 2) === 0xffd9) {
    // Skip EXIF and other length-prefixed segments before the frame header.
    let offset = 2;
    while (bytes[offset] === 0xff && offset + 9 < bytes.length) {
      while (bytes[offset] === 0xff) offset++;
      if (offset + 8 >= bytes.length) break;
      const marker = bytes[offset++];
      const length = bytes.readUInt16BE(offset);
      if (length < 2 || offset + length > bytes.length || marker === 0xda) break;
      if ([0xc0, 0xc1, 0xc2].includes(marker) && length >= 8 && bytes.includes(Buffer.from([0xff, 0xda]), offset + length)) {
        return check('jpg', bytes.readUInt16BE(offset + 5), bytes.readUInt16BE(offset + 3));
      }
      offset += length;
    }
  }
  throw new Error('动作示范图格式无效，仅支持 JPEG、PNG、静态 WebP');
}

export async function registerPosePhoto(key, source, file, dir = directory) {
  if (!/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(key)) throw new Error('动作键无效');
  if (!['AI', 'PHOTO'].includes(source)) throw new Error('素材来源必须为 AI 或 PHOTO');
  const stat = await fs.stat(file);
  if (!stat.isFile() || stat.size < 1 || stat.size > 20 * 1024 * 1024) throw new Error('照片大小应在 1 字节到 20 MiB 之间');
  const bytes = await fs.readFile(file);
  if (bytes.length !== stat.size) throw new Error('读取时照片已变化');
  const filename = key + '.' + posePhotoExtension(bytes);
  const sha256 = createHash('sha256').update(bytes).digest('hex');
  const manifest = path.join(dir, 'catalog.json');
  const temporary = manifest + '.new';
  const target = path.join(dir, filename);
  const pending = await fs.open(temporary, 'wx');
  let created = false;
  try {
    const rows = JSON.parse(await fs.readFile(manifest, 'utf8'));
    const pose = rows.find(row => row.kind === 'POSE' && row.key === key && row.version === 'v3' && row.active);
    if (!pose) throw new Error('未找到在用动作 ' + key);
    if (pose.image !== null || pose.presets.source !== 'TEXT') throw new Error('仅能补充文字动作，不能覆盖已有照片');
    if (rows.some(row => row.image?.sha256 === sha256)) throw new Error('照片内容重复');
    pose.presets.source = source;
    pose.image = { filename, sizeBytes: bytes.length, sha256 };
    await pending.writeFile(JSON.stringify(rows, null, 2) + '\n');
    const photo = await fs.open(target, 'wx');
    created = true;
    try { await photo.writeFile(bytes); }
    finally { await photo.close(); }
    await fs.rename(temporary, manifest);
    return pose.image;
  } catch (error) {
    await fs.rm(temporary, { force: true });
    if (created) await fs.unlink(target);
    throw error;
  } finally {
    await pending.close();
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  if (process.argv[2] === '--help' || process.argv.length !== 5) {
    console.log('node tools/register-pose-photo.mjs <动作键> <AI|PHOTO> <本地图片路径>');
    console.log('请先核实素材来源、使用范围和动作位置，仅用于未发布的 v3 文字动作。登记后执行 node tools/sync-catalog-assets.mjs --dry-run。');
    if (process.argv[2] !== '--help') process.exitCode = 1;
  } else {
    try {
      const image = await registerPosePhoto(...process.argv.slice(2));
      console.log(`已登记 ${image.filename} ${image.sha256}，未验收或上传`);
    } catch (error) {
      console.error(error.message);
      process.exitCode = 1;
    }
  }
}
