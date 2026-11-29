package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A pure function from {@link Bindable} states to a bindable state: its parameters are its dependencies, declared
 * (bindings plan §2.4).
 *
 * <pre>{@code
 * @Derive
 * static Status status(Doc doc, Prefs prefs) {
 *     return new Status(prefs.showPath() ? doc.path() : name(doc.path()));
 * }
 * }</pre>
 *
 * <p><b>Run once a batch, and only when an input changed,</b> at the end of the declaring part's batch, after its
 * handlers, in the order of its inputs, so a derivation over another sees its new value in the same batch. Its result
 * is published on the return type's topic when it differs from what was last published: the derivation is that state's
 * owner. It is computed once from the inputs' initial values when the part is built, so its value is defined from the
 * start.
 *
 * <p><b>A static method</b>, so its inputs are exactly its parameters: no field of the part is in scope. No
 * {@code Sender}, no {@link Owned}, no I/O, no lock, no static state.
 *
 * <p><b>Derivations form no cycle,</b> through any number of parts: a feedback loop goes through a handler or a
 * {@link Changed} hook writing an {@link Owned}, where it is visible and paced by the batch.
 *
 * <p><b>Checked and generated</b> (bindings plan B1, B2): a derivation that is not static, takes nothing or returns
 * nothing, and a cycle of them, are compile errors, and the wiring calls the method directly. An input the part does not
 * otherwise bind is read for it. <b>Purity is checked</b> on its body and the helpers it reaches: an effect, a send, a
 * write to an {@code Owned}, a lock or shared static state is a compile error at the line that does it.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface Derive {
}
