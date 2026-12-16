// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import org.cubedstrike.config.LocationPoint;

import java.util.UUID;

public final class PlayerMatchState {
    private final UUID playerId;
    private GameTeam team;
    private int money;
    private boolean alive = true;
    private boolean connected = true;
    private UUID lastDamager;
    private LocationPoint deathLocation;
    private boolean awaitingRespawn;

    public PlayerMatchState(final UUID playerId, final int money) {
        this.playerId = playerId;
        this.money = money;
    }

    public UUID playerId() {
        return this.playerId;
    }

    public GameTeam team() {
        return this.team;
    }

    public void team(final GameTeam team) {
        this.team = team;
    }

    public int money() {
        return this.money;
    }

    public void money(final int money) {
        this.money = Math.max(0, money);
    }

    public void addMoney(final int amount, final int cap) {
        this.money = Math.min(cap, Math.max(0, this.money + amount));
    }

    public boolean alive() {
        return this.alive;
    }

    public void alive(final boolean alive) {
        this.alive = alive;
    }

    public boolean connected() {
        return this.connected;
    }

    public void connected(final boolean connected) {
        this.connected = connected;
    }

    public UUID lastDamager() {
        return this.lastDamager;
    }

    public void lastDamager(final UUID lastDamager) {
        this.lastDamager = lastDamager;
    }

    public LocationPoint deathLocation() {
        return this.deathLocation;
    }

    public void deathLocation(final LocationPoint deathLocation) {
        this.deathLocation = deathLocation;
    }

    /**
     * 本次阵亡是否还没有完成“重生 + 落点”处理。阵亡时置位，
     * {@code RespawnPlayerEvent.Post} 的落点处理成功或下一回合统一复活后清除，
     * 用来避免对同一名玩家的重生重复传送。
     */
    public boolean awaitingRespawn() {
        return this.awaitingRespawn;
    }

    public void awaitingRespawn(final boolean awaitingRespawn) {
        this.awaitingRespawn = awaitingRespawn;
    }
}
