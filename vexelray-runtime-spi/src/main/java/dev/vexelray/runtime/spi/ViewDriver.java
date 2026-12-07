package dev.vexelray.runtime.spi;

import java.util.Objects;
import java.util.Set;

/**
 * How a profile drives a {@code @View}: the runtime owns the rules that make it presentation, the driver owns when and
 * where it runs (clean-slate plan §2.3).
 *
 * @param floorPhase   the earliest phase a view is built in (the GUI's: {@code tree})
 * @param mayTake      types a view may take besides shareable values (the GUI's: the {@code Gui} and its widgets)
 * @param drainer      the class the generated wiring calls to give a view its mailboxes (the GUI's: {@code Views}), by
 *                     canonical name: its static {@code mailbox(host, mailbox, topic, subscriber, capacity, keys...)},
 *                     taking the profile's host type, the mailbox's {@code class#method} name, the payload's topic, the
 *                     view's method, its capacity and the keys it hears, as {@code Inboxes.mailbox} takes them but a lane
 * @param ownPackages  package prefixes whose messages heard by a view are not crossings (the GUI's: {@code dev.vexelray.gui.})
 * @param drainsOnMain whether views are drained on the main thread, which lets a view take a main-thread value
 */
public record ViewDriver(String floorPhase, Set<String> mayTake, String drainer, Set<String> ownPackages,
                         boolean drainsOnMain) {

    /** A profile with no way to drive a view yet: a {@code @View} under it is a compile error. */
    public static final ViewDriver NONE = new ViewDriver("", Set.of(), "", Set.of(), false);

    public ViewDriver {
        Objects.requireNonNull(floorPhase, "floorPhase");
        mayTake = Set.copyOf(mayTake);
        Objects.requireNonNull(drainer, "drainer");
        ownPackages = Set.copyOf(ownPackages);
    }

    /** Whether this profile can drive a view at all. */
    public boolean drives() {
        return !drainer.isEmpty();
    }
}
