import { request } from '../lib/request';
import { PagedList, type PageResult } from '../lib/pagination';
import { errorMessage, query } from '../lib/ui';
import type { StudioGroup } from './studio-api';
import { fileImageUrl, forgetFileImage, saveImage, AlbumDenied } from '../lib/files';

type SeriesShot = {groupId:string; shotId:string; outputFileId:string; position:number};
type Cover = {version:string; coverShotId:string};
export type Slide = SeriesShot & {id:string; path:string; failed:boolean};
const target = (groupId:string,shotId?:string) => '/designs/' + encodeURIComponent(groupId)
    + (shotId ? '/shots/'+encodeURIComponent(shotId) : '');
const series = (seriesId:string) => '/design-series/'+encodeURIComponent(seriesId);

export const works = {
    detailPath: (groupId:string,shotId?:string) => '/pages/design-detail/index?' + query({id:groupId,shotId}),
    favorite: (groupId:string,shotId:string|undefined,enabled:boolean) =>
        request<{favorited:boolean}>(target(groupId,shotId)+'/favorite',{method:enabled?'PUT':'DELETE'}),
    remove: (groupId:string,shotId:string) =>
        request<StudioGroup | {groupDeleted:true} | null>(target(groupId,shotId),{method:'DELETE'}),
    hide: (groupId:string) => request<null>(target(groupId)+'/hide',{method:'POST'}),
    saveOutfit: (groupId:string,shotId:string,personId:string) =>
        request('/people/'+encodeURIComponent(personId)+'/outfits/from-design/'+encodeURIComponent(groupId),{
            method:'POST',body:{shotId}
        }),
    slides: (seriesId:string,page:number,pageSize:number) =>
        request<PageResult<SeriesShot> & Cover & {coverShot?:SeriesShot}>(series(seriesId)+'/shots?'+query({page,pageSize})),
    setCover: (seriesId:string,shotId:string,version:string) =>
        request<Cover>(series(seriesId)+'/cover',{method:'PUT',body:{shotId,version}})
};

export class Series {
    private pages = new PagedList<Slide>();
    private cover:Cover = {version:'',coverShotId:''};
    index = 0;
    error = '';
    constructor(readonly id:string) {}
    get current() { return this.pages.items[this.index]; }
    view() {
        return {
            slides:this.pages.items,index:this.index,total:this.pages.total,loading:this.pages.loading,
            current:this.current,coverShotId:this.cover.coverShotId,hasMore:this.pages.hasMore,error:this.error
        };
    }
    async load() {
        if (this.pages.loading) return;
        this.error = '';
        try {
            const first = !this.pages.page;
            await this.pages.load(async (page,pageSize)=>{
                const reply = await works.slides(this.id,page,pageSize);
                this.cover = {version:reply.version,coverShotId:reply.coverShotId};
                const cover = reply.coverShot;
                const shots = page===1 && cover && cover.shotId===reply.coverShotId &&
                    !reply.items.some(item=>item.shotId===cover.shotId) ? [cover,...reply.items] : reply.items;
                // Keep the existing slide and its download when the cover arrives on its own page.
                const loaded = new Map(this.pages.items.map(slide=>[slide.shotId,slide]));
                const items = shots.map(item=>{
                    const prior = loaded.get(item.shotId);
                    return prior && prior.outputFileId===item.outputFileId
                        ? prior : {...item,id:item.shotId,path:'',failed:false};
                });
                return {...reply,items};
            });
            if (first) this.index = Math.max(0,this.pages.items.findIndex(item=>item.shotId===this.cover.coverShotId));
        } catch (error) { this.error = errorMessage(error); }
    }
    async select(index:number,refresh:()=>void) {
        if (!this.pages.items[index]) return;
        this.index = index;
        refresh();
        const adjacent = this.pages.items.filter((_,i)=>Math.abs(i-index)<=1);
        await Promise.all(adjacent.map(async item=>{
            if (item.path || item.failed) return;
            try { item.path = await fileImageUrl(item.outputFileId,'DISPLAY'); }
            catch { item.failed = true; }
            refresh();
        }));
    }
    invalidate(shotId:string,path:string) {
        const slide = this.pages.items.find(item=>item.shotId===shotId);
        if (!slide || slide.path !== path) return;
        forgetFileImage(slide.outputFileId,path,'DISPLAY');
        slide.path = '';
        slide.failed = true;
    }
    async setCover() {
        if (this.current && this.current.shotId !== this.cover.coverShotId && !this.pages.loading)
            this.cover = await works.setCover(this.id,this.current.shotId,this.cover.version);
    }
}

// Album access can be revoked halfway through a batch. Stop prompting and keep the remaining IDs.
export async function savePhotos(photos:{shotId:string;path:string;fileId:string}[],current:()=>boolean) {
    const failed:string[] = [];
    let denied = false;
    for (const photo of photos) {
        if (!current()) break;
        if (!denied) {
            try {
                const path = photo.path || await fileImageUrl(photo.fileId,'DISPLAY');
                if (!current()) break;
                await saveImage(path,true);
                continue;
            } catch (error) { denied = error instanceof AlbumDenied; }
        }
        failed.push(photo.shotId);
    }
    return {failed,denied};
}
