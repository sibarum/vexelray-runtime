// Copied from vexelray-framework@65fb61e: vexelray-framework-processor/src/main/java/dev/vexelray/framework/processor/Graph.java
// Departs: reads the model, not javac Elements (clean-slate plan §2.10); run modes, roots and refusals are the
// environment's, not RunMode and Framework's; ComputeQueue (T3.1) is GUI and left for its profile; daemons, hooks and
// @OnMode spelling are checked here, which Graph did not have.
package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The checks that need every provider and part in view at once: who supplies a type in each mode, and what colour a
 * value arrives in.
 *
 * <p>A type nothing here provides is not this class's error: only a complete model can tell that from one another
 * module's recipe supplies, so the {@link Planner} says it, when it plans.
 */
final class Resolution {

    private final Model model;
    private final Environment env;
    private final Consumer<Problem> report;
    /** The types some recipe takes as {@code All<T>}: a set, not a part, so exempt from one provider winning. */
    private final List<Type> gathered = new ArrayList<>();

    Resolution(Model model, Consumer<Problem> report) {
        this.model = model;
        this.env = model.environment();
        this.report = report;
        for (Part.Provider p : model.parts(Part.Provider.class)) {
            for (Param parameter : p.params()) {
                Type piece = parameter.type().piece(Environment.ALL);
                if (piece != null && !gathered.contains(piece)) {
                    gathered.add(piece);
                }
            }
        }
    }

    void run() {
        for (Part p : model.parts()) {
            modesSpelled(p);
        }
        conflicts();
        gatheredUse();
        Part lentMain = null;
        for (Part p : model.parts()) {
            switch (p) {
                case Part.Provider provider -> {
                    for (Param parameter : provider.params()) {
                        providerParameter(provider, parameter);
                    }
                }
                case Part.Component component -> component(component);
                case Part.Job job -> job(job);
                case Part.Daemon daemon -> {
                    daemon(daemon);
                    after(daemon);
                    if (daemon.mainThread()) {
                        if (lentMain != null) {
                            error(daemon.where(), "@MainThread " + daemon.name() + ", and " + lentMain.name() + " is"
                                    + " @MainThread too. The host runs one daemon's mailbox on the main thread, so at"
                                    + " most one daemon declares it (clean-slate plan §2.3)");
                        }
                        lentMain = daemon;
                    }
                }
            }
            hooks(p);
            bindsWhereItMay(p);
        }
    }

    /**
     * An {@code Owned<T>} or {@code Live<T>} is a logic component's or a daemon's, whose batch flushes it; a
     * {@code Timed<T>} is a view's, read on the profile's timeline (B3). Each is typed by a declared state, and it
     * matches the part's bound state (bindings plan §2.2, §2.3, §5, B2).
     */
    private void bindsWhereItMay(Part p) {
        boolean view = p instanceof Part.Component c && c.view();
        boolean batched = p instanceof Part.Daemon || p instanceof Part.Component && !view;
        for (Param parameter : p.params()) {
            Type state = parameter.binds();
            if (state == null) {
                continue;
            }
            String raw = parameter.owns() ? "Owned" : parameter.timed() ? "Timed" : "Live";
            String what = raw + "<" + state.simple() + ">";
            if (parameter.timed() && !view) {
                error(parameter.where(), p.name() + " takes " + parameter.name() + ", a " + what + ". A Timed is a"
                        + " @View's: it is read on the timeline that draws the view. A part read on its own thread"
                        + " takes a Live<" + state.simple() + ">");
                continue;
            }
            if (parameter.timed() && env.root(Type.of(Environment.TIMELINE)) == null) {
                error(parameter.where(), p.name() + " takes " + parameter.name() + ", a " + what + ", and this"
                        + " profile has no timeline to read it on: a Timed is built from the KronBridge a host hands"
                        + " out, as the GUI's does (bindings plan §5, BQ10)");
                continue;
            }
            if (!parameter.timed() && !batched) {
                error(parameter.where(), p.name() + " takes " + parameter.name() + ", an " + what + ". Bound state is"
                        + " a @Component's or a @Daemon's, whose batch publishes it"
                        + (view ? "; a view reads one on its timeline, as a Timed<" + state.simple() + ">, where its"
                        + " profile has one (B3)" : ""));
                continue;
            }
            if (state.equals(Type.UNKNOWN)) {
                error(parameter.where(), parameter.name() + " is " + (parameter.owns() ? "an " : "a ") + raw
                        + " with no declared type argument. Bound state is declared by its type: " + raw + "<State>");
                continue;
            }
            Bound.Kind kind = parameter.owns() ? Bound.Kind.OWNS
                    : parameter.timed() ? Bound.Kind.TIMED : Bound.Kind.READS;
            boolean matched = false;
            for (Bound b : p.bound()) {
                matched |= b.state().equals(state) && (b.kind() == kind || kind == Bound.Kind.READS
                        && b.kind() == Bound.Kind.DERIVES);
            }
            if (!matched) {
                error(parameter.where(), p.name() + " takes " + parameter.name() + ", " + (parameter.owns() ? "an "
                        : "a ") + what + ", that its bound state does not list. The front end that read it left it"
                        + " out");
            }
        }
    }

    /** Whether {@code type} is one some recipe takes as {@code All<T>}. */
    boolean isGathered(Type type) {
        return gathered.contains(type);
    }

    // --- modes ---------------------------------------------------------------------------------------------------

    /** Every mode named is one the environment knows: {@code @OnMode(String[])} is checked here, not by javac (§3.3). */
    private void modesSpelled(Part p) {
        for (String mode : p.modes()) {
            if (!env.modes().contains(mode)) {
                error(p.where(), p.name() + " names the mode '" + mode + "', which this runtime does not have. Its"
                        + " modes are " + env.modes());
            }
        }
    }

    /** The modes {@code p} is declared for: every mode when it names none. */
    static Set<String> declared(Part p, Environment env) {
        if (p.modes().isEmpty()) {
            return new LinkedHashSet<>(env.modes());
        }
        Set<String> out = new LinkedHashSet<>(env.modes());
        out.retainAll(p.modes());
        return out;
    }

    // --- who supplies a type -------------------------------------------------------------------------------------

    /**
     * <b>Exactly one provider wins, in every mode, or it is an error naming both.</b> {@code @Default}'s rule (one
     * non-default wins, and failing that one default does) asked once per mode, because {@code @OnMode} makes the
     * question different in each.
     */
    private void conflicts() {
        List<Part.Provider> providers = model.parts(Part.Provider.class);
        Set<String> reported = new HashSet<>();
        for (String mode : env.modes()) {
            for (int i = 0; i < providers.size(); i++) {
                Part.Provider a = providers.get(i);
                // A recipe run for its effect provides nothing, and a type taken as All<T> is a set.
                if (a.effect() || isGathered(a.returns()) || !declared(a, env).contains(mode)
                        || !winsIn(a, mode, providers, env)) {
                    continue;
                }
                for (int j = i + 1; j < providers.size(); j++) {
                    Part.Provider b = providers.get(j);
                    if (!declared(b, env).contains(mode) || !a.returns().equals(b.returns())
                            || !winsIn(b, mode, providers, env)) {
                        continue;
                    }
                    if (reported.add(a.name() + "|" + b.name())) {
                        String both = a.isDefault()
                                ? "Two @Default providers, and nothing of the application's own to back either of"
                                  + " them off"
                                : "Two providers, and neither is a @Default";
                        error(b.where(), both + ": " + a.name() + " and " + b.name() + " both provide "
                                + a.returns().simple() + " in " + mode + ". The runtime has no business picking a"
                                + " winner: remove one, mark one @Default, or guard them to different modes with"
                                + " @OnMode");
                    }
                }
            }
        }
    }

    /** Whether {@code p} is a candidate in {@code mode}: a non-default always is, a default only unopposed. */
    static boolean winsIn(Part.Provider p, String mode, List<Part.Provider> providers, Environment env) {
        if (!p.isDefault() || p.effect()) {
            return true;
        }
        for (Part.Provider other : providers) {
            if (!other.isDefault() && declared(other, env).contains(mode) && other.returns().equals(p.returns())) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code All<T>} and {@code Optional<T>} where they are allowed and nowhere else: in a recipe, over a declared type,
     * and with a type taken as {@code All<T>} taken that way everywhere.
     */
    private void gatheredUse() {
        for (Part part : model.parts()) {
            boolean recipe = part instanceof Part.Provider;
            for (Param parameter : part.params()) {
                Type type = parameter.type();
                boolean all = type.name().equals(Environment.ALL);
                boolean optional = type.name().equals(Environment.OPTIONAL);
                if ((all || optional) && !recipe && parameter.setting() == null) {
                    error(parameter.where(), part.name() + " takes " + parameter.name() + ", "
                            + (all ? "an All" : "an Optional") + ", and only a recipe takes one: a part's pieces are"
                            + " laid out where it is built. Take it in the @Provides method that builds what holds"
                            + " them, and hand that the pieces");
                    continue;
                }
                if ((all || optional) && type.piece(all ? Environment.ALL : Environment.OPTIONAL) == null) {
                    error(parameter.where(), part.name() + " takes " + parameter.name() + ", a " + type.simple()
                            + ", with no declared type to gather: name one, as in "
                            + (all ? "All<SidePiece>" : "Optional<Centre>"));
                    continue;
                }
                Type single = optional ? type.piece(Environment.OPTIONAL) : all ? null : type;
                if (single != null && isGathered(single)) {
                    error(parameter.where(), part.name() + " takes " + parameter.name() + " as "
                            + (optional ? "an Optional of " : "") + "one " + single.simple() + ", and " + single.simple()
                            + " is taken as All<" + single.simple() + "> elsewhere, so it has any number of providers."
                            + " A type is a set or a part, not both: take All<" + single.simple() + "> here too, or"
                            + " give the one part a type of its own");
                }
                if (optional && single != null && env.root(single) != null) {
                    error(parameter.where(), part.name() + " takes " + parameter.name() + ", an Optional of "
                            + single.simple() + ", which the runtime always supplies: take it as it is");
                }
            }
        }
        for (Part.Provider p : model.parts(Part.Provider.class)) {
            if (p.isDefault() && isGathered(p.returns())) {
                error(p.where(), "@Default on " + p.name() + ", which provides " + p.returns().simple() + ", and "
                        + p.returns().simple() + " is taken as All<" + p.returns().simple() + ">: every provider of it"
                        + " is taken, so there is nothing for a default to stand back from. Remove @Default");
            }
        }
    }

    // --- what colour a value arrives in --------------------------------------------------------------------------

    /**
     * A component's constructor parameter: never a main-thread value (T2.2, unless it is a view, which is the main
     * thread's when its binding drains there), never another part (T2.3), and a provided value only when shareable
     * (T2.6).
     */
    private void component(Part.Component c) {
        String name = c.name();
        boolean inbox = c.params().stream().anyMatch(Param::inbox);
        if (c.view() && env.viewFloor().isEmpty()) {
            error(c.where(), "@View " + name + ", and this kind of runtime has no way to drive a view: its profile"
                    + " declares no view driver");
        }
        if (!c.hears().isEmpty() && !inbox) {
            error(c.where(), name + " declares @Hears and takes no Inbox. @Hears lists what a component hears through"
                    + " its inbox on the logic lane; a component on a lane of its own declares its mailboxes with"
                    + " @Subscribe");
        }
        if (inbox && !c.view() && !c.mailboxes().isEmpty()) {
            error(c.mailboxes().get(0).where(), name + " takes its Inbox and also declares a @Subscribe mailbox. A"
                    + " component hears one way: a component that takes its inbox subscribes there itself and lists"
                    + " what it hears in @Hears, which a mailbox the wiring adds would contradict");
        }
        for (Param parameter : c.params()) {
            if (parameter.setting() != null || refused(name, parameter)) {
                continue;
            }
            Part held = model.partOfClass(parameter.type());
            if (held instanceof Part.Component other && other.view() && !c.view()) {
                error(parameter.where(), "T7.4: " + name + " takes the view " + other.name() + ". A view is"
                        + " presentation, and only another view may hold it: send it a message instead");
            }
            if (parameter.inbox()) {
                if (c.view()) {
                    error(parameter.where(), "@View " + name + " takes an Inbox, which is a logic component's. A view"
                            + " hears through its @Subscribe methods, where its binding drains them");
                }
                continue;
            }
            if (parameter.ledger() != null) {
                if (c.view()) {
                    error(parameter.where(), "@View " + name + " takes a ledger's builder, a logic component's: a"
                            + " ledger runs its steps on its owner's lane, and a view is drained where the profile"
                            + " drives views");
                } else if (!inbox) {
                    error(parameter.where(), name + " takes a ledger's builder and no Inbox to build it on. A"
                            + " ledger runs on its owner's inbox: take the Inbox too, and build the ledger on it");
                }
                continue;
            }
            if (parameter.sends() != null || parameter.binds() != null) {
                continue;
            }
            String main = c.view() ? null : whyOnMain(parameter.type());
            if (main != null) {
                error(parameter.where(), "T2.2: " + name + " takes " + parameter.name() + ", a main-thread value ("
                        + main + "), and " + name + " is a @Component, which runs in the logic's ticks. No"
                        + " application part but a view takes one. Publish to it instead of holding it");
            }
            if (held instanceof Part.Component other && !other.view()) {
                error(parameter.where(), "T2.3: " + name + " holds " + other.name() + ". A component never holds"
                        + " another, on one lane or two: two components talk by messages whether or not they share"
                        + " a thread, so moving one to a lane of its own costs capacity and never behaviour. Send it"
                        + " a message");
            }
            // A view drained on the main thread takes what a recipe takes there: a provided value is shared with
            // nothing that runs beside it.
            if (main == null && held == null && !(c.view() && env.viewsOnMain())) {
                provided(name, parameter);
            }
            heldPart(name, parameter, held);
        }
    }

    /**
     * T2.6: a value provided to a component is shareable. A provided value can be injected into any number of parts,
     * so one that is not deeply immutable is state two owners hold. The host's own values are its roots'.
     */
    private void provided(String component, Param parameter) {
        if (env.root(parameter.type()) != null) {
            return;
        }
        for (Part.Provider p : model.parts(Part.Provider.class)) {
            if (p.returns().equals(parameter.type())) {
                Value v = model.value(parameter.type());
                if (v != null && v.unshareable() != null) {
                    error(parameter.where(), "T2.6: " + component + " takes " + parameter.name() + ", which "
                            + p.name() + " provides, and it is not shareable: " + v.unshareable() + ". A provided"
                            + " value can reach any number of parts, so one that can change is state they all hold."
                            + " Provide a record of immutable values, or make the state a component's and reach it"
                            + " by messages");
                }
                return;
            }
        }
    }

    /** T2.5 and T4.5: what no application part takes. Whether {@code parameter} was one. */
    private boolean refused(String who, Param parameter) {
        if (parameter.peerSends() != null) {
            error(parameter.where(), who + " takes " + parameter.name() + ", a PeerSender. Only a @Daemon sends down"
                    + " an accept end (clean-slate plan Q23): its sends are in its own round, one thread, in order");
            return true;
        }
        String why = env.refusal(parameter.type());
        if (why != null) {
            error(parameter.where(), who + " takes " + parameter.name() + ", a " + parameter.type().simple() + ". "
                    + why);
            return true;
        }
        return false;
    }

    /**
     * A recipe's parameter: a main-thread value only into a main-thread value (T2.2), and never a part (T3.7): a value
     * holding a component can be injected anywhere, which would carry it across lanes without a check seeing it.
     */
    private void providerParameter(Part.Provider provider, Param parameter) {
        if (parameter.setting() != null) {
            return;
        }
        String where = provider.name();
        if (refused(where, parameter)) {
            return;
        }
        Type piece = parameter.type().piece(Environment.ALL);
        if (piece == null) {
            piece = parameter.type().piece(Environment.OPTIONAL);
        }
        if (piece != null) {
            String onMain = whyOnMain(piece);
            if (onMain != null && !provider.mainThread()) {
                error(parameter.where(), "T2.2: " + where + " takes " + parameter.name() + ", whose pieces are"
                        + " main-thread values (" + onMain + "). A main-thread value goes only into another");
            }
            Part held = model.partOfClass(piece);
            if (held != null) {
                error(parameter.where(), "T3.7: " + where + " takes " + parameter.name() + ", whose pieces are the "
                        + held.kind() + " " + held.name() + ". The container hands out a channel or a shareable value,"
                        + " never the object");
            }
            return;
        }
        String main = whyOnMain(parameter.type());
        if (main != null && !provider.mainThread()) {
            error(parameter.where(), "T2.2: " + where + " takes " + parameter.name() + ", a main-thread value ("
                    + main + "), and provides a value that is not. A main-thread value goes only into another, so"
                    + " that nothing off the main thread reaches it: mark the recipe @MainThread, or reach the value"
                    + " by a message");
        }
        Part held = model.partOfClass(parameter.type());
        if (held instanceof Part.Component || held instanceof Part.Daemon) {
            error(parameter.where(), "T3.7: " + where + " takes the " + held.kind() + " " + held.name() + ". The"
                    + " container hands out a channel or a shareable value, never the object, and a provided value"
                    + " holding a part would carry it to whoever asks for that value");
        }
        if (parameter.inbox()) {
            error(parameter.where(), where + " takes an Inbox, which is a component's own: what arrives there runs on"
                    + " the component's turn on the logic lane, and a provided value can be injected anywhere. Take it"
                    + " in the @Component's constructor");
        }
        if (!(held instanceof Part.Component) && !(held instanceof Part.Daemon)) {
            heldPart(where, parameter, held);
        }
    }

    /**
     * A job's constructor parameter and field. A job runs on the job lane, a pool, and a source or destination on a
     * thread of its own, so each is a crossing: never a main-thread value (T2.2), never a part (T2.3), and a sender
     * only for a source, whose sending is what makes it one.
     */
    private void job(Part.Job job) {
        String who = job.kind() + " " + job.name();
        String lane = switch (job.job()) {
            case DESTINATION -> "a destination writes on a thread of its own";
            case SOURCE -> "a source runs on a thread of its own";
            case JOB -> "a job runs on the job lane";
        };
        for (Param parameter : job.params()) {
            if (parameter.setting() != null || refused(who, parameter)) {
                continue;
            }
            if (parameter.sends() != null) {
                if (!job.sends()) {
                    error(parameter.where(), who + " takes " + parameter.name() + ", a Sender. A job answers with"
                            + " its reply, which the wiring publishes, and sends nothing else: a request that leads to"
                            + " more is a component's to follow, and reading that keeps sending is a @Source");
                }
                continue;
            }
            String main = whyOnMain(parameter.type());
            if (main != null) {
                error(parameter.where(), "T2.2: " + who + " takes " + parameter.name() + ", a main-thread value ("
                        + main + "), and " + lane + ". Answer with what the main thread needs, and let a subscriber"
                        + " that is the main thread's act on it");
            }
            Part held = model.partOfClass(parameter.type());
            if (held instanceof Part.Component || held instanceof Part.Daemon) {
                error(parameter.where(), "T2.3: " + who + " takes the " + held.kind() + " " + held.name() + ". "
                        + Character.toUpperCase(lane.charAt(0)) + lane.substring(1) + ", which shares a thread with"
                        + " no part: carry what it needs in the request, and answer in the reply");
            } else {
                heldPart(who, parameter, held);
            }
            if (parameter.inbox()) {
                error(parameter.where(), who + " takes an Inbox, which is a component's own. It hears its request"
                        + " and answers with its reply; it has no inbox to hear in");
            }
        }
        for (Param field : job.fields()) {
            jobField(job, who, field);
        }
    }

    /**
     * A job's field: of a type that is shareable or that the container supplies, since two requests may run at once.
     * Whether the container supplies it is the whole program's answer, so a library leaves it to the runtime's own
     * compilation.
     */
    private void jobField(Part.Job job, String who, Param field) {
        Value v = model.value(field.type());
        if (v == null || v.unshareable() == null || env.root(field.type()) != null) {
            return;
        }
        if (job.job() == Part.Job.Kind.SOURCE && field.sends() != null) {
            return;     // what its constructor took, kept: an outside sender holds nothing that changes
        }
        for (Part.Provider p : model.parts(Part.Provider.class)) {
            if (p.returns().equals(field.type())) {
                return;
            }
        }
        if (model.complete()) {
            error(field.where(), who + " has the field " + field.name() + ", a " + field.type().simple() + ", which"
                    + " is neither shareable nor something the container supplies. Two requests may run at once, so a"
                    + " job keeps no state of its own: take the part from the container, or make the value a record"
                    + " of immutable values");
        }
    }

    /**
     * A daemon's constructor parameter (clean-slate plan §2.4, §2.5): no part, no inbox, a main-thread value only for
     * the main-thread daemon, and every value portable or declared local, since the runtime it talks to may be in
     * another process.
     */
    private void daemon(Part.Daemon d) {
        String who = "@Daemon " + d.name();
        if (d.mainThread() && !env.applicationMainThread()) {
            error(d.where(), "@MainThread " + d.name() + ": this kind of runtime keeps the main thread for its host"
                    + " (T7.1), so no daemon of the application's may own it");
        }
        for (Param parameter : d.params()) {
            if (parameter.setting() != null || parameter.sends() != null || parameter.binds() != null
                    || parameter.peerSends() != null || refused(who, parameter)) {
                continue;
            }
            Part held = model.partOfClass(parameter.type());
            if (held != null) {
                error(parameter.where(), who + " takes the " + held.kind() + " " + held.name() + ". A daemon is one"
                        + " thread and a mailbox, and holds no other part: reach it by publishing on its channel");
                continue;
            }
            if (parameter.inbox()) {
                error(parameter.where(), who + " takes an Inbox, which is a logic component's. A daemon hears in its"
                        + " own mailbox, through its @Subscribe methods");
                continue;
            }
            String main = whyOnMain(parameter.type());
            if (main != null && !d.mainThread()) {
                error(parameter.where(), "T2.2: " + who + " takes " + parameter.name() + ", a main-thread value ("
                        + main + "), and runs on a thread of its own. Only the @MainThread daemon takes one");
            }
            portable(who, parameter);
        }
    }

    /**
     * Injection is portable or explicitly local (plan §2.5): a {@code @Setting}, a sender, a root the host hands to
     * any runtime, or an intrabuf value crosses a link; anything else is fine only when the declaration says it is
     * local to this runtime.
     */
    private void portable(String who, Param parameter) {
        if (parameter.local()) {
            return;
        }
        Environment.Root root = env.root(parameter.type());
        if (root != null) {
            if (root.local()) {
                error(parameter.where(), who + " takes " + parameter.name() + ", a " + parameter.type().simple()
                        + ", which is local to its runtime. A daemon's runtime may be another process, so a local"
                        + " value is taken only by saying so: mark the parameter local");
            }
            return;
        }
        Value v = model.value(parameter.type());
        if (v == null || !v.intrabuf()) {
            error(parameter.where(), who + " takes " + parameter.name() + ", a " + parameter.type().simple()
                    + ", which is not portable: it is not an intrabuf record, and the parameter does not say it is"
                    + " local. A daemon is correct over the wire, so what it takes either crosses a link as it is or"
                    + " is declared local to its runtime (clean-slate plan §2.5)");
        }
    }

    /** A job, source or destination named as a parameter: reached by publishing its channel, never held. */
    private void heldPart(String who, Param parameter, Part held) {
        if (held instanceof Part.Job job) {
            String reach = switch (job.job()) {
                case JOB -> "publish the request and subscribe to the reply";
                case SOURCE -> "publish the request and subscribe to what it sends";
                case DESTINATION -> "publish what it writes";
            };
            error(parameter.where(), who + " takes the " + job.kind() + " " + job.name() + ". It is reached by"
                    + " publishing, never by holding it: " + reach);
        } else if (held instanceof Part.Daemon daemon) {
            error(parameter.where(), who + " takes the @Daemon " + daemon.name() + ". A daemon is reached by"
                    + " publishing on a channel it hears, never by holding it");
        }
    }

    /** Why a value of this type is main-thread, or {@code null} when it is not. */
    String whyOnMain(Type type) {
        if (!type.declared()) {
            return null;
        }
        Value v = model.value(type);
        if (v != null && v.mainThread()) {
            return type.simple() + " is @MainThread";
        }
        Environment.Root root = env.root(type);
        if (root != null && root.onMain()) {
            return type.simple() + " is the main thread's, and the host hands it out from " + root.phase();
        }
        for (Part.Provider p : model.parts(Part.Provider.class)) {
            if (p.mainThread() && p.returns().equals(type)) {
                return p.name() + " provides it @MainThread";
            }
        }
        return null;
    }

    // --- lifecycle hooks (plan §2.9) -----------------------------------------------------------------------------

    private void hooks(Part p) {
        if (p.hooks().isEmpty()) {
            return;
        }
        if (p instanceof Part.Job job && job.job() == Part.Job.Kind.JOB) {
            error(p.hooks().get(0).where(), "@Job " + p.name() + " has a lifecycle hook. A job holds no state to"
                    + " open or flush, so it has none; a part that does is a @Source, @Destination or @Daemon");
            return;
        }
        Set<String> own = new HashSet<>();
        for (Hook h : p.hooks()) {
            Environment.Stage stage = env.stage(h.stage());
            if (stage == null) {
                error(h.where(), p.name() + "." + h.method() + "() hooks the stage '" + h.stage() + "', which this"
                        + " kind of runtime never fires. Its stages are " + Environment.BUILT_IN_STAGES
                        + (env.stages().isEmpty() ? "" : " and "
                        + env.stages().stream().map(Environment.Stage::name).toList()));
                continue;
            }
            payload(p, h, stage);
            if (!h.inherited() && !own.add(h.stage())) {
                error(h.where(), p.name() + " has two hooks for '" + h.stage() + "'. There is at most one per stage"
                        + " per class, so their order is not a question");
            }
        }
        for (Hook h : p.hooks()) {
            if (h.inherited() && own.contains(h.stage())) {
                note(h.where(), p.name() + "'s own '" + h.stage() + "' hook overrides the inherited "
                        + h.method() + "(), which runs only if the override calls super");
            }
        }
    }

    /**
     * A hook takes its stage's payload or nothing (plan §2.9.1, A2), and a hook for a stage that fires each time is a
     * daemon's, heard in its mailbox (A4).
     */
    private void payload(Part p, Hook h, Environment.Stage stage) {
        String who = p.name() + "." + h.method() + "()";
        if (h.takes() != null && !stage.carries()) {
            error(h.where(), who + " takes " + h.takes().simple() + ", and the stage '" + stage.name() + "' hands"
                    + " nothing. A hook for it takes no parameter");
        } else if (h.takes() != null && !h.takes().name().equals(stage.payload())) {
            error(h.where(), who + " takes " + h.takes().simple() + ", and the stage '" + stage.name() + "' hands "
                    + stage.payload() + ". A hook takes the stage's payload, or nothing");
        }
        boolean hears = p instanceof Part.Daemon || p instanceof Part.Component c && !c.view();
        if (stage.each() && !hears) {
            error(h.where(), who + " hooks '" + stage.name() + "', which fires each time and so arrives as a message"
                    + " in a mailbox. A @Daemon or a @Component hooks it; a " + p.kind() + " hears a topic instead");
        }
    }

    // --- after (plan §2.9.1, B1-B4) -------------------------------------------------------------------------------

    /**
     * Each class a daemon comes after is a daemon of this runtime, not itself, and on no loop; one it takes already is
     * a note, since construction orders the two already.
     */
    private void after(Part.Daemon d) {
        Map<Type, Part.Daemon> daemons = new java.util.HashMap<>();
        for (Part.Daemon x : model.parts(Part.Daemon.class)) {
            daemons.put(x.type(), x);
        }
        for (Type t : d.after()) {
            if (t.equals(d.type())) {
                error(d.where(), "@Daemon " + d.name() + " comes after itself. after names the other daemons whose"
                        + " hooks run first");
                continue;
            }
            if (!daemons.containsKey(t)) {
                error(d.where(), "@Daemon " + d.name() + " comes after " + t.simple() + ", which is not a @Daemon of"
                        + " this runtime. after orders the hooks of daemons in one runtime; across runtimes, the"
                        + " link's gate is the wait (clusters plan §6)");
                continue;
            }
            for (Param parameter : d.params()) {
                if (parameter.type().equals(t)) {
                    note(d.where(), "@Daemon " + d.name() + " comes after " + t.simple() + ", which it takes, so"
                            + " construction orders the two already");
                }
            }
            List<Type> loop = loop(t, d.type(), daemons, new ArrayList<>());
            if (loop != null) {
                StringBuilder s = new StringBuilder(d.name());
                for (Type x : loop) {
                    s.append(" after ").append(x.simple());
                }
                error(d.where(), "@Daemon " + d.name() + "'s after makes a loop: " + s + ". A loop has no order");
            }
        }
    }

    /** The path from {@code from} back to {@code to} along after, or null. */
    private static List<Type> loop(Type from, Type to, Map<Type, Part.Daemon> daemons, List<Type> path) {
        if (path.contains(from)) {
            return null;
        }
        path.add(from);
        if (from.equals(to)) {
            return path;
        }
        Part.Daemon d = daemons.get(from);
        if (d != null) {
            for (Type next : d.after()) {
                List<Type> found = loop(next, to, daemons, new ArrayList<>(path));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private void error(Where where, String message) {
        report.accept(new Problem(true, where, message));
    }

    private void note(Where where, String message) {
        report.accept(new Problem(false, where, message));
    }
}
