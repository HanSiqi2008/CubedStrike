// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.chat;

import net.kyori.adventure.text.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * Generic message selector that filters entries via {@link Entry#applicable(Object)}
 * and ranks them by {@code priority + random[0, dramatic]}.
 */
public final class WeightedMessageSelector {
    private WeightedMessageSelector() {
    }

    public interface Entry<C> {
        String id();

        int priority();

        int dramatic();

        boolean applicable(C context);

        Component render(C context);
    }

    public static <C> Optional<Component> selectBest(
            final List<? extends Entry<C>> entries,
            final C context,
            final RandomGenerator random
    ) {
        final List<Component> top = selectTop(entries, context, 1, random);
        return top.isEmpty() ? Optional.empty() : Optional.of(top.getFirst());
    }

    public static <C> List<Component> selectTop(
            final List<? extends Entry<C>> entries,
            final C context,
            final int maxEntries,
            final RandomGenerator random
    ) {
        if (maxEntries <= 0 || entries.isEmpty()) {
            return List.of();
        }
        final List<Scored<C>> candidates = new ArrayList<>();
        for (final Entry<C> entry : entries) {
            if (!entry.applicable(context)) {
                continue;
            }
            final int bonus = entry.dramatic() > 0
                    ? random.nextInt(entry.dramatic() + 1)
                    : 0;
            candidates.add(new Scored<>(entry, entry.priority() + bonus));
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        candidates.sort(Comparator.<Scored<C>>comparingInt(Scored::score).reversed()
                .thenComparing(scored -> scored.entry().id()));
        final int limit = Math.min(maxEntries, candidates.size());
        final List<Component> result = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            result.add(candidates.get(i).entry().render(context));
        }
        return List.copyOf(result);
    }

    private record Scored<C>(Entry<C> entry, int score) {
    }
}
