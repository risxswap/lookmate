import { API_BASE } from '../config';
import type { SignedImage } from '../types/api';
import { ApiError, assertAccount, request, tokenHeaders } from './request';
import { getAccount } from './auth';
import { currentPersonId } from './current-person';
interface Intent {fileId:string;key:string;uploadUrl:string;token:string;expiresAt:string}
interface Asset {id:string;status:string;validationError:string|null}
export async function chooseImages(count=1) {
  const owner=getAccount()?.id;
  const result=await new Promise<WechatMiniprogram.ChooseMediaSuccessCallbackResult>((resolve,reject)=>wx.chooseMedia({count:Math.min(9,count),mediaType:['image'],sourceType:['album','camera'],sizeType:['original'],success:resolve,fail:reject}));
  assertAccount(owner);
  return result.tempFiles;
}
type UploadScope = 'PERSON_PHOTO' | 'DRESS' | 'AVATAR' | 'REFERENCE';

function checkTarget(owner: string | undefined, scope: UploadScope, personId?: string) {
  assertAccount(owner);
  if (scope === 'PERSON_PHOTO' || scope === 'DRESS') {
    if (!personId || personId !== currentPersonId()) throw new Error('人物已切换，请重新选择照片');
  } else if (scope !== 'REFERENCE' && scope !== 'AVATAR') throw new Error('请指定图片用途');
  else if (personId !== undefined) throw new Error('该图片用途不指定人物');
}

export async function chooseAndUpload(count: number, scope: UploadScope, personId?: string):Promise<string[]> {
  const owner=getAccount()?.id;
  checkTarget(owner, scope, personId);
  const selected=await chooseImages(count);
  const ids:string[]=[];
  for(const item of selected) {
    checkTarget(owner, scope, personId);
    ids.push(await uploadImage(item.tempFilePath, item.size, scope, personId));
    checkTarget(owner, scope, personId);
  }
  return ids;
}
export async function uploadImage(path:string,size:number,scope: UploadScope,personId?: string):Promise<string> {
  const owner=getAccount()?.id;
  checkTarget(owner, scope, personId);
  if(size>20*1024*1024)throw new Error('单张照片不能超过 20 MiB');
  const info=await new Promise<WechatMiniprogram.GetImageInfoSuccessCallbackResult>((resolve,reject)=>wx.getImageInfo({src:path,success:resolve,fail:reject}));
  checkTarget(owner, scope, personId);
  const type=info.type.toLowerCase();const mime=type==='jpg'||type==='jpeg'?'image/jpeg':type==='png'?'image/png':type==='webp'?'image/webp':null;
  if(!mime)throw new Error('请选择 JPEG、PNG 或 WebP 图片；不支持 HEIC');
  const intent = await request<Intent>('/files/upload-authorizations', {
    method: 'POST',
    body: {
      originalName: `photo.${type === 'jpeg' ? 'jpg' : type}`, sizeBytes: size, mimeType: mime,
      scope, ...(personId ? {personId} : {})
    }
  });
  checkTarget(owner, scope, personId);
  await new Promise<void>((resolve, reject) => wx.uploadFile({
    url: intent.uploadUrl,
    filePath: path,
    name: 'file',
    formData: {key: intent.key, token: intent.token},
    success: result => {
      if (result.statusCode >= 200 && result.statusCode < 300) resolve();
      else reject(new Error('图片上传失败，请重新选择并上传'));
    },
    fail: ({errMsg}) => {
      const domainBlocked = /not in (?:the )?domain list|合法域名/i.test(errMsg);
      reject(new Error(domainBlocked ? '微信上传域名未配置，请联系管理员' : '图片上传中断，请重新选择并上传'));
    }
  }));
  checkTarget(owner, scope, personId);
  const asset=await request<Asset>(`/files/${intent.fileId}/complete`,{method:'POST'});
  checkTarget(owner, scope, personId);
  if(!['TEMP','READY'].includes(asset.status))throw new Error(asset.validationError||'图片尚未登记为可用，请重新上传');
  return intent.fileId;
}
type ImageVariant = 'THUMBNAIL' | 'DISPLAY';
export async function fileUrl(id: string, variant: ImageVariant = 'DISPLAY'): Promise<string> {
  const value = await request<SignedImage>(`/files/${encodeURIComponent(id)}/access`, {
    method: 'POST', body: {variant}
  });
  return value.url;
}
export async function fileUrls(ids: string[], variant: ImageVariant = 'THUMBNAIL'): Promise<Record<string,string>> {
  const entries = await Promise.all([...new Set(ids)].filter(Boolean).map(async id => [id, await fileUrl(id, variant)] as const));
  return Object.fromEntries(entries);
}
const fileImageCache = new Map<string,string>();
const fileImageRequests = new Map<string,Promise<string>>();
const fileImageKey = (id: string, variant: ImageVariant): string => JSON.stringify([getAccount()?.id, id, variant]);
/** Keep private file covers on stable local paths, sharing concurrent access and download work. */
export async function fileImageUrl(id: string, variant: ImageVariant = 'THUMBNAIL'): Promise<string> {
  const owner = getAccount()?.id;
  const key = fileImageKey(id, variant);
  const cached = fileImageCache.get(key);
  if (cached) return cached;
  const pending = fileImageRequests.get(key);
  if (pending) return pending;
  const work = (async () => {
    const url = await fileUrl(id, variant);
    assertAccount(owner);
    const local = await download(url);
    assertAccount(owner);
    if (fileImageCache.size >= 80) fileImageCache.delete(fileImageCache.keys().next().value!);
    fileImageCache.set(key, local);
    return local;
  })();
  fileImageRequests.set(key, work);
  try { return await work; }
  catch (error) { assertAccount(owner); throw error; }
  finally { fileImageRequests.delete(key); }
}
export async function coverUrls(ids: string[], account: string | undefined, displayed: [string, string][]) {
  assertAccount(account);
  const previous = new Map(displayed.filter(([id, path]) => id && path));
  let failed = false;
  const entries = await Promise.all([...new Set(ids)].filter(Boolean).map(async id => {
    try {
      return [id, previous.get(id) || await fileImageUrl(id)] as const;
    } catch (error) {
      if (error instanceof ApiError && error.detail.code === 'ACCOUNT_CHANGED') throw error;
      failed = true;
      return [id, ''] as const;
    }
  }));
  assertAccount(account);
  return { urls: Object.fromEntries(entries) as Record<string, string>, failed };
}

function forgetCachedImage(cache: Map<string, string>, key: string, local: string) {
  if (cache.get(key) === local) cache.delete(key);
}
/** Ignore stale error events after a newer download has replaced this path. */
export function forgetFileImage(id: string, local: string, variant: ImageVariant = 'THUMBNAIL'): void {
  const key = fileImageKey(id, variant);
  forgetCachedImage(fileImageCache, key, local);
}
const imageCache = new Map<string,string>();
function referenceUrl(source: string) {
  return source.startsWith('/') ? API_BASE.replace(/\/api\/?$/, '') + source : source;
}
function referenceKey(url: string, variant: ImageVariant) {
  return JSON.stringify([getAccount()?.id, variant, url]);
}
export function forgetReferenceImage(source: string, local: string, variant: ImageVariant = 'THUMBNAIL') {
  forgetCachedImage(imageCache, referenceKey(referenceUrl(source), variant), local);
}
export function catalogThumbnail(source: string, thumbnail?: SignedImage): Promise<string> {
  return catalogImage(referenceUrl(source), 'THUMBNAIL', thumbnail);
}

export async function displayUrl(source: string, variant: ImageVariant = 'THUMBNAIL'): Promise<string> {
  const url = referenceUrl(source);
  if (!url.startsWith(`${API_BASE}/`)) return url;
  return catalogImage(url, variant);
}

async function catalogImage(url: string, variant: ImageVariant, thumbnail?: SignedImage): Promise<string> {
  const path = url.startsWith(`${API_BASE}/`) ? url.slice(API_BASE.length) : '';
  if (!/^\/(hairstyles|outfit-inspirations|catalogs\/(?:SCENE|POSE|TEMPLATE))\/assets\/v[1-9]\d*\/[\w-]+\.(?:png|jpe?g|webp)$/.test(path)) {
    throw new Error('素材图片路径无效');
  }
  const owner = getAccount()?.id;
  const key = referenceKey(url, variant);
  const cached = imageCache.get(key);
  if (cached) return cached;

  let local: string | undefined;
  if (thumbnail?.url?.startsWith('https://') && Date.parse(thumbnail.expiresAt) > Date.now()) {
    try {
      local = await download(thumbnail.url);
    } catch {
      // A rejected list signature may be renewed once, under the same account only.
      assertAccount(owner);
    }
  }
  if (!local) {
    const access = await request<SignedImage>(`${path}/access?variant=${variant}`);
    assertAccount(owner);
    local = await download(access.url);
  }
  assertAccount(owner);
  if (imageCache.size >= 80) imageCache.delete(imageCache.keys().next().value!);
  imageCache.set(key, local);
  return local;
}
export async function download(url:string,authenticated=false):Promise<string> {
  const owner=getAccount()?.id;
  const local=await new Promise<string>((resolve,reject)=>wx.downloadFile({url,header:authenticated?tokenHeaders():{},success:r=>r.statusCode===200?resolve(r.tempFilePath):reject(new Error('图片下载失败，请刷新后重试')),fail:()=>reject(new Error('图片下载失败，请检查网络'))}));
  assertAccount(owner); return local;
}
export class AlbumDenied extends Error {}
export async function saveImage(url:string,batch=false):Promise<void> {
  const owner=getAccount()?.id;
  const filePath=/^https?:\/\//.test(url)?await download(url,url.startsWith(`${API_BASE}/`)):url;
  assertAccount(owner);
  try {await new Promise<void>((resolve,reject)=>wx.saveImageToPhotosAlbum({filePath,success:()=>resolve(),fail:reject}));if(!batch) wx.showToast({title:'已保存到相册',icon:'success'});}
  catch(error) {
    const setting=await new Promise<WechatMiniprogram.GetSettingSuccessCallbackResult>(resolve=>wx.getSetting({success:resolve,fail:()=>resolve({authSetting:{},subscriptionsSetting:{mainSwitch:false,itemSettings:{}},errMsg:''})}));
    if(setting.authSetting['scope.writePhotosAlbum']===false)wx.showModal({title:'需要相册权限',content:'请在设置中允许保存到相册后，再点击保存图片。',confirmText:'打开设置',success:r=>{if(r.confirm)wx.openSetting({});}});
    else throw new Error('图片未保存，请稍后重试');
    if (batch) throw new AlbumDenied('请开启相册权限后重试');
  }
}
