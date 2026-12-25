// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api;

import org.cubedstrike.api.damage.DamageEventHandler;
import org.cubedstrike.api.damage.DamageInfo;
import org.cubedstrike.api.damage.DamageInfoProvider;
import org.cubedstrike.api.damage.DamageResult;
import org.cubedstrike.api.damage.DeathInfo;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Static, thread-safe registry shared between CubedStrike (host) and platform-specialized
 * implementations (such as a NeoForge mod or the default Sponge implementation).
 *
 * <p><b>Priority convention:</b> lower numeric value means higher priority.
 * For example, a platform-specialized NeoForge provider registers at
 * {@link #PRIORITY_PLATFORM_SPECIALIZED} ({@code 1000}), while the default Sponge
 * provider registers at {@link #PRIORITY_DEFAULT_SPONGE} ({@code 2000}). Regardless of
 * which platform initializes first, the lowest-priority-value provider becomes active.</p>
 */
public final class PlatformSpecializedRegistry {
    /**
     * Recommended priority for platform-specialized providers (e.g. NeoForge / TaCZ).
     */
    public static final int PRIORITY_PLATFORM_SPECIALIZED = 1000;

    /**
     * Recommended priority for the default Sponge API provider.
     */
    public static final int PRIORITY_DEFAULT_SPONGE = 2000;

    private static final Object LOCK = new Object();
    private static final Map<String, RegisteredProvider<DamageInfoProvider>> DAMAGE_PROVIDERS =
            new LinkedHashMap<>();
    private static volatile List<RegisteredProvider<DamageInfoProvider>> SORTED_DAMAGE_PROVIDERS =
            List.of();
    private static volatile DamageInfoProvider activeDamageProvider;
    private static volatile DamageEventHandler damageHandler;

    private PlatformSpecializedRegistry() {
    }

    /**
     * Registers or replaces a {@link DamageInfoProvider} with the given priority
     * (lower numeric value = higher priority).
     *
     * @return {@code true} if an existing provider with the same id was replaced
     */
    public static boolean registerDamageInfoProvider(
            final DamageInfoProvider provider,
            final int priority
    ) {
        Objects.requireNonNull(provider, "provider");
        final String id = Objects.requireNonNull(provider.id(), "provider.id()");
        if (id.isBlank()) {
            throw new IllegalArgumentException("provider.id() must not be blank");
        }
        final DamageInfoProvider previousActive;
        final DamageInfoProvider nextActive;
        final boolean replaced;
        synchronized (LOCK) {
            previousActive = activeDamageProvider;
            replaced = DAMAGE_PROVIDERS.put(id, new RegisteredProvider<>(provider, priority)) != null;
            nextActive = rebuildDamageProvidersLocked();
        }
        notifyActiveChange(previousActive, nextActive);
        return replaced;
    }

    /**
     * Unregisters a {@link DamageInfoProvider} by id and automatically promotes the next
     * highest-priority provider if needed.
     *
     * @return {@code true} if a provider with the given id was removed
     */
    public static boolean unregisterDamageInfoProvider(final String providerId) {
        if (providerId == null || providerId.isBlank()) {
            return false;
        }
        final DamageInfoProvider previousActive;
        final DamageInfoProvider nextActive;
        final boolean removed;
        synchronized (LOCK) {
            previousActive = activeDamageProvider;
            removed = DAMAGE_PROVIDERS.remove(providerId) != null;
            nextActive = removed ? rebuildDamageProvidersLocked() : previousActive;
        }
        if (removed) {
            notifyActiveChange(previousActive, nextActive);
        }
        return removed;
    }

    /**
     * Returns the currently active (lowest priority number) {@link DamageInfoProvider}.
     */
    public static Optional<DamageInfoProvider> activeDamageInfoProvider() {
        return Optional.ofNullable(activeDamageProvider);
    }

    /**
     * Returns {@code true} if {@code provider} is currently the active provider.
     */
    public static boolean isActiveDamageInfoProvider(final DamageInfoProvider provider) {
        return provider != null && provider == activeDamageProvider;
    }

    /**
     * Returns an immutable snapshot of all registered damage providers ordered from
     * highest priority (lowest numeric value) to lowest priority.
     */
    public static List<RegisteredProvider<DamageInfoProvider>> damageInfoProviders() {
        return SORTED_DAMAGE_PROVIDERS;
    }

    /**
     * Binds the host-side {@link DamageEventHandler} (or clears it when {@code null}).
     */
    public static void setDamageHandler(final DamageEventHandler handler) {
        damageHandler = handler;
    }

    /**
     * Dispatches a damage event from {@code source}. If {@code source} is not currently
     * the active provider (or no handler is bound), returns {@link DamageResult#PASS}
     * without invoking the handler, preventing duplicate event processing across platforms.
     */
    public static DamageResult dispatchDamage(
            final DamageInfoProvider source,
            final DamageInfo info
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(info, "info");
        if (source != activeDamageProvider) {
            return DamageResult.PASS;
        }
        final DamageEventHandler handler = damageHandler;
        if (handler == null) {
            return DamageResult.PASS;
        }
        final DamageResult result = handler.onDamage(info);
        return result == null ? DamageResult.ALLOW : result;
    }

    /**
     * Dispatches a death event from {@code source}. Ignored unless {@code source} is
     * currently the active provider and a handler is bound.
     */
    public static void dispatchDeath(
            final DamageInfoProvider source,
            final DeathInfo info
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(info, "info");
        if (source != activeDamageProvider) {
            return;
        }
        final DamageEventHandler handler = damageHandler;
        if (handler != null) {
            handler.onDeath(info);
        }
    }

    /**
     * Clears all registered providers and the bound handler. Intended for tests or shutdown.
     */
    public static void clear() {
        final DamageInfoProvider previousActive;
        synchronized (LOCK) {
            previousActive = activeDamageProvider;
            DAMAGE_PROVIDERS.clear();
            SORTED_DAMAGE_PROVIDERS = List.of();
            activeDamageProvider = null;
            damageHandler = null;
        }
        notifyActiveChange(previousActive, null);
    }

    private static DamageInfoProvider rebuildDamageProvidersLocked() {
        SORTED_DAMAGE_PROVIDERS = DAMAGE_PROVIDERS.values().stream()
                .sorted(Comparator
                        .<RegisteredProvider<DamageInfoProvider>>comparingInt(RegisteredProvider::priority)
                        .thenComparing(entry -> entry.provider().id()))
                .toList();
        activeDamageProvider = SORTED_DAMAGE_PROVIDERS.isEmpty()
                ? null
                : SORTED_DAMAGE_PROVIDERS.getFirst().provider();
        return activeDamageProvider;
    }

    private static void notifyActiveChange(
            final DamageInfoProvider previousActive,
            final DamageInfoProvider nextActive
    ) {
        if (previousActive == nextActive) {
            return;
        }
        if (previousActive != null) {
            try {
                previousActive.onDeactivated();
            } catch (final Throwable ignored) {
                // Lifecycle notification failure must not break registration.
            }
        }
        if (nextActive != null) {
            try {
                nextActive.onActivated();
            } catch (final Throwable ignored) {
                // Lifecycle notification failure must not break registration.
            }
        }
    }

    /**
     * Registry entry pairing a provider with its configured priority.
     */
    public record RegisteredProvider<T>(T provider, int priority) {
        public RegisteredProvider {
            Objects.requireNonNull(provider, "provider");
        }
    }
}
