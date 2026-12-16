// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public record ArenaConfig(String name, MapSettings map, RuleSettings rule, PlaceSettings place) {

    public ArenaConfig {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Arena name is required");
        }
        map = Objects.requireNonNull(map, "map");
        rule = Objects.requireNonNull(rule, "rule");
        place = Objects.requireNonNull(place, "place");
    }

    public ArenaConfig withEnabled(final boolean enabled) {
        return new ArenaConfig(this.name,
                new MapSettings(this.map.displayName(), this.map.dimension(), enabled),
                this.rule, this.place);
    }

    public ArenaConfig withLobby(final LocationPoint lobby) {
        return new ArenaConfig(this.name, this.map, this.rule,
                new PlaceSettings(lobby, this.place.ctSpawns(), this.place.tSpawns(),
                        this.place.c4Plants()));
    }

    public ArenaConfig withCtSpawn(final LocationPoint point) {
        final List<LocationPoint> points = new ArrayList<>(this.place.ctSpawns());
        points.add(point);
        return new ArenaConfig(this.name, this.map, this.rule,
                new PlaceSettings(this.place.lobby(), points, this.place.tSpawns(),
                        this.place.c4Plants()));
    }

    public ArenaConfig withTSpawn(final LocationPoint point) {
        final List<LocationPoint> points = new ArrayList<>(this.place.tSpawns());
        points.add(point);
        return new ArenaConfig(this.name, this.map, this.rule,
                new PlaceSettings(this.place.lobby(), this.place.ctSpawns(), points,
                        this.place.c4Plants()));
    }

    public ArenaConfig withC4Plant(final LocationPoint point) {
        final List<LocationPoint> points = new ArrayList<>(this.place.c4Plants());
        points.add(point);
        return new ArenaConfig(this.name, this.map, this.rule,
                new PlaceSettings(this.place.lobby(), this.place.ctSpawns(),
                        this.place.tSpawns(), points));
    }

    /**
     * Checks the content that can be validated without loading the world.
     */
    public void validatePlayable() {
        if (this.place.lobby() == null) {
            throw new IllegalStateException(this.name + ": waiting lobby is not configured");
        }
        if (this.place.ctSpawns().isEmpty() || this.place.tSpawns().isEmpty()) {
            throw new IllegalStateException(
                    this.name + ": at least one CT and one T spawn are required");
        }
        if (this.place.c4Plants().isEmpty()) {
            throw new IllegalStateException(this.name + ": at least one C4 plant is required");
        }
        if (this.rule.maxPlayer() < this.rule.minPlayer()) {
            throw new IllegalStateException(
                    this.name + ": max-player must be greater than or equal to min-player");
        }
        if (this.rule.minPlayer() < 2 || this.rule.maxPlayer() > 10) {
            throw new IllegalStateException(
                    this.name + ": player limits must be within the supported 2-10 range");
        }
    }

    public boolean tSpawnOverlapsPlant(final double radius) {
        final double radiusSquared = radius * radius;
        return this.place.tSpawns().stream().anyMatch(spawn ->
                this.place.c4Plants().stream()
                        .anyMatch(plant -> spawn.horizontalDistanceSquared(plant) <= radiusSquared));
    }

    public static ArenaConfig newArena(final String name) {
        return new ArenaConfig(name,
                new MapSettings(name, "multiworldplatform:" + name, false),
                new RuleSettings(2, 10, 8, false, false, 10_000, 4,
                        false, false, false, 6_000),
                new PlaceSettings(null, List.of(), List.of(), List.of()));
    }

    public record MapSettings(String displayName, String dimension, boolean enabled) {
        public MapSettings {
            if (displayName == null || displayName.isBlank()) {
                throw new IllegalArgumentException("map.display-name is required");
            }
            if (dimension == null || !dimension.contains(":")) {
                throw new IllegalArgumentException(
                        "map.dimension must use the namespace:path format");
            }
        }
    }

    public record RuleSettings(int minPlayer, int maxPlayer, int winRounds,
            boolean halftimeSwitch, boolean overtimeEnable, int overtimeStartMoney,
            int overtimeWinRounds, boolean naturalRegeneration, boolean naturalHunger,
            boolean doDaylightCycle, int mcTime) {

        public RuleSettings {
            if (minPlayer < 2 || maxPlayer > 10 || maxPlayer < minPlayer
                    || winRounds <= 0 || overtimeStartMoney < 0
                    || overtimeWinRounds <= 0 || mcTime < 0) {
                throw new IllegalArgumentException("Arena rule values are invalid");
            }
        }
    }

    public record PlaceSettings(LocationPoint lobby, List<LocationPoint> ctSpawns,
            List<LocationPoint> tSpawns, List<LocationPoint> c4Plants) {

        public PlaceSettings {
            ctSpawns = List.copyOf(ctSpawns);
            tSpawns = List.copyOf(tSpawns);
            c4Plants = List.copyOf(c4Plants);
        }
    }
}
