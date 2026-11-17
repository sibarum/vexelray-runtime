package dev.vexelray.runtime.spi;

import java.util.Objects;

/**
 * Where a profile's {@code @Setting} values come from: an expression over the host, with the first argument the quoted
 * key and the second the default, typed by the parameter through the host's overloads. The headless host and the GUI's
 * {@code Shell} both answer {@code host.setting(k, def)} with one precedence; what differs is the store beneath it.
 *
 * @param expression the {@link String#format} pattern of the call
 */
public record SettingSource(String expression) {

    /** {@code Host.setting(key, def)}: every host's, the GUI's included. */
    public static final SettingSource HOST = new SettingSource("host.setting(%1$s, %2$s)");

    public SettingSource {
        Objects.requireNonNull(expression, "expression");
    }

    /** The call for {@code quotedKey} with {@code def}. */
    public String call(String quotedKey, String def) {
        return String.format(expression, quotedKey, def);
    }
}
