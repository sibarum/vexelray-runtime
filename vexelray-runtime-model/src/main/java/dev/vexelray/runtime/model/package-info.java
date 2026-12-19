/**
 * The wiring model (clean-slate plan §2.10): one runtime's program as plain data, and every decision that is about
 * the program rather than about how it was written.
 *
 * <p><b>Front ends build it.</b> The annotation processor reads Java declarations into a {@link
 * dev.vexelray.runtime.model.Model}; Pontif's compiler builds one from a conductor topology; a test writes one by
 * hand. Each element carries an opaque {@link dev.vexelray.runtime.model.Where}, so a refusal names the Java element or
 * the source line it came from. Nothing here reads a Java body, and nothing here names {@code javax.lang.model}.
 *
 * <p><b>What runs on it</b> ({@link dev.vexelray.runtime.model.Model#check()}): who supplies a type and in which modes,
 * the colour rules, the channel rules, the portability rules of plan §2.5, the binding rules (bindings plan §4.1), the
 * flow rules (flows plan §5), a profile's own {@link dev.vexelray.runtime.model.Rule}s, and the construction
 * {@link dev.vexelray.runtime.model.Plan}: each part's phase, the modes it is built in, and the order. Writing that
 * plan as Java is the generator's, still to come.
 *
 * <p>Types are named by canonical name, never linked: the runtime's own types ({@code Inbox}, {@code Sender}, the
 * refused ones) are strings here, as vexelray-framework's processor names {@code Shell}'s.
 */
package dev.vexelray.runtime.model;
