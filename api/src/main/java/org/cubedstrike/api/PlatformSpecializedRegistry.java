// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api;

import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionHandler;
import org.cubedstrike.api.action.ExtraGameActionProvider;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.api.bot.BotNavBakeService;
import org.cubedstrike.api.combat.CombatActionContext;
import org.cubedstrike.api.combat.CombatActionGuard;
import org.cubedstrike.api.combat.CombatActionHandler;
import org.cubedstrike.api.combat.CombatActionResult;
import org.cubedstrike.api.damage.DamageEventHandler;
import org.cubedstrike.api.damage.DamageInfo;
import org.cubedstrike.api.damage.DamageInfoProvider;
import org.cubedstrike.api.damage.DamageResult;
import org.cubedstrike.api.damage.DeathInfo;
import org.cubedstrike.api.item.ItemCreationProvider;
import org.cubedstrike.api.item.ItemCreationSpec;
import org.cubedstrike.api.world.ArenaCleanupProvider;
import org.cubedstrike.api.world.ArenaCleanupScope;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Static, thread-safe registry shared between CubedStrike (host) and platform-specialized
 * implementations (such as a NeoForge mod or the default Sponge implementation).
 *
 * <p><b>Priority convention:</b> lower numeric value means higher priority.
 * Effective priority order is
 * {@link #IMPL_PRIORITY_BASE} ({@code 2000}) &lt; {@link #IMPL_PRIORITY_GAMEPLATFORM} ({@code 1000})
 * &lt; {@link #IMPL_PRIORITY_GAMECONTENT} ({@code 500}). Regardless of which platform
 * initializes first, the lowest-priority-value provider becomes active.</p>
 */
public final class PlatformSpecializedRegistry {
    /**
     * Base / fallback implementation priority (e.g. default Sponge API implementation).
     */
    public static final int IMPL_PRIORITY_BASE = 2000;

    /**
     * Game-platform implementation priority (e.g. NeoForge server bridge).
     */
    public static final int IMPL_PRIORITY_GAMEPLATFORM = 1000;

    /**
     * Game-content mod implementation priority (e.g. TaCZ / LRTactical specialized integration),
     * taking precedence over generic platform and base implementations.
     */
    public static final int IMPL_PRIORITY_GAMECONTENT = 500;

    private static final ProviderSlot<DamageInfoProvider> DAMAGE_SLOT = new ProviderSlot<>(
            DamageInfoProvider::id,
            DamageInfoProvider::onActivated,
            DamageInfoProvider::onDeactivated
    );
    private static final ProviderSlot<ItemCreationProvider> ITEM_CREATION_SLOT = new ProviderSlot<>(
            ItemCreationProvider::id,
            ItemCreationProvider::onActivated,
            ItemCreationProvider::onDeactivated
    );
    private static final ProviderSlot<ArenaCleanupProvider> ARENA_CLEANUP_SLOT = new ProviderSlot<>(
            ArenaCleanupProvider::id,
            ArenaCleanupProvider::onActivated,
            ArenaCleanupProvider::onDeactivated
    );
    private static final ProviderSlot<CombatActionGuard> COMBAT_ACTION_SLOT = new ProviderSlot<>(
            CombatActionGuard::id,
            CombatActionGuard::onActivated,
            CombatActionGuard::onDeactivated
    );
    private static final ProviderSlot<ExtraGameActionProvider> EXTRA_GAME_ACTION_SLOT = new ProviderSlot<>(
            ExtraGameActionProvider::id,
            ExtraGameActionProvider::onActivated,
            ExtraGameActionProvider::onDeactivated
    );

    private static volatile DamageEventHandler damageHandler;
    private static volatile CombatActionHandler combatActionHandler;
    private static volatile ExtraGameActionHandler extraGameActionHandler;
    private static volatile BotHostBridge botHostBridge;
    private static volatile BotNavBakeService botNavBakeService;

    private PlatformSpecializedRegistry() {
    }

    // =========================================================================
    // DamageInfoProvider
    // =========================================================================

    public static boolean registerDamageInfoProvider(
            final DamageInfoProvider provider,
            final int priority
    ) {
        return DAMAGE_SLOT.register(provider, priority);
    }

    public static boolean unregisterDamageInfoProvider(final String providerId) {
        return DAMAGE_SLOT.unregister(providerId);
    }

    public static Optional<DamageInfoProvider> activeDamageInfoProvider() {
        return DAMAGE_SLOT.active();
    }

    public static boolean isActiveDamageInfoProvider(final DamageInfoProvider provider) {
        return DAMAGE_SLOT.isActive(provider);
    }

    public static List<RegisteredProvider<DamageInfoProvider>> damageInfoProviders() {
        return DAMAGE_SLOT.all();
    }

    public static void setDamageHandler(final DamageEventHandler handler) {
        damageHandler = handler;
    }

    public static DamageResult dispatchDamage(
            final DamageInfoProvider source,
            final DamageInfo info
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(info, "info");
        if (!DAMAGE_SLOT.isActive(source)) {
            return DamageResult.PASS;
        }
        final DamageEventHandler handler = damageHandler;
        if (handler == null) {
            return DamageResult.PASS;
        }
        final DamageResult result = handler.onDamage(info);
        return result == null ? DamageResult.ALLOW : result;
    }

    public static void dispatchDeath(
            final DamageInfoProvider source,
            final DeathInfo info
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(info, "info");
        if (!DAMAGE_SLOT.isActive(source)) {
            return;
        }
        final DamageEventHandler handler = damageHandler;
        if (handler != null) {
            handler.onDeath(info);
        }
    }

    // =========================================================================
    // ItemCreationProvider
    // =========================================================================

    public static boolean registerItemCreationProvider(
            final ItemCreationProvider provider,
            final int priority
    ) {
        return ITEM_CREATION_SLOT.register(provider, priority);
    }

    public static boolean unregisterItemCreationProvider(final String providerId) {
        return ITEM_CREATION_SLOT.unregister(providerId);
    }

    public static Optional<ItemCreationProvider> activeItemCreationProvider() {
        return ITEM_CREATION_SLOT.active();
    }

    public static boolean isActiveItemCreationProvider(final ItemCreationProvider provider) {
        return ITEM_CREATION_SLOT.isActive(provider);
    }

    public static List<RegisteredProvider<ItemCreationProvider>> itemCreationProviders() {
        return ITEM_CREATION_SLOT.all();
    }

    /**
     * Delegates item creation to the currently active {@link ItemCreationProvider}.
     */
    public static Optional<Object> createNativeItemStack(
            final UUID contextPlayerId,
            final ItemCreationSpec spec
    ) {
        Objects.requireNonNull(spec, "spec");
        final ItemCreationProvider provider = ITEM_CREATION_SLOT.activeOrNull();
        if (provider == null) {
            return Optional.empty();
        }
        return provider.createNativeItemStack(contextPlayerId, spec);
    }

    /**
     * Returns the effective max stack size of a native item stack from the active
     * {@link ItemCreationProvider}, or {@code -1} if unavailable.
     */
    public static int maxStackSize(final Object nativeItemStack) {
        if (nativeItemStack == null) {
            return -1;
        }
        final ItemCreationProvider provider = ITEM_CREATION_SLOT.activeOrNull();
        return provider == null ? -1 : provider.maxStackSize(nativeItemStack);
    }

    /**
     * Extracts a modded sub-identifier (e.g. {@code GunId}, {@code MeleeWeaponId},
     * {@code ThrowableId}) from a native item stack via the active
     * {@link ItemCreationProvider}.
     */
    public static Optional<String> itemDetailId(final Object nativeItemStack) {
        if (nativeItemStack == null) {
            return Optional.empty();
        }
        final ItemCreationProvider provider = ITEM_CREATION_SLOT.activeOrNull();
        return provider == null ? Optional.empty() : provider.itemDetailId(nativeItemStack);
    }

    /**
     * Requests an immediate client sync of the player's inventory (armor/offhand slots)
     * through the currently active {@link ItemCreationProvider}.
     */
    public static void syncPlayerInventory(final UUID playerId) {
        if (playerId == null) {
            return;
        }
        final ItemCreationProvider provider = ITEM_CREATION_SLOT.activeOrNull();
        if (provider != null) {
            provider.syncPlayerInventory(playerId);
        }
    }

    // =========================================================================
    // ArenaCleanupProvider
    // =========================================================================

    public static boolean registerArenaCleanupProvider(
            final ArenaCleanupProvider provider,
            final int priority
    ) {
        return ARENA_CLEANUP_SLOT.register(provider, priority);
    }

    public static boolean unregisterArenaCleanupProvider(final String providerId) {
        return ARENA_CLEANUP_SLOT.unregister(providerId);
    }

    public static Optional<ArenaCleanupProvider> activeArenaCleanupProvider() {
        return ARENA_CLEANUP_SLOT.active();
    }

    public static boolean isActiveArenaCleanupProvider(final ArenaCleanupProvider provider) {
        return ARENA_CLEANUP_SLOT.isActive(provider);
    }

    public static List<RegisteredProvider<ArenaCleanupProvider>> arenaCleanupProviders() {
        return ARENA_CLEANUP_SLOT.all();
    }

    /**
     * Delegates arena entity cleanup to the currently active {@link ArenaCleanupProvider}.
     */
    public static int cleanupArena(
            final String worldKey,
            final ArenaCleanupScope scope
    ) {
        Objects.requireNonNull(worldKey, "worldKey");
        Objects.requireNonNull(scope, "scope");
        final ArenaCleanupProvider provider = ARENA_CLEANUP_SLOT.activeOrNull();
        if (provider == null) {
            return 0;
        }
        return provider.cleanup(worldKey, scope);
    }

    // =========================================================================
    // CombatActionGuard
    // =========================================================================

    public static boolean registerCombatActionGuard(
            final CombatActionGuard guard,
            final int priority
    ) {
        return COMBAT_ACTION_SLOT.register(guard, priority);
    }

    public static boolean unregisterCombatActionGuard(final String guardId) {
        return COMBAT_ACTION_SLOT.unregister(guardId);
    }

    public static Optional<CombatActionGuard> activeCombatActionGuard() {
        return COMBAT_ACTION_SLOT.active();
    }

    public static boolean isActiveCombatActionGuard(final CombatActionGuard guard) {
        return COMBAT_ACTION_SLOT.isActive(guard);
    }

    public static List<RegisteredProvider<CombatActionGuard>> combatActionGuards() {
        return COMBAT_ACTION_SLOT.all();
    }

    public static void setCombatActionHandler(final CombatActionHandler handler) {
        combatActionHandler = handler;
    }

    /**
     * Dispatches a combat action check from {@code source}. Returns {@link CombatActionResult#PASS}
     * if {@code source} is not currently the active guard or no handler is bound.
     */
    public static CombatActionResult dispatchCombatAction(
            final CombatActionGuard source,
            final CombatActionContext context
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(context, "context");
        if (!COMBAT_ACTION_SLOT.isActive(source)) {
            return CombatActionResult.PASS;
        }
        final CombatActionHandler handler = combatActionHandler;
        if (handler == null) {
            return CombatActionResult.PASS;
        }
        final CombatActionResult result = handler.onCombatAction(context);
        return result == null ? CombatActionResult.ALLOW : result;
    }

    // =========================================================================
    // ExtraGameActionProvider
    // =========================================================================

    public static boolean registerExtraGameActionProvider(
            final ExtraGameActionProvider provider,
            final int priority
    ) {
        return EXTRA_GAME_ACTION_SLOT.register(provider, priority);
    }

    public static boolean unregisterExtraGameActionProvider(final String providerId) {
        return EXTRA_GAME_ACTION_SLOT.unregister(providerId);
    }

    public static Optional<ExtraGameActionProvider> activeExtraGameActionProvider() {
        return EXTRA_GAME_ACTION_SLOT.active();
    }

    public static boolean isActiveExtraGameActionProvider(final ExtraGameActionProvider provider) {
        return EXTRA_GAME_ACTION_SLOT.isActive(provider);
    }

    public static List<RegisteredProvider<ExtraGameActionProvider>> extraGameActionProviders() {
        return EXTRA_GAME_ACTION_SLOT.all();
    }

    public static void setExtraGameActionHandler(final ExtraGameActionHandler handler) {
        extraGameActionHandler = handler;
    }

    /**
     * Dispatches an FPS game action event from {@code source} to the host plugin handler.
     * Ignored unless {@code source} is currently the active provider.
     */
    public static void dispatchExtraGameAction(
            final ExtraGameActionProvider source,
            final ExtraGameActionEvent event
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(event, "event");
        if (!EXTRA_GAME_ACTION_SLOT.isActive(source)) {
            return;
        }
        final ExtraGameActionHandler handler = extraGameActionHandler;
        if (handler != null) {
            handler.onExtraGameAction(event);
        }
    }

    // =========================================================================
    // BotHostBridge
    // =========================================================================

    public static void setBotHostBridge(final BotHostBridge bridge) {
        botHostBridge = bridge;
    }

    public static Optional<BotHostBridge> botHostBridge() {
        return Optional.ofNullable(botHostBridge);
    }

    public static void setBotNavBakeService(final BotNavBakeService service) {
        botNavBakeService = service;
    }

    public static Optional<BotNavBakeService> botNavBakeService() {
        return Optional.ofNullable(botNavBakeService);
    }

    /**
     * Clears all registered providers and handlers. Intended for tests or shutdown.
     */
    public static void clear() {
        DAMAGE_SLOT.clear();
        ITEM_CREATION_SLOT.clear();
        ARENA_CLEANUP_SLOT.clear();
        COMBAT_ACTION_SLOT.clear();
        EXTRA_GAME_ACTION_SLOT.clear();
        damageHandler = null;
        combatActionHandler = null;
        extraGameActionHandler = null;
        botHostBridge = null;
        botNavBakeService = null;
    }

    /**
     * Registry entry pairing a provider with its configured priority.
     */
    public record RegisteredProvider<T>(T provider, int priority) {
        public RegisteredProvider {
            Objects.requireNonNull(provider, "provider");
        }
    }

    private static final class ProviderSlot<T> {
        private final Object lock = new Object();
        private final Function<T, String> idExtractor;
        private final Consumer<T> onActivate;
        private final Consumer<T> onDeactivate;
        private final Map<String, RegisteredProvider<T>> providers = new LinkedHashMap<>();
        private volatile List<RegisteredProvider<T>> sorted = List.of();
        private volatile T active;

        private ProviderSlot(
                final Function<T, String> idExtractor,
                final Consumer<T> onActivate,
                final Consumer<T> onDeactivate
        ) {
            this.idExtractor = idExtractor;
            this.onActivate = onActivate;
            this.onDeactivate = onDeactivate;
        }

        private boolean register(final T provider, final int priority) {
            Objects.requireNonNull(provider, "provider");
            final String id = Objects.requireNonNull(this.idExtractor.apply(provider), "provider.id()");
            if (id.isBlank()) {
                throw new IllegalArgumentException("provider.id() must not be blank");
            }
            final T previous;
            final T next;
            final boolean replaced;
            synchronized (this.lock) {
                previous = this.active;
                replaced = this.providers.put(id, new RegisteredProvider<>(provider, priority)) != null;
                next = this.rebuildLocked();
            }
            this.notifyChange(previous, next);
            return replaced;
        }

        private boolean unregister(final String providerId) {
            if (providerId == null || providerId.isBlank()) {
                return false;
            }
            final T previous;
            final T next;
            final boolean removed;
            synchronized (this.lock) {
                previous = this.active;
                removed = this.providers.remove(providerId) != null;
                next = removed ? this.rebuildLocked() : previous;
            }
            if (removed) {
                this.notifyChange(previous, next);
            }
            return removed;
        }

        private Optional<T> active() {
            return Optional.ofNullable(this.active);
        }

        private T activeOrNull() {
            return this.active;
        }

        private boolean isActive(final T provider) {
            return provider != null && provider == this.active;
        }

        private List<RegisteredProvider<T>> all() {
            return this.sorted;
        }

        private void clear() {
            final T previous;
            synchronized (this.lock) {
                previous = this.active;
                this.providers.clear();
                this.sorted = List.of();
                this.active = null;
            }
            this.notifyChange(previous, null);
        }

        private T rebuildLocked() {
            this.sorted = this.providers.values().stream()
                    .sorted(Comparator
                            .<RegisteredProvider<T>>comparingInt(RegisteredProvider::priority)
                            .thenComparing(entry -> this.idExtractor.apply(entry.provider())))
                    .toList();
            this.active = this.sorted.isEmpty() ? null : this.sorted.getFirst().provider();
            return this.active;
        }

        private void notifyChange(final T previous, final T next) {
            if (previous == next) {
                return;
            }
            if (previous != null) {
                try {
                    this.onDeactivate.accept(previous);
                } catch (final Throwable ignored) {
                    // Lifecycle notification failure must not break registration.
                }
            }
            if (next != null) {
                try {
                    this.onActivate.accept(next);
                } catch (final Throwable ignored) {
                    // Lifecycle notification failure must not break registration.
                }
            }
        }
    }
}
