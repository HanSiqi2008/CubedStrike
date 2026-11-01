package org.cubedstrike.config;

import org.apache.logging.log4j.LogManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CubedStrikeConfigStoreTest {

    @TempDir
    Path temporary;

    @Test
    void initializesAndRoundTripsArenaCoordinates() throws Exception {
        final CubedStrikeConfigStore store =
                new CubedStrikeConfigStore(this.temporary, LogManager.getLogger());
        store.initialize();

        assertEquals("example.com", store.main().game().serverAddress());
        assertTrue(store.shops().isEmpty());
        assertTrue(store.arenas().isEmpty());

        ArenaConfig arena = store.createArena("de_test");
        arena = arena.withLobby(new LocationPoint(1.5, 64.0, 2.25));
        arena = arena.withCtSpawn(new LocationPoint(3, 65, 4));
        arena = arena.withTSpawn(new LocationPoint(5.5, 65.0, 6.5));
        arena = arena.withC4Plant(new LocationPoint(7, 66, 8));
        store.saveArena(arena);
        store.setArenaEnabled("de_test", true);

        assertEquals(1, store.arenas().size());
        final ArenaConfig saved = store.arena("de_test");
        assertTrue(saved.map().enabled());
        assertEquals(new LocationPoint(1.5, 64.0, 2.25), saved.place().lobby());
        assertEquals(1, saved.place().ctSpawns().size());
        assertEquals(new LocationPoint(5.5, 65.0, 6.5),
                saved.place().tSpawns().get(0));
        assertTrue(Files.exists(store.arenaFile("de_test")));
        saved.validatePlayable();
    }

    @Test
    void rejectsDuplicateShopSlotsWithoutReplacingTheOldCatalog() throws Exception {
        final CubedStrikeConfigStore store =
                new CubedStrikeConfigStore(this.temporary, LogManager.getLogger());
        store.initialize();
        Files.writeString(store.shopDirectory().resolve("first.toml"),
                shopToml("First", 4), StandardCharsets.UTF_8);

        final CubedStrikeConfigStore.ReloadReport firstReload = store.reloadShop();
        assertTrue(firstReload.success());
        assertEquals(1, store.shops().size());

        Files.writeString(store.shopDirectory().resolve("second.toml"),
                shopToml("Second", 4), StandardCharsets.UTF_8);
        final CubedStrikeConfigStore.ReloadReport conflicted = store.reloadShop();

        assertFalse(conflicted.success());
        assertEquals(1, store.shops().size());
        assertTrue(store.shops().containsKey("first.toml"));
        assertTrue(conflicted.errors().stream()
                .anyMatch(error -> error.contains("menu-slot 4")));
    }

    private static String shopToml(final String name, final int slot) {
        return """
                [info]
                name = "%s"
                lore = "test"
                cost = 100
                menu-slot = %d
                display-item = "minecraft:compass"

                [[item]]
                got-item = "minecraft:stone_sword"
                count = 1
                inventory-type = "main"
                inventory-replace = false
                """.formatted(name, slot);
    }
}
