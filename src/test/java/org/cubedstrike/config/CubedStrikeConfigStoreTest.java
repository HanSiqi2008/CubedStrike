// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import org.apache.logging.log4j.LogManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
        assertTrue(store.main().spectator().enable());
        assertTrue(store.main().spectator().guiEnable());
        assertEquals(ChatSettings.DeathMessageMode.BASIC, store.main().chat().deathMessages());
        assertTrue(store.main().chat().roundDiagnostic().enable());
        assertEquals(2, store.main().chat().roundDiagnostic().maxEntries());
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

    @Test
    void rejectsUnknownMainConfigKeys() throws Exception {
        final CubedStrikeConfigStore store =
                new CubedStrikeConfigStore(this.temporary, LogManager.getLogger());
        store.initialize();
        final Path mainFile = this.temporary.resolve("config.toml");
        Files.writeString(mainFile, Files.readString(mainFile)
                + System.lineSeparator() + "unknown-key = 1"
                + System.lineSeparator(), StandardCharsets.UTF_8);

        final IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, store::reloadMain);
        assertTrue(error.getMessage().contains("unknown-key"));
    }

    @Test
    void unknownArenaFieldIsReportedAndPreviousConfigIsKept() throws Exception {
        final CubedStrikeConfigStore store =
                new CubedStrikeConfigStore(this.temporary, LogManager.getLogger());
        store.initialize();
        store.createArena("de_bad");
        final Path arenaFile = store.arenaFile("de_bad");
        Files.writeString(arenaFile, Files.readString(arenaFile)
                + System.lineSeparator() + "oops = 1"
                + System.lineSeparator(), StandardCharsets.UTF_8);

        final CubedStrikeConfigStore.ReloadReport report =
                store.reloadArenas(Set.of());

        assertFalse(report.success());
        assertTrue(report.errors().stream().anyMatch(error -> error.contains("oops")));
        // 坏文件不应把上一次成功加载的竞技场从运行时抹掉。
        assertTrue(store.arenas().containsKey("de_bad"));
    }

    @Test
    void failedShopReloadKeepsThePreviousDefinition() throws Exception {
        final CubedStrikeConfigStore store =
                new CubedStrikeConfigStore(this.temporary, LogManager.getLogger());
        store.initialize();
        final Path shopFile = store.shopDirectory().resolve("first.toml");
        Files.writeString(shopFile, shopToml("First", 4), StandardCharsets.UTF_8);
        assertTrue(store.reloadShop().success());
        assertEquals(1, store.shops().size());

        Files.writeString(shopFile, shopToml("First", 4)
                + System.lineSeparator() + "bogus = true"
                + System.lineSeparator(), StandardCharsets.UTF_8);
        final CubedStrikeConfigStore.ReloadReport report = store.reloadShop();

        assertFalse(report.success());
        // 坏文件保留上一次成功加载的商品定义，而不是从在售目录消失。
        assertTrue(store.shops().containsKey("first.toml"));
        assertEquals("First", store.shops().get("first.toml").name());
    }

    @Test
    void rejectsInvalidArenaNames() throws Exception {
        final CubedStrikeConfigStore store =
                new CubedStrikeConfigStore(this.temporary, LogManager.getLogger());
        store.initialize();
        assertThrows(IllegalArgumentException.class,
                () -> store.createArena("Bad Name"));
    }

    @Test
    void loadsAndValidatesSpectatorConfigSection() throws Exception {
        final CubedStrikeConfigStore store =
                new CubedStrikeConfigStore(this.temporary, LogManager.getLogger());
        store.initialize();
        final Path mainFile = this.temporary.resolve("config.toml");
        final String updated = Files.readString(mainFile)
                .replace("enable = true", "enable = false")
                .replace("gui_enable = true", "gui_enable = false");
        Files.writeString(mainFile, updated, StandardCharsets.UTF_8);

        store.reloadMain();
        assertFalse(store.main().spectator().enable());
        assertFalse(store.main().spectator().guiEnable());

        Files.writeString(mainFile, updated.replace(
                "[spectator]", "[spectator]" + System.lineSeparator() + "extra = true"),
                StandardCharsets.UTF_8);
        final IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, store::reloadMain);
        assertTrue(error.getMessage().contains("extra"));
    }

    @Test
    void loadsAndValidatesChatConfigSection() throws Exception {
        final CubedStrikeConfigStore store =
                new CubedStrikeConfigStore(this.temporary, LogManager.getLogger());
        store.initialize();
        final Path mainFile = this.temporary.resolve("config.toml");
        final String updated = Files.readString(mainFile)
                .replace("death_messages = \"basic\"", "death_messages = \"enhanced\"")
                .replace("max_entries = 2", "max_entries = 4");
        Files.writeString(mainFile, updated, StandardCharsets.UTF_8);

        store.reloadMain();
        assertEquals(ChatSettings.DeathMessageMode.ENHANCED, store.main().chat().deathMessages());
        assertEquals(4, store.main().chat().roundDiagnostic().maxEntries());

        Files.writeString(mainFile,
                updated.replace("death_messages = \"enhanced\"", "death_messages = \"fancy\""),
                StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, store::reloadMain);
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
