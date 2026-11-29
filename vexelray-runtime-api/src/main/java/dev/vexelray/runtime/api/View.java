// Copied from vexelray-framework 3aded73:vexelray-framework-api/src/main/java/dev/vexelray/framework/api/View.java
// Departs: window() and the frame-tick wording moved to the GUI profile's view binding (clean-slate plan §2.3, Q3).
package dev.vexelray.runtime.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A view component: presentation, which shows what the logic decided and tells the logic what a person did, by
 * messages ({@code docs/threading.md}, T7.4).
 *
 * <p>Something has to turn "the editor opened a file" into "add a tab holding a text field", or "the query answered"
 * into "write these rows to the socket". A view is where that happens. It is built like a {@link Component}, from its
 * one constructor, and may take what its profile's view binding hands a view (a GUI's {@code Gui} and widgets, a
 * request's channel) and anything shareable.
 *
 * <p><b>When and where it runs is the profile's.</b> Its {@link Subscribe} methods are not mailboxes on a lane of its
 * own: the profile's view binding drains them. In a windowed runtime that is the GUI thread, in each frame's widget
 * tick; on a headless profile it can be per request, on the thread of the daemon that accepted it. The runtime does
 * not say which, so a view written against it says nothing about windows. Which window a GUI view lands in is said by
 * a GUI-profile annotation beside this one ({@code @InWindow("tools")}; plan Q3, ruled 2026-11-28).
 *
 * <p><b>Presentation only.</b> A view decides nothing that belongs to the application's logic, takes no {@link Job},
 * no inbox and no component on another lane, and nothing that is not a view may take it: the processor refuses each.
 *
 * <p>A message published on the view's own thread by what it presents (a widget's) is not a crossing, so T2.4 does not
 * check its type; anything else a view hears, a controller's message say, is checked as any payload is. Which
 * packages count as "what it presents" is the profile's.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
@Stability(Stability.Level.EXPERIMENTAL)
public @interface View {

    /** The lane name a view's {@code @Subscribe} methods are drained on: the profile's view binding. Reserved. */
    String LANE = "<view>";
}
