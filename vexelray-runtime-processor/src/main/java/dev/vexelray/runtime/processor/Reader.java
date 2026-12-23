package dev.vexelray.runtime.processor;

import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.Trees;
import dev.vexelray.runtime.model.Bound;
import dev.vexelray.runtime.model.Build;
import dev.vexelray.runtime.model.Channel;
import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.model.Hook;
import dev.vexelray.runtime.model.Mailbox;
import dev.vexelray.runtime.model.Model;
import dev.vexelray.runtime.model.Param;
import dev.vexelray.runtime.model.Part;
import dev.vexelray.runtime.model.Problem;
import dev.vexelray.runtime.model.Surface;
import dev.vexelray.runtime.model.Type;
import dev.vexelray.runtime.model.Value;
import dev.vexelray.runtime.model.Where;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.RecordComponentElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The annotation processor's front end (clean-slate plan §2.10): Java declarations with the R2 annotations, read
 * through {@code javax.lang.model} into a {@link Model}. Every decision about the program is the model's; this reads,
 * and refuses only what is about how a declaration was written (a part with two constructors, a {@code @Subscribe}
 * with two parameters), each at its element.
 *
 * <p>Each element of the model carries its javac {@link Element} as {@link Where#origin()}, so a refusal the model makes
 * is reported at the Java element it is about.
 */
final class Reader {

    static final String API = "dev.vexelray.runtime.api.";
    static final String CONFIGURATION = API + "Configuration";
    static final String PROVIDES = API + "Provides";
    static final String DEFAULT = API + "Default";
    static final String ON_MODE = API + "OnMode";
    static final String CONDITIONAL = API + "ConditionalOnType";
    static final String COMPONENT = API + "Component";
    static final String VIEW = API + "View";
    static final String HEARS = API + "Hears";
    static final String PUBLISHES = API + "Publishes";
    static final String GIVES = API + "Gives";
    static final String JOB = API + "Job";
    static final String SOURCE = API + "Source";
    static final String DESTINATION = API + "Destination";
    static final String DAEMON = API + "Daemon";
    static final String SUBSCRIBE = API + "Subscribe";
    static final String SETTING = API + "Setting";
    static final String MAIN_THREAD = API + "MainThread";
    static final String HOOK = API + "Hook";
    static final String LOCAL = API + "Local";
    static final String DEADLINE = API + "Deadline";
    static final String IDEMPOTENCY_KEY = API + "IdempotencyKey";
    static final String OWNED = API + "Owned";
    static final String LIVE = API + "Live";
    static final String TIMED = Environment.TIMED;
    static final String CLOSER = API + "Closer";
    static final String SUPERSEDED = API + "Superseded";
    static final String DERIVE = API + "Derive";
    static final String CHANGED = API + "Changed";
    static final String BINDABLE = API + "Bindable";
    static final String TOPIC_KIND = API + "TopicKind";
    static final String TOPIC = "sibarum.atchung.Topic";
    static final String INTRABUF = "sibarum.intrabuf.annotation.IntrabufMessage";
    static final String VEXEL_RUNTIME = API + "VexelRuntime";
    static final String SPAWN = API + "Spawn";
    static final String SPAWNS = API + "Spawn.All";
    static final String SURFACE = API + "Surface";
    static final String LINK = "dev.vexelray.runtime.link.Link";
    static final String ACCEPT = API + "Accept";
    static final String ACCEPTS = API + "Accept.All";
    static final String CONNECT = API + "Connect";
    static final String CONNECTS = API + "Connect.All";
    static final String FLOWS = API + "Flows";
    static final String FLOW = API + "Flow";

    static final java.util.Comparator<TypeElement> BY_NAME =
            java.util.Comparator.comparing(t -> t.getQualifiedName().toString());

    private final Elements elements;
    private final Types types;
    private final Trees trees;
    private final javax.annotation.processing.Filer filer;
    private final Shareable.Trust trust;
    private final List<Problem> problems = new ArrayList<>();
    /** Every type the parts name, for its {@link Value} row and, if it is a payload, its channel. */
    private final Map<Type, TypeMirror> seen = new LinkedHashMap<>();
    private final Set<Type> payloads = new LinkedHashSet<>();

    Reader(ProcessingEnvironment env) {
        this(env, Shareable.Trust.NONE);
    }

    /** A reader whose values are judged with {@code trust}: the selected profile's, or every loaded one's for a library. */
    Reader(ProcessingEnvironment env, Shareable.Trust trust) {
        this.trust = trust;
        this.elements = env.getElementUtils();
        this.types = env.getTypeUtils();
        this.filer = env.getFiler();
        Trees t;
        try {
            t = Trees.instance(env);
        } catch (IllegalArgumentException notJavac) {
            t = null;   // another compiler: a channel's kind is then read as edge, as from a class file
        }
        this.trees = t;
    }

    /** What the reader itself refused: the shape of a declaration. */
    List<Problem> problems() {
        return problems;
    }

    /**
     * Read the program.
     *
     * @param environment    the profile's facts
     * @param entry          the runtime's entry, or {@code null} for a library
     * @param entryAnnotation the profile's entry annotation, which names the starters
     * @param configurations the round's {@code @Configuration} classes
     * @param declared       the round's part classes, any kind
     * @param flows          the round's {@code @Flows} classes
     */
    Model read(Environment environment, TypeElement entry, String entryAnnotation, Set<TypeElement> configurations,
               Set<TypeElement> declared, Set<TypeElement> flows) {
        // Sorted by name: the order a round offers elements in is javac's, and the wiring is the same every build.
        Set<TypeElement> configs = new java.util.TreeSet<>(BY_NAME);
        configs.addAll(configurations);
        if (entry != null) {
            AnnotationMirror runtime = find(entry, entryAnnotation);
            for (TypeElement starter : classes(runtime, "starters")) {
                configs.add(starter);
            }
        }
        Set<TypeElement> parts = new java.util.TreeSet<>(BY_NAME);
        parts.addAll(declared);
        for (TypeElement c : configs) {
            AnnotationMirror conf = find(c, CONFIGURATION);
            for (String member : List.of("components", "jobs", "sources", "destinations", "daemons")) {
                parts.addAll(classes(conf, member));
            }
        }
        Model.Builder model = Model.in(environment);
        if (entry == null) {
            model.library();
        } else if (Boolean.TRUE.equals(value(find(entry, VEXEL_RUNTIME), "spawned"))) {
            model.spawned();       // what it reads and nothing in it owns is its parent's (Q7, the child's half)
        }
        if (entry != null) {
            build(entry, entryAnnotation, model);
        }
        List<Part> read = new ArrayList<>();
        for (TypeElement part : parts) {
            if (!live(part)) {
                continue;
            }
            Part p = part(part);
            if (p != null) {
                model.part(p);
                read.add(p);
            }
        }
        for (TypeElement c : configs) {
            if (!live(c)) {
                continue;
            }
            configurationShape(c);
            for (ExecutableElement m : ElementFilter.methodsIn(c.getEnclosedElements())) {
                if (has(m, PROVIDES) && live(m)) {
                    model.part(provider(c, m));
                }
            }
        }
        // Before the channels: a flow names its trigger and its steps' payloads, whose topics are read with the rest.
        Set<TypeElement> flowClasses = new java.util.TreeSet<>(BY_NAME);
        flowClasses.addAll(flows);
        FlowReader flowReader = new FlowReader(this, elements, types, trees, environment.addressed(),
                entry == null ? null : elements.getPackageOf(entry));
        for (TypeElement f : flowClasses) {
            flowReader.read(f).forEach(model::flow);
        }
        if (entry != null) {
            ends(entry, read, model);       // before the channels: a connect end names payloads of its own
        }
        for (Type payload : payloads) {
            TypeMirror mirror = seen.get(payload);
            TypeElement element = mirror == null ? null : element(mirror);
            if (element != null) {
                channels(element, payload, model);
            }
        }
        for (Map.Entry<Type, TypeMirror> e : seen.entrySet()) {
            TypeElement element = element(e.getValue());
            if (element != null) {
                model.value(value(e.getKey(), element, e.getValue()));
            }
        }
        if (entry != null) {
            spawns(entry, model);
        }
        return model.build();
    }

    // --- parts -----------------------------------------------------------------------------------------------------

    private Part part(TypeElement type) {
        Type t = use(type.asType());     // its own Value too: whether the wiring closes it
        Where where = where(type, simple(type));
        Set<String> modes = strings(find(type, ON_MODE), "value");
        ExecutableElement constructor = constructor(type);
        if (constructor == null) {
            return null;
        }
        List<Param> params = params(constructor);
        if (has(type, DAEMON)) {
            AnnotationMirror daemon = find(type, DAEMON);
            String id = string(daemon, "name");
            Object batch = value(daemon, "batch");
            Part.Daemon.Pace pace = new Part.Daemon.Pace(string(daemon, "frame"),
                    batch == null ? Part.Daemon.Pace.SHARED_BATCH : (Integer) batch, string(daemon, "stall"),
                    string(daemon, "busy"));
            List<Type> after = new ArrayList<>();
            for (TypeElement a : classes(daemon, "after")) {
                after.add(type(a.asType()));
            }
            return new Part.Daemon(t, has(type, MAIN_THREAD), params, mailboxes(type), bound(type, constructor),
                    hooks(type), modes, where, id.isEmpty() ? simple(type).toLowerCase(Locale.ROOT) : id, pace, after);
        }
        if (has(type, VIEW) || !has(type, COMPONENT)) {
            notBound(type);
        }
        if (has(type, DESTINATION)) {
            return destination(type, t, params, modes, where);
        }
        if (has(type, JOB) || has(type, SOURCE)) {
            boolean source = has(type, SOURCE);
            ExecutableElement run = run(type, source);
            if (run == null) {
                return null;
            }
            Type request = payload(run.getParameters().get(0).asType());
            Type reply = run.getReturnType().getKind() == TypeKind.VOID ? null : payload(run.getReturnType());
            boolean closer = run.getParameters().size() == 2;
            Type stop = source ? stop(type, SOURCE) : null;
            List<Param> fields = new ArrayList<>();
            for (VariableElement f : ElementFilter.fieldsIn(type.getEnclosedElements())) {
                if (!f.getModifiers().contains(Modifier.STATIC)) {
                    fields.add(new Param(f.getSimpleName().toString(), use(f.asType()), null, false,
                            where(f, simple(type) + "." + f.getSimpleName())));
                }
            }
            String lane = source ? Part.Job.SHARED_LANE : string(find(type, JOB), "lane");
            return new Part.Job(t, source ? Part.Job.Kind.SOURCE : Part.Job.Kind.JOB, request, reply, params, fields,
                    hooks(type), modes, where, lane.isEmpty() ? Part.Job.SHARED_LANE : lane, stop, closer, null);
        }
        boolean view = has(type, VIEW);
        String lane = view ? Part.Component.DEFAULT_LANE : string(find(type, COMPONENT), "lane");
        List<Type> hears = new ArrayList<>();
        for (TypeElement h : classes(find(type, HEARS), "value")) {
            hears.add(payload(h.asType()));
        }
        // What its ledger's steps send through their Out, which no sender shows: listed on the class or a method.
        Set<Type> publishes = new LinkedHashSet<>();
        for (TypeElement p : classes(find(type, PUBLISHES), "value")) {
            publishes.add(payload(p.asType()));
        }
        for (ExecutableElement m : ElementFilter.methodsIn(type.getEnclosedElements())) {
            for (TypeElement p : classes(find(m, PUBLISHES), "value")) {
                publishes.add(payload(p.asType()));
            }
        }
        return new Part.Component(t, lane.isEmpty() ? Part.Component.DEFAULT_LANE : lane, view, hears, params,
                mailboxes(type), view ? timed(constructor) : bound(type, constructor), hooks(type), modes, where,
                List.copyOf(publishes));
    }

    private Part.Provider provider(TypeElement configuration, ExecutableElement m) {
        Set<String> modes = new LinkedHashSet<>(strings(find(configuration, ON_MODE), "value"));
        Set<String> own = strings(find(m, ON_MODE), "value");
        if (modes.isEmpty()) {
            modes.addAll(own);
        } else if (!own.isEmpty()) {
            modes.retainAll(own);
            if (modes.isEmpty()) {
                error(m, simple(configuration) + "." + m.getSimpleName() + "() is guarded to modes its configuration"
                        + " is not: it exists in none");
            }
        }
        TypeMirror returns = m.getReturnType();
        Type t = returns.getKind() == TypeKind.VOID ? Type.VOID : use(returns);
        TypeElement returned = element(returns);
        boolean main = has(m, MAIN_THREAD) || returned != null && has(returned, MAIN_THREAD);
        return new Part.Provider(configuration.getQualifiedName().toString(), m.getSimpleName().toString(), t,
                params(m), has(m, DEFAULT), main, modes,
                where(m, simple(configuration) + "." + m.getSimpleName() + "()"),
                m.getModifiers().contains(Modifier.STATIC));
    }

    /** A configuration is constructed once by the wiring: a non-private constructor taking nothing. */
    private void configurationShape(TypeElement c) {
        boolean instance = ElementFilter.methodsIn(c.getEnclosedElements()).stream()
                .anyMatch(m -> has(m, PROVIDES) && !m.getModifiers().contains(Modifier.STATIC));
        if (!instance) {
            return;
        }
        for (ExecutableElement k : ElementFilter.constructorsIn(c.getEnclosedElements())) {
            if (k.getParameters().isEmpty() && !k.getModifiers().contains(Modifier.PRIVATE)) {
                return;
            }
        }
        error(c, "@Configuration " + simple(c) + " has no non-private constructor taking nothing, and the wiring"
                + " constructs it once to call its @Provides methods");
    }

    private List<Param> params(ExecutableElement executable) {
        List<Param> out = new ArrayList<>();
        for (VariableElement p : executable.getParameters()) {
            AnnotationMirror setting = find(p, SETTING);
            Param param = new Param(p.getSimpleName().toString(), use(p.asType()), null, has(p, LOCAL),
                    where(p, p.getSimpleName().toString()));
            if (setting != null) {
                param = param.setting(string(setting, "value"), string(setting, "def"));
            }
            if (param.sends() != null && !param.sends().equals(Type.UNKNOWN)) {
                payloads.add(param.sends());
            }
            out.add(param);
        }
        return out;
    }

    // --- bound state (bindings plan B2) ----------------------------------------------------------------------------

    /**
     * A component's or daemon's bound state: each {@code Owned<T>} and {@code Live<T>} its constructor takes, each
     * {@code @Derive} method, and each {@code @Changed} hook, attached to the state it watches. A derivation's input or
     * a hook's state the part does not otherwise bind is read for it, as if it took a {@code Live} of it (§2.4, §2.5).
     */
    private List<Bound> bound(TypeElement type, ExecutableElement constructor) {
        List<Bound> out = new ArrayList<>();
        for (VariableElement p : constructor.getParameters()) {
            TypeMirror ledger = boundArgument(p.asType(), Environment.LEDGER_BUILDER);
            if (ledger != null) {
                ledgerInitial(ledger, p);
            }
            TypeMirror state = boundArgument(p.asType(), OWNED);
            if (state != null && initial(state, p)) {
                Type s = payload(state);
                out.add(new Bound(Bound.Kind.OWNS, s, List.of(), where(p, p.getSimpleName().toString())));
            }
        }
        for (ExecutableElement m : methods(type)) {
            if (!has(m, DERIVE)) {
                continue;
            }
            String who = "@Derive " + simple(type) + "." + m.getSimpleName() + "()";
            if (!m.getModifiers().contains(Modifier.STATIC)) {
                error(m, who + " is not static. A derivation's inputs are exactly its parameters, so the part's fields"
                        + " are kept out of reach: make it static");
                continue;
            }
            if (m.getReturnType().getKind() == TypeKind.VOID || m.getParameters().isEmpty()) {
                error(m, who + " takes nothing or returns nothing. A derivation computes one bound state from others");
                continue;
            }
            if (!initial(m.getReturnType(), m)) {
                continue;
            }
            List<Type> inputs = new ArrayList<>();
            boolean ok = true;
            for (VariableElement in : m.getParameters()) {
                ok &= initial(in.asType(), in);
                inputs.add(payload(in.asType()));
            }
            if (ok) {
                out.add(new Bound(Bound.Kind.DERIVES, payload(m.getReturnType()), inputs,
                        where(m, simple(type) + "." + m.getSimpleName() + "()"), m.getSimpleName().toString(),
                        List.of()));
            }
        }
        for (VariableElement p : constructor.getParameters()) {
            TypeMirror state = boundArgument(p.asType(), LIVE);
            if (state != null && initial(state, p)) {
                read(out, payload(state), where(p, p.getSimpleName().toString()));
            }
        }
        for (Bound b : List.copyOf(out)) {
            for (Type in : b.inputs()) {
                read(out, in, b.where());
            }
        }
        for (ExecutableElement m : methods(type)) {
            if (!has(m, CHANGED)) {
                continue;
            }
            String who = "@Changed " + simple(type) + "." + m.getSimpleName() + "()";
            List<? extends VariableElement> ps = m.getParameters();
            if (m.getReturnType().getKind() != TypeKind.VOID || ps.isEmpty() || ps.size() > 2
                    || ps.size() == 2 && !types.isSameType(ps.get(0).asType(), ps.get(1).asType())) {
                error(m, who + " is not a hook: it takes the new value, or the value before and the new one, of one"
                        + " bound state, and returns nothing");
                continue;
            }
            if (!initial(ps.get(0).asType(), m)) {
                continue;
            }
            Type s = payload(ps.get(0).asType());
            Where w = where(m, simple(type) + "." + m.getSimpleName() + "()");
            read(out, s, w);
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).state().equals(s)) {
                    out.set(i, out.get(i).onChanged(new Bound.OnChanged(m.getSimpleName().toString(), ps.size() == 2,
                            w)));
                    break;
                }
            }
        }
        return out;
    }

    /** {@code state} read by the part, unless it binds it already. */
    private static void read(List<Bound> out, Type state, Where where) {
        for (Bound b : out) {
            if (b.state().equals(state)) {
                return;
            }
        }
        out.add(new Bound(Bound.Kind.READS, state, List.of(), where));
    }

    /** The {@code T} of an {@code Owned<T>} or {@code Live<T>} ({@code holder}), or null for anything else. */
    /**
     * A view's bound state: each {@code Timed<T>} it takes, read on the profile's timeline (bindings plan B3). A view
     * takes no {@code Owned} or {@code Live}, and has no {@code @Derive} or {@code @Changed}: those are a batch's.
     */
    private List<Bound> timed(ExecutableElement constructor) {
        List<Bound> out = new ArrayList<>();
        for (VariableElement p : constructor.getParameters()) {
            TypeMirror state = boundArgument(p.asType(), TIMED);
            if (state != null && initial(state, p)) {
                out.add(new Bound(Bound.Kind.TIMED, payload(state), List.of(), where(p, p.getSimpleName().toString())));
            }
        }
        return out;
    }

    private TypeMirror boundArgument(TypeMirror mirror, String holder) {
        if (mirror instanceof DeclaredType d && isType(d, holder) && d.getTypeArguments().size() == 1) {
            return d.getTypeArguments().get(0);
        }
        return null;
    }

    /**
     * Whether {@code state} has the initial value a bound state needs: a {@code public static final INITIAL} of its own
     * type (bindings plan §2.1), said at {@code at} when it has none.
     */
    private boolean initial(TypeMirror state, Element at) {
        TypeElement e = element(state);
        if (e == null) {
            return false;
        }
        for (VariableElement f : ElementFilter.fieldsIn(e.getEnclosedElements())) {
            if (f.getSimpleName().contentEquals("INITIAL")
                    && f.getModifiers().containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL))
                    && types.isSameType(f.asType(), state)) {
                return true;
            }
        }
        error(at, e.getSimpleName() + " is bound here and has no initial value. A bound state declares"
                + " public static final " + e.getSimpleName() + " INITIAL, so a bound value is never null and never"
                + " pending (bindings plan §2.1)");
        return false;
    }

    /**
     * A ledger's builder that a component takes (flows plan F6) is made by the wiring, from its state's
     * {@code public static final INITIAL}, as a bound state's first value is: said at {@code at} when it has none.
     */
    private void ledgerInitial(TypeMirror state, Element at) {
        TypeElement e = element(state);
        if (e == null) {
            return;
        }
        for (VariableElement f : ElementFilter.fieldsIn(e.getEnclosedElements())) {
            if (f.getSimpleName().contentEquals("INITIAL")
                    && f.getModifiers().containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL))
                    && types.isSameType(f.asType(), state)) {
                return;
            }
        }
        error(at, "the ledger of " + e.getSimpleName() + " is made by the wiring, which starts it at "
                + e.getSimpleName() + ".INITIAL, and it has none: declare public static final " + e.getSimpleName()
                + " INITIAL (flows plan F6)");
    }

    /** {@code @Derive} and {@code @Changed} are a logic component's or a daemon's: anywhere else, said at the method. */
    private void notBound(TypeElement type) {
        for (ExecutableElement m : methods(type)) {
            for (String a : List.of(DERIVE, CHANGED)) {
                if (has(m, a)) {
                    error(m, "@" + a.substring(a.lastIndexOf('.') + 1) + " " + simple(type) + "." + m.getSimpleName()
                            + "(): bound state is a @Component's or a @Daemon's, whose batch runs it"
                            + (has(type, VIEW) ? "; a view's bindings are its driver's, not built yet" : ""));
                }
            }
        }
    }

    /** The one non-private constructor, or {@code null} after saying there is not exactly one. */
    private ExecutableElement constructor(TypeElement type) {
        List<ExecutableElement> found = new ArrayList<>();
        for (ExecutableElement k : ElementFilter.constructorsIn(type.getEnclosedElements())) {
            if (!k.getModifiers().contains(Modifier.PRIVATE)) {
                found.add(k);
            }
        }
        if (found.size() != 1) {
            error(type, simple(type) + " has " + found.size() + " non-private constructors, and the wiring builds a"
                    + " part with its one: nothing is chosen for you");
            return null;
        }
        return found.get(0);
    }

    /**
     * A destination ({@code docs/components.md} section 12): {@code open()} for one connection at start, or
     * {@code open(Q)} for one per key of its request; {@code write(C, M)} for each message it writes; {@code close(C)};
     * and, when it is also a {@code @Source}, {@code run(Q, C)} reading from the connection and answering.
     */
    private Part.Job destination(TypeElement type, Type t, List<Param> params, Set<String> modes, Where where) {
        String who = "@Destination " + simple(type);
        ExecutableElement open = null;
        ExecutableElement close = null;
        ExecutableElement run = null;
        List<ExecutableElement> writes = new ArrayList<>();
        for (ExecutableElement m : methods(type)) {
            if (m.getModifiers().contains(Modifier.STATIC)) {
                continue;
            }
            switch (m.getSimpleName().toString()) {
                case "open" -> open = m;
                case "close" -> close = m;
                case "run" -> run = m;
                case "write" -> writes.add(m);
                default -> { }
            }
        }
        if (open == null || open.getParameters().size() > 1 || open.getReturnType().getKind() != TypeKind.DECLARED) {
            error(type, who + " needs an open() or open(request) returning its connection");
            return null;
        }
        TypeMirror connection = open.getReturnType();
        if (close == null || close.getParameters().size() != 1
                || !types.isSameType(close.getParameters().get(0).asType(), connection)) {
            error(type, who + " needs a close(" + element(connection).getSimpleName() + ") for the connection it opens");
            return null;
        }
        List<Mailbox> written = new ArrayList<>();
        for (ExecutableElement w : writes) {
            if (w.getParameters().size() != 2 || !types.isSameType(w.getParameters().get(0).asType(), connection)) {
                error(w, who + ".write takes the connection and one message: write("
                        + element(connection).getSimpleName() + ", Message)");
                return null;
            }
            written.add(new Mailbox("write", payload(w.getParameters().get(1).asType()), 0, List.of(),
                    where(w, simple(type) + ".write(" + element(w.getParameters().get(1).asType()) + ")")));
        }
        if (written.isEmpty()) {
            error(type, who + " writes nothing: it has no write(" + element(connection).getSimpleName()
                    + ", Message) method");
            return null;
        }
        Type request = open.getParameters().isEmpty() ? null : payload(open.getParameters().get(0).asType());
        boolean reads = has(type, SOURCE);
        Type reply = null;
        if (reads) {
            if (request == null || run == null || run.getParameters().size() != 2
                    || run.getReturnType().getKind() == TypeKind.VOID) {
                error(type, "@Source @Destination " + simple(type) + " reads its connection with run(request,"
                        + " connection) returning what it read, and opens one per request with open(request)");
                return null;
            }
            reply = payload(run.getReturnType());
        }
        Type stop = stop(type, DESTINATION);
        if (stop == null && reads) {
            stop = stop(type, SOURCE);
        }
        use(connection);
        return new Part.Job(t, Part.Job.Kind.DESTINATION, request, reply, params, List.of(), hooks(type), modes, where,
                Part.Job.SHARED_LANE, stop, false, new Part.Job.Connection(type(connection), written, reads));
    }

    /** The payload {@code stop = ...} names on {@code annotation}, or {@code null} when it names none. */
    private Type stop(TypeElement type, String annotation) {
        Object v = value(find(type, annotation), "stop");
        if (v instanceof TypeMirror m && m.getKind() == TypeKind.DECLARED) {
            return payload(m);
        }
        return null;
    }

    /** A job's {@code run}: one request (a source's may take a {@code Closer} after it). */
    private ExecutableElement run(TypeElement type, boolean source) {
        for (ExecutableElement m : methods(type)) {
            if (!m.getSimpleName().contentEquals("run") || m.getModifiers().contains(Modifier.STATIC)) {
                continue;
            }
            int n = m.getParameters().size();
            boolean closer = n == 2 && source && isType(m.getParameters().get(1).asType(), CLOSER);
            if (n == 1 || closer) {
                return m;
            }
        }
        error(type, (source ? "@Source " : "@Job ") + simple(type) + " has no run method taking its request");
        return null;
    }

    private List<Mailbox> mailboxes(TypeElement type) {
        List<Mailbox> out = new ArrayList<>();
        for (ExecutableElement m : methods(type)) {
            AnnotationMirror subscribe = find(m, SUBSCRIBE);
            if (subscribe == null) {
                continue;
            }
            int count = m.getParameters().size();
            boolean superseded = count == 2 && isType(m.getParameters().get(1).asType(), SUPERSEDED);
            if (superseded && !has(type, DAEMON)) {
                error(m, "@Subscribe " + simple(type) + "." + m.getSimpleName() + "() takes a Superseded, which is a"
                        + " daemon's: only a daemon's delivery can be superseded by a newer message for its key, a"
                        + " stop, or the close");
                continue;
            }
            boolean peer = count == 2 && isType(m.getParameters().get(1).asType(), Environment.PEER);
            if (peer && !has(type, DAEMON)) {
                error(m, "@Subscribe " + simple(type) + "." + m.getSimpleName() + "() takes a Peer, which is a"
                        + " daemon's: only a daemon hears from an accept end's peers, each message with the peer that"
                        + " sent it (clean-slate plan Q23)");
                continue;
            }
            if (peer && !strings(subscribe, "key").isEmpty()) {
                error(m, "@Subscribe " + simple(type) + "." + m.getSimpleName() + "() takes a Peer and filters by"
                        + " key. What a peer sends is heard as it comes, and the handler tells peers apart by the Peer");
                continue;
            }
            if (count != 1 && !superseded && !peer) {
                error(m, "@Subscribe " + simple(type) + "." + m.getSimpleName() + "() takes " + count + " parameters,"
                        + " and a mailbox delivers one message" + (has(type, DAEMON)
                        ? ", with a daemon's Superseded after it if it asks, or the Peer that sent it" : ""));
                continue;
            }
            Type payload = payload(m.getParameters().get(0).asType());
            Object capacity = value(subscribe, "capacity");
            Mailbox mailbox = new Mailbox(m.getSimpleName().toString(), payload,
                    capacity == null ? 0 : (Integer) capacity, new ArrayList<>(strings(subscribe, "key")),
                    where(m, simple(type) + "." + m.getSimpleName() + "()"), superseded);
            out.add(peer ? mailbox.fromPeers() : mailbox);
        }
        return out;
    }

    /** Hook methods: any annotated with an annotation that carries {@code @Hook}, on the class or a superclass. */
    private List<Hook> hooks(TypeElement type) {
        List<Hook> out = new ArrayList<>();
        for (ExecutableElement m : methods(type)) {
            for (AnnotationMirror a : m.getAnnotationMirrors()) {
                AnnotationMirror hook = find(a.getAnnotationType().asElement(), HOOK);
                if (hook == null) {
                    continue;
                }
                if (m.getParameters().size() > 1 || m.getReturnType().getKind() != TypeKind.VOID) {
                    error(m, "@" + a.getAnnotationType().asElement().getSimpleName() + " " + simple(type) + "."
                            + m.getSimpleName() + "(): a hook takes its stage's payload or nothing, and returns"
                            + " nothing");
                    continue;
                }
                boolean inherited = !m.getEnclosingElement().equals(type);
                Type takes = m.getParameters().isEmpty() ? null : type(m.getParameters().get(0).asType());
                Hook h = new Hook(string(hook, "value"), m.getSimpleName().toString(), false,
                        where(m, simple(type) + "." + m.getSimpleName() + "()"), takes);
                out.add(inherited ? h.asInherited() : h);
            }
        }
        return out;
    }

    /** The class's methods and its superclasses', a method overridden lower down left out, nearest class first. */
    private List<ExecutableElement> methods(TypeElement type) {
        List<ExecutableElement> out = new ArrayList<>();
        for (TypeElement t = type; t != null; t = element(t.getSuperclass())) {
            if (t.getQualifiedName().contentEquals("java.lang.Object")) {
                break;
            }
            for (ExecutableElement m : ElementFilter.methodsIn(t.getEnclosedElements())) {
                boolean overridden = false;
                for (ExecutableElement lower : out) {
                    overridden |= elements.overrides(lower, m, type);
                }
                if (!overridden) {
                    out.add(m);
                }
            }
        }
        return out;
    }

    // --- accept and connect ends (clean-slate plan Q23, ruled A) -------------------------------------------------

    /**
     * Each {@code @Accept} and {@code @Connect} on the entry. An accept end carries what the daemons say: up, each
     * payload heard with a {@code Peer}; down, each {@code PeerSender}'s. A connect end carries what it lists, since its
     * accept end is another program.
     */
    private void ends(TypeElement entry, List<Part> parts, Model.Builder model) {
        List<AnnotationMirror> accepts = repeated(entry, ACCEPT, ACCEPTS);
        List<AnnotationMirror> connects = repeated(entry, CONNECT, CONNECTS);
        if (accepts.isEmpty() && connects.isEmpty()) {
            return;
        }
        if (elements.getTypeElement(LINK) == null) {
            error(entry, simple(entry) + " declares an accept or connect end, and vexelray-runtime-link is not on its"
                    + " class path. The link is a module of its own: add it");
        }
        List<Type> up = new ArrayList<>();
        List<Type> down = new ArrayList<>();
        for (Part p : parts) {
            if (!(p instanceof Part.Daemon)) {
                continue;
            }
            for (Mailbox m : p.mailboxes()) {
                if (m.peer() && !up.contains(m.payload())) {
                    up.add(m.payload());
                }
            }
            for (Param param : p.params()) {
                Type t = param.peerSends();
                if (t != null && !t.equals(Type.UNKNOWN) && !down.contains(t)) {
                    down.add(t);
                }
            }
        }
        Where where = where(entry, simple(entry));
        for (AnnotationMirror a : accepts) {
            model.end(new Model.End(true, string(a, "name"), "", over(a), true, false,
                    !Boolean.FALSE.equals(value(a, "open")), outbox(a), up, down, codecs(concatenated(up, down)), where));
        }
        for (AnnotationMirror a : connects) {
            List<Type> sends = new ArrayList<>();
            List<Type> hears = new ArrayList<>();
            for (TypeElement t : classes(a, "up")) {
                sends.add(payload(t.asType()));
            }
            for (TypeElement t : classes(a, "down")) {
                hears.add(payload(t.asType()));
            }
            model.end(new Model.End(false, string(a, "name"), string(a, "to"), over(a),
                    !Boolean.FALSE.equals(value(a, "required")), Boolean.TRUE.equals(value(a, "many")), true, outbox(a),
                    sends, hears, codecs(concatenated(sends, hears)), where));
        }
    }

    private List<AnnotationMirror> repeated(TypeElement entry, String one, String all) {
        List<AnnotationMirror> found = new ArrayList<>();
        if (find(entry, one) != null) {
            found.add(find(entry, one));
        }
        if (value(find(entry, all), "value") instanceof List<?> list) {
            for (Object o : list) {
                if (((AnnotationValue) o).getValue() instanceof AnnotationMirror a) {
                    found.add(a);
                }
            }
        }
        return found;
    }

    private static String over(AnnotationMirror end) {
        Object over = value(end, "over");
        return over == null ? "LOCAL" : over.toString();
    }

    private static int outbox(AnnotationMirror end) {
        return value(end, "outbox") instanceof Integer n ? n : 256;
    }

    private static List<Type> concatenated(List<Type> a, List<Type> b) {
        List<Type> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    /** Each of {@code payloads} that is an intrabuf record, by the expression naming its codec. */
    private Map<Type, String> codecs(List<Type> payloads) {
        Map<Type, String> codecs = new LinkedHashMap<>();
        for (Type t : payloads) {
            TypeMirror mirror = seen.get(t);
            TypeElement element = mirror == null ? null : element(mirror);
            if (element != null && has(element, INTRABUF)) {
                codecs.put(t, codec(element));
            }
        }
        return codecs;
    }

    // --- spawns (clean-slate plan R5, Q7) --------------------------------------------------------------------------

    /**
     * Each {@code @Spawn} on the entry: the child's entry, its generated wiring, and the {@code @Surface} that wiring
     * carries. A child is compiled before its parent (one entry per compilation), so it is read from its class files.
     */
    private void spawns(TypeElement entry, Model.Builder model) {
        List<AnnotationMirror> found = new ArrayList<>();
        if (find(entry, SPAWN) != null) {
            found.add(find(entry, SPAWN));
        }
        if (value(find(entry, SPAWNS), "value") instanceof List<?> list) {
            for (Object o : list) {
                if (((AnnotationValue) o).getValue() instanceof AnnotationMirror a) {
                    found.add(a);
                }
            }
        }
        if (!found.isEmpty() && elements.getTypeElement(LINK) == null) {
            error(entry, simple(entry) + " spawns a runtime, and vexelray-runtime-link is not on its class path. The"
                    + " link is a module of its own, so a runtime that spawns nothing never loads it: add it");
        }
        for (AnnotationMirror spawn : found) {
            if (!(value(spawn, "runtime") instanceof TypeMirror m) || element(m) == null) {
                continue;   // javac has said why
            }
            TypeElement child = element(m);
            AnnotationMirror runtime = find(child, VEXEL_RUNTIME);
            if (runtime == null) {
                error(entry, "@Spawn(runtime = " + simple(child) + ".class) names a class that is not a runtime's"
                        + " entry. A spawn names the child's @VexelRuntime class");
                continue;
            }
            String wiringName = child.getQualifiedName() + "Wiring";
            TypeElement wiring = elements.getTypeElement(wiringName);
            AnnotationMirror surface = wiring == null ? null : find(wiring, SURFACE);
            if (surface == null) {
                error(entry, simple(entry) + " spawns " + simple(child) + ", and " + (wiring == null
                        ? "its generated wiring, " + wiringName + ", is not on the class path"
                        : wiringName + " carries no @Surface") + ". A spawned runtime is compiled before its parent,"
                        + " in its own compilation, with this processor, and its parent reads what its parts send and"
                        + " hear from there");
                continue;
            }
            Map<Type, String> codecs = new LinkedHashMap<>();
            Surface read = surface(string(runtime, "name"), surface, codecs, new java.util.HashSet<>(
                    Set.of(child.getQualifiedName().toString())));
            String name = string(spawn, "name");
            Object over = value(spawn, "over");
            Object in = value(spawn, "in");
            Object restarts = value(spawn, "restarts");
            Object count = value(spawn, "count");
            model.spawn(new Model.Spawn(name.isEmpty() ? read.runtime() : name, type(child.asType()), wiringName,
                    !Boolean.FALSE.equals(value(spawn, "required")),
                    over == null ? "LOCAL" : over.toString(), read, codecs, where(entry, simple(entry)),
                    in == null ? Model.Spawn.SAME_PROCESS : in.toString(),
                    restarts instanceof Integer n ? n : 0,
                    count instanceof Integer c ? c : 1));
        }
    }

    /** A wiring's {@code @Surface}, its spawns' followed as far as their wirings are on the class path. */
    private Surface surface(String runtime, AnnotationMirror surface, Map<Type, String> codecs, Set<String> seen) {
        List<Type> sends = new ArrayList<>();
        List<Type> hears = new ArrayList<>();
        for (List<Type> out : List.of(sends, hears)) {
            for (TypeElement t : classes(surface, out == sends ? "sends" : "hears")) {
                Type type = type(t.asType());
                out.add(type);
                String codec = codec(t);
                if (codecs != null && has(t, INTRABUF)
                        && elements.getTypeElement(codec.substring(0, codec.length() - ".CODEC".length())) != null) {
                    codecs.put(type, codec);
                }
            }
        }
        List<Surface> spawns = new ArrayList<>();
        for (TypeElement further : classes(surface, "spawns")) {
            TypeElement wiring = elements.getTypeElement(further.getQualifiedName() + "Wiring");
            AnnotationMirror next = wiring == null ? null : find(wiring, SURFACE);
            if (next != null && seen.add(further.getQualifiedName().toString())) {
                spawns.add(surface(string(find(further, VEXEL_RUNTIME), "name"), next, null, seen));
            }
        }
        List<Type> fromParent = classes(surface, "fromParent").stream().map(t -> type(t.asType())).toList();
        List<Type> toParent = classes(surface, "toParent").stream().map(t -> type(t.asType())).toList();
        return new Surface(runtime, sends, hears, spawns, fromParent, toParent);
    }

    /** The intrabuf processor's codec for a record: {@code app.Outer_RecIntrabuf.CODEC}, enclosing names joined. */
    static String codec(TypeElement record) {
        java.util.Deque<String> names = new java.util.ArrayDeque<>();
        Element e = record;
        while (e != null && e.getKind() != ElementKind.PACKAGE) {
            names.push(e.getSimpleName().toString());
            e = e.getEnclosingElement();
        }
        String pkg = e == null ? "" : ((javax.lang.model.element.PackageElement) e).getQualifiedName().toString();
        String simple = String.join("_", names) + "Intrabuf";
        return (pkg.isEmpty() ? simple : pkg + "." + simple) + ".CODEC";
    }

    // --- channels and values ---------------------------------------------------------------------------------------

    /**
     * Every {@code static final Topic<P>} declared where a payload's channel is: in the payload, or, when it declares
     * none, in the type enclosing it, as a widget declares {@code Button.PRESSED} for {@code Button.Pressed}. Each
     * one's kind is read from its initializer where there is one.
     */
    private void channels(TypeElement payload, Type t, Model.Builder model) {
        if (channels(payload, payload, t, model) == 0 && payload.getEnclosingElement() instanceof TypeElement owner) {
            channels(owner, payload, t, model);
        }
    }

    /** The channels of {@code payload} that {@code in} declares, added to {@code model}; how many there were. */
    private int channels(TypeElement in, TypeElement payload, Type t, Model.Builder model) {
        int count = 0;
        for (VariableElement f : ElementFilter.fieldsIn(in.getEnclosedElements())) {
            if (!f.getModifiers().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL))
                    || !(f.asType() instanceof DeclaredType d) || !isType(d, TOPIC) || d.getTypeArguments().size() != 1
                    || !types.isSameType(d.getTypeArguments().get(0), payload.asType())) {
                continue;
            }
            String expression = in.getQualifiedName() + "." + f.getSimpleName();
            String kind = factory(f);
            if ("of".equals(kind)) {
                kind = "edge";      // Topic.of is an edge by another name
            }
            boolean keyed = "state".equals(kind) && keyed(f);
            AnnotationMirror said = find(f, TOPIC_KIND);
            if (said != null && value(said, "value") instanceof VariableElement constant) {
                String saidKind = constant.getSimpleName().contentEquals("EDGE") ? "edge" : "state";
                boolean saidKeyed = constant.getSimpleName().contentEquals("KEYED_STATE");
                if (("state".equals(kind) || "edge".equals(kind)) && (!saidKind.equals(kind) || saidKeyed != keyed)) {
                    error(f, expression + " is marked @TopicKind(" + constant.getSimpleName() + "), but its initializer"
                            + " makes it " + (keyed ? "a keyed state" : "state".equals(kind) ? "a state" : "an edge")
                            + ". The annotation says what a class file cannot keep, so it says what the initializer"
                            + " does");
                }
                kind = saidKind;
                keyed = saidKeyed;
            } else if (kind == null && has(payload, BINDABLE)) {
                kind = "state";     // from a class file, with no initializer to read: a bound value is a state
            }
            Channel channel = new Channel(t, expression, "state".equals(kind), where(f, expression), keyed);
            model.channel(has(f, LOCAL) ? channel.asLocal() : channel);
            count++;
        }
        return count;
    }

    /** {@code state} or {@code edge}: the method a topic's initializer calls, or {@code null} with no source to read. */
    private String factory(VariableElement field) {
        if (trees == null) {
            return null;
        }
        Tree tree = trees.getTree(field);
        if (!(tree instanceof VariableTree v) || !(v.getInitializer() instanceof MethodInvocationTree call)) {
            return null;
        }
        ExpressionTree select = call.getMethodSelect();
        if (select instanceof MemberSelectTree member) {
            return member.getIdentifier().toString();
        }
        return select instanceof IdentifierTree id ? id.getName().toString() : null;
    }

    /**
     * Whether a state topic's initializer gives it a key: {@code Topic.state(Doc.class, Doc::path)} and
     * {@code Topic.state("doc", Doc.class, Doc::path)} do, {@code Topic.state(Doc.class)} and
     * {@code Topic.state("doc", Doc.class)} do not. Its last argument is the payload's class unless there is a key.
     */
    private boolean keyed(VariableElement field) {
        if (trees == null) {
            return false;
        }
        Tree tree = trees.getTree(field);
        if (!(tree instanceof VariableTree v) || !(v.getInitializer() instanceof MethodInvocationTree call)
                || call.getArguments().isEmpty()) {
            return false;
        }
        ExpressionTree last = call.getArguments().get(call.getArguments().size() - 1);
        boolean classLiteral = last instanceof MemberSelectTree m && m.getIdentifier().contentEquals("class");
        return !classLiteral;
    }

    /**
     * What the model knows of a type: its markers, and whether it is deeply immutable ({@link Shareable}), as state that
     * stays (a provided value, a job's field) and as a payload that crosses a lane.
     */
    private Value value(Type type, TypeElement element, TypeMirror mirror) {
        boolean deadline = false;
        boolean key = false;
        if (element.getKind() == ElementKind.RECORD) {
            for (RecordComponentElement c : element.getRecordComponents()) {
                deadline |= has(c, DEADLINE);
                key |= has(c, IDEMPOTENCY_KEY);
            }
        }
        TypeElement closeable = elements.getTypeElement("java.lang.AutoCloseable");
        boolean closes = closeable != null && types.isAssignable(types.erasure(element.asType()), closeable.asType());
        return new Value(type, has(element, MAIN_THREAD), Shareable.why(mirror, trust), has(element, INTRABUF), deadline, key,
                closes, where(element, simple(element)), Shareable.crossing(mirror, trust),
                Boolean.TRUE.equals(value(find(element, BINDABLE), "identity")));
    }

    // --- types -----------------------------------------------------------------------------------------------------

    /** A type a part takes or provides: remembered, for its value row. */
    private Type use(TypeMirror mirror) {
        Type t = type(mirror);
        if (mirror.getKind() == TypeKind.DECLARED) {
            seen.putIfAbsent(t, mirror);
            for (TypeMirror arg : ((DeclaredType) mirror).getTypeArguments()) {
                if (arg.getKind() == TypeKind.DECLARED) {
                    seen.putIfAbsent(type(arg), arg);
                }
            }
            if ((t.name().equals(Environment.SENDER) || t.name().equals(Environment.PEER_SENDER))
                    && t.args().size() == 1) {
                payloads.add(t.args().get(0));
            }
        }
        return t;
    }

    /** A type a channel is named by. */
    private Type payload(TypeMirror mirror) {
        Type t = use(mirror);
        payloads.add(t);
        return t;
    }

    Type type(TypeMirror mirror) {
        return switch (mirror.getKind()) {
            case DECLARED -> {
                DeclaredType d = (DeclaredType) mirror;
                List<Type> args = new ArrayList<>();
                for (TypeMirror a : d.getTypeArguments()) {
                    args.add(type(a));
                }
                yield new Type(((TypeElement) d.asElement()).getQualifiedName().toString(), args);
            }
            case VOID -> Type.VOID;
            case BOOLEAN, BYTE, SHORT, CHAR, INT, LONG, FLOAT, DOUBLE -> Type.of(mirror.getKind().name()
                    .toLowerCase(Locale.ROOT));
            default -> Type.UNKNOWN;
        };
    }

    private TypeElement element(TypeMirror mirror) {
        return mirror instanceof DeclaredType d && d.asElement() instanceof TypeElement t ? t : null;
    }

    private boolean isType(TypeMirror mirror, String name) {
        TypeElement e = element(mirror);
        return e != null && e.getQualifiedName().contentEquals(name);
    }

    // --- annotations -----------------------------------------------------------------------------------------------

    /**
     * Whether every {@code @ConditionalOnType} guard on the element and on its enclosing types passes: each named type
     * resolves on this compile's classpath. A guard that fails is code that does not exist.
     */
    boolean live(Element element) {
        for (Element e = element; e != null && e.getKind() != ElementKind.PACKAGE; e = e.getEnclosingElement()) {
            for (String name : strings(find(e, CONDITIONAL), "value")) {
                if (elements.getTypeElement(name) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    static AnnotationMirror find(Element e, String name) {
        for (AnnotationMirror a : e.getAnnotationMirrors()) {
            if (((TypeElement) a.getAnnotationType().asElement()).getQualifiedName().contentEquals(name)) {
                return a;
            }
        }
        return null;
    }

    static boolean has(Element e, String name) {
        return find(e, name) != null;
    }

    static Object value(AnnotationMirror a, String member) {
        if (a == null) {
            return null;
        }
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> e
                : a.getElementValues().entrySet()) {
            if (e.getKey().getSimpleName().contentEquals(member)) {
                return e.getValue().getValue();
            }
        }
        return null;
    }

    static String string(AnnotationMirror a, String member) {
        Object v = value(a, member);
        return v == null ? "" : v.toString();
    }

    static Set<String> strings(AnnotationMirror a, String member) {
        Set<String> out = new LinkedHashSet<>();
        if (value(a, member) instanceof List<?> list) {
            for (Object o : list) {
                out.add(((AnnotationValue) o).getValue().toString());
            }
        } else if (value(a, member) instanceof String s) {
            out.add(s);
        }
        return out;
    }

    private List<TypeElement> classes(AnnotationMirror a, String member) {
        List<TypeElement> out = new ArrayList<>();
        if (value(a, member) instanceof List<?> list) {
            for (Object o : list) {
                if (((AnnotationValue) o).getValue() instanceof TypeMirror m && element(m) != null) {
                    out.add(element(m));
                }
            }
        }
        return out;
    }

    // --- the build -------------------------------------------------------------------------------------------------

    /**
     * What the runtime was built from (clean-slate plan Q6, ruled 2026-11-30): the bill {@code vexelray-build-maven-plugin}
     * wrote into the class output before anything compiled, onto the model for the generator to bake in. Optional: with
     * none, a note, and the runtime says {@code source=unknown}. With an installer named in it, the entry's name must be
     * the installer's id, as the framework's {@code Declarations} holds {@code @VexelApp} to it: the runtime finds its
     * install record by its name, and a headless server is installed as a window is.
     */
    private void build(TypeElement entry, String entryAnnotation, Model.Builder model) {
        java.util.Properties bill = filer == null ? null : BuildBill.read(filer);
        if (bill == null) {
            problems.add(new Problem(false, where(entry, simple(entry)), "the build identity of "
                    + entry.getQualifiedName() + " is unknown: its pom does not run vexelray-build-maven-plugin's"
                    + " identify goal, so its --version and its start line will say source=unknown (see"
                    + " vexelray-build/README.md)"));
            return;
        }
        model.build(new Build(bill.getProperty("group", "-"), bill.getProperty("artifact", "-"),
                bill.getProperty("version", "-"), bill.getProperty("source", "unknown"), BuildBill.stack(bill),
                bill.getProperty("name", "").trim(), bill.getProperty("built", "").trim(),
                bill.getProperty("notices", "").trim(), BuildBill.issues(bill)));
        String installerId = bill.getProperty("installer.id");
        if (installerId == null) {
            return;
        }
        AnnotationMirror a = find(entry, entryAnnotation);
        String annotation = "@" + entryAnnotation.substring(entryAnnotation.lastIndexOf('.') + 1);
        String name = string(a, "name");
        Set<String> former = strings(a, "formerNames");
        if (!installerId.equals(name)) {
            error(entry, annotation + " " + simple(entry) + " is named \"" + name + "\", but its installer.json has the"
                    + " id \"" + installerId + "\". They are one value: the runtime finds its install record, for"
                    + " updates, by its name. Make them the same, and when it is a rename, list the old one in"
                    + " formerNames and in installer.json's replaces");
            return;
        }
        String replaces = bill.getProperty("installer.replaces", "");
        Set<String> installer = new java.util.TreeSet<>(replaces.isBlank() ? List.of() : List.of(replaces.split(",")));
        installer.removeAll(former);
        if (!installer.isEmpty()) {
            error(entry, annotation + " " + simple(entry) + " does not list " + installer + " among its formerNames,"
                    + " but its installer.json replaces " + (installer.size() == 1 ? "it" : "them") + ". A rename"
                    + " needs both: the installer moves the install, and the runtime moves its home directory");
        }
    }

    // --- what the flow reader asks of this one -------------------------------------------------------------------

    /** A flow's trigger: a payload, so its channel is read with the parts'. */
    Type flowPayload(TypeMirror mirror) {
        return payload(mirror);
    }

    /** A flow the reader cannot read, refused at {@code at}. */
    void flowError(Element at, String message) {
        error(at, message);
    }

    // --- places ----------------------------------------------------------------------------------------------------

    static Where where(Element e, String name) {
        return new Where(name, e);
    }

    static String simple(Element e) {
        return e.getSimpleName().toString();
    }

    private void error(Element at, String message) {
        problems.add(new Problem(true, where(at, simple(at)), message));
    }
}
