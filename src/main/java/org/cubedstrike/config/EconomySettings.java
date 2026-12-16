// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import java.util.List;

public record EconomySettings(int startMoney, int maxMoney, int killReward,
        int winRewardDefault, int winRewardC4, int plantDefuseBonus,
        List<Integer> loseStreakBonuses, boolean tTimeoutSurviveNoMoney) {

    public EconomySettings {
        if (startMoney < 0 || maxMoney < startMoney || killReward < 0
                || winRewardDefault < 0 || winRewardC4 < 0 || plantDefuseBonus < 0) {
            throw new IllegalArgumentException("economy values are outside valid ranges");
        }
        if (loseStreakBonuses == null || loseStreakBonuses.isEmpty()
                || loseStreakBonuses.stream().anyMatch(value -> value < 0)) {
            throw new IllegalArgumentException(
                    "eco.lose-streak-bonuses must be a non-empty non-negative array");
        }
        loseStreakBonuses = List.copyOf(loseStreakBonuses);
    }

    public int loseBonus(final int lossNumber) {
        final int index = Math.max(0, Math.min(lossNumber - 1,
                this.loseStreakBonuses.size() - 1));
        return this.loseStreakBonuses.get(index);
    }
}
