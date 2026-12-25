// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;

import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Owns all files below {@code config/cs-sponge}.
 *
 * <p>Reloads build complete replacement maps before publishing them. A syntax
 * error therefore never partially replaces a working in-memory config.</p>
 */
public final class CubedStrikeConfigStore {

    private static final Pattern ARENA_NAME =
            Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");

    private final Path directory;
    private final Path arenaDirectory;
    private final Path arenaCacheDirectory;
    private final Path shopDirectory;
    private final Path mainFile;
    private final Logger logger;

    private volatile MainConfig main;
    private volatile Map<String, ShopDefinition> shops = Map.of();
    private volatile Map<String, ArenaConfig> arenas = Map.of();

    public CubedStrikeConfigStore(final Path directory, final Logger logger) {
        this.directory = directory.toAbsolutePath().normalize();
        this.arenaDirectory = this.directory.resolve("arena");
        this.arenaCacheDirectory = this.arenaDirectory.resolve("cache");
        this.shopDirectory = this.directory.resolve("shop");
        this.mainFile = this.directory.resolve("config.toml");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Creates the directory tree and loads every configuration file.
     */
    public void initialize() throws IOException {
        Files.createDirectories(this.arenaDirectory);
        Files.createDirectories(this.arenaCacheDirectory);
        Files.createDirectories(this.shopDirectory);
        if (Files.notExists(this.mainFile)) {
            this.writeMain(defaultMainConfig());
        }
        this.reloadMain();
        this.reloadShop();
        this.reloadArenas(Set.of());
    }

    /**
     * Falls back to the built-in defaults when the main config is invalid, so a
     * typo disables gameplay instead of preventing the plugin from loading.
     */
    public void useBuiltInDefaults() {
        this.main = defaultMainConfig();
        this.shops = Map.of();
        this.arenas = Map.of();
    }

    public Path directory() {
        return this.directory;
    }

    public Path arenaDirectory() {
        return this.arenaDirectory;
    }

    public Path arenaCacheDirectory() {
        return this.arenaCacheDirectory;
    }

    public Path shopDirectory() {
        return this.shopDirectory;
    }

    public Path mainFile() {
        return this.mainFile;
    }

    public Path arenaFile(final String name) {
        return this.arenaDirectory.resolve(requireArenaName(name) + ".toml");
    }

    public Path arenaCache(final String name) {
        return this.arenaCacheDirectory.resolve(requireArenaName(name) + ".zip");
    }

    public MainConfig main() {
        return this.main;
    }

    public Map<String, ShopDefinition> shops() {
        return this.shops;
    }

    public Map<String, ArenaConfig> arenas() {
        return this.arenas;
    }

    public ArenaConfig arena(final String name) {
        final ArenaConfig config = this.arenas.get(name);
        if (config == null) {
            throw new IllegalArgumentException("Unknown arena: " + name);
        }
        return config;
    }

    public void reloadMain() throws IOException {
        final MainConfig loaded = readMain(this.mainFile);
        this.main = loaded;
    }

    /**
     * Loads all shop files and publishes them only if every file is valid and
     * every menu slot is unique.
     */
    public ReloadReport reloadShop() throws IOException {
        final Map<String, ShopDefinition> loaded = new LinkedHashMap<>();
        final Set<Integer> usedSlots = new HashSet<>();
        final List<String> errors = new ArrayList<>();
        for (final Path file : this.tomlFiles(this.shopDirectory)) {
            final String fileName = file.getFileName().toString();
            try {
                final ShopDefinition shop = readShop(file);
                if (!usedSlots.add(shop.menuSlot())) {
                    throw new IllegalArgumentException(
                            "menu-slot " + shop.menuSlot() + " is used by another shop file");
                }
                loaded.put(stripToml(fileName), shop);
            } catch (final IOException | RuntimeException error) {
                errors.add(fileName + ": " + error.getMessage());
            }
        }
        final Map<String, ShopDefinition> result = new LinkedHashMap<>();
        if (errors.isEmpty()) {
            loaded.values().stream()
                    .sorted(Comparator.comparingInt(ShopDefinition::menuSlot))
                    .forEach(shop -> result.put(shop.fileName(), shop));
        } else {
            // 单个坏文件不应让其它合法商店配置全部失效；坏文件保留上一次
            // 成功加载的定义，而不是从在售目录里消失。
            errors.forEach(error -> this.logger.error("Invalid shop config: {}", error));
            result.putAll(this.shops);
            loaded.values().stream()
                    .sorted(Comparator.comparingInt(ShopDefinition::menuSlot))
                    .forEach(shop -> result.put(shop.fileName(), shop));
        }
        this.shops = Map.copyOf(result);
        return new ReloadReport(errors.isEmpty(), loaded.size(), List.copyOf(errors));
    }

    /**
     * Reloads all arena files except the explicitly protected names.
     */
    public ReloadReport reloadArenas(final Set<String> protectedArenas) throws IOException {
        final Map<String, ArenaConfig> loaded = new HashMap<>(this.arenas);
        final Set<String> seen = new HashSet<>();
        final List<String> errors = new ArrayList<>();
        for (final Path file : this.tomlFiles(this.arenaDirectory)) {
            final String name = stripToml(file.getFileName().toString());
            if (protectedArenas.contains(name)) {
                seen.add(name);
                continue;
            }
            try {
                loaded.put(name, readArena(file, name));
                seen.add(name);
            } catch (final IOException | RuntimeException error) {
                errors.add(name + ": " + error.getMessage());
            }
        }
        if (errors.isEmpty()) {
            loaded.keySet().removeIf(name -> !seen.contains(name)
                    && !protectedArenas.contains(name));
        } else {
            // 单个坏文件仍应让其它合法竞技场生效；坏文件保留上一次成功加载的
            // 配置（启动时则只是不加载该竞技场），而不是清空全部。
            errors.forEach(error -> this.logger.error("Invalid arena config: {}", error));
        }
        this.arenas = Map.copyOf(loaded);
        return new ReloadReport(errors.isEmpty(), loaded.size(), List.copyOf(errors));
    }

    public ArenaConfig createArena(final String name) throws IOException {
        final String normalized = requireArenaName(name);
        if (this.arenas.containsKey(normalized)
                || Files.exists(this.arenaFile(normalized))) {
            throw new IllegalArgumentException("Arena already exists: " + normalized);
        }
        final ArenaConfig arena = ArenaConfig.newArena(normalized);
        this.saveArena(arena);
        return arena;
    }

    public void saveArena(final ArenaConfig arena) throws IOException {
        final String name = requireArenaName(arena.name());
        if (!arena.map().dimension().equals("multiworldplatform:" + name)) {
            throw new IllegalArgumentException(
                    "Arena dimension must be multiworldplatform:" + name);
        }
        this.writeArena(arena, this.arenaFile(name));
        final Map<String, ArenaConfig> replacement = new HashMap<>(this.arenas);
        replacement.put(name, arena);
        this.arenas = Map.copyOf(replacement);
    }

    public void setArenaEnabled(final String name, final boolean enabled) throws IOException {
        final ArenaConfig updated = this.arena(name).withEnabled(enabled);
        this.saveArena(updated);
    }

    /**
     * Removes only the arena TOML and cache. It intentionally never deletes a
     * world directory; that remains an explicit MultiWorldPlatform operation.
     */
    public void deleteArenaDefinition(final String name) throws IOException {
        final String normalized = requireArenaName(name);
        Files.deleteIfExists(this.arenaFile(normalized));
        Files.deleteIfExists(this.arenaCache(normalized));
        final Map<String, ArenaConfig> replacement = new HashMap<>(this.arenas);
        replacement.remove(normalized);
        this.arenas = Map.copyOf(replacement);
    }

    public boolean isArenaNameValid(final String name) {
        return name != null && ARENA_NAME.matcher(name).matches();
    }

    public static MainConfig defaultMainConfig() {
        return new MainConfig(
                new GameSettings("example.com", "minecraft:clock", 2, true,
                        16.0, 32.0, 2.0),
                new TimeSettings(30, 10, 60, 180, 40, 5, 10),
                new EconomySettings(800, 16_000, 300, 3_250, 3_500, 300,
                        List.of(1_400, 1_900, 2_400, 2_900, 3_400), true),
                new SpectatorSettings(true, true),
                ChatSettings.defaults(),
                AnalyzerSettings.defaults(),
                List.of(
                        new KitItem("minecraft:stone_sword", "", 1,
                                InventoryType.MAIN),
                        new KitItem("minecraft:bow", "", 1, InventoryType.SUB),
                        new KitItem("minecraft:wooden_sword", "", 1,
                                InventoryType.KNIFE),
                        new KitItem("minecraft:arrow", "", 64,
                                InventoryType.SUB_AMMO)),
                List.of(
                        new KitItem("minecraft:iron_sword", "", 1,
                                InventoryType.MAIN),
                        new KitItem("minecraft:bow", "", 1, InventoryType.SUB),
                        new KitItem("minecraft:wooden_sword", "", 1,
                                InventoryType.KNIFE),
                        new KitItem("minecraft:arrow", "", 64,
                                InventoryType.SUB_AMMO),
                        new KitItem("minecraft:diamond_pickaxe",
                                "[minecraft:can_break={blocks:[\"minecraft:obsidian\"]}]",
                                1, InventoryType.SPECIAL)));
    }

    private MainConfig readMain(final Path file) throws IOException {
        final CommentedConfig root = TomlConfigSupport.read(file);
        TomlConfigSupport.requireOnly(root, file.getFileName().toString(),
                Set.of("game", "time", "eco", "spectator", "chat", "analyzer",
                        "t-kit", "ct-kit"));
        final CommentedConfig game = TomlConfigSupport.section(root, "game");
        final CommentedConfig time = TomlConfigSupport.section(root, "time");
        final CommentedConfig eco = TomlConfigSupport.section(root, "eco");
        final CommentedConfig spectator = TomlConfigSupport.section(root, "spectator");
        final CommentedConfig chat = TomlConfigSupport.section(root, "chat");
        final CommentedConfig roundDiagnostic = TomlConfigSupport.section(chat, "round_diagnostic");
        final CommentedConfig analyzer = TomlConfigSupport.optionalSection(root, "analyzer");
        TomlConfigSupport.requireOnly(game, "config.toml [game]", Set.of(
                "server-address", "shop-item", "shopping-range", "friendly-fire",
                "c4-explode-range", "c4-damage-falloff-range", "c4-plant-range"));
        TomlConfigSupport.requireOnly(time, "config.toml [time]", Set.of(
                "lobby-waiting-time", "prepare-time", "shopping-time", "round-time",
                "c4-time", "check-time", "end-waiting-time"));
        TomlConfigSupport.requireOnly(eco, "config.toml [eco]", Set.of(
                "start-money", "max-money", "kill-reward", "win-reward-default",
                "win-reward-c4", "plant-defuse-bonus", "lose-streak-bonuses",
                "t-timeout-survive-no-money"));
        TomlConfigSupport.requireOnly(spectator, "config.toml [spectator]",
                Set.of("enable", "gui_enable"));
        TomlConfigSupport.requireOnly(chat, "config.toml [chat]",
                Set.of("death_messages", "round_diagnostic"));
        TomlConfigSupport.requireOnly(roundDiagnostic, "config.toml [chat.round_diagnostic]",
                Set.of("enable", "max_entries"));
        final GameSettings gameSettings = new GameSettings(
                TomlConfigSupport.requiredString(game, "server-address"),
                TomlConfigSupport.requiredString(game, "shop-item"),
                TomlConfigSupport.requiredInt(game, "shopping-range"),
                TomlConfigSupport.requiredBoolean(game, "friendly-fire"),
                TomlConfigSupport.requiredDouble(game, "c4-explode-range"),
                TomlConfigSupport.requiredDouble(game, "c4-damage-falloff-range"),
                TomlConfigSupport.requiredDouble(game, "c4-plant-range"));
        final TimeSettings timeSettings = new TimeSettings(
                TomlConfigSupport.requiredInt(time, "lobby-waiting-time"),
                TomlConfigSupport.requiredInt(time, "prepare-time"),
                TomlConfigSupport.requiredInt(time, "shopping-time"),
                TomlConfigSupport.requiredInt(time, "round-time"),
                TomlConfigSupport.requiredInt(time, "c4-time"),
                TomlConfigSupport.requiredInt(time, "check-time"),
                TomlConfigSupport.requiredInt(time, "end-waiting-time"));
        final EconomySettings economy = new EconomySettings(
                TomlConfigSupport.requiredInt(eco, "start-money"),
                TomlConfigSupport.requiredInt(eco, "max-money"),
                TomlConfigSupport.requiredInt(eco, "kill-reward"),
                TomlConfigSupport.requiredInt(eco, "win-reward-default"),
                TomlConfigSupport.requiredInt(eco, "win-reward-c4"),
                TomlConfigSupport.requiredInt(eco, "plant-defuse-bonus"),
                TomlConfigSupport.integerList(eco, "lose-streak-bonuses"),
                TomlConfigSupport.requiredBoolean(eco, "t-timeout-survive-no-money"));
        final SpectatorSettings spectatorSettings = new SpectatorSettings(
                TomlConfigSupport.requiredBoolean(spectator, "enable"),
                TomlConfigSupport.requiredBoolean(spectator, "gui_enable"));
        final ChatSettings chatSettings = new ChatSettings(
                ChatSettings.DeathMessageMode.parse(
                        TomlConfigSupport.requiredString(chat, "death_messages")),
                new ChatSettings.RoundDiagnosticSettings(
                        TomlConfigSupport.requiredBoolean(roundDiagnostic, "enable"),
                        TomlConfigSupport.requiredInt(roundDiagnostic, "max_entries")));
        final AnalyzerSettings analyzerSettings;
        if (analyzer == null) {
            analyzerSettings = AnalyzerSettings.defaults();
        } else {
            TomlConfigSupport.requireOnly(analyzer, "config.toml [analyzer]",
                    Set.of("enable", "directory", "stream", "post_hooks"));
            analyzerSettings = new AnalyzerSettings(
                    TomlConfigSupport.requiredBoolean(analyzer, "enable"),
                    TomlConfigSupport.requiredString(analyzer, "directory"),
                    TomlConfigSupport.requiredBoolean(analyzer, "stream"),
                    TomlConfigSupport.stringList(analyzer, "post_hooks"));
        }
        return new MainConfig(gameSettings, timeSettings, economy, spectatorSettings,
                chatSettings, analyzerSettings, readKit(root, "t-kit"), readKit(root, "ct-kit"));
    }

    private List<KitItem> readKit(final CommentedConfig root, final String key) {
        final List<KitItem> result = new ArrayList<>();
        for (final Object value : TomlConfigSupport.configList(root, key)) {
            if (!(value instanceof Config item)) {
                throw new IllegalArgumentException(key + " entries must be tables");
            }
            TomlConfigSupport.requireOnly(item, key + " entry", Set.of(
                    "got-item", "component", "count", "inventory-type"));
            result.add(new KitItem(
                    TomlConfigSupport.requiredString(item, "got-item"),
                    TomlConfigSupport.optionalString(item, "component", ""),
                    TomlConfigSupport.requiredInt(item, "count"),
                    InventoryType.parse(TomlConfigSupport.requiredString(item, "inventory-type"))));
        }
        return result;
    }

    private ShopDefinition readShop(final Path file) throws IOException {
        final String fileName = file.getFileName().toString();
        final CommentedConfig root = TomlConfigSupport.read(file);
        TomlConfigSupport.requireOnly(root, fileName, Set.of("info", "item"));
        final CommentedConfig info = TomlConfigSupport.section(root, "info");
        TomlConfigSupport.requireOnly(info, fileName + " [info]", Set.of(
                "name", "lore", "cost", "menu-slot", "display-item",
                "display-component"));
        final List<ShopEntry> entries = new ArrayList<>();
        for (final Object value : TomlConfigSupport.configList(root, "item")) {
            if (!(value instanceof Config item)) {
                throw new IllegalArgumentException("[[item]] entries must be tables");
            }
            TomlConfigSupport.requireOnly(item, fileName + " [[item]]", Set.of(
                    "got-item", "component", "count", "inventory-type",
                    "inventory-replace"));
            entries.add(new ShopEntry(
                    TomlConfigSupport.requiredString(item, "got-item"),
                    TomlConfigSupport.optionalString(item, "component", ""),
                    TomlConfigSupport.requiredInt(item, "count"),
                    InventoryType.parse(
                            TomlConfigSupport.requiredString(item, "inventory-type")),
                    TomlConfigSupport.requiredBoolean(item, "inventory-replace")));
        }
        return new ShopDefinition(fileName,
                TomlConfigSupport.requiredString(info, "name"),
                TomlConfigSupport.optionalString(info, "lore", ""),
                TomlConfigSupport.requiredInt(info, "cost"),
                TomlConfigSupport.requiredInt(info, "menu-slot"),
                TomlConfigSupport.requiredString(info, "display-item"),
                TomlConfigSupport.optionalString(info, "display-component", ""),
                entries);
    }

    private ArenaConfig readArena(final Path file, final String expectedName)
            throws IOException {
        final CommentedConfig root = TomlConfigSupport.read(file);
        TomlConfigSupport.requireOnly(root, file.getFileName().toString(),
                Set.of("map", "rule", "place"));
        final CommentedConfig map = TomlConfigSupport.section(root, "map");
        final CommentedConfig rule = TomlConfigSupport.section(root, "rule");
        final CommentedConfig place = TomlConfigSupport.section(root, "place");
        TomlConfigSupport.requireOnly(map, expectedName + " [map]",
                Set.of("display-name", "dimension", "enabled"));
        TomlConfigSupport.requireOnly(rule, expectedName + " [rule]", Set.of(
                "min-player", "max-player", "win-rounds", "halftime-switch",
                "overtime-enable", "overtime-start-money", "overtime-win-rounds",
                "natural-regeneration", "natural-hungry", "doDaylightCycle",
                "mc-time"));
        TomlConfigSupport.requireOnly(place, expectedName + " [place]", Set.of(
                "lobby-location", "ct-spawn", "t-spawn", "c4-plant-location"));
        final LocationPoint lobby = readOptionalPoint(place, "lobby-location");
        final ArenaConfig arena = new ArenaConfig(expectedName,
                new ArenaConfig.MapSettings(
                        TomlConfigSupport.requiredString(map, "display-name"),
                        TomlConfigSupport.requiredString(map, "dimension"),
                        TomlConfigSupport.requiredBoolean(map, "enabled")),
                new ArenaConfig.RuleSettings(
                        TomlConfigSupport.requiredInt(rule, "min-player"),
                        TomlConfigSupport.requiredInt(rule, "max-player"),
                        TomlConfigSupport.requiredInt(rule, "win-rounds"),
                        TomlConfigSupport.requiredBoolean(rule, "halftime-switch"),
                        TomlConfigSupport.requiredBoolean(rule, "overtime-enable"),
                        TomlConfigSupport.requiredInt(rule, "overtime-start-money"),
                        TomlConfigSupport.requiredInt(rule, "overtime-win-rounds"),
                        TomlConfigSupport.requiredBoolean(rule, "natural-regeneration"),
                        TomlConfigSupport.requiredBoolean(rule, "natural-hungry"),
                        TomlConfigSupport.requiredBoolean(rule, "doDaylightCycle"),
                        TomlConfigSupport.requiredInt(rule, "mc-time")),
                new ArenaConfig.PlaceSettings(lobby,
                        TomlConfigSupport.locationList(place, "ct-spawn"),
                        TomlConfigSupport.locationList(place, "t-spawn"),
                        TomlConfigSupport.locationList(place, "c4-plant-location")));
        if (!arena.map().dimension().equals("multiworldplatform:" + expectedName)) {
            throw new IllegalArgumentException(
                    "map.dimension must be multiworldplatform:" + expectedName);
        }
        return arena;
    }

    private void writeMain(final MainConfig config) throws IOException {
        final CommentedConfig root = TomlConfigSupport.newDocument();

        final CommentedConfig game = TomlConfigSupport.subsection(root, "game");
        game.set("server-address", config.game().serverAddress());
        game.set("shop-item", config.game().shopItem());
        game.set("shopping-range", config.game().shoppingRange());
        game.set("friendly-fire", config.game().friendlyFire());
        game.set("c4-explode-range", config.game().c4ExplodeRange());
        game.set("c4-damage-falloff-range", config.game().c4DamageFalloffRange());
        game.set("c4-plant-range", config.game().c4PlantRange());

        final CommentedConfig time = TomlConfigSupport.subsection(root, "time");
        time.set("lobby-waiting-time", config.time().lobbyWaitingTime());
        time.set("prepare-time", config.time().prepareTime());
        time.set("shopping-time", config.time().shoppingTime());
        time.set("round-time", config.time().roundTime());
        time.set("c4-time", config.time().c4Time());
        time.set("check-time", config.time().checkTime());
        time.set("end-waiting-time", config.time().endWaitingTime());

        final CommentedConfig eco = TomlConfigSupport.subsection(root, "eco");
        eco.set("start-money", config.economy().startMoney());
        eco.set("max-money", config.economy().maxMoney());
        eco.set("kill-reward", config.economy().killReward());
        eco.set("win-reward-default", config.economy().winRewardDefault());
        eco.set("win-reward-c4", config.economy().winRewardC4());
        eco.set("plant-defuse-bonus", config.economy().plantDefuseBonus());
        eco.set("lose-streak-bonuses", config.economy().loseStreakBonuses());
        eco.set("t-timeout-survive-no-money",
                config.economy().tTimeoutSurviveNoMoney());

        final CommentedConfig spectator = TomlConfigSupport.subsection(root, "spectator");
        spectator.set("enable", config.spectator().enable());
        spectator.set("gui_enable", config.spectator().guiEnable());

        final CommentedConfig chat = TomlConfigSupport.subsection(root, "chat");
        chat.set("death_messages", config.chat().deathMessages().configName());
        final CommentedConfig roundDiagnostic =
                TomlConfigSupport.subsection(chat, "round_diagnostic");
        roundDiagnostic.set("enable", config.chat().roundDiagnostic().enable());
        roundDiagnostic.set("max_entries", config.chat().roundDiagnostic().maxEntries());

        final CommentedConfig analyzer = TomlConfigSupport.subsection(root, "analyzer");
        analyzer.set("enable", config.analyzer().enable());
        analyzer.set("directory", config.analyzer().directory());
        analyzer.set("stream", config.analyzer().stream());
        analyzer.set("post_hooks", config.analyzer().postHooks());

        writeKit(root, "t-kit", config.tKit());
        writeKit(root, "ct-kit", config.ctKit());
        TomlConfigSupport.writeAtomically(root, this.mainFile);
    }

    private static void writeKit(final CommentedConfig root, final String key,
            final List<KitItem> items) {
        final List<Config> tables = new ArrayList<>();
        for (final KitItem item : items) {
            final Config table = root.createSubConfig();
            table.set("got-item", item.gotItem());
            table.set("component", item.component());
            table.set("count", item.count());
            table.set("inventory-type", item.inventoryType().configName());
            tables.add(table);
        }
        root.set(key, tables);
    }

    private void writeArena(final ArenaConfig arena, final Path file) throws IOException {
        final CommentedConfig root = TomlConfigSupport.newDocument();
        final CommentedConfig map = TomlConfigSupport.subsection(root, "map");
        map.set("display-name", arena.map().displayName());
        map.set("dimension", arena.map().dimension());
        map.set("enabled", arena.map().enabled());
        TomlConfigSupport.setKeyComment(map, "enabled",
                "Runtime startup restores cached maps only when this is true");

        final CommentedConfig rule = TomlConfigSupport.subsection(root, "rule");
        rule.set("min-player", arena.rule().minPlayer());
        rule.set("max-player", arena.rule().maxPlayer());
        rule.set("win-rounds", arena.rule().winRounds());
        rule.set("halftime-switch", arena.rule().halftimeSwitch());
        rule.set("overtime-enable", arena.rule().overtimeEnable());
        rule.set("overtime-start-money", arena.rule().overtimeStartMoney());
        rule.set("overtime-win-rounds", arena.rule().overtimeWinRounds());
        rule.set("natural-regeneration", arena.rule().naturalRegeneration());
        rule.set("natural-hungry", arena.rule().naturalHunger());
        rule.set("doDaylightCycle", arena.rule().doDaylightCycle());
        rule.set("mc-time", arena.rule().mcTime());

        final CommentedConfig place = TomlConfigSupport.subsection(root, "place");
        if (arena.place().lobby() != null) {
            place.set("lobby-location", toList(arena.place().lobby()));
        }
        place.set("ct-spawn", points(arena.place().ctSpawns()));
        place.set("t-spawn", points(arena.place().tSpawns()));
        place.set("c4-plant-location", points(arena.place().c4Plants()));
        TomlConfigSupport.writeAtomically(root, file);
    }

    private static List<Object> points(final List<LocationPoint> points) {
        final List<Object> result = new ArrayList<>(points.size());
        points.forEach(point -> result.add(toList(point)));
        return result;
    }

    private static List<Number> toList(final LocationPoint point) {
        return List.of(point.x(), point.y(), point.z());
    }

    private static LocationPoint readOptionalPoint(final Config config, final String key) {
        final Object value = config.getRaw(List.of(key));
        return value == null ? null : LocationPoint.fromToml(value, key);
    }

    private List<Path> tomlFiles(final Path directory) throws IOException {
        try (Stream<Path> paths = Files.list(directory)) {
            return paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString()
                            .toLowerCase(Locale.ROOT).endsWith(".toml"))
                    .sorted(Comparator.comparing(path ->
                            path.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
        }
    }

    private static String stripToml(final String fileName) {
        return fileName.substring(0, fileName.length() - ".toml".length());
    }

    private static String requireArenaName(final String input) {
        if (input == null || !ARENA_NAME.matcher(input).matches()) {
            throw new IllegalArgumentException(
                    "Arena names must be 1-64 lowercase characters: a-z, 0-9, _, . or -");
        }
        return input;
    }

    public record ReloadReport(boolean success, int loaded, List<String> errors) {
        public ReloadReport {
            errors = List.copyOf(errors);
        }
    }
}
