package dev.vexelray.runtime.link;

import dev.vexelray.runtime.spi.Vouch;

import java.util.Set;

/** What {@link LocalJobTest}'s library vouches for, found on the test's processor path as a real library's would be. */
public final class LanesVouch implements Vouch {

    @Override
    public Set<String> handles() {
        return Set.of("app.lanes.Handle");
    }
}
