// Copied in part from vexelray-framework@65fb61e: vexelray-framework-processor/src/main/java/dev/vexelray/framework/processor/Generator.java
// Departs: the writing half only, over a Plan rather than javac Elements (clean-slate plan §2.10); it returns the source
// instead of writing through a Filer, so any front end writes it where it writes things. Written since: the build bill,
// answer hearers, and views, through the profile's drainer. The GUI's other members (the window, the icon, close
// hearers, draws) are its profile's, added through Profile.members (framework migration plan D3, D8).
// Daemons are new. A provider answering null is passed on unreported (Absences is not called yet).
package dev.vexelray.runtime.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Writes a runtime's wiring from its {@link Plan}: one subclass of the profile's wiring base that builds every part in
 * the phase the plan put it in, in the plan's order, under an {@code if} on the run mode where the plan narrowed it.
 *
 * <p>The output is plain Java: constructor calls and method calls in dependency order, a few {@code if}s on the mode,
 * and the runtime's static doors ({@code Inboxes}, {@code Jobs}, {@code Sources}, {@code Daemons}, {@code Bindings}), nothing else. So it
 * costs a native binary what a hand-written wiring costs, and nothing in it reflects. Names are fully qualified
 * throughout, because two parts from two packages can share a simple name.
 *
 * <p>The class is public and carries {@code @Surface}, what its parts send and hear, so a parent compiled elsewhere can
 * spawn it and work out what the link carries (clean-slate plan Q7). Each {@code @Spawn} becomes a link factory
 * ({@code link0()}: {@code Link.child}, where it runs, each topic the link carries with its intrabuf codec), spawned at
 * the start of the first phase, so its start is the first started hook and the parent's own run with the child up; and
 * {@code runtime(name)} and {@code runtimes()} answer for each child, so the binary runs it with {@code --runtime}
 * (Q13), as a child process does.
 *
 * <p><b>What it does not write yet</b>, each refused by name rather than written half: a destination (its open, write
 * and close are not on the model), a view under a profile that drives none, and a source
 * with no reply.
 */
public final class Generator {

    static final String CORE = "dev.vexelray.runtime.core.";
    static final String DAEMONS = CORE + "Daemons";
    static final String INBOXES = CORE + "Inboxes";
    static final String JOBS = CORE + "Jobs";
    static final String SOURCES = CORE + "Sources";
    static final String DESTINATIONS = CORE + "Destinations";
    static final String ABSENCES = CORE + "Absences";
    static final String RUNTIME_INFO = CORE + "RuntimeInfo";
    static final String BUILD_INFO = CORE + "BuildInfo";
    /** An answer to an {@code Ask}, addressed to the part that asked: each hearer is handed only its own. */
    static final String ANSWER = CORE + "Answer";
    /** A {@code @Subscribe}'s capacity when it names none, as the annotation's default. */
    static final int CAPACITY = 64;
    /**
     * A keyed flow's mailboxes: a run per key, and every key may move in one round (a hundred documents typed into in
     * one frame), so their depth is how many keys the application has live, as the runtime's {@code Flow} says.
     */
    static final int KEYED_CAPACITY = 4096;

    /**
     * What the wiring is written as, besides the program: the profile's half (its base, its host, its phase methods)
     * and the entry's (the class's name, the runtime's name).
     *
     * @param wiringClass  the generated class's canonical name
     * @param runtimeName  the runtime's name: its app id, log names and home directory come from it
     * @param wiringBase   the profile's wiring base class, by canonical name
     * @param hostType     the host type its phase methods take
     * @param phaseMethods each phase's method on the base
     * @param viewDrainer  the class a view's mailboxes are given to, by canonical name, or empty when the profile drives
     *                     no view: its {@code mailbox(host, mailbox, topic, subscriber, capacity, keys...)}, with the
     *                     arguments a component's {@code Inboxes.mailbox} takes but its lane (D5); and its
     *                     {@code coordinator(host)}, the view's own queue as an atchung {@code Inbox}, where a flow whose
     *                     every place is a view runs (flows-first P3)
     * @param members      what the profile adds to the class besides the program ({@link Member})
     * @param afters       what the profile adds to a part's construction ({@link After})
     * @param formerNames  what the runtime was called before, from its entry: written into its {@code RuntimeInfo}, so
     *                     its host finds the home directory an older name left
     */
    public record Target(String wiringClass, String runtimeName, String wiringBase, String hostType,
                         Map<String, String> phaseMethods, String viewDrainer, List<Member> members,
                         List<After> afters, List<String> formerNames) {
        public Target {
            Objects.requireNonNull(wiringClass, "wiringClass");
            Objects.requireNonNull(runtimeName, "runtimeName");
            Objects.requireNonNull(wiringBase, "wiringBase");
            Objects.requireNonNull(hostType, "hostType");
            phaseMethods = Map.copyOf(phaseMethods);
            Objects.requireNonNull(viewDrainer, "viewDrainer");
            members = List.copyOf(members);
            afters = List.copyOf(afters);
            formerNames = List.copyOf(formerNames);
        }

        /** A target for a runtime with no former name. */
        public Target(String wiringClass, String runtimeName, String wiringBase, String hostType,
                      Map<String, String> phaseMethods, String viewDrainer, List<Member> members, List<After> afters) {
            this(wiringClass, runtimeName, wiringBase, hostType, phaseMethods, viewDrainer, members, afters, List.of());
        }

        /** A target for a profile that drives no view and adds nothing. */
        public Target(String wiringClass, String runtimeName, String wiringBase, String hostType,
                      Map<String, String> phaseMethods) {
            this(wiringClass, runtimeName, wiringBase, hostType, phaseMethods, "", List.of(), List.of());
        }

        /** This target, with {@code more} members after its own. */
        public Target with(List<Member> more) {
            List<Member> all = new ArrayList<>(members);
            all.addAll(more);
            return new Target(wiringClass, runtimeName, wiringBase, hostType, phaseMethods, viewDrainer, all, afters,
                    formerNames);
        }

        /** This target, with {@code more} statements after parts' construction besides its own. */
        public Target after(List<After> more) {
            List<After> all = new ArrayList<>(afters);
            all.addAll(more);
            return new Target(wiringClass, runtimeName, wiringBase, hostType, phaseMethods, viewDrainer, members, all,
                    formerNames);
        }

        /** This target, for a runtime once called {@code names}. */
        public Target formerNames(List<String> names) {
            return new Target(wiringClass, runtimeName, wiringBase, hostType, phaseMethods, viewDrainer, members, afters,
                    names);
        }

        public String packageName() {
            int dot = wiringClass.lastIndexOf('.');
            return dot < 0 ? "" : wiringClass.substring(0, dot);
        }

        public String simpleName() {
            return wiringClass.substring(wiringClass.lastIndexOf('.') + 1);
        }
    }

    /**
     * A member a profile adds to the wiring (framework migration plan D3): a fact about the program that only the
     * profile has a word for, such as the GUI's {@code icon()} or {@code closeHearers()}. Written into the class as it is
     * given, after the runtime's own members.
     *
     * @param name   the method's name, kept from the parts' fields and accessors so neither hides the other
     * @param source its declaration, annotations and body included, indented by four
     */
    public record Member(String name, String source) {
        public Member {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(source, "source");
        }

        /** {@code @Override public <returns> <name>() { return <expression>; }}: the usual shape. */
        public static Member returning(String returns, String name, String expression) {
            return new Member(name, "    @Override\n    public " + returns + " " + name + "() {\n        return "
                    + expression + ";\n    }\n");
        }
    }

    /**
     * A statement a profile adds to a part's construction (framework migration plan D8): written after the runtime's
     * own, in the phase the part is built in and inside its guard, so it runs once the part exists and only if it does.
     * The GUI's draw registration is one, handing the window a lambda that calls the view's static draw method with
     * the view's state field.
     *
     * @param part      the part's type, by canonical name
     * @param statement the statement, {@link #FIELD} standing for the field the part is held in
     */
    public record After(String part, String statement) {
        /** What a statement writes for the part's field. */
        public static final String FIELD = "{field}";

        public After {
            Objects.requireNonNull(part, "part");
            Objects.requireNonNull(statement, "statement");
        }
    }

    /**
     * The written wiring, or why there is none.
     *
     * @param className its canonical name
     * @param source    the Java source, or {@code null} when anything was refused
     * @param problems  what was refused
     */
    public record Result(String className, String source, List<Problem> problems) {
        public Result {
            problems = List.copyOf(problems);
        }

        public boolean failed() {
            return source == null;
        }
    }

    private final Model model;
    private final Environment env;
    private final Plan plan;
    private final Target target;
    private final List<Problem> problems = new ArrayList<>();
    /** The field each part is held in; none for a recipe run for its effect. */
    private final Map<Part, String> fields = new LinkedHashMap<>();
    /** The field each slot type is held in, shared by the writers of each mode. */
    private final Map<Type, String> slotFields = new LinkedHashMap<>();
    private final Map<String, String> configurations = new LinkedHashMap<>();
    // Taken by the class itself: a field named like a phase method's parameter or local would shadow it, and an accessor
    // named like one of Wiring's methods taking nothing would override it. A phase method only overloads an accessor.
    /** What it writes for the flows. */
    private final FlowWriter flows;
    private final Set<String> names = new HashSet<>(List.of("INFO", "host", "mode", "info", "again", "topics",
            "busGraph", "runtime", "runtimes", "settingKeys", "build", "answerHearers"));

    private Generator(Model model, Plan plan, Target target) {
        this.model = model;
        this.env = model.environment();
        this.plan = plan;
        this.target = target;
        this.flows = new FlowWriter(model, plan, target.viewDrainer());
    }

    /** Write the wiring for a model that checked clean, from the plan its check returned. */
    public static Result write(Model model, Plan plan, Target target) {
        Objects.requireNonNull(plan, "plan: a model with errors, or a library, has no plan to write");
        return new Generator(model, plan, target).write();
    }

    private Result write() {
        for (Plan.Step s : plan.steps()) {
            refuseWhatIsNotWrittenYet(s.part());
        }
        for (String phase : env.phases()) {
            if (linksHere() && !target.phaseMethods().containsKey(env.phases().get(0))) {
                error(Where.named(target.wiringClass()), "the profile names no method for the phase '"
                        + env.phases().get(0) + "', where a spawn or an end is written");
            }
            if ((!plan.phase(phase).isEmpty() || flows.writesIn(phase)) && !target.phaseMethods().containsKey(phase)) {
                error(Where.named(target.wiringClass()), "the profile names no method for the phase '" + phase + "'");
            }
        }
        for (After a : target.afters()) {
            if (plan.steps().stream().noneMatch(s -> s.part().type().name().equals(a.part()))) {
                error(Where.named(target.wiringClass()), "the profile adds a statement after " + a.part()
                        + ", which the wiring does not build");
            }
        }
        flows.refuse(problems::add);
        Set<String> added = new HashSet<>();
        for (Member m : target.members()) {
            // busGraph() is Wiring's and never the generator's: an accessor may not take its name, and a profile that
            // draws its own graph, as the GUI's does, writes it.
            boolean open = m.name().equals("busGraph");
            if (!added.add(m.name()) || !open && !names.add(m.name())) {
                error(Where.named(target.wiringClass()), "the profile adds a member " + m.name() + "(), which the"
                        + " wiring already has");
            }
        }
        if (!problems.isEmpty()) {
            return new Result(target.wiringClass(), null, problems);
        }
        nameFields();
        return new Result(target.wiringClass(), source(), problems);
    }

    private void refuseWhatIsNotWrittenYet(Part p) {
        if (p instanceof Part.Job j && j.job() == Part.Job.Kind.SOURCE && j.reply() == null) {
            error(p.where(), "@Source " + p.name() + " answers with nothing, and the generator writes a source only"
                    + " with the payload it sends");
        }
        if (p instanceof Part.Component c && c.view() && target.viewDrainer().isEmpty()) {
            error(p.where(), "@View " + p.name() + ": the generator writes no view, since no profile here drives one");
        }
        for (Bound b : p.bound()) {
            if (b.kind() == Bound.Kind.DERIVES && b.method().isEmpty()) {
                error(b.where(), p.name() + " derives " + b.state().simple() + " with no method named, and the"
                        + " generator calls a derivation by its static method");
            }
        }
    }

    // --- names ---------------------------------------------------------------------------------------------------

    private void nameFields() {
        // A slot with one writer, a provider, is named for its method, as the accessor a test calls was before the
        // runtime (Recipes.look() is look()); a slot several modes write, or a component's, for its type.
        Map<Type, Integer> writers = new HashMap<>();
        for (Plan.Step s : plan.steps()) {
            if (!(s.part() instanceof Part.Provider pr && pr.effect())) {
                writers.merge(s.part().type(), 1, Integer::sum);
            }
        }
        // Who gets a name first, when two want one, is the old processor's: what a provider's method names, then what a
        // type names, then the configurations (cruncher's examples() is examples, and its Examples examples2). Each
        // map still fills in the plan's order, which is the order the fields are declared in.
        Map<Part, String> named = new HashMap<>();
        for (Plan.Step s : plan.steps()) {
            Part p = s.part();
            if (p instanceof Part.Provider provider && !provider.effect()) {
                if (gathered(p.type())) {
                    named.put(p, unique(provider.method()));
                } else if (writers.get(p.type()) == 1) {
                    named.put(p, slotFields.computeIfAbsent(p.type(), t -> unique(provider.method())));
                }
            }
        }
        for (Plan.Step s : plan.steps()) {
            Part p = s.part();
            if (!(p instanceof Part.Provider provider && provider.effect()) && !named.containsKey(p)) {
                named.put(p, slotFields.computeIfAbsent(p.type(), t -> unique(decapitalize(simple(t.name())))));
            }
        }
        for (Plan.Step s : plan.steps()) {
            if (named.containsKey(s.part())) {
                fields.put(s.part(), named.get(s.part()));
            }
        }
        for (boolean effects : new boolean[] {false, true}) {
            for (Plan.Step s : plan.steps()) {
                if (s.part() instanceof Part.Provider provider && provider.effect() == effects && !provider.isStatic()
                        && !configurations.containsKey(provider.configuration())) {
                    configurations.put(provider.configuration(),
                            unique(decapitalize(simple(provider.configuration()))));
                }
            }
        }
    }

    /** Whether {@code type} is taken as {@code All<T>}: each of its providers is then a field of its own. */
    private boolean gathered(Type type) {
        for (Plan.Step s : plan.steps()) {
            for (Plan.Arg a : s.args()) {
                if (a instanceof Plan.Arg.Every e && e.piece().equals(type)) {
                    return true;
                }
            }
        }
        return false;
    }

    private String unique(String base) {
        String name = base;
        for (int i = 2; !names.add(name); i++) {
            name = base + i;
        }
        return name;
    }

    // --- the class -----------------------------------------------------------------------------------------------

    private String source() {
        StringBuilder src = new StringBuilder();
        if (!target.packageName().isEmpty()) {
            src.append("package ").append(target.packageName()).append(";\n\n");
        }
        src.append("/**\n")
                .append(" * What the runtime {@code ").append(target.runtimeName()).append("}")
                .append(" builds, and in which phase: generated from its wiring model by\n")
                .append(" * {@code vexelray-runtime-model}. Not to be edited: change what it was generated from.\n")
                .append(" */\n")
                .append("@javax.annotation.processing.Generated(\"dev.vexelray.runtime.model.Generator\")\n")
                .append(surface())
                .append("public final class ").append(target.simpleName()).append(" extends ").append(target.wiringBase())
                .append(" {\n\n");

        Set<String> keys = new LinkedHashSet<>();
        for (Plan.Step s : plan.steps()) {
            for (Plan.Arg a : s.args()) {
                if (a instanceof Plan.Arg.FromSetting setting) {
                    keys.add(setting.setting().key());
                }
            }
        }
        src.append("    private static final ").append(RUNTIME_INFO).append(" INFO = new ").append(RUNTIME_INFO)
                .append("(").append(literal(target.runtimeName())).append(", ");
        String sep = "";
        // Its former names, so the host adopts the home directory an older name left (Headless, VexelApplication).
        if (!target.formerNames().isEmpty()) {
            src.append("java.util.List.of(");
            for (String f : target.formerNames()) {
                src.append(sep).append(literal(f));
                sep = ", ";
            }
            src.append("), ");
            sep = "";
        }
        src.append("java.util.Set.of(");
        for (String k : keys) {
            src.append(sep).append(literal(k));
            sep = ", ";
        }
        src.append("));\n\n");
        flows.fields(src);

        for (Map.Entry<String, String> c : configurations.entrySet()) {
            src.append("    private final ").append(c.getKey()).append(' ').append(c.getValue()).append(" = new ")
                    .append(c.getKey()).append("();\n");
        }
        Set<String> declared = new HashSet<>();
        for (Map.Entry<Part, String> f : fields.entrySet()) {
            if (declared.add(f.getValue())) {
                src.append("    private ").append(f.getKey().type()).append(' ').append(f.getValue()).append(";\n");
            }
        }

        src.append("\n    @Override\n    public ").append(RUNTIME_INFO).append(" info() {\n        return INFO;\n    }\n");
        build(model.build(), src);

        src.append("\n    @Override\n    public java.util.List<sibarum.atchung.Topic<?>> topics() {\n")
                .append("        return java.util.List.of(");
        sep = "";
        // By name: the order a front end met the channels in is not the program's, and the wiring is the same for any.
        for (Channel c : model.channels().stream().sorted(java.util.Comparator.comparing(Channel::expression))
                .toList()) {
            src.append(sep).append("\n                ").append(c.expression());
            sep = ",";
        }
        src.append(");\n    }\n");

        src.append("\n    @Override\n    public ").append(target.wiringBase()).append(" again() {\n        return new ")
                .append(target.simpleName()).append("();\n    }\n");
        answerHearers(src);
        for (Member m : target.members()) {
            src.append('\n').append(m.source());
        }
        if (!model.spawns().isEmpty()) {
            links(src);
        }
        if (!model.ends().isEmpty()) {
            endKeys(src);
        }

        // What was built, readable by whoever holds the wiring: typed and checked by javac, so nothing looks anything up.
        declared.clear();
        for (Map.Entry<Part, String> f : fields.entrySet()) {
            if (declared.add(f.getValue())) {
                src.append("\n    /** The {@code ").append(f.getValue()).append("} this wiring built; null before its")
                        .append(" phase, or in a mode that does not build it. */\n")
                        .append("    ").append(f.getKey().type()).append(' ').append(f.getValue()).append("() {\n")
                        .append("        return ").append(f.getValue()).append(";\n    }\n");
            }
        }

        for (String phase : env.phases()) {
            List<Plan.Step> here = plan.phase(phase);
            boolean spawnsHere = phase.equals(env.phases().get(0)) && linksHere();
            if (here.isEmpty() && !spawnsHere && !flows.writesIn(phase)) {
                continue;
            }
            src.append("\n    @Override\n    public void ").append(target.phaseMethods().get(phase)).append('(')
                    .append(target.hostType()).append(" host) {\n");
            if (here.stream().anyMatch(s -> !s.modes().containsAll(env.modes()))) {
                src.append("        String mode = host.launch().mode();\n");
            }
            // First: a child's start is a started hook, so the parent's own started hooks run with the link up.
            if (spawnsHere) {
                spawns(src);
                ends(src);
            }
            for (Plan.Step s : here) {
                statement(s, src);
            }
            flows.coordinators(phase, src);
            src.append("    }\n");
        }
        return src.append("}\n").toString();
    }

    /**
     * {@code answerHearers()}: each part that hears {@code Answer}, by name, sorted. An {@code Ask} names its asker, and
     * its answer reaches only the part of that name; these are the names something hears, so whoever shows the
     * question can say when a choice is offered by a part that will never hear the answer. Written only when there is
     * one, since the base answers none.
     */
    private void answerHearers(StringBuilder src) {
        Set<String> hearers = new java.util.TreeSet<>();
        for (Plan.Step s : plan.steps()) {
            Part p = s.part();
            for (Mailbox m : p instanceof Part.Job ? List.<Mailbox>of() : p.mailboxes()) {
                if (m.payload().name().equals(ANSWER)) {
                    hearers.add(p.type().name());
                }
            }
            for (Plan.Arg a : s.args()) {
                if (a instanceof Plan.Arg.OwnInbox inbox
                        && inbox.hears().stream().anyMatch(c -> c.payload().name().equals(ANSWER))) {
                    hearers.add(p.type().name());
                }
            }
        }
        if (hearers.isEmpty()) {
            return;
        }
        src.append("\n    @Override\n    public java.util.List<String> answerHearers() {\n        return java.util.List.of(");
        String sep = "";
        for (String h : hearers) {
            src.append(sep).append(literal(h));
            sep = ", ";
        }
        src.append(");\n    }\n");
    }

    // --- links (clean-slate plan R5, Q7) ---------------------------------------------------------------------------

    static final String LINK = "dev.vexelray.runtime.link.Link";

    /** {@code @Surface(...)}: what this runtime's parts send and hear, for a parent compiled elsewhere. */
    private String surface() {
        Surface own = Surface.of(target.runtimeName(), model);
        StringBuilder out = new StringBuilder("@dev.vexelray.runtime.api.Surface(");
        String sep = "";
        for (Map.Entry<String, List<Type>> e : List.of(Map.entry("sends", own.sends()), Map.entry("hears", own.hears()),
                Map.entry("spawns", model.spawns().stream().map(Model.Spawn::entry).toList()),
                Map.entry("fromParent", own.fromParent()), Map.entry("toParent", own.toParent()))) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            out.append(sep).append("\n        ").append(e.getKey()).append(" = {");
            String comma = "";
            for (Type t : e.getValue()) {
                out.append(comma).append("\n                ").append(t.name()).append(".class");
                comma = ",";
            }
            out.append('}');
            sep = ",";
        }
        return out.append(")\n").toString();
    }

    /**
     * Each {@code @Spawn}, declared in the parent: its factory's link spawned in this host, every instance of a counted
     * one (clean-slate plan Q22), as many as its count setting says.
     */
    private void spawns(StringBuilder src) {
        for (int i = 0; i < model.spawns().size(); i++) {
            src.append("        link").append(i).append(model.spawns().get(i).isCounted() ? "().spawnAll(host);\n"
                    : "().spawn(host);\n");
        }
    }

    /**
     * Each {@code @Spawn}'s link, described once ({@code link0()}, ...): what the parent spawns, and what this binary
     * runs as for {@code --runtime=<name>} in a child process (Q13), with {@code runtime} and {@code runtimes}.
     */
    private void links(StringBuilder src) {
        Surface own = Surface.of(target.runtimeName(), model);
        String entry = target.wiringClass().endsWith("Wiring")
                ? target.wiringClass().substring(0, target.wiringClass().length() - "Wiring".length())
                : target.wiringClass();
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < model.spawns().size(); i++) {
            Model.Spawn s = model.spawns().get(i);
            all.append(i == 0 ? "" : ", ").append("link").append(i).append("()");
            src.append("\n    /** The link to {@code ").append(s.name()).append("}: what it carries each way. */\n")
                    .append("    private static ").append(LINK).append(".Spawn link").append(i).append("() {\n")
                    .append("        return ").append(LINK).append(".child(").append(literal(s.name()))
                    .append(", new ").append(s.wiring()).append("())\n")
                    .append("                .over(").append(LINK).append(".Transport.").append(s.over()).append(")\n");
            if (s.childProcess()) {
                src.append("                .in(").append(LINK).append(".In.CHILD_PROCESS)\n");
            }
            // Named whatever the placement: spawn.<name>.in=child may move an in-JVM child out.
            src.append("                .entry(").append(literal(entry)).append(")\n");
            src.append("                .required(").append(s.required()).append(")\n");
            if (s.restarts() > 0) {
                src.append("                .restartOnFailure(").append(s.restarts()).append(")\n");
            }
            if (s.isCounted()) {
                src.append("                .count(").append(s.count()).append(")\n");
            }
            carried(src, "down", own.carried(s.surface()), s);
            carried(src, "up", s.surface().carried(own), s);
            src.setLength(src.length() - 1);
            src.append(";\n    }\n");
        }
        src.append("\n    @Override\n    public ").append(target.wiringBase()).append(" runtime(String name) {\n")
                .append("        ").append(target.wiringBase()).append(" own = super.runtime(name);\n")
                .append("        return own != null ? own : ").append(LINK).append(".runtime(name, ").append(all)
                .append(");\n    }\n")
                .append("\n    @Override\n    public java.util.List<String> runtimes() {\n")
                .append("        return ").append(LINK).append(".runtimes(super.runtimes(), ").append(all)
                .append(");\n    }\n");
        if (model.ends().isEmpty()) {       // else endKeys() writes them, these among them
            src.append("\n    @Override\n    public java.util.Set<String> settingKeys() {\n")
                    .append("        return ").append(LINK).append(".settingKeys(super.settingKeys(), ").append(all)
                    .append(");\n    }\n");
        }
    }

    private void carried(StringBuilder src, String way, List<Type> topics, Model.Spawn s) {
        carried(src, way, topics, s.codecs());
    }

    private void carried(StringBuilder src, String way, List<Type> topics, Map<Type, String> codecs) {
        for (Type t : topics) {
            Channel c = model.channel(t);
            src.append("                .").append(way).append('(').append(c.expression()).append(", ")
                    .append(codecs.get(t)).append(")\n");
        }
    }

    // --- accept and connect ends (clean-slate plan Q23) ----------------------------------------------------------

    static final String PEERS = "dev.vexelray.runtime.link.Peers";

    /** Whether the first phase writes links: a spawn or an end. */
    private boolean linksHere() {
        return !model.spawns().isEmpty() || !model.ends().isEmpty();
    }

    /** Each {@code @Accept} and {@code @Connect}, declared in this host: it listens or connects in its started. */
    private void ends(StringBuilder src) {
        for (Model.End e : model.ends()) {
            src.append("        ").append(LINK).append(e.accept() ? ".accept(host, " : ".connect(host, ")
                    .append(literal(e.name())).append(")\n");
            if (!e.accept()) {
                if (!e.to().isEmpty()) {
                    src.append("                .to(").append(literal(e.to())).append(")\n");
                }
                src.append("                .required(").append(e.required()).append(")\n");
            }
            if (!e.many()) {        // a many end has no default address for it to be of
                src.append("                .over(").append(LINK).append(".Transport.").append(e.over()).append(")\n");
            }
            src.append("                .outbox(").append(e.outbox()).append(")\n");
            if (!e.open()) {
                src.append("                .openAtStart(false)\n");
            }
            carried(src, "up", e.up(), e.codecs());
            carried(src, "down", e.down(), e.codecs());
            src.append(e.many() ? "                .openMany();\n" : "                .open();\n");
        }
    }

    /** {@code settingKeys()}: the base's, each spawn's, and each end's address. */
    private void endKeys(StringBuilder src) {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < model.spawns().size(); i++) {
            all.append(i == 0 ? "" : ", ").append("link").append(i).append("()");
        }
        src.append("\n    @Override\n    public java.util.Set<String> settingKeys() {\n")
                .append("        java.util.Set<String> keys = new java.util.TreeSet<>(")
                .append(model.spawns().isEmpty() ? "super.settingKeys()"
                        : LINK + ".settingKeys(super.settingKeys(), " + all + ")")
                .append(");\n");
        for (Model.End e : model.ends()) {
            src.append("        keys.add(").append(LINK).append(e.accept() ? ".acceptKey(" : e.many() ? ".connectsKey(" : ".connectKey(")
                    .append(literal(e.name())).append("));\n");
            if (!e.accept()) {
                src.append("        keys.add(").append(LINK).append(".backoffKey(").append(literal(e.name()))
                        .append("));\n");
            }
        }
        src.append("        return java.util.Set.copyOf(keys);\n    }\n");
    }

    // --- one part --------------------------------------------------------------------------------------------------

    private void statement(Plan.Step s, StringBuilder src) {
        Part p = s.part();
        String indent = "        ";
        boolean guard = !s.modes().containsAll(env.modes());
        if (guard) {
            src.append(indent).append("if (");
            String or = "";
            for (String m : env.modes()) {
                if (s.modes().contains(m)) {
                    src.append(or).append(literal(m)).append(".equals(mode)");
                    or = " || ";
                }
            }
            src.append(") {\n");
            indent += "    ";
        }
        String field = fields.get(p);
        String daemon = p instanceof Part.Daemon ? field + "Daemon" : null;
        if (daemon != null) {
            Part.Daemon d = (Part.Daemon) p;
            src.append(indent).append(DAEMONS).append(".Daemon ").append(daemon).append(" = host.daemons().daemon(")
                    .append(literal(d.id())).append(", ").append(d.mainThread()).append(pacing(d.pace()))
                    .append(");\n");
        }
        String bindings = bindings(p, field, daemon, indent, src);
        StringBuilder args = new StringBuilder();
        String sep = "";
        for (Plan.Arg a : s.args()) {
            // A ledger's builder is made, and the flows' steps declared on it, before its owner is built (F6).
            args.append(sep).append(a instanceof Plan.Arg.Ledger l ? flows.ledger(p, l.state(), indent, src)
                    : expression(a, p, daemon));
            sep = ", ";
        }
        if (p instanceof Part.Provider provider) {
            String target = provider.isStatic() ? provider.configuration() : configurations.get(provider.configuration());
            String call = target + "." + provider.method() + "(" + args + ")";
            src.append(indent).append(provider.effect() ? call : field + " = " + call).append(";\n");
        } else {
            src.append(indent).append(field).append(" = new ").append(p.type()).append('(').append(args).append(");\n");
        }
        if (field == null) {
            close(guard, src);
            return;
        }

        List<String> after = new ArrayList<>();
        if (bindings != null) {
            for (Bound b : p.bound()) {
                for (Bound.OnChanged h : b.changed()) {
                    after.add(bindings + ".onChanged(" + handle(field, b.state()) + ", " + (h.before()
                            ? "(before, now) -> " + field + "." + h.method() + "(before, now)"
                            : "now -> " + field + "." + h.method() + "(now)") + ");");
                }
            }
        }
        Environment.HandBack handBack = env.handBack(p.type());
        if (handBack != null) {
            after.add("host." + handBack.method() + "(" + field + ");");
        }
        Value v = model.value(p.type());
        if (handBack == null && v != null && v.closeable()) {
            // A component with its lane, so one still inside a handler at shutdown is not closed under it.
            String lane = p instanceof Part.Component c && !c.view() ? ", " + literal(c.lane()) : "";
            after.add("host.disposer().register(" + field + lane + ");");
        }
        String name = p.type().name();
        for (Mailbox m : p instanceof Part.Job ? List.<Mailbox>of() : p.mailboxes()) {
            String topic = model.channel(m.payload()).expression();
            int capacity = m.capacity() > 0 ? m.capacity() : CAPACITY;
            String mailbox = literal(name + "#" + m.method());
            // The answers to its own questions and no other part's, by the address an Ask's answer carries.
            List<String> heard = m.payload().name().equals(ANSWER) ? List.of(name) : m.keys();
            if (p instanceof Part.Daemon && m.peer()) {
                // Heard from each end that brings it from peers, each message with its peer (clean-slate plan Q23, Q24).
                for (Model.End e : model.peersBringing(m.payload())) {
                    after.add("host.daemons().mailbox(" + daemon + ", " + literal(name + "#" + m.method() + "@"
                            + e.name()) + ", " + PEERS + ".from(" + literal(e.name()) + ", " + topic + "),"
                            + " (message, superseded) -> " + field + "." + m.method() + "(message.message(),"
                            + " message.peer()), " + capacity + ");");
                }
            } else if (p instanceof Part.Daemon) {
                // A key filter is the pump's, so a message with another key never wakes the daemon.
                StringBuilder keys = new StringBuilder();
                if (!heard.isEmpty()) {
                    keys.append(", null, java.util.Set.of(");
                    String between = "";
                    for (String k : heard) {
                        keys.append(between).append(literal(k));
                        between = ", ";
                    }
                    keys.append(')');
                }
                after.add("host.daemons().mailbox(" + daemon + ", " + mailbox + ", " + topic + ", (message, superseded)"
                        + " -> " + field + "." + m.method() + (m.superseded() ? "(message, superseded), " : "(message), ")
                        + capacity + keys + ");");
            } else {
                StringBuilder keys = new StringBuilder();
                for (String k : heard) {
                    keys.append(", ").append(literal(k));
                }
                Part.Component c = (Part.Component) p;
                // A view's mail is its driver's to drain, where and when the profile runs views (D5).
                after.add(c.view()
                        ? target.viewDrainer() + ".mailbox(host, " + mailbox + ", " + topic + ", " + field + "::"
                          + m.method() + ", " + capacity + keys + ");"
                        : INBOXES + ".mailbox(host, " + literal(name) + ", " + literal(c.lane()) + ", " + mailbox + ", "
                          + topic + ", " + field + "::" + m.method() + ", " + capacity + keys + ");");
            }
        }
        if (p instanceof Part.Job j) {
            String request = j.request() == null ? null : model.channel(j.request()).expression();
            String reply = j.reply() == null ? null : model.channel(j.reply()).expression();
            String stop = j.stop() == null ? "null" : model.channel(j.stop()).expression();
            if (j.job() == Part.Job.Kind.DESTINATION) {
                after.add(destination(j, field, request, reply, stop));
            } else if (j.job() == Part.Job.Kind.SOURCE) {
                String run = j.closer() ? field + "::run" : "(request, closer) -> " + field + ".run(request)";
                after.add(SOURCES + ".run(host, " + literal(name) + ", " + literal(threadName(j)) + ", " + request
                        + ", " + run + ", " + reply + ", " + stop + ");");
            } else if (flowTakes(j)) {
                // A flow starts on this job's request and works the job: the flow hands it each one, so the job
                // hearing the topic as well would run it twice (flows plan F5).
            } else {
                String lane = j.lane().equals(Part.Job.SHARED_LANE) ? "" : literal(j.lane()) + ", ";
                after.add(reply == null
                        ? JOBS + ".effect(host, " + literal(name) + ", " + lane + request + ", " + field + "::run);"
                        : JOBS + ".reply(host, " + literal(name) + ", " + lane + request + ", " + field + "::run, " + reply
                          + ");");
            }
        }
        for (Hook h : p.hooks()) {
            String payload = h.takes() == null ? "" : h.takes().name() + ".class, ";
            Environment.Stage stage = env.stage(h.stage());
            if (p instanceof Part.Daemon) {
                after.add("host.daemons().hook(host.lifecycle(), " + daemon + ", " + literal(h.stage()) + ", "
                        + payload + field + "::" + h.method() + ");");
            } else if (p instanceof Part.Component c && stage != null && stage.each()) {
                // A message on the component's inbox, heard on its lane with its mail (plan §2.9.1, A4).
                after.add(INBOXES + ".hook(host, " + literal(name) + ", " + literal(c.lane()) + ", "
                        + literal(h.stage()) + ", " + payload + field + "::" + h.method() + ");");
            } else {
                after.add("host.lifecycle().on(" + literal(h.stage()) + ", " + literal(name) + ", " + payload + field
                        + "::" + h.method() + ");");
            }
        }
        if (p instanceof Part.Daemon d && !d.after().isEmpty()) {
            StringBuilder names = new StringBuilder();
            for (Type t : d.after()) {
                for (Part.Daemon other : model.parts(Part.Daemon.class)) {
                    if (other.type().equals(t)) {
                        names.append(", ").append(literal(other.id()));
                    }
                }
            }
            after.add("host.daemons().after(host.lifecycle(), " + daemon + names + ");");
        }
        after.addAll(flows.answers(p, field, daemon, state -> handle(field, state), this::valueField));
        for (After a : target.afters()) {
            if (a.part().equals(p.type().name())) {
                after.add(a.statement().replace(After.FIELD, field));
            }
        }
        // A recipe may answer null, which means absent: nothing is then subscribed, closed or handed back, and it is
        // reported once, here, naming what is built with the null (Provides). A constructor cannot return null.
        String absent = p instanceof Part.Provider ? absence(p, handBack != null) : null;
        if (!after.isEmpty()) {
            boolean nullable = p instanceof Part.Provider;
            String inner = nullable ? indent + "    " : indent;
            if (nullable) {
                src.append(indent).append("if (").append(field).append(" != null) {\n");
            }
            for (String line : after) {
                src.append(inner).append(line).append('\n');
            }
            if (nullable) {
                src.append(indent).append(absent != null ? "} else {\n" : "}\n");
            }
        } else if (absent != null) {
            src.append(indent).append("if (").append(field).append(" == null) {\n");
        }
        if (absent != null) {
            src.append(indent).append("    ").append(absent).append('\n').append(indent).append("}\n");
        }
        close(guard, src);
    }

    /**
     * The call reporting that recipe {@code p} answered null: its name, its type, and every part built with what it
     * provides. A primitive is never absent.
     */
    private String absence(Part p, boolean handedBack) {
        if (p.type().primitive()) {
            return null;
        }
        StringBuilder call = new StringBuilder(ABSENCES).append(handedBack ? ".handedBack(" : ".provided(")
                .append(literal(p.name())).append(", ").append(literal(p.type().simple()));
        for (Plan.Step s : plan.steps()) {
            for (Plan.Arg a : s.args()) {
                // Not an All or an Optional: All.of drops a null and ofNullable makes it empty, so neither is built
                // with it, and the framework never listed them.
                boolean takes = a instanceof Plan.Arg.Built b && b.writers().contains(p);
                if (takes) {
                    call.append(", ").append(literal(s.part().name()));
                    break;
                }
            }
        }
        return call.append(");").toString();
    }

    /**
     * A destination on its topics (Destinations): a connection per key of its request, or one opened at start, written
     * by its {@code write} methods, read by its {@code run} when it is also a source, and closed by its {@code close}.
     */
    private String destination(Part.Job j, String field, String request, String reply, String stop) {
        Part.Job.Connection c = j.connection();
        String connection = c.type().toString();
        StringBuilder writes = new StringBuilder("java.util.List.of(");
        for (int i = 0; i < c.writes().size(); i++) {
            Mailbox w = c.writes().get(i);
            writes.append(i == 0 ? "" : ", ").append(DESTINATIONS).append(".<").append(connection).append(", ")
                    .append(w.payload()).append(">write(").append(model.channel(w.payload()).expression())
                    .append(", (c, m) -> ").append(field).append(".").append(w.method()).append("(c, m))");
        }
        writes.append(")");
        String name = literal(j.type().name());
        String thread = literal(threadName(j));
        String close = "c -> " + field + ".close(c)";
        if (request == null) {
            return DESTINATIONS + ".<" + connection + ">atStart(host, " + name + ", " + thread + ", () -> " + field
                    + ".open(), " + close + ", " + writes + ");";
        }
        String replyType = j.reply() == null ? "java.lang.Object" : j.reply().toString();
        return DESTINATIONS + ".<" + j.request() + ", " + connection + ", " + replyType + ">keyed(host, " + name + ", "
                + thread + ", " + request + ", q -> " + field + ".open(q), "
                + (c.reads() ? "(q, c) -> " + field + ".run(q, c), " + reply : "null, null") + ", " + stop + ", "
                + close + ", " + writes + ");";
    }

    private static void close(boolean guard, StringBuilder src) {
        if (guard) {
            src.append("        }\n");
        }
    }

    // --- bound state (bindings plan B2) ----------------------------------------------------------------------------

    /**
     * A part's bound state, before its constructor: its {@code Bindings}, then each {@code Owned} and {@code Live},
     * then each derivation once its inputs are made, as locals the constructor and the {@code @Changed} hooks use.
     * The name of the bindings local, or null when the part binds nothing a batch flushes. A view's {@code Timed} is
     * no batch's: it is a cell on the profile's timeline, made from its {@code KronBridge} root (B3).
     */
    private String bindings(Part p, String field, String daemon, String indent, StringBuilder src) {
        if (field == null) {
            return null;
        }
        Environment.Root timeline = env.root(Type.of(Environment.TIMELINE));
        for (Bound b : p.bound()) {
            if (b.kind() == Bound.Kind.TIMED && timeline != null) {
                src.append(indent).append("var ").append(handle(field, b.state())).append(" = ")
                        .append(Environment.TIMED).append(".of(").append(timeline.expression()).append(", ")
                        .append(model.channel(b.state()).expression()).append(", ").append(b.state().name())
                        .append(".INITIAL);\n");
            }
        }
        if (p.bound().stream().allMatch(b -> b.kind() == Bound.Kind.TIMED)) {
            return null;
        }
        String bindings = field + "Bindings";
        String from = p instanceof Part.Component c
                ? "component(host, " + literal(p.type().name()) + ", " + literal(c.lane()) + ")"
                : "daemon(host, " + daemon + ")";
        src.append(indent).append("var ").append(bindings).append(" = ").append(CORE).append("Bindings.")
                .append(from).append(";\n");
        List<Bound> left = new ArrayList<>(p.bound().stream().filter(b -> b.kind() != Bound.Kind.TIMED).toList());
        java.util.Set<Type> made = new java.util.HashSet<>();
        while (!left.isEmpty()) {
            Bound next = null;
            for (Bound b : left) {
                if (b.kind() != Bound.Kind.DERIVES || made.containsAll(b.inputs())) {
                    next = b;
                    break;
                }
            }
            if (next == null) {         // the model refuses a cycle, so this is not reached
                next = left.get(0);
            }
            left.remove(next);
            made.add(next.state());
            String topic = model.channel(next.state()).expression();
            Value known = model.value(next.state());
            String initial = next.state().name() + ".INITIAL"
                    + (known != null && known.identity() ? ", " + CORE + "Bindings.Change.IDENTITY" : "");
            src.append(indent).append("var ").append(handle(field, next.state())).append(" = ").append(bindings);
            switch (next.kind()) {
                case OWNS -> src.append(".owned(").append(topic).append(", ").append(initial).append(");\n");
                case READS -> src.append(".live(").append(topic).append(", ").append(initial).append(");\n");
                case TIMED -> throw new IllegalStateException("a Timed is made above, from the timeline");
                case DERIVES -> {
                    StringBuilder call = new StringBuilder();
                    StringBuilder inputs = new StringBuilder();
                    for (Type in : next.inputs()) {
                        call.append(call.isEmpty() ? "" : ", ").append(handle(field, in)).append(".get()");
                        inputs.append(", ").append(handle(field, in));
                    }
                    src.append(".derive(").append(topic).append(", ").append(initial).append(", () -> ")
                            .append(p.type().name()).append('.').append(next.method()).append('(').append(call)
                            .append(")").append(inputs).append(");\n");
                }
            }
        }
        return bindings;
    }

    /** The local holding a part's handle on a bound state: {@code editorDoc}. */
    /**
     * Whether a flow starts on {@code j}'s request and works {@code j}: the request is then the flow's trigger, and the
     * flow is what hands it to the job (flows plan F5, a view's request worked and told back).
     */
    private boolean flowTakes(Part.Job j) {
        if (j.request() == null) {
            return false;
        }
        for (Flow f : model.flows()) {
            if (!f.startsOn(j.request())) {
                continue;
            }
            for (Flow.Link l : f.links()) {
                for (Flow.Step s : l.alternatives()) {
                    if (s.place() == Flow.Place.JOB && j.type().equals(s.on())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static String handle(String field, Type state) {
        return field + state.simple();
    }

    private String expression(Plan.Arg a, Part p, String daemon) {
        return switch (a) {
            case Plan.Arg.Binds b -> handle(fields.get(p), b.state());
            case Plan.Arg.Ledger l -> throw new IllegalStateException("a ledger's builder is made where its owner"
                    + " is built");
            case Plan.Arg.FromHost h -> h.root().expression();
            case Plan.Arg.FromSetting s -> setting(s.setting(), s.type());
            case Plan.Arg.OwnInbox inbox -> {
                StringBuilder call = new StringBuilder(INBOXES).append(".of(host, ").append(literal(p.type().name()))
                        .append(", ").append(literal(inbox.lane()));
                for (Channel c : inbox.hears()) {
                    call.append(", ").append(c.expression());
                }
                yield call.append(')').toString();
            }
            case Plan.Arg.Sends send -> switch (p) {
                case Part.Daemon d -> "host.daemons().sender(" + daemon + ", " + send.channel().expression() + ")";
                case Part.Component c when !c.view() -> INBOXES + ".sender(host, " + literal(c.type().name()) + ", "
                        + literal(c.lane()) + ", " + send.channel().expression() + ")";
                // Outside every tick, each message a cause of its own, paced by its hearer: a source, or a
                // destination that reads as it goes (MainFrame's Shell), as the framework handed both.
                case Part.Job j when j.sends() -> SOURCES + ".sender(host, "
                        + literal(j.type().name()) + ", " + send.channel().expression() + ")";
                default -> "host.senders().to(" + send.channel().expression() + ")";
            };
            case Plan.Arg.PeerSends send -> {
                StringBuilder call = new StringBuilder("new dev.vexelray.runtime.link.PeerSender<>(java.util.List.of(");
                String sep = "";
                for (String end : send.ends()) {
                    call.append(sep).append("host.daemons().sender(").append(daemon).append(", ").append(PEERS)
                            .append(".to(").append(literal(end)).append(", ").append(send.channel().expression())
                            .append("))");
                    sep = ", ";
                }
                yield call.append("))").toString();
            }
            case Plan.Arg.Built b -> slotFields.get(b.type());
            case Plan.Arg.Every e -> {
                StringBuilder call = new StringBuilder(Environment.ALL).append(".<").append(e.piece()).append(">of(");
                String sep = "";
                for (Part piece : e.providers()) {
                    call.append(sep).append(fields.get(piece));
                    sep = ", ";
                }
                yield call.append(')').toString();
            }
            case Plan.Arg.Maybe m -> m.writers().isEmpty()
                    ? "java.util.Optional.<" + m.piece() + ">empty()"
                    : "java.util.Optional.<" + m.piece() + ">ofNullable(" + slotFields.get(m.piece()) + ")";
        };
    }

    /** {@code host.setting(...)} with a default literal of the parameter's own type: the overload picks the type. */
    private static String setting(Param.Setting setting, Type type) {
        String k = literal(setting.key());
        return switch (type.name()) {
            case "int" -> "host.setting(" + k + ", " + Integer.parseInt(setting.def()) + ")";
            case "long" -> "host.setting(" + k + ", " + Long.parseLong(setting.def()) + "L)";
            case "float" -> "host.setting(" + k + ", " + Float.parseFloat(setting.def()) + "f)";
            case "boolean" -> "host.setting(" + k + ", " + Boolean.parseBoolean(setting.def()) + ")";
            case "java.util.List" -> "host.settingList(" + k + ")";
            default -> "host.setting(" + k + ", " + literal(setting.def()) + ")";
        };
    }

    /**
     * A source's or a destination's thread name after {@code vexel-source-}: its simple name in lower case, words joined
     * by hyphens ({@code ScanRepos} is {@code scan-repos}), as the framework named it before the runtime: a thread dump
     * and a liveness report show it.
     */
    static String threadName(Part.Job j) {
        String simple = j.type().simple();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < simple.length(); i++) {
            char c = simple.charAt(i);
            if (Character.isUpperCase(c) && i > 0 && !Character.isUpperCase(simple.charAt(i - 1))) {
                out.append('-');
            }
            out.append(Character.toLowerCase(c));
        }
        return out.toString();
    }

    static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    static String decapitalize(String s) {
        return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    /**
     * The third argument of a daemon's declaration when its {@code @Daemon} changes the shared pacing: the shared one,
     * with each change; nothing when it changes none, so the two-argument call stands.
     */
    static String pacing(Part.Daemon.Pace pace) {
        if (pace.equals(Part.Daemon.Pace.SHARED)) {
            return "";
        }
        StringBuilder out = new StringBuilder(", host.daemons().pacing()");
        if (!pace.frame().isEmpty()) {
            out.append(".frame(").append(literal(pace.frame())).append(')');
        }
        if (pace.batch() != Part.Daemon.Pace.SHARED_BATCH) {
            out.append(".batch(").append(pace.batch()).append(')');
        }
        if (!pace.stall().isEmpty()) {
            out.append(".stall(").append(literal(pace.stall())).append(')');
        }
        if (!pace.busy().isEmpty()) {
            out.append(".busy(").append(literal(pace.busy())).append(')');
        }
        return out.toString();
    }

    /**
     * {@code build()}, what the runtime was built from, as a constant (clean-slate plan Q6), when the front end read it:
     * nothing is read at run time, so a native image needs no resource for it. Without it the base's
     * {@code BuildInfo.UNKNOWN} stands, as the framework's generator leaves its shell's.
     */
    private static void build(Build build, StringBuilder src) {
        if (build == null) {
            return;
        }
        src.append("\n    @Override\n    public ").append(BUILD_INFO).append(" build() {\n")
                .append("        return new ").append(BUILD_INFO).append("(\n                ")
                .append(literal(build.group())).append(", ").append(literal(build.artifact())).append(", ")
                .append(literal(build.version())).append(",\n                ").append(literal(build.source()))
                .append(",\n                java.util.List.of(");
        for (int i = 0; i < build.stack().size(); i++) {
            src.append(i == 0 ? "\n                        " : ",\n                        ")
                    .append(literal(build.stack().get(i)));
        }
        src.append("),\n                ").append(literal(build.name())).append(", ").append(literal(build.built()))
                .append(",\n                ").append(literal(build.notices()))
                .append(",\n                java.util.Map.ofEntries(");
        int n = 0;
        for (Map.Entry<String, String> e : build.issues().entrySet()) {
            src.append(n++ == 0 ? "\n                        " : ",\n                        ")
                    .append("java.util.Map.entry(").append(literal(e.getKey())).append(", ")
                    .append(literal(e.getValue())).append(')');
        }
        src.append("));\n    }\n");
    }

    /** The field holding the part of {@code type}, a provided value's included: what a view step is told on. */
    private String valueField(Type type) {
        for (Map.Entry<Part, String> e : fields.entrySet()) {
            if (e.getKey().type().equals(type)) {
                return e.getValue();
            }
        }
        throw new IllegalStateException("no field holds a " + type + ": the flows check lets a view step run only on"
                + " a view or on a value one takes");
    }

    static String literal(String s) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private void error(Where where, String message) {
        problems.add(new Problem(true, where, message));
    }
}
