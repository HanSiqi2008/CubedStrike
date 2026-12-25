// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Server-side NeoForge bridge mod for CubedStrike.
 *
 * <p>Intentionally does NOT import any {@code org.cubedstrike.api.*} types directly so that
 * this mod can safely load even when CubedStrike (Sponge) is absent or loaded at a later
 * lifecycle stage.</p>
 */
@Mod(value = CubedStrikeNeoForgeMod.MOD_ID, dist = Dist.DEDICATED_SERVER)
public final class CubedStrikeNeoForgeMod {
    public static final String MOD_ID = "cubedstrike_neoforge";
    private static final String REGISTRY_CLASS_NAME =
            "org.cubedstrike.api.PlatformSpecializedRegistry";
    private static final String BRIDGE_CLASS_NAME =
            "org.cubedstrike.neoforge.bridge.CubedStrikeApiBridge";

    private static final Logger LOGGER = LoggerFactory.getLogger(CubedStrikeNeoForgeMod.class);

    private final AtomicBoolean bridgeRegistered = new AtomicBoolean(false);

    public CubedStrikeNeoForgeMod(final IEventBus modEventBus) {
        modEventBus.addListener(this::onCommonSetup);
        NeoForge.EVENT_BUS.addListener(this::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(this::onServerStopped);

        // Attempt early registration in case Sponge/CubedStrike API is already on the classpath.
        this.tryConnectRegistry("mod-construct", false);
    }

    private void onCommonSetup(final FMLCommonSetupEvent event) {
        this.tryConnectRegistry("fml-common-setup", false);
    }

    private void onServerAboutToStart(final ServerAboutToStartEvent event) {
        // Final retry point after both NeoForge mods and Sponge plugins have been discovered.
        this.tryConnectRegistry("server-about-to-start", true);
    }

    private void onServerStopped(final ServerStoppedEvent event) {
        if (!this.bridgeRegistered.compareAndSet(true, false)) {
            return;
        }
        try {
            final Class<?> bridgeClass = Class.forName(
                    BRIDGE_CLASS_NAME, true, CubedStrikeNeoForgeMod.class.getClassLoader());
            final Method unregister = bridgeClass.getMethod("unregister");
            unregister.invoke(null);
            LOGGER.info("Unregistered CubedStrike NeoForge specialized providers on server stop.");
        } catch (final Throwable t) {
            LOGGER.warn("Failed to cleanly unregister CubedStrike NeoForge providers", t);
        }
    }

    private void tryConnectRegistry(final String stage, final boolean logIfMissing) {
        if (this.bridgeRegistered.get()) {
            return;
        }
        if (!isRegistryClassAvailable()) {
            if (logIfMissing) {
                LOGGER.info(
                        "CubedStrike API ({}) not found on classpath at stage '{}'; "
                                + "specialized bridge remains inactive.",
                        REGISTRY_CLASS_NAME, stage);
            }
            return;
        }
        if (!this.bridgeRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            final Class<?> bridgeClass = Class.forName(
                    BRIDGE_CLASS_NAME, true, CubedStrikeNeoForgeMod.class.getClassLoader());
            final Method register = bridgeClass.getMethod("register");
            register.invoke(null);
            LOGGER.info(
                    "Connected to CubedStrike PlatformSpecializedRegistry at stage '{}'.",
                    stage);
        } catch (final Throwable t) {
            this.bridgeRegistered.set(false);
            LOGGER.error(
                    "Detected {} at stage '{}' but failed to initialize bridge",
                    REGISTRY_CLASS_NAME, stage, t);
        }
    }

    private static boolean isRegistryClassAvailable() {
        final ClassLoader modLoader = CubedStrikeNeoForgeMod.class.getClassLoader();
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
