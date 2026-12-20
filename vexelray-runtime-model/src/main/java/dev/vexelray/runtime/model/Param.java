package dev.vexelray.runtime.model;

import java.util.Objects;

/**
 * One value a part takes: a constructor's or a recipe's parameter, or (for a job) a field, which the checks hold to
 * the same rules.
 *
 * @param name    as declared
 * @param type    its type
 * @param setting the {@code @Setting} it is bound to, or {@code null}
 * @param local   declared local to its runtime (plan §2.5, spelled per Q16): a daemon may then take a value that does
 *                not cross a link
 * @param where   its declaration
 */
public record Param(String name, Type type, Setting setting, boolean local, Where where) {

    public Param {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(where, "where");
    }

    public static Param of(String name, Type type) {
        return new Param(name, type, null, false, Where.named(name));
    }

    public Param setting(String key, String def) {
        return new Param(name, type, new Setting(key, def), local, where);
    }

    public Param asLocal() {
        return new Param(name, type, setting, true, where);
    }

    public Param at(Where where) {
        return new Param(name, type, setting, local, where);
    }

    /** The payload a {@code Sender<T>} sends, {@link Type#UNKNOWN} for a raw one, or {@code null} when not a sender. */
    public Type sends() {
        if (!type.name().equals(Environment.SENDER)) {
            return null;
        }
        return type.args().size() == 1 && type.args().get(0).declared() ? type.args().get(0) : Type.UNKNOWN;
    }

    /**
     * What a {@code PeerSender<T>} parameter sends down the runtime's accept ends (clean-slate plan Q23): its
     * payload, {@link Type#UNKNOWN} when it is not a declared type, or {@code null} when this is no peer sender.
     */
    public Type peerSends() {
        if (!type.name().equals(Environment.PEER_SENDER)) {
            return null;
        }
        return type.args().size() == 1 && type.args().get(0).declared() ? type.args().get(0) : Type.UNKNOWN;
    }

    public boolean inbox() {
        return type.name().equals(Environment.INBOX);
    }

    /**
     * The state of the ledger a {@code Ledger.Builder<S>} is of (flows plan F6), {@link Type#UNKNOWN} for a raw one, or
     * {@code null} when it is no ledger's builder.
     */
    public Type ledger() {
        if (!type.name().equals(Environment.LEDGER_BUILDER)) {
            return null;
        }
        return type.args().size() == 1 && type.args().get(0).declared() ? type.args().get(0) : Type.UNKNOWN;
    }

    /**
     * The state an {@code Owned<T>}, a {@code Live<T>} or a {@code Timed<T>} binds, {@link Type#UNKNOWN} for a raw one, or {@code null} when
     * it is neither (bindings plan §2.2, §2.3).
     */
    public Type binds() {
        if (!type.name().equals(Environment.OWNED) && !type.name().equals(Environment.LIVE) && !timed()) {
            return null;
        }
        return type.args().size() == 1 && type.args().get(0).declared() ? type.args().get(0) : Type.UNKNOWN;
    }

    /** Whether it is a {@code Timed<T>}: a view reads the state on a timeline (bindings plan B3). */
    public boolean timed() {
        return type.name().equals(Environment.TIMED);
    }

    /** Whether it is an {@code Owned<T>}: the part writes the state. */
    public boolean owns() {
        return type.name().equals(Environment.OWNED);
    }

    /**
     * A {@code @Setting} binding.
     *
     * @param key the settings key
     * @param def its default, as written
     */
    public record Setting(String key, String def) {
        public Setting {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(def, "def");
        }
    }
}
