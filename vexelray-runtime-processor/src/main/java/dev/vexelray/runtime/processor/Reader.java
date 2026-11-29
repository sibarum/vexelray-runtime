package dev.vexelray.runtime.processor;

import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.Trees;
import dev.vexelray.runtime.model.Channel;
import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.model.Hook;
import dev.vexelray.runtime.model.Mailbox;
import dev.vexelray.runtime.model.Model;
import dev.vexelray.runtime.model.Param;
import dev.vexelray.runtime.model.Part;
import dev.vexelray.runtime.model.Problem;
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
    static final String CLOSER = API + "Closer";
    static final String TOPIC = "sibarum.atchung.Topic";
    static final String INTRABUF = "sibarum.intrabuf.annotation.IntrabufMessage";

    static final java.util.Comparator<TypeElement> BY_NAME =
            java.util.Comparator.comparing(t -> t.getQualifiedName().toString());

    private final Elements elements;
    private final Types types;
    private final Trees trees;
    private final List<Problem> problems = new ArrayList<>();
    /** Every type the parts name, for its {@link Value} row and, if it is a payload, its channel. */
    private final Map<Type, TypeMirror> seen = new LinkedHashMap<>();
    private final Set<Type> payloads = new LinkedHashSet<>();

    Reader(ProcessingEnvironment env) {
        this.elements = env.getElementUtils();
        this.types = env.getTypeUtils();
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
     */
    Model read(Environment environment, TypeElement entry, String entryAnnotation, Set<TypeElement> configurations,
               Set<TypeElement> declared) {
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
        }
        for (TypeElement part : parts) {
            if (!live(part)) {
                continue;
            }
            Part p = part(part);
            if (p != null) {
                model.part(p);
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
                model.value(value(e.getKey(), element));
            }
        }
        return model.build();
    }

    // --- parts -----------------------------------------------------------------------------------------------------

    private Part part(TypeElement type) {
        Type t = type(type.asType());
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
            return new Part.Daemon(t, has(type, MAIN_THREAD), params, mailboxes(type), List.of(), hooks(type), modes,
                    where, id.isEmpty() ? simple(type).toLowerCase(Locale.ROOT) : id, pace, after);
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
        return new Part.Component(t, lane.isEmpty() ? Part.Component.DEFAULT_LANE : lane, view, hears, params,
                mailboxes(type), List.of(), hooks(type), modes, where);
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
            TypeElement held = element(p.asType());
            if (held != null && (held.getQualifiedName().contentEquals(OWNED)
                    || held.getQualifiedName().contentEquals(LIVE))) {
                error(p, p.getSimpleName() + " is bound state, which the processor reads from bindings plan B2 on."
                        + " Wire its Bindings by hand for now");
            }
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
            if (m.getParameters().size() != 1) {
                error(m, "@Subscribe " + simple(type) + "." + m.getSimpleName() + "() takes "
                        + m.getParameters().size() + " parameters, and a mailbox delivers one message");
                continue;
            }
            Type payload = payload(m.getParameters().get(0).asType());
            Object capacity = value(subscribe, "capacity");
            out.add(new Mailbox(m.getSimpleName().toString(), payload, capacity == null ? 0 : (Integer) capacity,
                    new ArrayList<>(strings(subscribe, "key")), where(m, simple(type) + "." + m.getSimpleName() + "()")));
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

    // --- channels and values ---------------------------------------------------------------------------------------

    /** Every {@code static final Topic<P>} the payload declares; its kind read from the initializer where there is one. */
    private void channels(TypeElement payload, Type t, Model.Builder model) {
        for (VariableElement f : ElementFilter.fieldsIn(payload.getEnclosedElements())) {
            if (!f.getModifiers().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL))
                    || !(f.asType() instanceof DeclaredType d) || !isType(d, TOPIC) || d.getTypeArguments().size() != 1
                    || !types.isSameType(d.getTypeArguments().get(0), payload.asType())) {
                continue;
            }
            String expression = payload.getQualifiedName() + "." + f.getSimpleName();
            model.channel(new Channel(t, expression, "state".equals(factory(f)), where(f, expression)));
        }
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

    private Value value(Type type, TypeElement element) {
        boolean deadline = false;
        boolean key = false;
        String unshareable = null;
        if (element.getKind() == ElementKind.RECORD) {
            for (RecordComponentElement c : element.getRecordComponents()) {
                deadline |= has(c, DEADLINE);
                key |= has(c, IDEMPOTENCY_KEY);
                if (c.asType().getKind() == TypeKind.ARRAY && unshareable == null) {
                    unshareable = "its component " + c.getSimpleName() + " is an array, which can be written to";
                }
            }
        } else if (element.getKind() == ElementKind.CLASS) {
            for (VariableElement f : ElementFilter.fieldsIn(element.getEnclosedElements())) {
                if (!f.getModifiers().contains(Modifier.STATIC) && !f.getModifiers().contains(Modifier.FINAL)) {
                    unshareable = "it has the field " + f.getSimpleName() + ", which is not final";
                    break;
                }
            }
        }
        TypeElement closeable = elements.getTypeElement("java.lang.AutoCloseable");
        boolean closes = closeable != null && types.isAssignable(types.erasure(element.asType()), closeable.asType());
        return new Value(type, has(element, MAIN_THREAD), unshareable, has(element, INTRABUF), deadline, key, closes,
                where(element, simple(element)));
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
            if (t.name().equals(Environment.SENDER) && t.args().size() == 1) {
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
