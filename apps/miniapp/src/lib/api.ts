import { currentPersonPath, workspace } from './current-person';
import { request } from './request';
import { query } from './ui';
import type { Account, Page, Profile, Measurement, Category, Dress, Hairstyle, OutfitInspiration, Collection, Favorite, Outfit, OutfitGroup } from '../types/api';
const id=(value:string)=>encodeURIComponent(value);
export function list<T>(path:string,page=1,pageSize=20,filters:Record<string,unknown>={}):Promise<Page<T>> {return request(`${path}?${query({...filters,page,pageSize})}`);}
export const api={
  profile:()=>request<Profile>(currentPersonPath('/profile')),
  workspace,
  categories: async () => {
    const categories = await request<Category[]>('/dresses/categories');
    if (!Array.isArray(categories)) throw new Error('衣物分类加载失败，请重新加载');
    return categories;
  },
  dresses:(page=1,pageSize=20,categoryId='')=>list<Dress>(currentPersonPath('/dresses'),page,pageSize,{categoryId}),
  dress:(dressId:string)=>request<Dress>(currentPersonPath(`/dresses/${id(dressId)}`)),
  measurements:(page=1,pageSize=20)=>list<Measurement>(currentPersonPath('/measurements'),page,pageSize),
  hairstyles:(page=1,pageSize=20,filters:Record<string,unknown>={})=>list<Hairstyle>('/hairstyles',page,pageSize,filters),
  inspirations:(page=1,pageSize=20,filters:Record<string,unknown>={})=>list<OutfitInspiration>('/outfit-inspirations',page,pageSize,filters),
  collections:(page=1,pageSize=20)=>list<Collection>('/collections',page,pageSize),
  favorites:(page=1,pageSize=20,collectionId='')=>list<Favorite>('/favorites',page,pageSize,{collectionId}),
  outfits:(page=1,pageSize=20,filters:Record<string,unknown>={})=>list<Outfit>(currentPersonPath('/outfits'),page,pageSize,filters),
  outfit:(outfitId:string)=>request<Outfit>(currentPersonPath(`/outfits/${id(outfitId)}`)),
  outfitGroups:(page=1,pageSize=20)=>list<OutfitGroup>(currentPersonPath('/outfit-groups'),page,pageSize),
  avatar:(fileId:string|null)=>request<Account>('/profile/avatar',{method:'PUT',body:{fileId}}),
};
