package cc.riskswap.lookmate.recommend.service;

import java.util.*;
import java.util.stream.Collectors;

/** Produces a stable full order and a smaller featured set per kind and person count. */
public record Selection(Material item, int position, boolean featured) {
    private static final int PAGE_SIZE = 6;
    private static final int MAX_PAGES = 4;

    public static List<Selection> rank(
            List<Material> catalog, List<Channel> followed, List<Material.Ref> recent) {
        Map<Material.Ref, Material> byRef =
                catalog.stream().collect(Collectors.toMap(Material::ref, x -> x));
        var history = recent.stream().distinct().map(byRef::get).filter(Objects::nonNull).toList();
        List<Channel> interests =
                followed.isEmpty()
                        ? history.stream()
                                .flatMap(x -> x.channels().stream())
                                .distinct()
                                .limit(3)
                                .toList()
                        : followed;
        Set<Material> seen = new HashSet<>(history);
        List<Selection> ranked = new ArrayList<>();
        var kinds =
                catalog.stream()
                        .collect(
                                Collectors.groupingBy(
                                        Material::kind, LinkedHashMap::new, Collectors.toList()));
        for (var items : kinds.values()) {
            // Weave count-specific pose lists so the gallery without a count filter shows multiple
            // group sizes.
            var partitions =
                    items.stream()
                            .collect(
                                    Collectors.groupingBy(
                                            m ->
                                                    m.kind().equals("POSE")
                                                            ? m.participants()
                                                            : List.<Integer>of(),
                                            LinkedHashMap::new,
                                            Collectors.toList()));
            List<Queue<Selection>> queues =
                    partitions.values().stream().map(part -> order(part, interests, seen)).toList();
            int position = 0;
            while (position < items.size()) {
                for (var queue : queues) {
                    Selection next = queue.poll();
                    if (next != null)
                        ranked.add(new Selection(next.item, ++position, next.featured));
                }
            }
        }
        return ranked;
    }

    private static Queue<Selection> order(
            List<Material> items, List<Channel> interests, Set<Material> seen) {
        // Prefer alternatives to recently used items inside each channel. Stable sort preserves the
        // directory order.
        var left =
                new LinkedHashSet<>(
                        items.stream().sorted(Comparator.comparing(seen::contains)).toList());
        boolean cold = interests.isEmpty();
        Queue<Material> own =
                draw(
                        left,
                        cold
                                ? List.of(
                                        Channel.HIKING,
                                        Channel.COAST,
                                        Channel.STREET,
                                        Channel.HERITAGE,
                                        Channel.DAILY,
                                        Channel.STUDIO,
                                        Channel.NATURE,
                                        Channel.TRAVEL,
                                        Channel.SPORT)
                                : interests);
        List<Channel> adjacent =
                interests.stream().flatMap(c -> c.adjacent().stream()).distinct().toList();
        Queue<Material> discovery = draw(left, adjacent);
        int pages = cold ? 2 : MAX_PAGES;
        int selected =
                Math.min(
                        PAGE_SIZE * pages,
                        Math.max(
                                PAGE_SIZE,
                                own.size()
                                        + Math.min(
                                                discovery.size(), own.size() / (PAGE_SIZE - 1))));
        List<Material> order = new ArrayList<>();
        while (!own.isEmpty()) {
            if (order.size() % PAGE_SIZE == PAGE_SIZE - 1 && !discovery.isEmpty())
                order.add(discovery.remove());
            else order.add(own.remove());
        }
        order.addAll(discovery);
        order.addAll(left);
        Queue<Selection> result = new ArrayDeque<>();
        for (int i = 0; i < order.size(); i++)
            result.add(new Selection(order.get(i), i + 1, i < selected));
        return result;
    }

    private static Queue<Material> draw(Set<Material> left, List<Channel> channels) {
        var buckets =
                channels.stream()
                        .map(
                                c ->
                                        left.stream()
                                                .filter(item -> item.channels().contains(c))
                                                .collect(Collectors.toCollection(ArrayDeque::new)))
                        .toList();
        Queue<Material> result = new ArrayDeque<>();
        boolean more;
        do {
            more = false;
            for (var bucket : buckets) {
                while (!bucket.isEmpty()) {
                    var candidate = bucket.remove();
                    if (left.remove(candidate)) {
                        result.add(candidate);
                        more = true;
                        break;
                    }
                }
            }
        } while (more);
        return result;
    }
}
