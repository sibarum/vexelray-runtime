package dev.vexelray.runtime.spi;

import java.util.Set;

/**
 * Types a library vouches for as shareable on their own contract, where a declaration cannot prove it (clean-slate plan
 * §1.4; the knowledge engine's G7). The same two kinds a profile trusts ({@link Profile#trustedValues},
 * {@link Profile#trustedHandles}): values everywhere, handles only in what crosses a lane, a payload or a job's request
 * or reply, never state a holder keeps.
 *
 * <p><b>Why not a profile's.</b> A profile is a kind of executable, and one compilation runs one. A library's parts are
 * read again in every entry that lists them, under that entry's profile, so trust a library needs would have to be in
 * every profile that might list it. A vouch is the library's own, and holds in every compilation it is on the
 * processor path of, whatever the profile. The engine hands an open transaction to a job this way: the daemon that
 * owns it sends it on a {@code @Local} topic, and does not touch it until the job's reply comes back.
 *
 * <p>Found with {@code ServiceLoader} on the processor path, from
 * {@code META-INF/services/dev.vexelray.runtime.spi.Vouch}, as a profile is. Nothing about it reaches the binary.
 * Trust is not proof: a handle vouched for is passed on the word of whoever wrote it, who says how it is kept safe.
 */
public interface Vouch {

    /** Canonical names of types accepted everywhere a shareable value is: a payload, a job's field, a provided value. */
    default Set<String> values() {
        return Set.of();
    }

    /** Canonical names of types accepted only in what crosses a lane: a payload, a job's request or reply. */
    default Set<String> handles() {
        return Set.of();
    }
}
