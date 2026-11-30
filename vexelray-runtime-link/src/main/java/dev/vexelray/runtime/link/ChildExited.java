package dev.vexelray.runtime.link;

import dev.vexelray.runtime.api.IdempotencyKey;
import dev.vexelray.runtime.api.Stability;
import sibarum.atchung.Topic;
import sibarum.intrabuf.annotation.IntrabufMessage;

/**
 * A spawned runtime has ended, on its parent's bus (clean-slate plan §5.1, Q14). Published once per run of a child,
 * after its {@link LinkState} turns {@code lost}, whether it closed in order, failed to start, or was closed by its
 * parent closing.
 *
 * @param id      the run's key: the child's name and its run number
 * @param runtime the child's name, as it was spawned
 * @param status  its exit status: 0 for an orderly close, {@code Headless.START_FAILED} when a {@code started} hook
 *                failed, {@code Headless.CLOSE_FAILED} when a closing hook did, or the status it was stopped with
 * @param parent  whether the parent's own close ended it, which no policy acts on
 */
@IntrabufMessage(name = "vexelray.link.ChildExited")
@Stability(Stability.Level.EXPERIMENTAL)
public record ChildExited(@IdempotencyKey String id, String runtime, int status, boolean parent) {

    public static final Topic<ChildExited> TOPIC = Topic.edge(ChildExited.class);
}
