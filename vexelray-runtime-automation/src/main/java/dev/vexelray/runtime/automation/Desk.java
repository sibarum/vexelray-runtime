package dev.vexelray.runtime.automation;

import java.util.function.Supplier;

/**
 * The desk a process runs at, as the automation socket needs it: somewhere a person can ask for the hand (a tray entry),
 * a way to turn the windows towards whoever holds it, a way to say a message to the person, and what keeps a background
 * run from ending for idleness while a command is being answered (vexelray-gui docs/plans/check-in.md).
 *
 * <p><b>Handed in, because the runtime names no OS binding.</b> On a desktop it is the background run's tray and
 * presence, which the GUI's host hands over ({@link AutomationServer#desk}); a headless runtime has no tray and no
 * windows, and runs with {@link #NONE}: nobody can check in, so the hand is only ever an agent's.
 */
public interface Desk {

    /** A desk with nothing on it: no tray, nothing to face, nobody to tell. */
    Desk NONE = new Desk() {
    };

    /** Whom the windows face: the agent driving them, hidden from the person, or the person. */
    enum Facing {
        AGENT,
        PERSON
    }

    /** Held while a command runs; closing it never throws. */
    interface Held extends AutoCloseable {
        @Override
        void close();
    }

    /** Whether there is a tray to put an entry in: a background run. */
    default boolean active() {
        return false;
    }

    /** Add the tray's entry, its label read each time the menu opens. */
    default void menu(Supplier<String> label, Runnable chosen) {
    }

    /** Run {@code run} when the person clicks a message {@link #announce} raised. */
    default void onAnnouncementClicked(Runnable run) {
    }

    /** Turn the windows towards {@code to}. */
    default void face(Facing to) {
    }

    /** Say {@code text} to the person, titled {@code title}. */
    default void announce(String title, String text) {
    }

    /** Keep the run awake until the returned value is closed. */
    default Held hold() {
        return () -> { };
    }
}
