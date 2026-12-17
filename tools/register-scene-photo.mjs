#!/usr/bin/env node
import fs from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { fileURLToPath, pathToFileURL } from 'node:url';

const directory = fileURLToPath(new URL('../apps/server/src/main/resources/studio-catalog/v2/', import.meta.url));

function photoExtension(bytes) {
  if (bytes.subarray(0, 3).equals(Buffer.from('ffd8ff', 'hex')) &&
      bytes.subarray(-2).equals(Buffer.from('ffd9', 'hex'))) return 'jpg';
  if (bytes.subarray(0, 8).equals(Buffer.from('89504e470d0a1a0a', 'hex')) &&
      bytes.toString('ascii', 12, 16) === 'IHDR') return 'png';
  if (bytes.toString('ascii', 0, 4) === 'RIFF' && bytes.toString('ascii', 8, 15) === 'WEBPVP8') return 'webp';
  throw new Error('仅支持 JPEG、PNG、WebP 格式的场景照片');
}

// Add a photo to a previously text-only, unpublished scene. Never approve or upload it.
export async function registerScenePhoto(key, source, dir = directory) {
  if (!/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(key)) throw new Error('场景键无效');
  const stat = await fs.stat(source);
  if (!stat.isFile() || stat.size < 1 || stat.size > 20 * 1024 * 1024) throw new Error('照片大小应在 1 字节到 20 MiB 之间');
  const bytes = await fs.readFile(source);
  if (bytes.length !== stat.size) throw new Error('读取时照片已变化');
  const filename = key + '.' + photoExtension(bytes);
  const sha256 = createHash('sha256').update(bytes).digest('hex');
  const manifest = path.join(dir, 'catalog.json');
  const temporary = manifest + '.new';
  const target = path.join(dir, filename);
  // Exclusive creation serializes local registrations and keeps the old manifest readable.
  const pending = await fs.open(temporary, 'wx');
  let created = false;
  try {
    const rows = JSON.parse(await fs.readFile(manifest, 'utf8'));
    const scene = rows.find(row => row.kind === 'SCENE' && row.key === key && row.version === 'v2' && row.active);
    if (!scene) throw new Error('未找到在用场景 ' + key);
    if (scene.image !== null) throw new Error('该场景已登记照片，不能覆盖');
    if (rows.some(row => row.image?.sha256 === sha256)) throw new Error('照片内容重复');
    scene.image = { filename, sizeBytes: bytes.length, sha256 };
    await pending.writeFile(JSON.stringify(rows, null, 2) + '\n');
    const photo = await fs.open(target, 'wx');
    created = true;
    try { await photo.writeFile(bytes); }
    finally { await photo.close(); }
    await fs.rename(temporary, manifest);
    return scene.image;
  } catch (error) {
    await fs.rm(temporary, { force: true });
    if (created) await fs.unlink(target);
    throw error;
  } finally {
    await pending.close();
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  if (process.argv[2] === '--help' || process.argv.length !== 4) {
    console.log('node tools/register-scene-photo.mjs <场景键> <已核实使用权的本地照片路径>');
    console.log('仅用于未发布的 v2 文字场景。请先检查取景位置和内容，登记后运行 node tools/sync-catalog-assets.mjs --dry-run。');
    if (process.argv[2] !== '--help') process.exitCode = 1;
  } else {
    try {
      const image = await registerScenePhoto(process.argv[2], process.argv[3]);
      console.log(`已登记 ${image.filename} ${image.sha256}，未验收或上传`);
    } catch (error) {
      console.error(error.message);
      process.exitCode = 1;
    }
  }
}
