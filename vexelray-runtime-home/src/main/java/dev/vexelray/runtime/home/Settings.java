// Copied from vexelray-gui 4e5555ae:vexelray-gui-core/src/main/java/dev/vexelray/gui/core/app/Settings.java
// Departs: the package; its marks are vexelray-runtime-api's @Stability, the same two levels, where gui-core's were its own.
package dev.vexelray.runtime.home;

import dev.vexelray.runtime.api.Stability;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static dev.vexelray.runtime.api.Stability.Level.EXPERIMENTAL;
import static dev.vexelray.runtime.api.Stability.Level.FROZEN;

/**
 * Per-user application settings, persisted as {@code $HOME/.{appName}/settings.properties} — window placement,
 * open files, user preferences: the small facts an application wants back on its next launch.
 *
 * <p><b>Format and location are deliberately boring.</b> Java properties: zero dependencies, line-diffable,
 * hand-editable, and forgiving of unknown keys — an older build reading a newer file skips what it doesn't know
 * instead of failing. The directory itself is {@link AppHome} — a dot-directory under the user's home, named for
 * the application, holding this file and whatever else the application keeps between launches.
 *
 * <p><b>Explicit save, atomic write.</b> Mutations touch memory; {@link #save()} writes everything, via a
 * temporary file moved into place, so a crash mid-write leaves the previous settings intact rather than a
 * truncated file. Call it at the natural checkpoints — shutdown, or after a change worth surviving a crash.
 * A missing or unreadable file is an empty store, never an exception at startup: settings are a convenience,
 * and an app must not refuse to launch over a corrupt preferences file.
 *
 * <p>Thread-safe: all access is serialized on the instance. Values are typed at the accessor, not the store —
 * a malformed value falls back to the caller's default, same policy as a missing one.
 */
@Stability(FROZEN)
public final class Settings {

    /** Separates list elements inside one property value (paths may contain anything printable; this cannot). */
    private static final String LIST_SEPARATOR = "\u001F";

    private final Path file;
    private final Properties props = new Properties();

    private Settings(Path file) {
        this.file = file;
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
            } catch (IOException e) {
                // A corrupt or unreadable settings file is an empty store, not a launch failure.
            }
        }
    }

    /**
     * Open (or start empty) the settings for {@code appName}: {@code $HOME/.{appName}/settings.properties}.
     * The directory is created on the first {@link #save()}, not here — merely reading settings leaves no mark.
     *
     * <p>Shorthand for {@code AppHome.of(appName).settings()}; go through {@link AppHome} directly for a second
     * store beside this one, for any other file in the directory, or to redirect where the directory lives.
     */
    @Stability(EXPERIMENTAL)
    public static Settings open(String appName) {
        return AppHome.of(appName).settings();
    }

    /** Open (or start empty) a settings file at an explicit path — for tests, or a non-standard location. */
    @Stability(FROZEN)
    public static Settings at(Path file) {
        return new Settings(file);
    }

    /** Where this store persists. */
    @Stability(FROZEN)
    public Path path() {
        return file;
    }

    /**
     * Write every setting to disk atomically: to a sibling temporary file first, then moved into place, so a
     * crash mid-write can lose this save but never the file. Creates the parent directory on first use.
     */
    @Stability(FROZEN)
    public synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                props.store(out, null);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);   // best effort where FS can't atomic
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not save settings to " + file, e);
        }
    }

    // --- typed accessors: the type lives at the call site, and a malformed value is a missing one ---

    @Stability(FROZEN)
    public synchronized String getString(String key, String def) {
        String v = props.getProperty(key);
        return v != null ? v : def;
    }

    @Stability(FROZEN)
    public synchronized Settings putString(String key, String value) {
        if (value == null) {
            props.remove(key);
        } else {
            props.setProperty(key, value);
        }
        return this;
    }

    @Stability(FROZEN)
    public synchronized int getInt(String key, int def) {
        try {
            String v = props.getProperty(key);
            return v != null ? Integer.parseInt(v.trim()) : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Stability(FROZEN)
    public synchronized Settings putInt(String key, int value) {
        props.setProperty(key, Integer.toString(value));
        return this;
    }

    @Stability(FROZEN)   // judged: one of the store's typed accessors, beside getInt and getFloat, which applications call
    public synchronized long getLong(String key, long def) {
        try {
            String v = props.getProperty(key);
            return v != null ? Long.parseLong(v.trim()) : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Stability(FROZEN)   // judged: one of the store's typed accessors, beside putInt and putString, which applications call
    public synchronized Settings putLong(String key, long value) {
        props.setProperty(key, Long.toString(value));
        return this;
    }

    @Stability(FROZEN)
    public synchronized float getFloat(String key, float def) {
        try {
            String v = props.getProperty(key);
            return v != null ? Float.parseFloat(v.trim()) : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Stability(FROZEN)   // judged: the setter of getFloat, which applications call
    public synchronized Settings putFloat(String key, float value) {
        props.setProperty(key, Float.toString(value));
        return this;
    }

    @Stability(FROZEN)   // judged: one of the store's typed accessors, beside getInt and getFloat, which applications call
    public synchronized boolean getBoolean(String key, boolean def) {
        String v = props.getProperty(key);
        return v != null ? Boolean.parseBoolean(v.trim()) : def;
    }

    @Stability(FROZEN)   // judged: one of the store's typed accessors, beside putInt and putString, which applications call
    public synchronized Settings putBoolean(String key, boolean value) {
        props.setProperty(key, Boolean.toString(value));
        return this;
    }

    /** An ordered list of strings (e.g. the open files) — stored as one property, order preserved. */
    @Stability(FROZEN)
    public synchronized List<String> getList(String key) {
        String v = props.getProperty(key);
        if (v == null || v.isEmpty()) {
            return List.of();
        }
        return List.of(v.split(LIST_SEPARATOR, -1));
    }

    /** Store an ordered list under {@code key}. Null or empty removes it. Elements must not contain U+001F. */
    @Stability(FROZEN)
    public synchronized Settings putList(String key, List<String> values) {
        if (values == null || values.isEmpty()) {
            props.remove(key);
            return this;
        }
        List<String> checked = new ArrayList<>(values.size());
        for (String v : values) {
            if (v.contains(LIST_SEPARATOR)) {
                throw new IllegalArgumentException("list elements must not contain U+001F: " + v);
            }
            checked.add(v);
        }
        props.setProperty(key, String.join(LIST_SEPARATOR, checked));
        return this;
    }

    /** Remove {@code key} entirely, so the caller's default applies again. */
    @Stability(FROZEN)
    public synchronized Settings remove(String key) {
        props.remove(key);
        return this;
    }

    /** Whether {@code key} is present. */
    @Stability(FROZEN)
    public synchronized boolean has(String key) {
        return props.containsKey(key);
    }
}
