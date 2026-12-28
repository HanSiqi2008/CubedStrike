// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

import java.util.concurrent.CompletableFuture;

/**
 * Optional service registered by the {@code :bot} extension so the Sponge host plugin
 * (e.g. {@code /cs bake} during arena setup mode) can trigger asynchronous NavMesh baking.
 */
@FunctionalInterface
public interface BotNavBakeService {

    /**
     * Bakes the navigation mesh for the specified arena and saves it to disk.
     * May perform off-thread merging/serialization and completes with a user-facing summary.
     */
    CompletableFuture<BotActionResult> bakeArenaNav(String arenaName);
}
