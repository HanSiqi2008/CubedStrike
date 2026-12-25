// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import java.util.List;
import java.util.Objects;

/**
 * Configuration for the binary TLV match analyzer recorder.
 */
public record AnalyzerSettings(
        boolean enable,
        String directory,
        boolean stream,
        List<String> postHooks
) {
    public static final String DEFAULT_DIRECTORY = "css/analyzer";

    public AnalyzerSettings {
        directory = Objects.requireNonNull(directory, "directory").trim();
        if (directory.isEmpty()) {
            throw new IllegalArgumentException("analyzer.directory must not be blank");
        }
        postHooks = List.copyOf(Objects.requireNonNull(postHooks, "postHooks"));
        for (final String hook : postHooks) {
            if (hook == null || hook.isBlank()) {
                throw new IllegalArgumentException(
                        "analyzer.post_hooks entries must be non-empty strings");
            }
        }
    }

    public static AnalyzerSettings defaults() {
        return new AnalyzerSettings(false, DEFAULT_DIRECTORY, false, List.of());
    }
}
