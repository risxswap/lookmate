import { STORAGE_PREFIX } from '../config';
import { assertCacheReady } from './startup-cache';
import { getAccount } from './auth';
const PREFIX = STORAGE_PREFIX + 'v1:';
function key(scope:string,accountId?:string):string {assertCacheReady();const id=accountId||getAccount()?.id;if(!id)throw new Error('请先登录');return `${PREFIX}${id}:${scope}`;}
export function readStored<T>(scope:string,accountId?:string):T|null {const raw=wx.getStorageSync(key(scope,accountId));return raw===undefined||raw===''?null:raw as T;}
export function writeStored<T>(scope:string,value:T|null,accountId?:string):void {const k=key(scope,accountId);if(value===null)wx.removeStorageSync(k);else wx.setStorageSync(k,value);}

const selectionKey = 'current-person';
export const validPersonId = (id: unknown): id is string => typeof id === 'string' && /^[1-9]\d*$/.test(id);

export function currentPersonId(): string {
    const account = getAccount();
    if (!account) return '';
    const selected = readStored<string>(selectionKey, account.id);
    if (validPersonId(selected)) return selected;
    return validPersonId(account.defaultPersonId) ? account.defaultPersonId : '';
}

export function rememberPersonId(accountId: string, personId: string) {
    if (!validPersonId(personId)) throw new Error('请先选择人物');
    if (readStored(selectionKey, accountId) !== personId) writeStored(selectionKey, personId, accountId);
}

export function requestKey():Promise<string> {return new Promise((resolve,reject)=>wx.getUserCryptoManager().getRandomValues({length:16,success:r=>resolve(Array.from(new Uint8Array(r.randomValues),b=>b.toString(16).padStart(2,'0')).join('')),fail:()=>reject(new Error('无法创建提交标识，请重试'))}));}

export async function uuid(): Promise<string> {
    const hex = await requestKey();
    const variant = (8 | (parseInt(hex[16], 16) & 3)).toString(16);
    return [hex.slice(0,8), hex.slice(8,12), '4'+hex.slice(13,16), variant+hex.slice(17,20), hex.slice(20)].join('-');
}
