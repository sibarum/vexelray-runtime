// Copied from vexelray-framework 3aded73:vexelray-framework-processor/src/main/java/dev/vexelray/framework/processor/Declarations.java
// Departs: the generic shape checks, read by annotation name. Cut as the GUI's: @Draw, @BeforeFrame, @MainThread's
// refusal (the model's, by profile), and @VexelApp's starters, icon, names and second app. Cut as the Reader's or the
// model's already: constructor counts, a configuration's no-arg constructor, a job with no run, a @Subscribe's parameter
// count, a destination's shape. Not ported, ruled out (2026-11-29): returnsAnInterface (a @Provides returning a public record or a
// concrete class of this application's own is refused there; the runtime's T2.6 advises a record of immutable values,
// and its samples provide records). Adapted: @Subscribe is a daemon's too (its second parameter a Superseded), a
// capacity of 0 is the default, @Setting binds any part's constructor, a daemon is one kind only (@Daemon's javadoc),
// and a @Job(lane) is held to the lane rules. The reserved lanes are the runtime's, "logic" and "job".
package dev.vexelray.runtime.processor;

import javax.annotation.processing.Messager;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The checks that need one declaration and nothing else: its kind, its modifiers, its parameters, its return type. None
 * of them resolves a dependency, so each is reported where it is found, in the round it is found in.
 *
 * <p>Every message names the rule it enforces and says what to write instead, because a compile error is the one moment
 * a reader is certain to be looking at the rule.
 */
final class Declarations {

    private static final String COMPONENT = Reader.COMPONENT;
    private static final String VIEW = Reader.VIEW;
    private static final String JOB = Reader.JOB;
    private static final String SOURCE = Reader.SOURCE;
    private static final String DESTINATION = Reader.DESTINATION;
    private static final String DAEMON = Reader.DAEMON;
    private static final String PROVIDES = Reader.PROVIDES;
    private static final String CONFIGURATION = Reader.CONFIGURATION;
    private static final String SETTING = Reader.SETTING;
    private static final String SUBSCRIBE = Reader.SUBSCRIBE;
    private static final String CLOSER = Reader.CLOSER;

    private static final Pattern LANE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9._-]*");

    /**
     * The lanes the runtime names itself: {@code Logic.LANE} and {@code Lanes.JOB_LANE} in {@code -core}, written out
     * because the processor takes no {@code -core}. A named job lane's threads are {@code job-<lane>}, under the job
     * lane, so it is held to the same rule.
     */
    static final Set<String> RESERVED_LANES = Set.of("logic", "job");

    private final Messager messager;
    private final Shareable.Trust trust;

    Declarations(Messager messager, Shareable.Trust trust) {
        this.trust = trust;
        this.messager = messager;
    }

    // --- one kind per class ----------------------------------------------------------------------------------

    /**
     * One class is one kind of part. A source that is also a destination is one part, a connection read and written;
     * every other pair is refused, each with its reason.
     */
    void kinds(TypeElement type) {
        String name = Reader.simple(type);
        if (has(type, COMPONENT) && has(type, VIEW)) {
            error(type, name + " is both a @Component and a @View. A component decides on its lane, and a view shows"
                    + " what was decided where its profile's driver runs it: one class cannot be both");
        }
        if (has(type, SOURCE) && has(type, JOB)) {
            error(type, "@Source " + name + " is also a @Job. A job answers one request on the job lane; a source runs"
                    + " on a thread of its own for as long as what it reads from lasts");
        }
        if (has(type, DESTINATION) && has(type, JOB)) {
            error(type, "@Destination " + name + " is also a @Job. A job answers one request on the job lane; a"
                    + " destination writes on a thread of its own for as long as its connection is open");
        }
        if ((has(type, JOB) || has(type, SOURCE)) && has(type, COMPONENT)) {
            error(type, (has(type, JOB) ? "@Job " : "@Source ") + name + " is also a @Component. A job runs on the job"
                    + " lane, a pool with no order and no state; a component runs in the logic's ticks, one delivery"
                    + " at a time");
        }
        if (has(type, DAEMON)) {
            List<String> also = new ArrayList<>();
            for (String kind : List.of(COMPONENT, VIEW, JOB, SOURCE, DESTINATION)) {
                if (has(type, kind)) {
                    also.add("@" + kind.substring(kind.lastIndexOf('.') + 1));
                }
            }
            if (!also.isEmpty()) {
                error(type, "@Daemon " + name + " is also " + String.join(" and ", also) + ". A daemon is one thread"
                        + " and a mailbox for the runtime's life, the unit a runtime is built from, and one class is"
                        + " one kind");
            }
        }
    }

    // --- @Component, @View, @Daemon ----------------------------------------------------------------------------

    /**
     * A component or a view is an actor: a class the wiring constructs, on one declared lane. A daemon is held to the
     * same shape.
     */
    void component(TypeElement type) {
        String kind = kind(type);
        String name = Reader.simple(type);
        if (type.getKind() == ElementKind.RECORD) {
            error(type, kind + " " + name + " is a record, and a value is not the container's business: a part has a"
                    + " thread and a mailbox. Provide a value with @Provides, or make it configuration with @Setting");
            return;
        }
        if (type.getKind() != ElementKind.CLASS) {
            error(type, kind + " " + name + " is not a class. A part is constructed by the wiring, so it has to be"
                    + " something the wiring can call new on");
            return;
        }
        if (type.getModifiers().contains(Modifier.ABSTRACT)) {
            error(type, kind + " " + name + " is abstract, and the wiring cannot construct it");
        }
        if (type.getNestingKind() == NestingKind.MEMBER && !type.getModifiers().contains(Modifier.STATIC)) {
            error(type, kind + " " + name + " is an inner class, so constructing it needs an instance of the class"
                    + " around it. Make it static, or top-level");
        }
        if (!has(type, COMPONENT)) {
            return;     // a view's lane is its driver's, and a daemon's is its own thread
        }
        String lane = string(find(type, COMPONENT), "lane");
        if (!lane.isEmpty()) {
            lane("@Component " + name, type, lane, "vexel-component-<lane>", "run on the logic lane with every"
                    + " other component");
        }
        for (Element e : type.getEnclosedElements()) {
            if (e.getKind() == ElementKind.FIELD && !e.getModifiers().contains(Modifier.STATIC)) {
                synchronised(name, (VariableElement) e);
            }
        }
    }

    /** A declared lane: a name, and not one the runtime keeps for itself. */
    private void lane(String who, Element at, String lane, String thread, String instead) {
        if (lane.isBlank()) {
            error(at, who + " has a blank lane. A declared lane is a thread of its own, named " + thread + " in a"
                    + " thread dump; leave the lane out to " + instead);
        } else if (!LANE_NAME.matcher(lane).matches()) {
            error(at, who + " has the lane \"" + lane + "\", which is not a name. A lane is a letter followed by"
                    + " letters, digits, '.', '_' or '-'; that is what keeps the default lane's reserved name from"
                    + " being something an application could write by accident");
        } else if (RESERVED_LANES.contains(lane)) {
            error(at, who + " has the lane \"" + lane + "\", which is the runtime's own: \"logic\" is the lane every"
                    + " component without one shares, and \"job\" is where @Job runs. A lane is one thread under one"
                    + " name, and a liveness policy interrupts it by that name, so a second lane by it would be"
                    + " interrupted with the first. Name it for what it does, or leave the lane out to " + instead);
        }
    }

    /**
     * T2.7: a component's state is touched by its own deliveries and nothing else, one at a time, so a field asking for
     * synchronisation is evidence that something else touches it. Decidable from the declaration: a {@code volatile}
     * field, anything of {@code java.util.concurrent} (its locks and atomics included), or a functional interface,
     * which is code somebody else will run.
     */
    private void synchronised(String component, VariableElement field) {
        String why = null;
        if (field.getModifiers().contains(Modifier.VOLATILE)) {
            why = "is volatile";
        } else if (field.asType() instanceof DeclaredType d && d.asElement() instanceof TypeElement t) {
            String qualified = t.getQualifiedName().toString();
            if (qualified.startsWith("java.util.concurrent.")) {
                why = "is a " + Reader.simple(t) + ", from java.util.concurrent";
            } else if (functional(t)) {
                why = "is a " + Reader.simple(t) + ", a functional interface: code that some other caller runs";
            }
        }
        if (why != null) {
            error(field, "T2.7: " + component + "'s field " + field.getSimpleName() + " " + why + ". A component's"
                    + " state is changed by its own deliveries, one at a time, and by nothing else, so it needs no"
                    + " synchronisation and holds no callback: keep a plain field, and reach anything else by a"
                    + " message");
        }
    }

    /** A functional interface by declaration, or one of the JDK's: what a field holding code looks like. */
    private static boolean functional(TypeElement type) {
        if (type.getKind() != ElementKind.INTERFACE) {
            return false;
        }
        String qualified = type.getQualifiedName().toString();
        return qualified.equals("java.lang.Runnable") || qualified.startsWith("java.util.function.")
                || has(type, "java.lang.FunctionalInterface");
    }

    private static String kind(TypeElement type) {
        return has(type, VIEW) ? "@View" : has(type, DAEMON) ? "@Daemon" : "@Component";
    }

    // --- @Provides, @Default, @Configuration -------------------------------------------------------------------

    void provides(ExecutableElement method) {
        String where = where(method);
        if (!has(method.getEnclosingElement(), CONFIGURATION)) {
            error(method, "@Provides " + where + " is not inside a @Configuration class, which is the only place the"
                    + " wiring looks for one");
        }
        if (method.getModifiers().contains(Modifier.PRIVATE)) {
            error(method, "@Provides " + where + " is private, so the generated wiring cannot call it");
        }
        if (method.getModifiers().contains(Modifier.ABSTRACT)) {
            error(method, "@Provides " + where + " is abstract, and has no recipe to call");
        }
    }

    /** The wiring calls a configuration's providers on it, so it is a class, and constructible when they are not static. */
    void configuration(TypeElement type) {
        String name = Reader.simple(type);
        if (type.getKind() != ElementKind.CLASS) {
            error(type, "@Configuration " + name + " is not a class, and the wiring calls its providers on one");
            return;
        }
        boolean instance = false;
        for (Element e : type.getEnclosedElements()) {
            if (e.getKind() == ElementKind.METHOD && has(e, PROVIDES) && !e.getModifiers().contains(Modifier.STATIC)) {
                instance = true;
            }
        }
        if (instance && type.getModifiers().contains(Modifier.ABSTRACT)) {
            error(type, "@Configuration " + name + " is abstract, and the wiring constructs it to call its"
                    + " providers");
        }
    }

    void orphanDefault(ExecutableElement method) {
        if (!has(method, PROVIDES)) {
            error(method, "@Default on " + where(method) + ", which is not a @Provides method. A default is a"
                    + " provider that backs off, so it has to be a provider");
        }
    }

    /** What a configuration lists is what it says it is: each class literal is that kind of part. */
    void listed(TypeElement configuration) {
        AnnotationMirror mirror = find(configuration, CONFIGURATION);
        String name = Reader.simple(configuration);
        listedAs(configuration, name, mirror, "components", COMPONENT, "@Component");
        listedAs(configuration, name, mirror, "jobs", JOB, "@Job");
        listedAs(configuration, name, mirror, "sources", SOURCE, "@Source");
        listedAs(configuration, name, mirror, "destinations", DESTINATION, "@Destination");
        listedAs(configuration, name, mirror, "daemons", DAEMON, "@Daemon");
    }

    private void listedAs(TypeElement configuration, String name, AnnotationMirror mirror, String member,
                          String annotation, String kind) {
        for (TypeMirror type : types(mirror, member)) {
            TypeElement t = type instanceof DeclaredType d && d.asElement() instanceof TypeElement e ? e : null;
            if (t == null || type.getKind() == TypeKind.ERROR) {
                error(configuration, "@Configuration " + name + " lists " + type + " among its " + member + ", and it"
                        + " does not resolve. A listed class comes from the module that declares it, so that module"
                        + " has to be on the class path");
            } else if (!has(t, annotation)) {
                String is = "";
                for (String other : List.of(COMPONENT, JOB, SOURCE, DESTINATION, DAEMON)) {
                    if (!other.equals(annotation) && has(t, other)) {
                        String o = other.substring(other.lastIndexOf('.') + 1);
                        is = " It is a @" + o + ": list it under " + o.toLowerCase(java.util.Locale.ROOT) + "s";
                        break;
                    }
                }
                error(configuration, "@Configuration " + name + " lists " + Reader.simple(t) + " among its " + member
                        + ", and it is not a " + kind + "." + is);
            }
        }
    }

    // --- @Setting --------------------------------------------------------------------------------------------

    /** A setting binds by key to one of the settings' typed accessors, and its default is parsed here, not at start. */
    void setting(VariableElement parameter) {
        AnnotationMirror mirror = find(parameter, SETTING);
        String key = string(mirror, "value");
        String def = string(mirror, "def");
        String name = "@Setting(\"" + key + "\") " + parameter.getSimpleName();
        Element executable = parameter.getEnclosingElement();
        boolean injected = executable.getKind() == ElementKind.CONSTRUCTOR
                ? isPart(executable.getEnclosingElement())
                : has(executable, PROVIDES);
        if (!injected) {
            error(parameter, name + " is not on a parameter the container supplies. It binds a part's constructor"
                    + " parameter or a @Provides method's");
        }
        if (key.isBlank()) {
            error(parameter, name + " has a blank key, which --key= and -Dkey= cannot name");
        }
        SettingType type = SettingType.of(parameter.asType());
        if (type == null) {
            error(parameter, name + " is a " + parameter.asType() + ", and the settings have no accessor for one. A"
                    + " setting is a String, int, long, float, boolean or List<String>");
            return;
        }
        String refused = type.refuse(def);
        if (refused != null) {
            error(parameter, name + " has def = \"" + def + "\", " + refused + ". A default that does not parse is a"
                    + " build error rather than a fallback that silently never worked");
        }
    }

    private static boolean isPart(Element type) {
        for (String kind : List.of(COMPONENT, VIEW, JOB, SOURCE, DESTINATION, DAEMON)) {
            if (has(type, kind)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The types the settings have a typed accessor for, each with its own idea of what a default is. Stricter than the
     * accessors, on purpose: {@code Boolean.parseBoolean} calls {@code "yes"} false without complaint, which is right for
     * a file somebody edited by hand and wrong for a default in source.
     */
    private enum SettingType {
        STRING {
            @Override
            String refuse(String def) {
                return null;
            }
        },
        INT {
            @Override
            String refuse(String def) {
                try {
                    Integer.parseInt(def);
                    return null;
                } catch (NumberFormatException e) {
                    return "which is not an int";
                }
            }
        },
        LONG {
            @Override
            String refuse(String def) {
                try {
                    Long.parseLong(def);
                    return null;
                } catch (NumberFormatException e) {
                    return "which is not a long";
                }
            }
        },
        FLOAT {
            @Override
            String refuse(String def) {
                try {
                    Float.parseFloat(def);
                    return null;
                } catch (NumberFormatException e) {
                    return "which is not a float";
                }
            }
        },
        BOOLEAN {
            @Override
            String refuse(String def) {
                return def.equals("true") || def.equals("false") ? null : "which is neither true nor false";
            }
        },
        LIST {
            @Override
            String refuse(String def) {
                return def.isEmpty() ? null : "and a list has no default: an absent list is empty";
            }
        };

        /** Why {@code def} cannot be this type's default, or {@code null} when it can. */
        abstract String refuse(String def);

        static SettingType of(TypeMirror type) {
            switch (type.getKind()) {
                case INT -> {
                    return INT;
                }
                case LONG -> {
                    return LONG;
                }
                case FLOAT -> {
                    return FLOAT;
                }
                case BOOLEAN -> {
                    return BOOLEAN;
                }
                default -> {
                }
            }
            if (!(type instanceof DeclaredType d) || !(d.asElement() instanceof TypeElement element)) {
                return null;
            }
            String name = element.getQualifiedName().toString();
            if (name.equals("java.lang.String")) {
                return STRING;
            }
            if (name.equals("java.util.List") && d.getTypeArguments().size() == 1
                    && d.getTypeArguments().get(0) instanceof DeclaredType arg
                    && arg.asElement() instanceof TypeElement a
                    && a.getQualifiedName().contentEquals("java.lang.String")) {
                return LIST;
            }
            return null;
        }
    }

    // --- @Subscribe ------------------------------------------------------------------------------------------

    void subscribe(ExecutableElement method) {
        String where = where(method);
        AnnotationMirror subscribe = find(method, SUBSCRIBE);
        Element owner = method.getEnclosingElement();
        if (!has(owner, COMPONENT) && !has(owner, VIEW) && !has(owner, DAEMON)) {
            error(method, "@Subscribe " + where + " is not on a @Component, a @View or a @Daemon. A mailbox belongs to"
                    + " something with a thread to drain it: a component's lane, a view's driver, or a daemon's own");
        }
        if (method.getModifiers().contains(Modifier.PRIVATE) || method.getModifiers().contains(Modifier.STATIC)) {
            error(method, "@Subscribe " + where + " is private or static, so the generated wiring cannot hand it to"
                    + " the part's mailbox as an instance method");
        }
        if (method.getReturnType().getKind() != TypeKind.VOID) {
            error(method, "@Subscribe " + where + " returns a value, and a delivery has nowhere to put one. Publish"
                    + " the result on a topic instead");
        }
        if (!method.getThrownTypes().isEmpty()) {
            error(method, "@Subscribe " + where + " declares " + method.getThrownTypes() + ". A delivery has nowhere"
                    + " to send a checked exception: handle it here, or publish what went wrong on a topic someone"
                    + " subscribes to. Wrapping it in an unchecked exception ends the runtime, as any failure"
                    + " nothing declared does");
        }
        if (!method.getParameters().isEmpty()) {
            TypeMirror payload = method.getParameters().get(0).asType();
            if (payload.getKind() != TypeKind.DECLARED || !((DeclaredType) payload).getTypeArguments().isEmpty()) {
                error(method, "@Subscribe " + where + " takes " + payload + ", which cannot name a channel. A payload"
                        + " is a class or interface with no type arguments: wrap a primitive or a generic in a"
                        + " record, which is also what makes the channel readable");
            }
        }
        List<String> keys = strings(subscribe, "key");
        if (keys.stream().anyMatch(String::isBlank) || keys.size() != new HashSet<>(keys).size()) {
            error(method, "@Subscribe " + where + " filters by the keys " + keys + ", which has a blank or a repeated"
                    + " one. Name each key it is handed once, or leave the filter out to be handed every key");
        }
    }

    // --- @Job, @Source -----------------------------------------------------------------------------------------

    /** A job: a final, static class with final fields and one run method, its request and reply crossing a lane. */
    void job(TypeElement type) {
        if (!shape(type, "@Job")) {
            return;
        }
        String lane = string(find(type, JOB), "lane");
        if (!lane.isEmpty() && !lane.equals("<jobs>")) {
            lane("@Job " + Reader.simple(type), type, lane, "vexel-job-<lane>", "run on the shared job lane");
        }
        run(type, false);
    }

    /**
     * A source is a job that sends while it runs: held to everything a job is, except that its {@code run} may take a
     * {@code Closer} after the request and must return a reply, since a run's end is always news.
     */
    void source(TypeElement type) {
        if (has(type, DESTINATION)) {
            return;     // a connection read and written: its run takes the connection, which the Reader checks
        }
        if (shape(type, "@Source")) {
            run(type, true);
        }
    }

    /** A final, static class with final fields: whether it is a class at all, so the rest can be asked. */
    private boolean shape(TypeElement type, String kind) {
        String name = Reader.simple(type);
        if (type.getKind() != ElementKind.CLASS) {
            error(type, kind + " " + name + " is not a class. A job is constructed by the wiring and holds no state, so"
                    + " it is a final class whose run method is the work");
            return false;
        }
        if (!type.getModifiers().contains(Modifier.FINAL)) {
            error(type, kind + " " + name + " is not final. A job holds no mutable state, and a subclass could add"
                    + " some the checks never see");
        }
        if (type.getNestingKind() == NestingKind.MEMBER && !type.getModifiers().contains(Modifier.STATIC)) {
            error(type, kind + " " + name + " is an inner class, so constructing it needs an instance of the class"
                    + " around it, and it would hold that instance. Make it static, or top-level");
        }
        for (Element e : type.getEnclosedElements()) {
            if (e.getKind() == ElementKind.FIELD && !e.getModifiers().contains(Modifier.STATIC)
                    && !e.getModifiers().contains(Modifier.FINAL)) {
                error(e, kind + " " + name + " has the field " + e.getSimpleName() + ", which is not final. Two"
                        + " requests may run at once on the job lane, so a job holds no state that changes: keep it in"
                        + " the part that sent the request, and carry what the job needs in the request");
            }
        }
        return true;
    }

    /** Its one run method's shape, when it has exactly one (the Reader says so when it has none). */
    private void run(TypeElement type, boolean source) {
        String kind = source ? "@Source" : "@Job";
        List<ExecutableElement> runs = new ArrayList<>();
        for (Element e : type.getEnclosedElements()) {
            if (e.getKind() == ElementKind.METHOD && e.getSimpleName().contentEquals("run")
                    && !e.getModifiers().contains(Modifier.PRIVATE) && !e.getModifiers().contains(Modifier.STATIC)) {
                runs.add((ExecutableElement) e);
            }
        }
        if (runs.size() > 1) {
            error(type, kind + " " + Reader.simple(type) + " has " + runs.size() + " run methods, and must have exactly"
                    + " one: an instance method taking the request and returning the reply" + (source
                    ? ", which says why the run ended" : ", or void for a job run only for its effect"));
        }
        if (runs.size() != 1) {
            return;
        }
        ExecutableElement run = runs.get(0);
        String where = where(run);
        int parameters = run.getParameters().size();
        if (source && parameters == 2 && !closer(run.getParameters().get(1))) {
            error(run, where + " takes " + run.getParameters().get(1).getSimpleName() + " after its request, and the"
                    + " only thing a source's run takes there is a Closer: what it hands the runtime to close when the"
                    + " run is stopped");
        }
        if (parameters < 1 || parameters > (source ? 2 : 1)) {
            error(run, where + " takes " + parameters + " parameters, and must take " + (source
                    ? "the request, whose type names the channel it arrives on, and may take a Closer after it"
                    : "exactly one: the request, whose type names the channel it arrives on"));
        } else {
            message(run, "request", run.getParameters().get(0).asType());
        }
        if (source && run.getReturnType().getKind() == TypeKind.VOID) {
            error(run, where + " returns nothing. A source's run returns why it ended, stopped, went away or failed,"
                    + " carrying what the caller needs to tell which run it was: a run's end is always news");
        }
        if (!run.getThrownTypes().isEmpty()) {
            error(run, where + " declares " + run.getThrownTypes() + ". A failure a job expects is part of its reply,"
                    + " a field the subscriber has to read; anything else that escapes ends the runtime. Catch it"
                    + " here and answer with it");
        }
        if (run.getReturnType().getKind() != TypeKind.VOID) {
            message(run, "reply", run.getReturnType());
        }
    }

    /** A job's request or reply: a class with no type arguments that can cross a lane as itself (T2.4). */
    private void message(ExecutableElement run, String what, TypeMirror type) {
        String where = where(run);
        if (type.getKind() != TypeKind.DECLARED || !((DeclaredType) type).getTypeArguments().isEmpty()) {
            error(run, where + "'s " + what + " is " + type + ", which cannot name a channel. A message is a class or"
                    + " interface with no type arguments: wrap it in a record");
            return;
        }
        String why = Shareable.crossing(type, trust);
        if (why != null) {
            error(run, "T2.4: " + where + "'s " + what + " is " + type + ", and it cannot cross a lane as itself: "
                    + why + ". Requests and replies cross between the sender's lane and the job lane, so they are"
                    + " deeply immutable: primitives, strings, enums, records and final classes of those, and lists,"
                    + " sets and maps of those");
        }
    }

    private static boolean closer(VariableElement parameter) {
        return parameter.asType() instanceof DeclaredType d && d.asElement() instanceof TypeElement t
                && t.getQualifiedName().contentEquals(CLOSER);
    }

    // --- reading annotations ---------------------------------------------------------------------------------

    private static AnnotationMirror find(Element e, String annotation) {
        for (AnnotationMirror a : e.getAnnotationMirrors()) {
            if (a.getAnnotationType().asElement() instanceof TypeElement t
                    && t.getQualifiedName().contentEquals(annotation)) {
                return a;
            }
        }
        return null;
    }

    private static boolean has(Element e, String annotation) {
        return find(e, annotation) != null;
    }

    private static Object value(AnnotationMirror a, String member) {
        if (a == null) {
            return null;
        }
        for (var entry : a.getElementValues().entrySet()) {
            if (entry.getKey().getSimpleName().contentEquals(member)) {
                return entry.getValue().getValue();
            }
        }
        return null;
    }

    private static String string(AnnotationMirror a, String member) {
        Object v = value(a, member);
        return v == null ? "" : v.toString();
    }

    private static List<String> strings(AnnotationMirror a, String member) {
        List<String> out = new ArrayList<>();
        Object v = value(a, member);
        if (v instanceof List<?> list) {
            for (Object o : list) {
                out.add(((AnnotationValue) o).getValue().toString());
            }
        } else if (v instanceof String s) {
            out.add(s);
        }
        return out;
    }

    private static List<TypeMirror> types(AnnotationMirror a, String member) {
        List<TypeMirror> out = new ArrayList<>();
        Object v = value(a, member);
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (((AnnotationValue) o).getValue() instanceof TypeMirror t) {
                    out.add(t);
                }
            }
        } else if (v instanceof TypeMirror t) {
            out.add(t);
        }
        return out;
    }

    private static String where(ExecutableElement method) {
        return Reader.simple(method.getEnclosingElement()) + "." + method.getSimpleName();
    }

    private void error(Element element, String message) {
        messager.printMessage(Diagnostic.Kind.ERROR, message, element);
    }
}
