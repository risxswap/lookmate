import { currentPersonScope } from '../../lib/current-person';
import { catalogThumbnail } from '../../lib/files';
import type { SignedImage } from '../../types/api';

// Keep in-flight covers across pagination, independently of the list request.
export class CatalogCovers {
    private pending = new Map<string, { source: string; result: Promise<string> }>();

    clear() {
        this.pending.clear();
    }

    pendingCover(id: string) {
        return this.pending.get(id)?.result;
    }

    async load(id: string, source: string, thumbnail: SignedImage | undefined, apply: (url: string) => void) {
        if (this.pending.get(id)?.source === source) return;
        const scope = currentPersonScope();
        const ticket = { source, result: catalogThumbnail(source, thumbnail).catch(() => '') };
        this.pending.set(id, ticket);
        const url = await ticket.result;
        if (this.pending.get(id) !== ticket) return;
        this.pending.delete(id);
        if (scope === currentPersonScope()) apply(url);
    }
}

// PagedList keeps the same object for unchanged rows, even when a new page overlaps.
export function catalogPatch<T, V>(items: T[], previous: T[], render: (item: T) => V) {
    if (!previous.length) return { items: items.map(render) };
    const patch: Record<string, V> = {};
    items.forEach((item, index) => {
        if (item !== previous[index]) patch[`items[${index}]`] = render(item);
    });
    return patch;
}
