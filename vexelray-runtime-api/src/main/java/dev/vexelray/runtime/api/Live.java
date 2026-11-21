package dev.vexelray.runtime.api;

/**
 * A part's view of a {@link Bindable} state: the latest value of its topic that this part has been delivered (bindings
 * plan §2.3).
 *
 * <p>Taken in a part's constructor, as a {@code Sender} is, and the wiring feeds it: there is no subscription to write.
 * It is a proxy of a topic's latest value, not of an object, so it is the same whether the state's owner is on this
 * lane, another daemon, or another runtime behind a link.
 *
 * <p><b>Stable within a batch.</b> A handler reads the value as it stood when the part's last batch ended. A new value
 * that arrives during a batch is taken at the batch's end, before the part's derivations and {@link Changed} hooks run,
 * so one handler never reads two versions of one state, and the derivations see every input the batch delivered.
 *
 * <p>Only on the part's own thread, as everything the part holds.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public interface Live<T> {

    /** The value as of this part's last batch end; the type's {@code INITIAL} before anything arrived. */
    T get();
}
