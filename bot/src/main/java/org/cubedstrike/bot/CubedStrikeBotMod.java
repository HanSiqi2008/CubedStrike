// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Independent server-side NeoForge Bot extension mod for CubedStrike.
 *
 * <p>Does not directly import {@code org.cubedstrike.api.*} so it safely stays dormant
 * if CubedStrike is not installed.</p>
 */
@Mod(value = CubedStrikeBotMod.MOD_ID, dist = Dist.DEDICATED_SERVER)
public final class CubedStrikeBotMod {
    public static final String MOD_ID = "cubedstrike_bot";
    private static final String REGISTRY_CLASS_NAME =
            "org.cubedstrike.api.PlatformSpecializedRegistry";
    private static final String RUNTIME_BRIDGE_CLASS =
            "org.cubedstrike.bot.BotRuntimeBridge";

    private static final Logger LOGGER = LoggerFactory.getLogger(CubedStrikeBotMod.class);

    private final AtomicBoolean initialized = new AtomicBoolean(false);
    // Remain inert when the optional host API is not installed.
    public static java.util.function.Consumer<net.minecraft.server.level.ServerPlayer> querySwing = player -> {};

    public CubedStrikeBotMod(final IEventBus modEventBus) {
        modEventBus.addListener(this::onCommonSetup);
        NeoForge.EVENT_BUS.addListener(this::onServerAboutToStart);
        this.tryInitialize("mod-construct", false);
    }

    private void onCommonSetup(final FMLCommonSetupEvent event) {
        this.tryInitialize("fml-common-setup", false);
    }

    private void onServerAboutToStart(final ServerAboutToStartEvent event) {
        this.tryInitialize("server-about-to-start", true);
    }

    private void tryInitialize(final String stage, final boolean logIfMissing) {
        if (this.initialized.get()) {
            return;
        }
        if (!isRegistryClassAvailable()) {
            if (logIfMissing) {
                LOGGER.info("CubedStrike API ({}) not found at stage '{}'; Bot mod remains inactive.",
                        REGISTRY_CLASS_NAME, stage);
            }
            return;
        }
        if (!this.initialized.compareAndSet(false, true)) {
            return;
        }
        try {
            final Path configDir = FMLPaths.CONFIGDIR.get().resolve("cs-sponge").resolve("bot");
            final Class<?> bridgeClass = Class.forName(
                    RUNTIME_BRIDGE_CLASS, true, CubedStrikeBotMod.class.getClassLoader());
            final Method init = bridgeClass.getMethod("initialize", Path.class);
            init.invoke(null, configDir);
            LOGGER.info("Connected CubedStrike Bot mod to host API at stage '{}'.", stage);
        } catch (final Throwable t) {
            this.initialized.set(false);
            LOGGER.error("Failed to initialize CubedStrike Bot runtime bridge at stage '{}'", stage, t);
        }
    }

    private static boolean isRegistryClassAvailable() {
        final ClassLoader modLoader = CubedStrikeBotMod.class.getClassLoader();
        if (canLoad(REGISTRY_CLASS_NAME, modLoader)) {
            return true;
        }
        final ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        return contextLoader != null && contextLoader != modLoader
                && canLoad(REGISTRY_CLASS_NAME, contextLoader);
    }

    private static boolean canLoad(final String className, final ClassLoader loader) {
        try {
            Class.forName(className, false, loader);
            return true;
        } catch (final ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }
}
