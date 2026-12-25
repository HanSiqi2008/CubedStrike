// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.io.WritingMode;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.electronwill.nightconfig.toml.TomlParser;
import com.electronwill.nightconfig.toml.TomlWriter;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Strict typed accessors around NightConfig's TOML implementation.
 */
final class TomlConfigSupport {

    private TomlConfigSupport() {
    }

    static CommentedConfig read(final Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return new TomlParser().parse(reader);
        } catch (final RuntimeException error) {
            throw new IOException("Invalid TOML in " + file + ": " + error.getMessage(), error);
        }
    }

    /**
     * Rejects unknown fields so a typo fails loudly instead of being silently
     * ignored（纲要 2.3.1–2.3.3 的严格校验要求）.
     */
    static void requireOnly(final Config config, final String context,
            final Set<String> allowed) {
        for (final Config.Entry entry : config.entrySet()) {
            if (!allowed.contains(entry.getKey())) {
                throw new IllegalArgumentException(
                        context + ": 未知字段 '" + entry.getKey() + "'");
            }
        }
    }

    static void writeAtomically(final CommentedConfig config, final Path file)
            throws IOException {
        Files.createDirectories(file.getParent());
        final Path temporary = Files.createTempFile(file.getParent(),
                file.getFileName().toString(), ".tmp");
        try {
            new TomlWriter().write(config, temporary, WritingMode.REPLACE,
                    StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (final java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static CommentedConfig section(final UnmodifiableConfig root, final String name) {
        final Object value = root.getRaw(List.of(name));
        if (!(value instanceof Config config)) {
            throw new IllegalArgumentException("[" + name + "] section is required");
        }
        return (CommentedConfig) config;
    }

    static CommentedConfig optionalSection(final UnmodifiableConfig root, final String name) {
        final Object value = root.getRaw(List.of(name));
        if (value == null) {
            return null;
        }
        if (!(value instanceof Config config)) {
            throw new IllegalArgumentException("[" + name + "] must be a table");
        }
        return (CommentedConfig) config;
    }

    static CommentedConfig newDocument() {
        return TomlFormat.newConfig();
    }

    static CommentedConfig subsection(final CommentedConfig parent, final String name) {
        final CommentedConfig child = parent.createSubConfig();
        parent.set(name, child);
        return child;
    }

    static String requiredString(final UnmodifiableConfig config, final String key) {
        final Object value = config.getRaw(List.of(key));
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(key + " must be a non-empty string");
        }
        return text;
    }

    static String optionalString(final UnmodifiableConfig config, final String key,
            final String fallback) {
        final Object value = config.getRaw(List.of(key));
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException(key + " must be a string");
        }
        return text;
    }

    static int requiredInt(final UnmodifiableConfig config, final String key) {
        final Object value = config.getRaw(List.of(key));
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
        final double doubleValue = number.doubleValue();
        if (doubleValue != Math.rint(doubleValue)
                || doubleValue < Integer.MIN_VALUE || doubleValue > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
        return number.intValue();
    }

    static double requiredDouble(final UnmodifiableConfig config, final String key) {
        final Object value = config.getRaw(List.of(key));
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        return number.doubleValue();
    }

    static boolean requiredBoolean(final UnmodifiableConfig config, final String key) {
        final Object value = config.getRaw(List.of(key));
        if (!(value instanceof Boolean result)) {
            throw new IllegalArgumentException(key + " must be true or false");
        }
        return result;
    }

    static List<String> stringList(final UnmodifiableConfig config, final String key) {
        final Object value = config.getRaw(List.of(key));
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> values)) {
            throw new IllegalArgumentException(key + " must be a string array");
        }
        final List<String> result = new ArrayList<>(values.size());
        for (final Object element : values) {
            if (!(element instanceof String text)) {
                throw new IllegalArgumentException(key + " must contain only strings");
            }
            result.add(text);
        }
        return result;
    }

    static List<Integer> integerList(final UnmodifiableConfig config, final String key) {
        final Object value = config.getRaw(List.of(key));
        if (!(value instanceof List<?> values)) {
            throw new IllegalArgumentException(key + " must be an integer array");
        }
        final List<Integer> result = new ArrayList<>(values.size());
        for (final Object element : values) {
            if (!(element instanceof Number number)
                    || number.doubleValue() != Math.rint(number.doubleValue())) {
                throw new IllegalArgumentException(key + " must contain only integers");
            }
            result.add(number.intValue());
        }
        return result;
    }

    static List<LocationPoint> locationList(final UnmodifiableConfig config,
            final String key) {
        final Object value = config.getRaw(List.of(key));
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> values)) {
            throw new IllegalArgumentException(key + " must be an array of [x, y, z] arrays");
        }
        final List<LocationPoint> result = new ArrayList<>(values.size());
        for (final Object element : values) {
            result.add(LocationPoint.fromToml(element, key));
        }
        return result;
    }

    static List<?> configList(final UnmodifiableConfig root, final String key) {
        final Object value = root.getRaw(List.of(key));
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException(key + " must be an array of tables");
        }
        return list;
    }

    static void setKeyComment(final CommentedConfig section, final String key,
            final String comment) {
        section.setComment(key, comment);
    }
}
