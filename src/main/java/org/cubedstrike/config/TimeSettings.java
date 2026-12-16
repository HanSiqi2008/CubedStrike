// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

public record TimeSettings(int lobbyWaitingTime, int prepareTime, int shoppingTime,
        int roundTime, int c4Time, int checkTime, int endWaitingTime) {

    public TimeSettings {
        if (lobbyWaitingTime < 0 || prepareTime < 0 || shoppingTime < 0 || roundTime <= 0
                || c4Time <= 0 || checkTime < 0 || endWaitingTime < 0) {
            throw new IllegalArgumentException("time values are outside valid ranges");
        }
        if (shoppingTime > prepareTime + roundTime) {
            throw new IllegalArgumentException(
                    "time.shopping-time exceeds prepare-time + round-time");
        }
    }
}
