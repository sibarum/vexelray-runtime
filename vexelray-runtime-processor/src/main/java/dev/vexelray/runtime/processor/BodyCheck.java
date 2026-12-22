// Copied from vexelray-framework 3aded73:vexelray-framework-processor/src/main/java/dev/vexelray/framework/processor/StepCheck.java
// Departs: the generic half. Kept: the body reader (its effect tables, the ANALYZE listener, helper following, the
// Body scanner), ledger steps with T4.5's @Publishes check and its converse, and a component's deliveries (T5.8). Cut,
// as the GUI's: @Draw bodies, display functions handed to the widget library, and handlers handed to Gui. Added: a
// @Derive method (bindings plan §2.4, B2) and a @Changed hook's write-back note (BQ5). Errors go to javac's Trees, not
// Report.
package dev.vexelray.runtime.processor;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.SynchronizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TaskEvent;
import com.sun.source.util.TaskListener;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.annotation.processing.ProcessingEnvironment;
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
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Reads Java bodies after javac has analyzed them, and refuses what is certainly wrong in one, each kind of body held to
 * its own rules:
 *
 * <ul>
 *   <li><b>A ledger's step</b>, declared on an atchung {@code Ledger.Builder} (vexelray-framework's
 *       {@code docs/plans/chains.md}, rule 4 and design F): it sees only its state, its arguments and its {@code Out}.
 *       A capture (a local from outside it, the enclosing object's fields or methods), a static field written or read
 *       when not final, a volatile field, a lock, and any listed effect are refused. What it sends through its
 *       {@code Out} is held to {@code @Publishes} (T4.5, below).</li>
 *   <li><b>A component's delivery</b>, a {@code @Subscribe} method of a {@code @Component} ({@code docs/threading.md}
 *       T5.8): it never blocks, never sleeps and never waits for a reply. It owns its part's state, so nothing it
 *       captures is refused; what is refused is an effect that certainly makes its thread wait (disk, the network, a
 *       sleep, a join, a future's {@code get}, a latch, a queue's {@code take}). What waits only while another thread
 *       holds something, or starts a thread without waiting on it, is let through. A function declared in the body is
 *       not read (it may be kept and run later, elsewhere), and a helper is followed only where the call certainly runs
 *       it. A daemon's delivery is not held to it: a daemon's own thread is where blocking work belongs.</li>
 *   <li><b>A {@code @Derive} method</b> (bindings plan §2.4): a pure function of its inputs. Every listed effect, a send,
 *       a write to an {@code Owned}, a lock and shared static state are refused; allocation is allowed.</li>
 * </ul>
 *
 * <p>And it notes a {@code @Changed} hook that writes a state its own class derives from (bindings plan BQ5).
 *
 * <p><b>A list of definite wrongs, never a proof.</b> Java cannot express that a body is safe, so a check that asked for
 * proof would refuse correct code. So this refuses only what no such body does, and lets through what it cannot judge:
 * a call into code it cannot read (a library, an interface, a class analyzed earlier), or a body held in a variable. A
 * method a body calls is read the same way when its source is in this compilation.
 *
 * <p><b>What a step sends is declared</b> (T4.5). A part's other sends are its constructor's {@code Sender}s, which the
 * wiring reads; a step sends through its {@code Out}, which no constructor shows, so the class that declares the step
 * lists what it sends in {@code @Publishes}. Each {@code out.send(topic, message)} a step reaches is held to the list,
 * the union of {@code @Publishes} on the class that declares the step, its methods, and each class enclosing it. Only a
 * part's steps are held to it (a step in a class that is no {@code @Component} and lists nothing is a test's or a
 * library's), and a send whose payload is a type variable, a wildcard or raw is let through. <b>The converse is a
 * warning, and only where it is certain</b>: a payload a component lists on itself that none of its steps sends, said
 * only when its steps are certainly its only way to send (its constructors take nothing but an {@code Inbox} and
 * {@code Sender}s, its {@code Inbox} goes only into {@code Ledger.Builder.build}, a builder never leaves its locals, and
 * every step's body was read).
 *
 * <p><b>When it reads: after javac has attributed a class, never while annotations are processed.</b> Asking javac what
 * a name means in a tree it has not attributed makes it attribute the class there and then, and attribution rewrites
 * trees in place. So the check listens for each class's {@code ANALYZE} event, after flow analysis and before
 * desugaring. A helper in a class analyzed earlier has since been desugared, so a call into one is not read. Under a
 * compiler without javac's tree API there is nothing to read, and nothing is refused.
 */
public final class BodyCheck implements TaskListener {

    private static final String DERIVE = Reader.DERIVE;
    private static final String CHANGED = Reader.CHANGED;
    private static final String OWNED = Reader.OWNED;
    private static final String COMPONENT = Reader.COMPONENT;
    private static final String SUBSCRIBE = Reader.SUBSCRIBE;
    private static final String PUBLISHES = Reader.PUBLISHES;
    private static final String BUILDER = "sibarum.atchung.Ledger.Builder";
    private static final String OUT = "sibarum.atchung.Out";
    private static final String INBOX = "sibarum.atchung.Inbox";
    private static final String TOPIC = Reader.TOPIC;
    private static final String SENDER = "sibarum.atchung.Sender";

    /** What an effect is, said in the error, and whether it certainly makes its thread wait, which is all T5.8 asks. */
    private enum Effect {
        IO("does I/O", true),
        NETWORK("goes to the network", true),
        /** A call whose purpose is to wait for another thread or the clock: a sleep, a join, a future, a latch. */
        BLOCKS("blocks its thread", true),
        /** A lock, a semaphore's permit, a bounded queue's room: it waits only while another thread holds it. */
        CONTENDS("waits whenever another thread holds what it asks for", false),
        /** A notify, a yield: it touches another thread's schedule and never waits itself. */
        SIGNALS("coordinates with another thread", false),
        THREAD("starts work on another thread", false),
        EXIT("ends the process", false),
        PROCESS("starts a process", false);

        final String what;
        final boolean blocking;

        Effect(String what, boolean blocking) {
            this.what = what;
            this.blocking = blocking;
        }
    }

    /** "*" is every method and constructor of the type; "<init>" is its constructors. */
    private static final Map<String, Map<String, Effect>> EFFECTS = new HashMap<>();

    /** Packages every type of which is an effect. */
    private static final Map<String, Effect> PACKAGES = Map.of(
            "java.nio.channels", Effect.IO,
            "java.net.http", Effect.NETWORK);

    /** {@code java.io.File}'s methods that only read the path, not the disk. */
    private static final Set<String> PURE_FILE = Set.of("<init>", "getName", "getPath", "getParent",
            "getParentFile", "isAbsolute", "getAbsolutePath", "getAbsoluteFile", "toPath", "toString", "equals",
            "hashCode", "compareTo", "toURI");

    /** The loggers a body run in every frame may not call: a log line there is a cost, enabled or not (D9). */
    private static final Set<String> LOGGERS = Set.of("sibarum.probe.Log", "java.util.logging.Logger",
            "java.lang.System.Logger", "org.slf4j.Logger", "org.apache.logging.log4j.Logger");

    /** Whether {@code type}, or any of its supertypes, is one of {@code names}. */
    private boolean is(TypeElement type, Set<String> names) {
        if (names.contains(type.getQualifiedName().toString())) {
            return true;
        }
        for (TypeMirror sup : types.directSupertypes(type.asType())) {
            if (sup instanceof DeclaredType d && d.asElement() instanceof TypeElement t && is(t, names)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code type} is declared in {@code pkg} or a package under it. */
    private static boolean inPackage(TypeElement type, String pkg) {
        Element at = type;
        while (at != null && at.getKind() != ElementKind.PACKAGE) {
            at = at.getEnclosingElement();
        }
        String name = at == null ? "" : at.toString();
        return name.equals(pkg) || name.startsWith(pkg + ".");
    }

    /** What sends a message or writes a bound state, by type: what a derivation may not call. */
    private static final Map<String, Set<String>> SENDS = Map.of(
            SENDER, Set.of("send"),
            "dev.vexelray.runtime.link.PeerSender", Set.of("send", "sendAll", "close"),
            OUT, Set.of("send", "result", "resume"),
            "sibarum.atchung.Atchung", Set.of("publish"),
            OWNED, Set.of("set", "update"));

    static {
        all(Effect.IO, "java.io.FileInputStream", "java.io.FileOutputStream", "java.io.FileReader",
                "java.io.FileWriter", "java.io.RandomAccessFile", "java.io.Console", "java.nio.file.Files");
        all(Effect.NETWORK, "java.net.Socket", "java.net.ServerSocket", "java.net.DatagramSocket",
                "java.net.MulticastSocket", "java.net.URLConnection", "java.net.HttpURLConnection");
        some(Effect.NETWORK, "java.net.URL", "openConnection", "openStream", "getContent");
        some(Effect.NETWORK, "java.net.InetAddress", "getByName", "getAllByName", "getLocalHost");
        some(Effect.IO, "java.nio.file.Path", "toRealPath", "register");
        some(Effect.EXIT, "java.lang.System", "exit");
        some(Effect.EXIT, "java.lang.Runtime", "exit", "halt");
        some(Effect.PROCESS, "java.lang.Runtime", "exec");
        some(Effect.PROCESS, "java.lang.ProcessBuilder", "start");
        some(Effect.BLOCKS, "java.lang.Process", "waitFor");
        some(Effect.THREAD, "java.lang.Thread", "<init>", "start", "ofVirtual", "ofPlatform",
                "startVirtualThread", "setDaemon", "setPriority", "interrupt", "stop", "suspend", "resume");
        some(Effect.BLOCKS, "java.lang.Thread", "sleep", "join");
        some(Effect.SIGNALS, "java.lang.Thread", "yield", "onSpinWait");
        some(Effect.BLOCKS, "java.lang.Object", "wait");
        some(Effect.SIGNALS, "java.lang.Object", "notify", "notifyAll");
        some(Effect.BLOCKS, "java.util.concurrent.Future", "get");
        some(Effect.BLOCKS, "java.util.concurrent.CompletableFuture", "join");
        some(Effect.THREAD, "java.util.concurrent.CompletableFuture", "runAsync", "supplyAsync");
        some(Effect.BLOCKS, "java.util.concurrent.CountDownLatch", "await");
        some(Effect.BLOCKS, "java.util.concurrent.CyclicBarrier", "await");
        some(Effect.CONTENDS, "java.util.concurrent.Semaphore", "acquire", "acquireUninterruptibly");
        some(Effect.BLOCKS, "java.util.concurrent.BlockingQueue", "take");
        some(Effect.CONTENDS, "java.util.concurrent.BlockingQueue", "put");
        some(Effect.BLOCKS, "java.util.concurrent.Exchanger", "exchange");
        some(Effect.BLOCKS, "java.util.concurrent.Phaser", "arriveAndAwaitAdvance", "awaitAdvance",
                "awaitAdvanceInterruptibly");
        some(Effect.CONTENDS, "java.util.concurrent.locks.Lock", "lock", "lockInterruptibly", "tryLock");
        some(Effect.BLOCKS, "java.util.concurrent.locks.Condition", "await", "awaitNanos", "awaitUninterruptibly",
                "awaitUntil");
        some(Effect.THREAD, "java.util.concurrent.Executor", "execute");
        some(Effect.THREAD, "java.util.concurrent.ExecutorService", "submit", "invokeAll", "invokeAny");
        all(Effect.THREAD, "java.util.concurrent.Executors");
    }

    private static void all(Effect effect, String... types) {
        for (String t : types) {
            EFFECTS.computeIfAbsent(t, k -> new HashMap<>()).put("*", effect);
        }
    }

    private static void some(Effect effect, String type, String... methods) {
        Map<String, Effect> m = EFFECTS.computeIfAbsent(type, k -> new HashMap<>());
        for (String name : methods) {
            m.put(name, effect);
        }
    }

    private final Trees trees;
    private final Types types;
    /** Where something was said, so a helper two bodies reach is reported once. */
    private final Set<Tree> said = new HashSet<>();
    /** The top-level classes analyzed so far: each is desugared after its event, so none is read again. */
    private final Set<TypeElement> analyzed = new HashSet<>();
    /** The top-level class being read, whose trees are attributed and not yet desugared. */
    private TypeElement current;
    /** What the steps of the top-level class being read send, for the converse. */
    private Sent sent;
    /** The methods the deliveries of the top-level class being read have reached, shared so each is said once. */
    private Set<Element> delivered;

    private BodyCheck(Trees trees, Types types) {
        this.trees = trees;
        this.types = types;
    }

    /**
     * Listen to this compilation, to read each class once javac has analyzed it. Does nothing under a compiler whose
     * trees cannot be read: then nothing is refused.
     */
    static void install(ProcessingEnvironment env) {
        try {
            BodyCheck check = new BodyCheck(Trees.instance(env), env.getTypeUtils());
            JavacTask.instance(env).addTaskListener(check);
            INSTALLED.put(env, check);
        } catch (IllegalArgumentException notJavac) {
            // Not javac: no trees to read.
        }
    }

    /** A class analyzed: check its steps, deliveries, derivations and hooks, then what its components list and never send. */
    @Override
    public void finished(TaskEvent event) {
        if (event.getKind() != TaskEvent.Kind.ANALYZE || event.getTypeElement() == null) {
            return;
        }
        TreePath path = trees.getPath(event.getTypeElement());
        current = event.getTypeElement();
        List<TypeElement> listing = new ArrayList<>();
        listing(current, listing);
        sent = new Sent(!listing.isEmpty());
        delivered = new HashSet<>();
        try {
            if (path != null) {
                new Finder(path.getCompilationUnit()).scan(path, null);
                if (sent.certain) {
                    for (TypeElement component : listing) {
                        unsent(component, path.getCompilationUnit());
                    }
                }
            }
            read(current);
            for (Watcher w : watchers) {
                w.analyzed(current, bodies);
            }
        } finally {
            analyzed.add(current);
            current = null;
            sent = null;
            delivered = null;
        }
    }

    /** Each derivation and each {@code @Changed} hook declared in {@code type} or a class it nests. */
    private void read(TypeElement type) {
        Set<String> derivedFrom = new HashSet<>();
        for (ExecutableElement m : ElementFilter.methodsIn(type.getEnclosedElements())) {
            if (has(m, DERIVE)) {
                for (VariableElement p : m.getParameters()) {
                    derivedFrom.add(erased(p.asType()));
                }
                follow(Subject.derive(Reader.simple(type) + "." + m.getSimpleName() + "()"), m, new HashSet<>());
            }
        }
        for (ExecutableElement m : ElementFilter.methodsIn(type.getEnclosedElements())) {
            if (has(m, CHANGED) && !derivedFrom.isEmpty()) {
                writesBack(type, m, derivedFrom);
            }
        }
        for (TypeElement nested : ElementFilter.typesIn(type.getEnclosedElements())) {
            read(nested);
        }
    }

    // ------------------------------------------------------------------ BQ5: a @Changed hook writing back

    /**
     * Note each {@code Owned<T>} write in {@code hook}'s own body where {@code T} is a state its class derives from: a
     * feedback loop in disguise, allowed and paced by the part's next batch (bindings plan BQ5), and said so that it is
     * not a surprise.
     */
    private void writesBack(TypeElement type, ExecutableElement hook, Set<String> derivedFrom) {
        TreePath path = trees.getPath(hook);
        if (path == null || !(path.getLeaf() instanceof MethodTree tree) || tree.getBody() == null) {
            return;
        }
        CompilationUnitTree unit = path.getCompilationUnit();
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                Element e = trees.getElement(getCurrentPath());
                if (e instanceof ExecutableElement m && SENDS.get(OWNED).contains(m.getSimpleName().toString())
                        && call.getMethodSelect() instanceof MemberSelectTree select) {
                    TypeMirror receiver = trees.getTypeMirror(new TreePath(getCurrentPath(), select.getExpression()));
                    if (receiver instanceof DeclaredType d && isClass(d, OWNED) && d.getTypeArguments().size() == 1) {
                        String state = erased(d.getTypeArguments().get(0));
                        if (derivedFrom.contains(state) && said.add(call)) {
                            trees.printMessage(Diagnostic.Kind.NOTE, "@Changed " + Reader.simple(type) + "."
                                    + hook.getSimpleName() + "() writes " + simpleName(state) + ", which "
                                    + Reader.simple(type) + " derives from: a feedback loop, published at the end of"
                                    + " its next batch and paced by it (bindings plan BQ5)", call, unit);
                        }
                    }
                }
                return super.visitMethodInvocation(call, unused);
            }
        }.scan(path, null);
    }

    // ------------------------------------------------------------------ T4.5: what a step sends is declared

    /**
     * What the steps of one top-level class send, and whether that is all they can: the converse is said only while
     * {@link #certain} holds, and is not looked for at all ({@link #wanted} false) when no component there lists a
     * payload.
     */
    private static final class Sent {
        final boolean wanted;
        boolean certain = true;
        /** Each class around a step, to the payloads (by channel name) the step sends. */
        final Map<TypeElement, Set<String>> by = new HashMap<>();

        Sent(boolean wanted) {
            this.wanted = wanted;
        }

        /** Something a step may send through, or a step may be declared by, that the check cannot read. */
        void unsure() {
            certain = false;
        }
    }

    /**
     * What a step is held to: the payloads listed on the classes around its declaration, which class to tell the author
     * to list a payload on, and whether it is held at all (a part's step), with the classes its sends are recorded
     * against for the converse.
     */
    private record Sends(boolean checked, Set<String> declared, TypeElement listOn, List<TypeElement> around) {
        static final Sends NONE = new Sends(false, Set.of(), null, List.of());
    }

    /** What a step declared at {@code at} is held to: see {@link Sends}. */
    private Sends sends(TreePath at) {
        List<TypeElement> around = new ArrayList<>();
        for (TreePath p = at; p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof ClassTree && trees.getElement(p) instanceof TypeElement t) {
                around.add(t);
            }
        }
        Set<String> declared = new HashSet<>();
        TypeElement component = null;
        TypeElement listing = null;
        for (TypeElement t : around) {
            boolean lists = listed(t, declared);
            for (Element member : t.getEnclosedElements()) {
                lists |= member.getKind() == ElementKind.METHOD && listed(member, declared);
            }
            if (component == null && has(t, COMPONENT)) {
                component = t;
            }
            if (listing == null && lists) {
                listing = t;
            }
        }
        TypeElement listOn = component != null ? component : listing;
        if (listOn == null) {
            return Sends.NONE;
        }
        return new Sends(true, declared, listOn, around);
    }

    /** Add what {@code @Publishes} on {@code e} lists to {@code into}; @return whether it lists anything. */
    private boolean listed(Element e, Set<String> into) {
        List<TypeMirror> listed = publishes(e);
        for (TypeMirror payload : listed) {
            if (element(payload) != null) {
                into.add(channel(payload));
            }
        }
        return !listed.isEmpty();
    }

    /** The {@code @Components} in {@code type} and the types it declares that list payloads on themselves. */
    private void listing(TypeElement type, List<TypeElement> into) {
        if (has(type, COMPONENT) && has(type, PUBLISHES)) {
            into.add(type);
        }
        for (Element member : type.getEnclosedElements()) {
            if (member instanceof TypeElement nested) {
                listing(nested, into);
            }
        }
    }

    /**
     * Warn of each payload {@code component} lists on itself that none of its steps sends, when its steps are certainly
     * its only way to send. Called only while every step of its top-level class was read.
     */
    private void unsent(TypeElement component, CompilationUnitTree unit) {
        Set<String> sends = sent.by.get(component);
        if (sends == null) {
            return;     // no step of its own: it sends some other way, or not yet
        }
        Set<String> senders = new HashSet<>();
        for (Element member : component.getEnclosedElements()) {
            if (member.getKind() != ElementKind.CONSTRUCTOR) {
                continue;
            }
            for (VariableElement p : ((ExecutableElement) member).getParameters()) {
                TypeMirror type = p.asType();
                if (isClass(type, SENDER) && type instanceof DeclaredType d && d.getTypeArguments().size() == 1
                        && element(d.getTypeArguments().get(0)) != null) {
                    senders.add(channel(d.getTypeArguments().get(0)));
                } else if (!isClass(type, INBOX)) {
                    return;     // a Timer, or a value provided: something else may send for it
                }
            }
        }
        AnnotationMirror publishes = find(component, PUBLISHES);
        Tree at = trees.getTree(component, publishes);
        for (TypeMirror payload : publishes(component)) {
            TypeElement type = element(payload);
            if (type == null || sends.contains(channel(payload)) || senders.contains(channel(payload))) {
                continue;
            }
            String name = Reader.simple(type);
            String message = "T4.5: @Publishes on " + Reader.simple(component) + " lists " + name + ", and no step of "
                    + Reader.simple(component) + " sends it, and nothing else of it can, so the graph draws a send"
                    + " that never happens: take " + name + " out of @Publishes, or send it from the step that should";
            if (at != null) {
                trees.printMessage(Diagnostic.Kind.WARNING, message, at, unit);
            } else {
                trees.printMessage(Diagnostic.Kind.WARNING, message, trees.getTree(component), unit);
            }
        }
    }

    /** Whether {@code m} is {@code Out.send(topic, message)}. */
    private static boolean isSend(ExecutableElement m) {
        return m.getSimpleName().contentEquals("send") && m.getParameters().size() == 2
                && m.getEnclosingElement() instanceof TypeElement owner && owner.getQualifiedName().contentEquals(OUT);
    }

    /** Whether {@code m} is one of {@code Out}'s own methods, or takes an {@code Out}. */
    private static boolean takesOut(ExecutableElement m) {
        if (m.getEnclosingElement() instanceof TypeElement owner && owner.getQualifiedName().contentEquals(OUT)) {
            return true;
        }
        for (VariableElement p : m.getParameters()) {
            if (isClass(p.asType(), OUT)) {
                return true;
            }
        }
        return false;
    }

    /** Finds the {@code step(name, body)} calls and the components' deliveries in one compilation unit. */
    private final class Finder extends TreePathScanner<Void, Void> {
        private final CompilationUnitTree unit;

        Finder(CompilationUnitTree unit) {
            this.unit = unit;
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
            Element m = trees.getElement(getCurrentPath());
            if (m instanceof ExecutableElement method && method.getSimpleName().contentEquals("step")
                    && method.getEnclosingElement() instanceof TypeElement owner
                    && owner.getQualifiedName().contentEquals(BUILDER) && call.getArguments().size() == 2) {
                String name = call.getArguments().get(0) instanceof LiteralTree lit && lit.getValue() instanceof String s
                        ? s : "?";
                ExpressionTree body = call.getArguments().get(1);
                TreePath at = new TreePath(getCurrentPath(), body);
                Subject step = Subject.step(name, sends(getCurrentPath()));
                for (TypeElement t : step.sends().around()) {
                    sent.by.computeIfAbsent(t, k -> new HashSet<>());
                }
                if (body instanceof LambdaExpressionTree) {
                    new Body(step, unit, false, new HashSet<>()).scan(at, null);
                } else if (!(body instanceof MemberReferenceTree ref
                        && named(step, trees.getElement(at), ref, unit, new HashSet<>()))) {
                    sent.unsure();      // a body held in a variable, or one whose source is not here
                }
            }
            return super.visitMethodInvocation(call, unused);
        }

        /** A builder taken as a parameter came from somewhere else, where more steps may be declared on it. */
        @Override
        public Void visitVariable(VariableTree v, Void unused) {
            if (sent.wanted && trees.getElement(getCurrentPath()) instanceof VariableElement e
                    && (e.getKind() == ElementKind.PARAMETER || e.getKind() == ElementKind.FIELD)
                    && isClass(e.asType(), BUILDER)) {
                sent.unsure();
            }
            return super.visitVariable(v, unused);
        }

        /** Every expression, while the converse is still sure: whether a builder or an inbox goes out of sight. */
        @Override
        public Void scan(Tree tree, Void unused) {
            if (sent.wanted && sent.certain && tree instanceof ExpressionTree && getCurrentPath() != null) {
                escapes(new TreePath(getCurrentPath(), tree));
            }
            return super.scan(tree, unused);
        }

        /**
         * A {@code Ledger.Builder} used other than as the receiver of its own methods, a discarded result or a local's
         * value, or an {@code Inbox} used other than as {@code build}'s argument: either may carry steps or sends to code
         * this does not read, so the converse is not said.
         */
        private void escapes(TreePath at) {
            if (trees.getElement(at) instanceof TypeElement) {
                return;     // a type's name, as in a declaration or an import
            }
            TypeMirror type = trees.getTypeMirror(at);
            Tree leaf = at.getLeaf();
            Tree parent = at.getParentPath().getLeaf();
            if (isClass(type, BUILDER)) {
                boolean kept = (parent instanceof MemberSelectTree s && s.getExpression() == leaf)
                        || parent instanceof ExpressionStatementTree
                        || (parent instanceof VariableTree
                        && trees.getElement(at.getParentPath()).getKind() == ElementKind.LOCAL_VARIABLE);
                if (!kept) {
                    sent.unsure();
                }
            } else if (isClass(type, INBOX)) {
                boolean built = parent instanceof MethodInvocationTree call && call.getArguments().contains(leaf)
                        && trees.getElement(at.getParentPath()) instanceof ExecutableElement m
                        && m.getSimpleName().contentEquals("build")
                        && m.getEnclosingElement() instanceof TypeElement owner
                        && owner.getQualifiedName().contentEquals(BUILDER);
                if (!built) {
                    sent.unsure();
                }
            }
        }

        /** A {@code @Subscribe} method of a {@code @Component}: read for what blocks (T5.8). */
        @Override
        public Void visitMethod(MethodTree tree, Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement method && tree.getBody() != null
                    && has(method, SUBSCRIBE) && has(method.getEnclosingElement(), COMPONENT)) {
                delivered.add(method);
                new Body(Subject.delivery("@Subscribe " + where(method)), unit, true, delivered)
                        .scan(getCurrentPath(), null);
            }
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement method && tree.getBody() != null
                    && has(method, Reader.GIVES)) {
                new Given(method, unit).scan(getCurrentPath(), null);
            }
            return super.visitMethod(tree, unused);
        }
    }

    /**
     * Holds a flow's step to its {@code @Gives} (flows plan §7.11): an {@code out.result(...)} in it, or for a step that
     * takes no {@code Out}, a {@code return}, of a type that is certainly none of those listed. A type some listed one
     * is a subtype of may be that one, so it passes.
     */
    private final class Given extends TreePathScanner<Void, Void> {
        private final ExecutableElement method;
        private final CompilationUnitTree unit;
        private final List<TypeMirror> listed;
        private final boolean ledger;

        Given(ExecutableElement method, CompilationUnitTree unit) {
            this.method = method;
            this.unit = unit;
            this.listed = listed(find(method, Reader.GIVES));
            this.ledger = method.getParameters().stream().anyMatch(p -> isClass(p.asType(), OUT));
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
            if (ledger && call.getArguments().size() == 1
                    && trees.getElement(getCurrentPath()) instanceof ExecutableElement m
                    && m.getSimpleName().contentEquals("result")
                    && m.getEnclosingElement() instanceof TypeElement owner
                    && owner.getQualifiedName().contentEquals(OUT)) {
                given(new TreePath(getCurrentPath(), call.getArguments().get(0)));
            }
            return super.visitMethodInvocation(call, unused);
        }

        @Override
        public Void visitReturn(com.sun.source.tree.ReturnTree r, Void unused) {
            if (!ledger && r.getExpression() != null) {
                given(new TreePath(getCurrentPath(), r.getExpression()));
            }
            return super.visitReturn(r, unused);
        }

        /** A lambda's returns are its own. */
        @Override
        public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
            return ledger ? super.visitLambdaExpression(lambda, unused) : null;
        }

        /** And so are a local class's. */
        @Override
        public Void visitClass(com.sun.source.tree.ClassTree type, Void unused) {
            return null;
        }

        private void given(TreePath at) {
            if (at.getLeaf() instanceof com.sun.source.tree.ParenthesizedTree p) {
                given(new TreePath(at, p.getExpression()));
                return;
            }
            if (at.getLeaf() instanceof com.sun.source.tree.ConditionalExpressionTree c) {
                given(new TreePath(at, c.getTrueExpression()));
                given(new TreePath(at, c.getFalseExpression()));
                return;
            }
            TypeMirror type = trees.getTypeMirror(at);
            TypeElement is = element(type);
            if (is == null || dev.vexelray.runtime.model.Flow.FAILURES.contains(is.getQualifiedName().toString())) {
                return;     // null, or a type this cannot name; atchung's failures are outcomes of any step
            }
            for (TypeMirror t : listed) {
                if (isClass(t, "java.lang.Object") || types.isAssignable(types.erasure(t), types.erasure(type))
                        || types.isAssignable(types.erasure(type), types.erasure(t))) {
                    return;
                }
            }
            if (said.add(at.getLeaf())) {
                String name = Reader.simple(is);
                trees.printMessage(Diagnostic.Kind.ERROR, "step '" + method.getSimpleName() + "' gives " + name
                        + ", and its @Gives does not list it, so a flow's next link is checked without it: add " + name
                        + ".class to @Gives on " + method.getSimpleName(), at.getLeaf(), unit);
            }
        }
    }

    /**
     * A step written as a method reference: a bound receiver is a capture; the method's body is read if it is here.
     *
     * @return whether its body was read
     */
    private boolean named(Subject step, Element target, MemberReferenceTree ref, CompilationUnitTree unit,
                          Set<Element> seen) {
        if (!(target instanceof ExecutableElement method)) {
            return false;
        }
        boolean isStatic = method.getModifiers().contains(Modifier.STATIC);
        Element qualifier = trees.getElement(new TreePath(trees.getPath(unit, ref), ref.getQualifierExpression()));
        boolean unbound = qualifier != null && (qualifier.getKind().isClass() || qualifier.getKind().isInterface());
        if (!isStatic && !unbound) {
            if (said.add(ref)) {
                trees.printMessage(Diagnostic.Kind.ERROR, step.name() + " is a method reference on an object, "
                        + ref.getQualifierExpression() + ", so it captures it. " + step.rule() + ": declare the step"
                        + " as a static method, or keep what it needs in the ledger's state.", ref, unit);
            }
            return false;
        }
        return follow(step, method, seen);
    }

    // ------------------------------------------------------------------ following a body

    /**
     * Read {@code method}'s body as part of {@code subject}'s, if its source is in this compilation.
     *
     * @return whether it was read, now or before
     */
    private boolean follow(Subject subject, ExecutableElement method, Set<Element> seen) {
        if (subject.holds().exact() && overridable(method)) {
            return false;   // what runs may be an override this cannot see
        }
        if (!seen.add(method)) {
            return true;
        }
        TypeElement top = topLevel(method);
        if (top != topLevel(current) && analyzed.contains(top)) {
            return false;   // desugared since it was analyzed: what is there now is not the source
        }
        TreePath path = trees.getPath(method);
        if (path == null || !(path.getLeaf() instanceof MethodTree tree) || tree.getBody() == null) {
            return false;
        }
        boolean hasThis = !method.getModifiers().contains(Modifier.STATIC);
        new Body(subject, path.getCompilationUnit(), hasThis, seen).scan(path, null);
        return true;
    }

    /**
     * Whether a call to {@code method} may run another body than its own: an instance method that is not private or
     * final, in a class that is neither final nor anonymous (a record, and an enum without constant bodies, are final).
     */
    private static boolean overridable(ExecutableElement method) {
        Set<Modifier> m = method.getModifiers();
        if (method.getKind() != ElementKind.METHOD || m.contains(Modifier.STATIC) || m.contains(Modifier.PRIVATE)
                || m.contains(Modifier.FINAL)) {
            return false;
        }
        return !(method.getEnclosingElement() instanceof TypeElement owner)
                || !(owner.getModifiers().contains(Modifier.FINAL) || owner.getNestingKind() == NestingKind.ANONYMOUS);
    }

    /** Reads one body: the step's, delivery's or derivation's, or a method it reaches. */
    private final class Body extends TreePathScanner<Void, Void> {
        private final Subject subject;
        private final CompilationUnitTree unit;
        /** Whether {@code this} belongs to the body (a method reached on its receiver), so using it captures nothing. */
        private final boolean hasThis;
        private final Set<Element> seen;
        private final Set<Element> locals = new LinkedHashSet<>();

        Body(Subject subject, CompilationUnitTree unit, boolean hasThis, Set<Element> seen) {
            this.subject = subject;
            this.unit = unit;
            this.hasThis = hasThis;
            this.seen = seen;
        }

        @Override
        public Void visitVariable(VariableTree v, Void unused) {
            Element e = trees.getElement(getCurrentPath());
            if (e != null) {
                locals.add(e);
            }
            return super.visitVariable(v, unused);
        }

        @Override
        public Void visitIdentifier(IdentifierTree id, Void unused) {
            if (id.getName().contentEquals("this") || id.getName().contentEquals("super")) {
                if (!hasThis && subject.holds().confined()) {
                    error("uses " + id.getName() + ", so it captures the enclosing object", subject.carry(), id);
                }
                return null;
            }
            Element e = trees.getElement(getCurrentPath());
            if (e == null) {
                return null;
            }
            ElementKind k = e.getKind();
            if (!subject.holds().confined()) {
                if (k == ElementKind.FIELD) {
                    field(e, id, true);
                }
            } else if (k == ElementKind.LOCAL_VARIABLE || k == ElementKind.PARAMETER
                    || k == ElementKind.EXCEPTION_PARAMETER || k == ElementKind.RESOURCE_VARIABLE
                    || k == ElementKind.BINDING_VARIABLE) {
                if (!locals.contains(e)) {
                    error("captures '" + e.getSimpleName() + "' from outside it", subject.carry(), id);
                }
            } else if (k == ElementKind.FIELD || k == ElementKind.ENUM_CONSTANT) {
                field(e, id, true);
            } else if (k == ElementKind.METHOD && !e.getModifiers().contains(Modifier.STATIC) && !hasThis) {
                error("calls " + e.getSimpleName() + "() on the enclosing object, so it captures it", subject.carry(),
                        id);
            }
            return null;
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree select, Void unused) {
            Element e = trees.getElement(getCurrentPath());
            if (e != null && (e.getKind() == ElementKind.FIELD || e.getKind() == ElementKind.ENUM_CONSTANT)) {
                field(e, select, false);
            }
            return super.visitMemberSelect(select, unused);
        }

        /** A field used: static and written, static and not final, volatile, a process stream, or this's. */
        private void field(Element e, Tree at, boolean bare) {
            if (!subject.holds().shared()) {
                return;
            }
            boolean isStatic = e.getModifiers().contains(Modifier.STATIC);
            String name = owner(e) + "." + e.getSimpleName();
            if (e.getModifiers().contains(Modifier.VOLATILE)) {
                error("uses the volatile field " + name + ", which is state another thread changes", subject.carry(),
                        at);
                return;
            }
            if (isStatic) {
                if (written(at)) {
                    error("writes the static field " + name, subject.carry(), at);
                } else if (!e.getModifiers().contains(Modifier.FINAL)) {
                    error("reads the static field " + name + ", which is not final, so another thread may be changing"
                            + " it", "make it a constant, or " + subject.carry(), at);
                } else if (owner(e).equals("java.lang.System") && Set.of("in", "out", "err")
                        .contains(e.getSimpleName().toString())) {
                    error("uses " + name + ", the process's own stream, which does I/O", subject.noEffects(), at);
                }
                return;
            }
            if (bare && !hasThis && subject.holds().confined()) {
                error("uses the field " + e.getSimpleName() + " of the enclosing object, so it captures it",
                        subject.carry(), at);
            }
        }

        /** Whether the tree at the current path is what an assignment, a compound assignment or ++/-- writes. */
        private boolean written(Tree at) {
            Tree parent = getCurrentPath().getParentPath().getLeaf();
            return (parent instanceof AssignmentTree a && a.getVariable() == at)
                    || (parent instanceof CompoundAssignmentTree c && c.getVariable() == at)
                    || (parent instanceof UnaryTree u && u.getExpression() == at
                    && (u.getKind() == Tree.Kind.PREFIX_INCREMENT || u.getKind() == Tree.Kind.POSTFIX_INCREMENT
                    || u.getKind() == Tree.Kind.PREFIX_DECREMENT || u.getKind() == Tree.Kind.POSTFIX_DECREMENT));
        }

        /**
         * A class declared inside the body (anonymous, local, a record) has its own {@code this}: its members are read
         * with it, and with the body's locals. A delivery does not read it ({@link Holds#deferred}).
         */
        @Override
        public Void visitClass(ClassTree type, Void unused) {
            if (!subject.holds().deferred()) {
                return null;
            }
            Body inner = new Body(subject, unit, true, seen);
            inner.locals.addAll(locals);
            for (Tree member : type.getMembers()) {
                inner.scan(new TreePath(getCurrentPath(), member), null);
            }
            return null;
        }

        /** An annotation is not code the body runs. */
        @Override
        public Void visitAnnotation(AnnotationTree annotation, Void unused) {
            return null;
        }

        /** A lambda in the body. A delivery does not read one: it may run now or be kept and run later, elsewhere. */
        @Override
        public Void visitLambdaExpression(LambdaExpressionTree lambda, Void unused) {
            return subject.holds().deferred() ? super.visitLambdaExpression(lambda, unused) : null;
        }

        @Override
        public Void visitSynchronized(SynchronizedTree sync, Void unused) {
            if (subject.holds().confined()) {
                error("takes a lock (synchronized), which can stall its thread", subject.noEffects(), sync);
            }
            return super.visitSynchronized(sync, unused);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
            Element e = trees.getElement(getCurrentPath());
            if (e instanceof ExecutableElement m) {
                if (subject.holds().ledger() && isSend(m)) {
                    send(call);
                } else if (!effect(m, call) && !framed(m, call) && !(subject.holds().quiet() && sends(m, call))
                        && !follow(subject, m, seen) && subject.holds().ledger() && handsOut(call.getArguments())) {
                    sent.unsure();      // an Out handed to code that is not read may send anything
                }
            }
            return super.visitMethodInvocation(call, unused);
        }

        /** Refuse a call that sends a message or writes a bound state; @return whether it was refused. */
        private boolean sends(ExecutableElement m, Tree at) {
            if (!(m.getEnclosingElement() instanceof TypeElement owner)) {
                return false;
            }
            String type = owner.getQualifiedName().toString();
            Set<String> sending = SENDS.get(type);
            if (sending == null || !sending.contains(m.getSimpleName().toString())) {
                return false;
            }
            error("calls " + owner.getSimpleName() + "." + m.getSimpleName() + ", which "
                    + (type.equals(OWNED) ? "writes a bound state" : "sends a message"), subject.silent(), at);
            return true;
        }

        /** {@code out.send(topic, message)}: held to the list of what the step's class publishes (T4.5). */
        private void send(MethodInvocationTree call) {
            TypeMirror topic = trees.getTypeMirror(new TreePath(getCurrentPath(), call.getArguments().get(0)));
            TypeMirror payload = isClass(topic, TOPIC) && ((DeclaredType) topic).getTypeArguments().size() == 1
                    ? ((DeclaredType) topic).getTypeArguments().get(0) : null;
            if (payload == null || payload.getKind() != TypeKind.DECLARED) {
                sent.unsure();      // a type variable, a wildcard or a raw topic: no one channel to hold it to
                return;
            }
            String channel = channel(payload);
            Sends sends = subject.sends();
            for (TypeElement t : sends.around()) {
                sent.by.computeIfAbsent(t, k -> new HashSet<>()).add(channel);
            }
            if (sends.checked() && !sends.declared().contains(channel) && said.add(call)) {
                String name = Reader.simple(element(payload));
                String on = Reader.simple(sends.listOn());
                trees.printMessage(Diagnostic.Kind.ERROR, "T4.5: " + subject.name() + " sends " + name + ", and " + on
                        + " does not list it in @Publishes, so the message graph is missing the send: add " + name
                        + ".class to @Publishes on " + on, call, unit);
            }
        }

        /** Whether any of {@code arguments} is an {@code Out}. */
        private boolean handsOut(List<? extends ExpressionTree> arguments) {
            for (ExpressionTree a : arguments) {
                if (isClass(trees.getTypeMirror(new TreePath(getCurrentPath(), a)), OUT)) {
                    return true;
                }
            }
            return false;
        }

        /** A constructor called: refused if it is an effect; read when its source is here ({@link Holds#exact}). */
        @Override
        public Void visitNewClass(NewClassTree create, Void unused) {
            Element e = trees.getElement(getCurrentPath());
            if (subject.holds().ledger() && handsOut(create.getArguments())) {
                sent.unsure();          // a constructor is not read, and this one is handed the Out
            }
            if (e instanceof ExecutableElement m && !effect(m, create)) {
                if (subject.frame() != null) {
                    error("creates a new " + m.getEnclosingElement().getSimpleName() + ", which allocates in every"
                            + " frame", subject.frame().allocates(), create);
                } else if (subject.holds().exact()) {
                    follow(subject, m, seen);
                }
            }
            return super.visitNewClass(create, unused);
        }

        // ------------------------------------------------------------------ a body run in every frame (D9)

        @Override
        public Void visitNewArray(NewArrayTree create, Void unused) {
            if (subject.frame() != null) {
                error("builds an array, which allocates in every frame", subject.frame().allocates(), create);
            }
            return super.visitNewArray(create, unused);
        }

        @Override
        public Void visitBinary(BinaryTree binary, Void unused) {
            // Once per string built: a + b + c is one, reported at its outermost +.
            if (subject.frame() != null && binary.getKind() == Tree.Kind.PLUS && string() && !constant(binary)
                    && getCurrentPath().getParentPath().getLeaf().getKind() != Tree.Kind.PLUS) {
                error("builds a string, which allocates in every frame", subject.frame().allocates(), binary);
            }
            return super.visitBinary(binary, unused);
        }

        @Override
        public Void visitCompoundAssignment(CompoundAssignmentTree assign, Void unused) {
            if (subject.frame() != null && assign.getKind() == Tree.Kind.PLUS_ASSIGNMENT && string()) {
                error("builds a string, which allocates in every frame", subject.frame().allocates(), assign);
            }
            return super.visitCompoundAssignment(assign, unused);
        }

        /**
         * Refuse what a body run in every frame may not call: a logger, a thread, the bus, a type its profile refuses,
         * or varargs, which builds an array. @return whether it was refused, so the method is not read on top of it.
         */
        private boolean framed(ExecutableElement m, MethodInvocationTree call) {
            if (subject.frame() == null || !(m.getEnclosingElement() instanceof TypeElement owner)) {
                return false;
            }
            String what = owner.getSimpleName() + "." + m.getSimpleName();
            if (is(owner, LOGGERS)) {
                error("calls " + what + ", a logger's, and a body run in every frame logs nothing",
                        "log where something changed, or count with a Probe", call);
                return true;
            }
            if (is(owner, Set.of("java.lang.Thread"))) {
                error("calls " + what + ", and a body run in every frame has no business with a thread",
                        "take what it needs from what it is handed", call);
                return true;
            }
            if (inPackage(owner, "sibarum.atchung")) {
                error("calls " + what + ", which reaches the bus, and a body run in every frame sends nothing",
                        "send from a @Subscribe method", call);
                return true;
            }
            for (Refused r : subject.frame().refused()) {
                if (is(owner, Set.of(r.type()))) {
                    error("calls " + what + ". " + r.why(), r.fix(), call);
                    return true;
                }
            }
            int params = m.getParameters().size();
            if (m.isVarArgs() && (call.getArguments().size() != params || trees.getTypeMirror(
                    new TreePath(getCurrentPath(), call.getArguments().get(params - 1))).getKind() != TypeKind.ARRAY)) {
                error("calls " + what + " with varargs, which builds an array in every frame",
                        subject.frame().allocates(), call);
                return true;
            }
            return false;
        }

        /** Whether the expression at the current path is a String. */
        private boolean string() {
            return isClass(trees.getTypeMirror(getCurrentPath()), "java.lang.String");
        }

        /** Whether {@code tree} is a compile-time constant, which javac folds and so allocates nothing. */
        private boolean constant(ExpressionTree tree) {
            if (tree instanceof LiteralTree) {
                return true;
            }
            if (tree instanceof ParenthesizedTree p) {
                return constant(p.getExpression());
            }
            if (tree instanceof BinaryTree b) {
                return constant(b.getLeftOperand()) && constant(b.getRightOperand());
            }
            if (tree instanceof IdentifierTree || tree instanceof MemberSelectTree) {
                Element e = trees.getElement(trees.getPath(unit, tree));
                return e instanceof VariableElement v && v.getConstantValue() != null;
            }
            return false;
        }

        /** A method reference in the body: a function, so a delivery does not read it, as it does not read a lambda. */
        @Override
        public Void visitMemberReference(MemberReferenceTree ref, Void unused) {
            if (!subject.holds().deferred()) {
                return null;
            }
            Element e = trees.getElement(getCurrentPath());
            if (e instanceof ExecutableElement m && !effect(m, ref)) {
                if (subject.holds().quiet()) {
                    sends(m, ref);
                }
                if (subject.holds().ledger() && (handsOut(List.of(ref.getQualifierExpression())) || takesOut(m))) {
                    sent.unsure();      // a method reference is not read, and this one sends or is handed an Out
                }
            }
            return super.visitMemberReference(ref, unused);
        }

        /** Refuse {@code m} if it is a listed effect the body is held to; @return whether it was. */
        private boolean effect(ExecutableElement m, Tree at) {
            if (!(m.getEnclosingElement() instanceof TypeElement owner)) {
                return false;
            }
            String method = m.getKind() == ElementKind.CONSTRUCTOR ? "<init>" : m.getSimpleName().toString();
            Effect found = effectOf(owner, method);
            if (found == null || !subject.holds().refuses(found)) {
                return false;
            }
            String what = m.getKind() == ElementKind.CONSTRUCTOR ? "new " + owner.getSimpleName()
                    : owner.getSimpleName() + "." + method;
            error("calls " + what + ", which " + found.what, subject.noEffects(), at);
            return true;
        }

        private void error(String what, String fix, Tree at) {
            if (!said.add(at)) {
                return;
            }
            trees.printMessage(Diagnostic.Kind.ERROR, subject.name() + " " + what + ". " + subject.rule() + ": " + fix
                    + ".", at, unit);
        }
    }

    /** The effect {@code method} of {@code type} or of any of its supertypes is listed as, or null. */
    private Effect effectOf(TypeElement type, String method) {
        String name = type.getQualifiedName().toString();
        if (name.equals("java.io.File") && !PURE_FILE.contains(method)) {
            return Effect.IO;
        }
        Element pkg = type.getEnclosingElement();
        while (pkg != null && pkg.getKind() != ElementKind.PACKAGE) {
            pkg = pkg.getEnclosingElement();
        }
        if (pkg != null) {
            Effect whole = PACKAGES.get(pkg.toString());
            if (whole != null) {
                return whole;
            }
        }
        Map<String, Effect> listed = EFFECTS.get(name);
        if (listed != null) {
            Effect e = listed.get("*");
            if (e == null) {
                e = listed.get(method);
            }
            if (e != null) {
                return e;
            }
        }
        if (method.equals("<init>")) {
            return null;    // a constructor is its own type's, never a supertype's
        }
        for (TypeMirror sup : types.directSupertypes(type.asType())) {
            if (sup instanceof DeclaredType d && d.asElement() instanceof TypeElement t) {
                Effect e = effectOf(t, method);
                if (e != null) {
                    return e;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ reading annotations and types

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

    /** The payload types {@code @Publishes} on {@code e} lists; empty when it has none. */
    private static List<TypeMirror> publishes(Element e) {
        AnnotationMirror a = find(e, PUBLISHES);
        return a == null ? new ArrayList<>() : listed(a);
    }

    /** The types {@code a} lists as its value, a class literal each. */
    static List<TypeMirror> listed(AnnotationMirror a) {
        List<TypeMirror> out = new ArrayList<>();
        for (var entry : a.getElementValues().entrySet()) {
            if (!entry.getKey().getSimpleName().contentEquals("value")) {
                continue;
            }
            Object v = entry.getValue().getValue();
            if (v instanceof List<?> list) {
                for (Object o : list) {
                    if (((AnnotationValue) o).getValue() instanceof TypeMirror t) {
                        out.add(t);
                    }
                }
            } else if (v instanceof TypeMirror t) {
                out.add(t);
            }
        }
        return out;
    }

    private static TypeElement element(TypeMirror type) {
        return type instanceof DeclaredType d && d.asElement() instanceof TypeElement t ? t : null;
    }

    /** A channel is named by its payload type (T4.1). */
    private static String channel(TypeMirror payload) {
        return element(payload).getQualifiedName().toString();
    }

    private static boolean isClass(TypeMirror type, String name) {
        return type instanceof DeclaredType d && d.asElement() instanceof TypeElement t
                && t.getQualifiedName().contentEquals(name);
    }

    /** A type's qualified name without type arguments, or its text for anything not declared. */
    private static String erased(TypeMirror type) {
        TypeElement t = element(type);
        return t != null ? t.getQualifiedName().toString() : type.toString();
    }

    private static String simpleName(String qualified) {
        return qualified.substring(qualified.lastIndexOf('.') + 1);
    }

    /** {@code Type.method}, the way a reader would look for it. */
    private static String where(ExecutableElement method) {
        return Reader.simple(method.getEnclosingElement()) + "." + method.getSimpleName();
    }

    /** The top-level class {@code e} is declared in, or null for one outside any class. */
    private static TypeElement topLevel(Element e) {
        TypeElement top = null;
        for (Element at = e; at != null && at.getKind() != ElementKind.PACKAGE; at = at.getEnclosingElement()) {
            if (at instanceof TypeElement t) {
                top = t;
            }
        }
        return top;
    }

    private static String owner(Element field) {
        return field.getEnclosingElement() instanceof TypeElement t ? t.getQualifiedName().toString()
                : String.valueOf(field.getEnclosingElement());
    }

    /**
     * What a body is held to.
     *
     * @param ledger   it is a ledger's step, whose {@code out.send} calls are held to {@code @Publishes} (T4.5)
     * @param confined it sees only what it is handed: a capture of a local, of {@code this} or of the enclosing object's
     *                 members is refused, and so is a lock
     * @param shared   state another thread can see is refused: a static field written or read when not final, a
     *                 volatile field, the process's own streams
     * @param blocking only an effect that certainly makes its thread wait is refused; else every listed effect is
     * @param deferred a lambda, a method reference or a class declared in the body is read as part of it
     * @param quiet    a call that sends on the bus or writes a bound state is refused ({@link #SENDS})
     * @param exact    a method is followed only where the call certainly runs its body: not one an override may replace
     */
    private record Holds(boolean ledger, boolean confined, boolean shared, boolean blocking, boolean deferred,
                         boolean quiet, boolean exact) {

        static final Holds STEP = new Holds(true, true, true, false, true, false, false);
        static final Holds DELIVERY = new Holds(false, false, false, true, false, false, true);
        static final Holds DERIVE = new Holds(false, true, true, false, true, true, true);

        boolean refuses(Effect effect) {
            return !blocking || effect.blocking;
        }
    }

    /**
     * What a body is read as, and so how its errors are worded.
     *
     * @param frame what it is held to on top of its holds because it runs in every frame, or null when it does not
     */
    private record Subject(String name, String rule, String carry, String noEffects, String silent, Sends sends,
                           Holds holds, Frame frame) {

        /** A profile's body, read by its rules ({@link Bodies#read}). */
        static Subject of(Rules r) {
            return new Subject(r.name(), r.rule(), r.carry(), r.noEffects(), r.silent(), Sends.NONE,
                    new Holds(false, r.confined(), r.shared(), r.blocking(), r.deferred(), r.quiet(), r.exact()),
                    r.frame());
        }

        static Subject step(String name, Sends sends) {
            return new Subject("step '" + name + "'",
                    "A step sees only its state, its arguments and its Out (docs/plans/chains.md, design F)",
                    "carry it in the step's arguments, or keep it in the ledger's state",
                    "a step makes no effects and never waits: send a message to a @Job that does it, and take its"
                            + " reply in a later step", "", sends, Holds.STEP, null);
        }

        static Subject delivery(String where) {
            return new Subject(where,
                    "A component's delivery never blocks, never sleeps and never waits for a reply"
                            + " (docs/threading.md T5.8)",
                    "keep it in the component's state",
                    "make it a @Job (docs/components.md section 10), a @Source if it reads for as long as it is"
                            + " connected (section 11), or a @Destination if it writes where a write may wait"
                            + " (section 12), send it a request, and take its reply in a later delivery", "",
                    Sends.NONE, Holds.DELIVERY, null);
        }

        static Subject derive(String where) {
            return new Subject("@Derive " + where,
                    "A derivation is a pure function of its inputs: it may run at any batch end where one changed, and"
                            + " its only output is what it returns (bindings plan §2.4)",
                    "take what it needs as a parameter, a bound state, so it is an input",
                    "a derivation makes no effects and never waits: do it in a @Subscribe method, a @Changed hook or"
                            + " a @Job",
                    "a derivation's only output is what it returns: send or write from a @Changed hook on its result",
                    Sends.NONE, Holds.DERIVE, null);
        }
    }

    // ------------------------------------------------------------------ for a profile's checks (migration plan D9)

    /**
     * What a profile holds a body to, read by this same reader with its effect tables (framework migration plan D9):
     * the GUI profile's {@code @Draw} methods and display functions, or any body a profile has rules for. Each rule is
     * what it is for the runtime's own bodies ({@link Holds}); the words are the profile's, and say what is wrong as
     * {@code <name> <what it did>. <rule>: <fix>.}
     *
     * @param name      the body, as the error names it ({@code "@Draw Board.draw"})
     * @param rule      the rule it breaks, with where it is written
     * @param carry     the fix for a capture or shared state
     * @param noEffects the fix for an effect or a lock
     * @param silent    the fix for a send or a bound state written, when {@code quiet}
     * @param confined  it sees only what it is handed: a capture is refused, and so is a lock
     * @param shared    state another thread can see is refused
     * @param blocking  only an effect that certainly makes its thread wait is refused; else every listed effect is
     * @param deferred  a lambda, a method reference or a class declared in the body is read as part of it
     * @param quiet     a call that sends on the bus or writes a bound state is refused
     * @param exact     a method is followed only where the call certainly runs its body
     * @param frame     what it is held to because it runs in every frame, or null when it does not
     */
    public record Rules(String name, String rule, String carry, String noEffects, String silent, boolean confined,
                        boolean shared, boolean blocking, boolean deferred, boolean quiet, boolean exact, Frame frame) {
        public Rules {
            java.util.Objects.requireNonNull(name, "name");
            java.util.Objects.requireNonNull(rule, "rule");
            java.util.Objects.requireNonNull(carry, "carry");
            java.util.Objects.requireNonNull(noEffects, "noEffects");
            java.util.Objects.requireNonNull(silent, "silent");
        }
    }

    /**
     * What a body that runs in every frame is held to besides its rules: it allocates nothing (a {@code new}, an array,
     * a string built, a varargs call), logs nothing, touches no {@code Thread}, and does not reach the bus; and calls
     * none of the profile's own {@code refused} types, each with its reason.
     *
     * @param allocates the fix for anything it allocates
     * @param refused   types whose methods it may not call, each with why and what to do instead
     */
    public record Frame(String allocates, List<Refused> refused) {
        public Frame {
            java.util.Objects.requireNonNull(allocates, "allocates");
            refused = List.copyOf(refused);
        }
    }

    /** A type a body that runs in every frame may not call: the error says {@code calls T.m. <why>}, then {@code fix}. */
    public record Refused(String type, String why, String fix) {
    }

    /** A profile's check, told of each class javac has analyzed, when its trees can be read. */
    @FunctionalInterface
    public interface Watcher {
        void analyzed(TypeElement type, Bodies bodies);
    }

    /** The reader, as a {@link Watcher} is handed it while a class's trees are attributed and not yet desugared. */
    public interface Bodies {

        /** javac's trees, for the watcher to find what it reads (a lambda handed to a widget, say). */
        Trees trees();

        /**
         * Read {@code method}'s body by {@code rules}, if its source is in this compilation and not yet desugared.
         *
         * @return whether it was read
         */
        boolean read(ExecutableElement method, Rules rules);

        /** Read the body at {@code body}, a lambda, a method or any tree, by {@code rules}. */
        void read(TreePath body, Rules rules);
    }

    private static final Map<ProcessingEnvironment, BodyCheck> INSTALLED =
            java.util.Collections.synchronizedMap(new WeakHashMap<>());

    private final List<Watcher> watchers = new ArrayList<>();

    /**
     * Tell {@code watcher} of each class this compilation analyzes from now on, with the reader: how a profile's
     * {@code Check} reads bodies (D9). Does nothing under a compiler whose trees cannot be read, where nothing is read.
     */
    public static void watch(ProcessingEnvironment env, Watcher watcher) {
        BodyCheck installed = INSTALLED.get(env);
        if (installed != null) {
            installed.watchers.add(watcher);
        }
    }

    private final Bodies bodies = new Bodies() {
        @Override
        public Trees trees() {
            return trees;
        }

        @Override
        public boolean read(ExecutableElement method, Rules rules) {
            return follow(Subject.of(rules), method, new HashSet<>());
        }

        @Override
        public void read(TreePath body, Rules rules) {
            // A method's own this is its body's; a lambda's or anything else's is the enclosing object's.
            boolean hasThis = body.getLeaf() instanceof MethodTree && trees.getElement(body) instanceof ExecutableElement m
                    && !m.getModifiers().contains(Modifier.STATIC);
            new Body(Subject.of(rules), body.getCompilationUnit(), hasThis, new HashSet<>()).scan(body, null);
        }
    };
}
