package dev.vexelray.runtime.spi;

import dev.vexelray.runtime.model.Entry;
import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.model.Generator;
import dev.vexelray.runtime.model.Model;
import dev.vexelray.runtime.model.Plan;
import dev.vexelray.runtime.model.Rule;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One kind of executable a runtime can be: its lifecycle, what its host hands out, and its own rules (clean-slate plan
 * §2.1, §2.2, §2.8, §2.9).
 *
 * <p><b>On the processor path, never the runtime path.</b> A profile is compile-time code, like the processor, loaded
 * with {@code ServiceLoader} from javac's path; the binary never sees it, so nothing about it reaches native-image.
 * Its run-time half is its host, a {@code dev.vexelray.runtime.core.Host} subclass, which it names by string
 * ({@link #hostType()}), as vexelray-framework's processor names {@code Shell}: so the graphics stack, or anything else
 * a host links, stays off the processor path. A profile and its host are a pair, and the profile's table test holds
 * the strings here against the real classes.
 *
 * <p><b>What a profile can't do</b>: lift a refusal the runtime makes for every profile (the raw bus, {@code Senders},
 * {@code Lanes}, executors, the {@code Disposer}, the portability rules). It can only add refusals ({@link #refused()}).
 *
 * <p>The headless profile is built into {@code vexelray-runtime-processor}; the GUI profile will be
 * {@code vexelray-framework-profile}, today's {@code Framework} table written as one of these.
 */
public interface Profile {

    /** Canonical name of the entry annotation that selects this profile ({@code dev.vexelray.runtime.api.VexelRuntime}). */
    String entry();

    /** The construction phases, in order: a part is built in the latest phase of anything it takes. */
    List<String> phases();

    /** The generated wiring's base class, by canonical name. */
    String wiringBase();

    /** The method of {@link #wiringBase()} that a phase's construction goes in. */
    String phaseMethod(String phase);

    /** The host type the wiring's phase methods take, by canonical name: {@code Host} or a subclass. */
    String hostType();

    /** What the host owns and hands out. Today's {@code Framework.ROOTS}. */
    List<Root> roots();

    /** What a part can hand back to replace the host's own. Today's {@code Framework.HAND_BACKS}. */
    List<HandBack> handBacks();

    /** Types a part may not take in this profile, each with its reason, added to the runtime's own refusals. */
    Map<String, String> refused();

    /** Whether application code may own the main thread (plan §2.3): the GUI's says no, the headless one yes. */
    boolean mainThreadForApplication();

    /** Where {@code @Setting} values come from. */
    SettingSource settings();

    /** How a {@code @View} is driven. */
    ViewDriver views();

    /**
     * Value types accepted as shareable on their own contract wherever a value is judged, as the GUI's {@code Paint}
     * is: a provided value, a job's field, a payload. Local by nature.
     */
    Set<String> trustedValues();

    /**
     * Handles accepted on their own contract only in what crosses a lane, a payload or a job's request or reply, as the
     * GUI's {@code Feed} is: a seam built to be handed over, and never state a holder keeps, so a provided value or a
     * job's field of one is still refused. Local by nature. None by default.
     */
    default Set<String> trustedHandles() {
        return Set.of();
    }

    /**
     * Payload types whose messages each name an address, by canonical name, each to its accessor method (flows plan
     * F3): what a flow's address trigger, {@code Flow.on(Trigger.class, address)}, filters by. The GUI's:
     * {@code dev.vexelray.gui.core.Addressed}, by {@code address()}. None by default.
     */
    default Map<String, String> addressed() {
        return Map.of();
    }

    /** Annotations only this profile understands ({@code @Draw}); met under another profile, each is a compile error. */
    Set<String> annotations();

    /** The checks this profile adds over Java bodies, run by the annotation processor alone; see {@link #rules()}. */
    List<Check> checks();

    /** The run modes this profile knows, for {@code @OnMode} and {@code @Default}'s per-mode question (plan §3.3). */
    List<String> modes();

    /**
     * The lifecycle stages this profile's host fires, besides the runtime's three ({@link Stage#BUILT_IN}), each with
     * the hook annotation that hooks it (plan §2.9). A hook for a stage not here is a compile error at the hook.
     */
    List<Stage> stages();

    /**
     * The rules this profile adds over the wiring model (clean-slate plan §2.10): run for every front end, Java or
     * Pontif, after the runtime's own. {@link #checks()} are the javac front end's, for what only a Java body shows.
     */
    default List<Rule> rules() {
        return List.of();
    }

    /**
     * What this profile adds to the wiring besides the program (framework migration plan D3): a fact about the plan
     * that only it has a word for, such as the GUI's {@code icon()}, {@code startsHidden()} or {@code closeHearers()}.
     * It reads the plan, the entry's own members ({@link Entry#members()}, D4), and anything its {@link #checks()} read
     * in the same compilation. A name the wiring already has is a compile error.
     */
    default List<Generator.Member> members(Plan plan, Entry entry) {
        return List.of();
    }

    /**
     * What this profile adds to a part's construction (framework migration plan D8): a statement written after the
     * runtime's own for that part, such as the GUI's draw registration, which needs the view built. It reads what
     * {@link #members} does, its {@link #checks()}' findings most of all, since a draw is a method the model has no word
     * for. A statement after a part the wiring does not build is a compile error.
     */
    default List<Generator.After> after(Plan plan, Entry entry) {
        return List.of();
    }

    /**
     * {@link #members(Plan, Entry)} with the model the plan was made from, for a member that reads what the plan does not
     * carry: a channel's constant ({@link dev.vexelray.runtime.model.Channel#expression()}), as the GUI's bus graph
     * does. What the processor calls; by default the plan's alone.
     */
    default List<Generator.Member> members(Model model, Plan plan, Entry entry) {
        return members(plan, entry);
    }

    /** {@link #after(Plan, Entry)} with the model the plan was made from; what the processor calls. */
    default List<Generator.After> after(Model model, Plan plan, Entry entry) {
        return after(plan, entry);
    }

    /**
     * What a wiring for this profile is written as: its base, its host and its phase methods, with the entry's class
     * name and runtime name.
     */
    default Generator.Target target(String wiringClass, String runtimeName) {
        Map<String, String> methods = new LinkedHashMap<>();
        for (String phase : phases()) {
            methods.put(phase, phaseMethod(phase));
        }
        return new Generator.Target(wiringClass, runtimeName, wiringBase(), hostType(), methods, views().drainer(),
                List.of(), List.of());
    }

    /** This profile's facts as the model reads them. */
    default Environment environment() {
        List<Environment.Root> roots = new ArrayList<>();
        for (Root r : roots()) {
            roots.add(new Environment.Root(r.type(), r.expression(), r.phase(), r.onMain(), r.local()));
        }
        List<Environment.HandBack> handBacks = new ArrayList<>();
        for (HandBack h : handBacks()) {
            handBacks.add(new Environment.HandBack(h.type(), h.method(), h.lastPhase(), "The host takes it back through "
                    + h.method() + "()"));
        }
        List<Environment.Stage> stages = new ArrayList<>();
        for (Stage s : stages()) {
            stages.add(new Environment.Stage(s.name(), s.payload(), s.each()));
        }
        // A profile that drives views has the view place, told (F3), and the place where a view is read, which answers
        // in the view's tick (flows-first FFQ5); one that hands out a timeline has the timeline place, which answers
        // when a motion settles (F4).
        List<Environment.Place> places = new ArrayList<>();
        if (views().drives()) {
            places.add(new Environment.Place(Environment.VIEW, true));
            places.add(new Environment.Place(Environment.READ, false));
        }
        if (roots.stream().anyMatch(r -> r.type().equals(Environment.TIMELINE))) {
            places.add(new Environment.Place(Environment.TIMELINE_PLACE, false));
        }
        return new Environment(phases(), modes(), roots, handBacks, refused(), mainThreadForApplication(),
                views().drives() ? views().floorPhase() : "", stages, views().ownPackages(),
                views().drives() && views().drainsOnMain(), places, addressed());
    }
}
