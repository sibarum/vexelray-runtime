package dev.vexelray.runtime.processor;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import dev.vexelray.runtime.model.Flow;
import dev.vexelray.runtime.model.Type;
import dev.vexelray.runtime.model.Where;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;

/**
 * Reads a {@code @Flows} class's flows (flows plan F2, FQ1) into the wiring model: each static method returning
 * {@code dev.vexelray.runtime.api.Flow}, whose body is {@code return} and the builder's calls, nothing else.
 *
 * <p>It reads the source tree, not the compiled program: during annotation processing a method's body is parsed but not
 * yet attributed, so names are resolved here as javac would for a type name, through the class's own nesting, its
 * single-type imports, its package, its on-demand imports and {@code java.lang}. That is enough for the language a
 * flow is written in, which names types and static methods only: class literals, method references, the builder's
 * calls, {@code Duration.ofMillis/ofSeconds/ofMinutes} of a whole number, and {@code Retrigger}'s constants. Anything
 * else is refused at the method, naming what was met.
 */
final class FlowReader {

    private static final String RETRIGGER = Reader.API + "Retrigger";
    private static final String DURATION = "java.time.Duration";
    /** What the generated wiring builds each flow with. */
    private static final String COORDINATOR = "dev.vexelray.runtime.flow.Flow";
    /** What a played step gives: kronometer's motion, played in a shred on the timeline (flows plan F4). */
    static final String MOTION = "sibarum.kronometer.anim.Motion";
    /** What a ledger's step says its outcome through (flows plan F6). */
    private static final String OUT = "sibarum.atchung.Out";
    private static final Set<String> STEPS =
            Set.of("decide", "mutate", "check", "step", "work", "tell", "read", "play");

    private final Reader reader;
    private final Elements elements;
    private final Trees trees;
    private final javax.lang.model.util.Types types;
    /** The profile's addressed payload types, by canonical name, each to its accessor (flows plan F3). */
    private final java.util.Map<String, String> addressed;
    /** The package the wiring is written in, the entry's; {@code null} for a library, which gets no wiring. */
    private final PackageElement wiring;
    /** What has been refused as out of the wiring's reach: said once, however many flows name it. */
    private final Set<Element> unreachable = new java.util.HashSet<>();

    FlowReader(Reader reader, Elements elements, javax.lang.model.util.Types types, Trees trees,
               java.util.Map<String, String> addressed, PackageElement wiring) {
        this.reader = reader;
        this.elements = elements;
        this.types = types;
        this.trees = trees;
        this.addressed = addressed;
        this.wiring = wiring;
    }

    /** Every flow {@code type} declares that reads cleanly; what does not is refused through the reader. */
    List<Flow> read(TypeElement type) {
        List<Flow> out = new ArrayList<>();
        if (trees == null) {
            reader.flowError(type, "@Flows is read from its source, and this compiler offers none: compile it with"
                    + " javac");
            return out;
        }
        if (elements.getTypeElement(COORDINATOR) == null) {
            reader.flowError(type, "@Flows " + type.getSimpleName() + " declares flows, and their coordinator is not"
                    + " on the compile path: depend on dev.vexelray.runtime:vexelray-runtime-flow");
            return out;
        }
        for (ExecutableElement m : ElementFilter.methodsIn(type.getEnclosedElements())) {
            if (!returnsFlow(m)) {
                continue;
            }
            Flow f = new One(type, m).read();
            if (f != null) {
                out.add(f);
            }
        }
        if (ElementFilter.methodsIn(type.getEnclosedElements()).stream().noneMatch(this::returnsFlow)) {
            reader.flowError(type, "@Flows " + type.getSimpleName() + " declares no flow: a flow is a static method"
                    + " returning Flow");
        }
        return out;
    }

    private boolean returnsFlow(ExecutableElement m) {
        return m.getReturnType() instanceof DeclaredType d
                && ((TypeElement) d.asElement()).getQualifiedName().contentEquals(Reader.FLOW);
    }

    /** Stops a read at the first thing it cannot read. */
    private static final class Unread extends RuntimeException {
        Unread(String message) {
            super(message, null, false, false);
        }
    }

    /** One flow method, read. */
    private final class One {
        private final TypeElement type;
        private final ExecutableElement method;
        private final String name;
        private CompilationUnitTree unit;
        /** The names its steps and waits have taken so far, since each step's topic is named after it. */
        private final Set<String> names = new java.util.HashSet<>();

        One(TypeElement type, ExecutableElement method) {
            this.type = type;
            this.method = method;
            this.name = type.getQualifiedName() + "." + method.getSimpleName();
        }

        Flow read() {
            try {
                return flow();
            } catch (Unread u) {
                reader.flowError(method, "Flow '" + name + "': " + u.getMessage() + ". A flow is written in the"
                        + " builder's calls alone, which the processor reads and never runs (flows plan FQ1)");
                return null;
            }
        }

        private Flow flow() {
            if (!method.getModifiers().contains(Modifier.STATIC) || !method.getParameters().isEmpty()) {
                throw new Unread("a flow is a static method with no parameters");
            }
            MethodTree tree = trees.getTree(method);
            TreePath path = trees.getPath(method);
            if (tree == null || path == null || tree.getBody() == null) {
                throw new Unread("its source is not in this compilation");
            }
            unit = path.getCompilationUnit();
            List<? extends StatementTree> body = tree.getBody().getStatements();
            if (body.size() != 1 || !(body.get(0) instanceof ReturnTree ret) || ret.getExpression() == null) {
                throw new Unread("its body is one statement, return Flow.on(...) and the builder's calls");
            }

            // Unwind the chain: the innermost call is Flow.on(...), and each call around it is one of the builder's.
            List<MethodInvocationTree> calls = new ArrayList<>();
            ExpressionTree e = ret.getExpression();
            while (e instanceof MethodInvocationTree mi) {
                calls.add(0, mi);
                if (mi.getMethodSelect() instanceof MemberSelectTree ms) {
                    e = ms.getExpression();
                } else {
                    e = null;
                    break;
                }
            }
            if (calls.isEmpty()) {
                throw new Unread("it returns " + ret.getExpression() + ", where Flow.on(...) was expected");
            }
            MethodInvocationTree root = calls.get(0);
            if (!called(root).equals("on") || !vocabulary(e, root, Reader.FLOW)) {
                throw new Unread("it starts with " + root + ", where Flow.on(Trigger.class) was expected");
            }
            List<? extends ExpressionTree> on = root.getArguments();
            if (on.isEmpty() || on.size() > 2) {
                throw new Unread("Flow.on(...) takes the trigger's class, and the one address it starts on, if any");
            }
            TypeElement trigger = classLiteral(on.get(0));
            reached(trigger);
            Type triggerType = reader.flowPayload(trigger.asType());
            Flow.Builder flow = Flow.on(name, Type.of(type.getQualifiedName().toString()), triggerType)
                    .at(Reader.where(method, name));
            if (on.size() == 2) {
                flow.address(constant(on.get(1)), accessor(trigger));
            }

            List<List<Flow.Step>> links = new ArrayList<>();
            boolean addressedAll = on.size() == 2;
            boolean keyed = false;
            for (MethodInvocationTree call : calls.subList(1, calls.size())) {
                String c = called(call);
                List<? extends ExpressionTree> args = call.getArguments();
                switch (c) {
                    case "orOn" -> {   // flows plan §7.11: another trigger of the same flow
                        if (!links.isEmpty() || keyed) {
                            throw new Unread("orOn(...) names what else starts the flow, right after Flow.on(...)");
                        }
                        if (args.isEmpty() || args.size() > 2) {
                            throw new Unread("orOn(...) takes a trigger's class, and the one address it starts on, if"
                                    + " any");
                        }
                        TypeElement also = classLiteral(args.get(0));
                        reached(also);
                        addressedAll &= args.size() == 2;
                        flow.orOn(reader.flowPayload(also.asType()), args.size() == 1 ? null
                                : new Flow.Address(constant(args.get(1)), accessor(also)));
                    }
                    case "then", "or" -> {
                        if (args.size() != 2) {
                            throw new Unread(c + "(...) takes the type it is for and a step");
                        }
                        if (c.equals("or") && links.isEmpty()) {
                            throw new Unread("or(...) adds to a link a then(...) began");
                        }
                        Flow.Step s = step(classLiteral(args.get(0)), args.get(1));
                        if (c.equals("then")) {
                            links.add(new ArrayList<>());
                        }
                        links.get(links.size() - 1).add(s);
                    }
                    case "within" -> {
                        if (links.isEmpty()) {
                            throw new Unread("within(...) bounds a link a then(...) began");
                        }
                        List<Flow.Step> last = links.get(links.size() - 1);
                        last.set(last.size() - 1, last.get(last.size() - 1).within(duration(only(call))));
                    }
                    case "any", "none", "all" -> {
                        Flow.Wait kind = Flow.Wait.valueOf(c.toUpperCase(java.util.Locale.ROOT));
                        List<ExpressionTree> heard = new ArrayList<>(args);
                        String join = "";
                        Type joined = null;
                        if (kind == Flow.Wait.ALL) {
                            if (args.size() < 3 || args.size() > 4) {
                                throw new Unread("all(...) takes two or three Flow.heard(...) and the record's"
                                        + " constructor that joins them, Type::new");
                            }
                            ExpressionTree last = heard.remove(heard.size() - 1);
                            TypeElement record = constructor(last, heard.size(), "all");
                            join = record.getQualifiedName() + "::new";
                            joined = Type.of(record.getQualifiedName().toString());
                        }
                        if (heard.isEmpty()) {
                            throw new Unread(c + "(...) waits for at least one Flow.heard(...)");
                        }
                        List<Flow.Branch> branches = new ArrayList<>();
                        for (ExpressionTree h : heard) {
                            branches.add(branch(h));
                        }
                        String stepName = unique(c + "#" + (links.size() + 1));
                        links.add(new ArrayList<>(List.of(Flow.Step.waiting(kind, stepName,
                                new Flow.Waiting(branches, join, null), joined).at(Reader.where(method, name)))));
                    }
                    case "during" -> {   // flows-first P3: a stream, and the step for each item of it
                        if (args.size() != 2) {
                            throw new Unread("during(...) takes the stream, Flow.heard(...), and the step for each"
                                    + " item of it");
                        }
                        Flow.Branch stream = branch(args.get(0));
                        Flow.Step each = step(stream.arrives(), args.get(1));
                        String stepName = unique("during#" + (links.size() + 1));
                        links.add(new ArrayList<>(List.of(Flow.Step.waiting(Flow.Wait.DURING, stepName,
                                new Flow.Waiting(List.of(stream), "", null, each), null)
                                .at(Reader.where(method, name)))));
                    }
                    case "until" -> {
                        Flow.Step w = links.isEmpty() ? null : links.get(links.size() - 1).get(0);
                        if (w == null || w.waits() != Flow.Wait.DURING || w.waiting().branches().size() > 1) {
                            throw new Unread("until(...) ends the during(...) just before it, once");
                        }
                        if (args.isEmpty()) {
                            throw new Unread("until(...) names what ends the stream, Flow.heard(...)");
                        }
                        List<Flow.Branch> branches = new ArrayList<>(w.waiting().branches());
                        for (ExpressionTree a : args) {
                            branches.add(branch(a));
                        }
                        links.get(links.size() - 1).set(0, Flow.Step.waiting(Flow.Wait.DURING, w.name(),
                                new Flow.Waiting(branches, "", null, w.waiting().each()), null).at(w.where()));
                    }
                    case "before" -> {
                        Flow.Step w = lastWait(links, "before(...)");
                        TypeElement message = classLiteral(only(call));
                        reached(message);
                        links.get(links.size() - 1).set(0,
                                w.closedBy(reader.flowPayload(message.asType())));
                    }
                    case "forever" -> {
                        if (links.isEmpty() || !args.isEmpty()) {
                            throw new Unread("forever() is said of the link before it, and takes nothing");
                        }
                        List<Flow.Step> last = links.get(links.size() - 1);
                        last.set(last.size() - 1, last.get(last.size() - 1).forever());
                    }
                    case "keyedByAddress" -> {
                        if (!args.isEmpty() || !addressedAll) {
                            throw new Unread("keyedByAddress() takes nothing, and keys a flow that starts on an"
                                    + " address, Flow.on(Trigger.class, \"<tree>.<stem>.*\")" + (calls.size() > 1 && called(calls.get(1)).equals("orOn")
                                            ? ", and so does each orOn(...)" : ""));
                        }
                        keyed = true;
                        flow.keyedByAddress();
                    }
                    case "runWithin" -> flow.runWithin(duration(only(call)));
                    case "retrigger" -> flow.retrigger(retrigger(only(call)));
                    case "queue" -> flow.queue(whole(only(call)));
                    case "ends" -> {
                        List<Type> ends = new ArrayList<>();
                        for (ExpressionTree a : args) {
                            ends.add(Type.of(classLiteral(a).getQualifiedName().toString()));
                        }
                        flow.ends(ends.toArray(Type[]::new));
                    }
                    default -> throw new Unread("it calls " + c + "(...), which is not one of the builder's");
                }
            }
            for (List<Flow.Step> link : links) {
                flow.then(link.toArray(Flow.Step[]::new));
            }
            return flow.build();
        }

        /**
         * {@code Flow.decide(X::m)}, {@code mutate(S.class, X::m)}, {@code check(S.class, X::m)}, {@code work(J.class)}
         * {@code tell(T.class, X::m)}, {@code read(T.class, X::m)} or {@code play(T.class, X::m)}.
         */
        private Flow.Step step(TypeElement takes, ExpressionTree expression) {
            reached(takes);
            return step(Type.of(takes.getQualifiedName().toString()), expression);
        }

        /** A step that takes {@code in}: a link's type, or what a during's stream arrives as. */
        private Flow.Step step(Type in, ExpressionTree expression) {
            if (!(expression instanceof MethodInvocationTree call) || !STEPS.contains(called(call))
                    || !vocabulary(receiver(call), call, Reader.FLOW)) {
                throw new Unread("a step is Flow.decide, mutate, check, step, work, tell, read or play, and it met "
                        + expression);
            }
            String kind = called(call);
            List<? extends ExpressionTree> args = call.getArguments();
            Where at = Reader.where(method, name);
            switch (kind) {
                case "decide" -> {
                    ExecutableElement m = reference(args.size() == 1 ? args.get(0) : null, 1, kind);
                    return Flow.Step.decide(stepName(m), in, returned(m))
                            .calling(call(m)).at(at);
                }
                case "mutate", "check" -> {
                    if (args.size() != 2) {
                        throw new Unread(kind + "(...) takes the state's class and a static method");
                    }
                    TypeElement state = classLiteral(args.get(0));
                    Type s = Type.of(state.getQualifiedName().toString());
                    ExecutableElement m = reference(args.get(1), 2, kind);
                    if (kind.equals("mutate")) {
                        if (!sameType(m.getReturnType(), state)) {
                            throw new Unread("mutate(" + state.getSimpleName() + ".class, ...) runs "
                                    + m.getSimpleName() + ", which gives " + m.getReturnType() + ": a mutation"
                                    + " gives the state after");
                        }
                        return Flow.Step.mutate(stepName(m), s, in, s).calling(call(m)).at(at);
                    }
                    return Flow.Step.check(stepName(m), s, in, returned(m))
                            .calling(call(m)).at(at);
                }
                case "step" -> {   // flows plan F6: a ledger's step, (state, in, out) -> state
                    if (args.size() != 2) {
                        throw new Unread("step(...) takes the ledger's state's class and a static method");
                    }
                    TypeElement state = classLiteral(args.get(0));
                    reached(state);
                    ExecutableElement m = reference(args.get(1), 3, kind);
                    if (!sameType(m.getReturnType(), state) || !sameType(m.getParameters().get(0).asType(), state)) {
                        throw new Unread("step(" + state.getSimpleName() + ".class, ...) runs " + m.getSimpleName()
                                + ", which is not a step of that ledger: a ledger's step takes its state, what came"
                                + " before and atchung's Out, and gives the state after");
                    }
                    TypeMirror out = m.getParameters().get(2).asType();
                    if (!(out instanceof DeclaredType d
                            && ((TypeElement) d.asElement()).getQualifiedName().contentEquals(OUT))) {
                        throw new Unread("step(...) runs " + m.getSimpleName() + ", whose third parameter is " + out
                                + ": a ledger's step takes atchung's " + OUT);
                    }
                    Flow.Step s = Flow.Step.ledger(stepName(m), Type.of(state.getQualifiedName().toString()), in)
                            .calling(call(m)).at(at);
                    List<Type> said = said(m);
                    return said == null ? s : s.giving(said);
                }
                case "tell" -> {
                    if (args.size() != 2) {
                        throw new Unread("tell(...) takes the class it is told on and a static method");
                    }
                    TypeElement on = classLiteral(args.get(0));
                    ExecutableElement m = reference(args.get(1), 2, kind);
                    return Flow.Step.tell(stepName(m), Type.of(on.getQualifiedName().toString()), in)
                            .calling(call(m)).at(at);
                }
                case "read" -> {   // flows-first FFQ5: the view answers in its tick
                    if (args.size() != 2) {
                        throw new Unread("read(...) takes the class it is read on and a static method");
                    }
                    TypeElement on = classLiteral(args.get(0));
                    ExecutableElement m = reference(args.get(1), 2, kind);
                    return Flow.Step.read(stepName(m), Type.of(on.getQualifiedName().toString()), in,
                            returned(m)).calling(call(m)).at(at);
                }
                case "play" -> {
                    if (args.size() != 2) {
                        throw new Unread("play(...) takes the class it is played on and a static method");
                    }
                    TypeElement on = classLiteral(args.get(0));
                    ExecutableElement m = reference(args.get(1), 2, kind);
                    return Flow.Step.play(stepName(m), Type.of(on.getQualifiedName().toString()), in)
                            .calling(call(m)).at(at);
                }
                default -> {   // work
                    TypeElement job = classLiteral(only(call));
                    List<Type> gives = new ArrayList<>();
                    for (ExecutableElement run : ElementFilter.methodsIn(job.getEnclosedElements())) {
                        if (run.getSimpleName().contentEquals("run")) {
                            gives = gives(run.getReturnType());
                        }
                    }
                    String simple = job.getSimpleName().toString();
                    String stepName = unique(Character.toLowerCase(simple.charAt(0)) + simple.substring(1));
                    return Flow.Step.work(stepName, Type.of(job.getQualifiedName().toString()), in,
                            gives.toArray(Type[]::new)).at(at);
                }
            }
        }

        /** The wait the last link is, refused when it is a step's. */
        private Flow.Step lastWait(List<List<Flow.Step>> links, String what) {
            if (links.isEmpty() || links.get(links.size() - 1).get(0).place() != Flow.Place.WAIT) {
                throw new Unread(what + " closes the wait before it, none(...), and follows none");
            }
            return links.get(links.size() - 1).get(0);
        }

        /**
         * {@code Flow.heard(M.class)}, {@code heard(M.class, address)}, {@code heard(M.class, address, R::new)} or
         * {@code heard(M.class, R::new)}: what a wait waits for (flows-first P1).
         */
        private Flow.Branch branch(ExpressionTree expression) {
            if (expression instanceof MethodInvocationTree at && called(at).equals("heardAtTrigger")
                    && vocabulary(receiver(at), at, Reader.FLOW)) {   // flows-first P3
                if (at.getArguments().size() != 1) {
                    throw new Unread("Flow.heardAtTrigger(...) takes the message's class only");
                }
                TypeElement message = classLiteral(at.getArguments().get(0));
                reached(message);
                return new Flow.Branch(reader.flowPayload(message.asType()),
                        Flow.Address.ofTrigger(accessor(message)), null, "");
            }
            if (!(expression instanceof MethodInvocationTree call) || !called(call).equals("heard")
                    || !vocabulary(receiver(call), call, Reader.FLOW)) {
                throw new Unread("a wait waits for Flow.heard(Message.class, ...), and it met " + expression);
            }
            List<? extends ExpressionTree> args = call.getArguments();
            if (args.isEmpty() || args.size() > 3) {
                throw new Unread("Flow.heard(...) takes the message's class, the address it is at if any, and the"
                        + " record it arrives as if any, Type::new");
            }
            TypeElement message = classLiteral(args.get(0));
            reached(message);
            Type m = reader.flowPayload(message.asType());
            Flow.Address address = null;
            TypeElement as = null;
            for (ExpressionTree a : args.subList(1, args.size())) {
                if (a instanceof MemberReferenceTree) {
                    as = constructor(a, 1, "heard");
                } else if (address == null && as == null) {
                    address = new Flow.Address(constant(a), accessor(message));
                } else {
                    throw new Unread("Flow.heard(...) names its address before the record it arrives as, and met " + a);
                }
            }
            return as == null
                    ? new Flow.Branch(m, address, null, "")
                    : new Flow.Branch(m, address, Type.of(as.getQualifiedName().toString()),
                            as.getQualifiedName() + "::new");
        }

        /** The record {@code R::new} names, which has a constructor of {@code arity} parameters. */
        private TypeElement constructor(ExpressionTree t, int arity, String kind) {
            if (!(t instanceof MemberReferenceTree ref) || ref.getMode() != MemberReferenceTree.ReferenceMode.NEW) {
                throw new Unread(kind + "(...) takes a record's constructor, Type::new, and met " + t);
            }
            TypeElement owner = resolveType(ref.getQualifierExpression());
            List<ExecutableElement> found = ElementFilter.constructorsIn(owner.getEnclosedElements()).stream()
                    .filter(c -> c.getParameters().size() == arity).toList();
            if (found.isEmpty()) {
                throw new Unread(ref + " has no constructor of " + arity + " parameter" + (arity == 1 ? "" : "s")
                        + ", and " + kind + "(...) hands it " + arity);
            }
            if (found.size() == 1) {   // of several, javac picks by what they take
                reached(found.get(0));
                signature(found.get(0));
            } else {
                reached(owner);
            }
            return owner;
        }

        /** The one static method {@code X::m} names, taking {@code arity} parameters. */
        private ExecutableElement reference(ExpressionTree t, int arity, String kind) {
            if (t instanceof LambdaExpressionTree) {
                throw new Unread(kind + "(...) is handed a lambda: write the step as a static method and name it,"
                        + " Type::method");
            }
            if (!(t instanceof MemberReferenceTree ref) || ref.getMode() != MemberReferenceTree.ReferenceMode.INVOKE) {
                throw new Unread(kind + "(...) takes a static method, Type::method, and met " + t);
            }
            TypeElement owner = resolveType(ref.getQualifierExpression());
            List<ExecutableElement> found = new ArrayList<>();
            for (ExecutableElement m : ElementFilter.methodsIn(owner.getEnclosedElements())) {
                if (m.getSimpleName().contentEquals(ref.getName())) {
                    found.add(m);
                }
            }
            if (found.size() != 1) {
                throw new Unread(ref + " names " + (found.isEmpty() ? "no method" : found.size() + " methods") + ":"
                        + " a step names one");
            }
            ExecutableElement m = found.get(0);
            if (!m.getModifiers().contains(Modifier.STATIC)) {
                throw new Unread(ref + " is not static: a step is a function of what it is handed, never of an"
                        + " object's state");
            }
            if (m.getParameters().size() != arity) {
                throw new Unread(ref + " takes " + m.getParameters().size() + " parameters, and " + kind + "(...)"
                        + " hands it " + arity);
            }
            boolean told = kind.equals("tell");
            if (!told && m.getReturnType().getKind() == TypeKind.VOID) {
                throw new Unread(ref + " gives nothing: a step gives the outcome the next link takes");
            }
            if (told && m.getReturnType().getKind() != TypeKind.VOID) {
                throw new Unread(ref + " gives " + m.getReturnType() + ": a told step gives nothing, since nothing"
                        + " waits for it (flows plan §3)");
            }
            if (kind.equals("play") && !(m.getReturnType() instanceof DeclaredType d
                    && ((TypeElement) d.asElement()).getQualifiedName().contentEquals(MOTION))) {
                throw new Unread(ref + " gives " + m.getReturnType() + ": a played step gives the motion the timeline"
                        + " plays, a " + MOTION + " (flows plan F4)");
            }
            reached(m);
            if (kind.equals("decide") || kind.equals("step")) {
                signature(m);
            }
            return m;
        }

        /**
         * Refuse {@code named}, a step or a type the generated wiring writes, unless the wiring can reach it from its
         * own package: said at the first of it and the types around it that is not visible there, with the fix, since
         * javac would say it in generated code.
         */
        private void reached(Element named) {
            for (Element e = named; wiring != null && e != null && e.getKind() != ElementKind.PACKAGE;
                    e = e.getEnclosingElement()) {
                Set<Modifier> is = e.getModifiers();
                boolean hidden = is.contains(Modifier.PRIVATE);
                if (is.contains(Modifier.PUBLIC) || !hidden && elements.getPackageOf(e).equals(wiring)) {
                    continue;
                }
                if (unreachable.add(e)) {
                    String access = hidden ? "private" : is.contains(Modifier.PROTECTED) ? "protected"
                            : "package-private";
                    String wrote = written(named);
                    String what = written(e);
                    // At the thing itself when its source is here, else at the flow that names it.
                    reader.flowError(trees.getPath(e) == null ? method : e, "Flow '" + name + "' uses " + wrote
                            + ", and " + (e == named ? "it" : what) + " is " + access + ": the generated wiring names"
                            + " it from " + (wiring.isUnnamed() ? "the unnamed package"
                                    : "package " + wiring.getQualifiedName()) + ". Make " + what + " public");
                }
                return;
            }
        }

        /**
         * The types {@code m} takes and gives, for a step the wiring hands over as a method reference: the JVM links the
         * reference by its whole signature, so one it cannot reach compiles and fails when the wiring runs, with an
         * {@code IllegalAccessError}.
         */
        private void signature(ExecutableElement m) {
            List<TypeMirror> all = new ArrayList<>();
            all.add(m.getReturnType());
            m.getParameters().forEach(p -> all.add(p.asType()));
            for (TypeMirror t : all) {
                TypeMirror u = types.erasure(t);
                while (u instanceof javax.lang.model.type.ArrayType a) {
                    u = a.getComponentType();
                }
                if (u instanceof DeclaredType d) {
                    reached(d.asElement());
                }
            }
        }

        /** {@code e} as an author writes it: {@code Interactions.moved}, {@code Keeper.Unsaved}. */
        private String written(Element e) {
            if (e.getKind() == ElementKind.CONSTRUCTOR) {
                return written(e.getEnclosingElement()) + "'s constructor";
            }
            Element in = e.getEnclosingElement();
            return in instanceof TypeElement ? written(in) + "." + e.getSimpleName() : e.getSimpleName().toString();
        }

        private String call(ExecutableElement m) {
            return ((TypeElement) m.getEnclosingElement()).getQualifiedName() + "::" + m.getSimpleName();
        }

        private String stepName(ExecutableElement m) {
            return unique(m.getSimpleName().toString());
        }

        /**
         * {@code name}, or {@code name#2} and so on where the flow has used it: a method run by two of a flow's links is
         * two steps, each with a topic of its own, and so are two methods of one name in two classes.
         */
        private String unique(String name) {
            String free = name;
            for (int n = 2; !names.add(free); n++) {
                free = name + "#" + n;
            }
            return free;
        }

        /**
         * What {@code @Gives} on {@code m} says it gives, each permitted type of a sealed one; {@code null} when it says
         * nothing. Refused on a step whose return type already says it, since the two could disagree.
         */
        private List<Type> said(ExecutableElement m) {
            javax.lang.model.element.AnnotationMirror gives = Reader.find(m, Reader.GIVES);
            if (gives == null) {
                return null;
            }
            boolean ledger = m.getParameters().size() == 3;
            if (!ledger && !(m.getReturnType() instanceof DeclaredType d
                    && ((TypeElement) d.asElement()).getQualifiedName().contentEquals("java.lang.Object"))) {
                throw new Unread("@Gives on " + m.getSimpleName() + " says what its return type, " + m.getReturnType()
                        + ", already does: it is for a ledger's step, or one that returns Object");
            }
            List<Type> out = new ArrayList<>();
            for (TypeMirror t : BodyCheck.listed(gives)) {
                gives(t).forEach(g -> {
                    if (!out.contains(g)) {
                        out.add(g);
                    }
                });
            }
            return out;
        }

        /** What the step {@code m} gives by returning it: what {@code @Gives} says, else its return type. */
        private Type[] returned(ExecutableElement m) {
            List<Type> said = said(m);
            return (said == null ? gives(m.getReturnType()) : said).toArray(Type[]::new);
        }

        /** What a step that returns {@code m} may give: each permitted type of a sealed one, {@code Object} as any. */
        private List<Type> gives(TypeMirror m) {
            List<Type> out = new ArrayList<>();
            if (m.getKind() == TypeKind.VOID) {
                return out;
            }
            if (!(m instanceof DeclaredType d)) {
                out.add(Flow.ANY);
                return out;
            }
            TypeElement te = (TypeElement) d.asElement();
            List<? extends TypeMirror> permitted = te.getPermittedSubclasses();
            if (permitted.isEmpty()) {
                out.add(Type.of(te.getQualifiedName().toString()));
            } else {
                for (TypeMirror p : permitted) {
                    out.addAll(gives(p));
                }
            }
            return out;
        }

        private boolean sameType(TypeMirror m, TypeElement state) {
            return m instanceof DeclaredType d && d.asElement().equals(state);
        }

        /** The accessor of the address {@code trigger} carries, as the profile names it; refused if it carries none. */
        private String accessor(TypeElement trigger) {
            for (java.util.Map.Entry<String, String> a : new java.util.TreeMap<>(addressed).entrySet()) {
                TypeElement carrier = elements.getTypeElement(a.getKey());
                if (carrier != null
                        && types.isAssignable(types.erasure(trigger.asType()), types.erasure(carrier.asType()))) {
                    return a.getValue();
                }
            }
            throw new Unread(trigger.getSimpleName() + " carries no address this profile names"
                    + (addressed.isEmpty() ? " (it names none)"
                            : ": it names " + new java.util.TreeSet<>(addressed.keySet()))
                    + ", so an address cannot start the flow");
        }

        /** A string literal, or a {@code static final String} constant named in scope: an address, as written. */
        private String constant(ExpressionTree t) {
            if (t instanceof com.sun.source.tree.LiteralTree l && l.getValue() instanceof String s) {
                return s;
            }
            javax.lang.model.element.VariableElement field = null;
            if (t instanceof MemberSelectTree ms) {
                field = field(resolveType(ms.getExpression()), ms.getIdentifier().toString());
            } else if (t instanceof com.sun.source.tree.IdentifierTree id) {
                for (Element in = type; in instanceof TypeElement te && field == null; in = in.getEnclosingElement()) {
                    field = field(te, id.getName().toString());
                }
            }
            if (field != null && field.getConstantValue() instanceof String s) {
                return s;
            }
            throw new Unread("an address is a string literal or a static final String constant, and it met " + t);
        }

        private javax.lang.model.element.VariableElement field(TypeElement owner, String name) {
            for (javax.lang.model.element.VariableElement v : ElementFilter.fieldsIn(owner.getEnclosedElements())) {
                if (v.getSimpleName().contentEquals(name)) {
                    return v;
                }
            }
            return null;
        }

        // --- the language's leaves -----------------------------------------------------------------------------

        private ExpressionTree only(MethodInvocationTree call) {
            if (call.getArguments().size() != 1) {
                throw new Unread(called(call) + "(...) takes one argument");
            }
            return call.getArguments().get(0);
        }

        private TypeElement classLiteral(ExpressionTree t) {
            if (t instanceof MemberSelectTree ms && ms.getIdentifier().contentEquals("class")) {
                return resolveType(ms.getExpression());
            }
            throw new Unread("a type is named by its class literal, Type.class, and it met " + t);
        }

        private Duration duration(ExpressionTree t) {
            if (t instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof MemberSelectTree ms
                    && resolveType(ms.getExpression()).getQualifiedName().contentEquals(DURATION)
                    && mi.getArguments().size() == 1) {
                long n = whole(mi.getArguments().get(0));
                return switch (ms.getIdentifier().toString()) {
                    case "ofMillis" -> Duration.ofMillis(n);
                    case "ofSeconds" -> Duration.ofSeconds(n);
                    case "ofMinutes" -> Duration.ofMinutes(n);
                    default -> throw new Unread("a bound is Duration.ofMillis, ofSeconds or ofMinutes, and it met " + t);
                };
            }
            throw new Unread("a bound is Duration.ofMillis(n), ofSeconds(n) or ofMinutes(n), and it met " + t);
        }

        private int whole(ExpressionTree t) {
            if (t instanceof LiteralTree l && (l.getValue() instanceof Integer || l.getValue() instanceof Long)) {
                return ((Number) l.getValue()).intValue();
            }
            throw new Unread("a number here is written as a whole number, and it met " + t);
        }

        private Flow.Retrigger retrigger(ExpressionTree t) {
            String constant;
            if (t instanceof MemberSelectTree ms && resolveType(ms.getExpression()).getQualifiedName()
                    .contentEquals(RETRIGGER)) {
                constant = ms.getIdentifier().toString();
            } else if (t instanceof IdentifierTree id && staticallyImports(RETRIGGER, id.getName().toString())) {
                constant = id.getName().toString();
            } else {
                throw new Unread("retrigger(...) takes one of Retrigger's constants, and it met " + t);
            }
            return Flow.Retrigger.valueOf(constant);
        }

        private String called(MethodInvocationTree call) {
            ExpressionTree select = call.getMethodSelect();
            if (select instanceof MemberSelectTree ms) {
                return ms.getIdentifier().toString();
            }
            return ((IdentifierTree) select).getName().toString();
        }

        private ExpressionTree receiver(MethodInvocationTree call) {
            return call.getMethodSelect() instanceof MemberSelectTree ms ? ms.getExpression() : null;
        }

        /** Whether {@code call}, on {@code receiver}, is {@code owner}'s: named through it, or statically imported. */
        private boolean vocabulary(ExpressionTree receiver, MethodInvocationTree call, String owner) {
            if (receiver == null) {
                return staticallyImports(owner, called(call));
            }
            TypeElement t = resolve(receiver.toString());
            return t != null && t.getQualifiedName().contentEquals(owner);
        }

        private boolean staticallyImports(String owner, String member) {
            for (ImportTree i : unit.getImports()) {
                String q = i.getQualifiedIdentifier().toString();
                if (i.isStatic() && (q.equals(owner + "." + member) || q.equals(owner + ".*"))) {
                    return true;
                }
            }
            return false;
        }

        // --- names, resolved as javac resolves a type name -----------------------------------------------------

        private TypeElement resolveType(ExpressionTree t) {
            TypeElement found = resolve(t.toString());
            if (found == null) {
                throw new Unread("it names " + t + ", which is no type in scope");
            }
            return found;
        }

        private TypeElement resolve(String name) {
            int dot = name.indexOf('.');
            if (dot < 0) {
                return simpleName(name);
            }
            TypeElement qualified = elements.getTypeElement(name);
            if (qualified != null) {
                return qualified;
            }
            TypeElement outer = simpleName(name.substring(0, dot));
            for (String part : name.substring(dot + 1).split("\\.")) {
                if (outer == null) {
                    return null;
                }
                outer = member(outer, part);
            }
            return outer;
        }

        private TypeElement simpleName(String name) {
            for (Element e = type; e != null && e.getKind() != ElementKind.PACKAGE; e = e.getEnclosingElement()) {
                if (e instanceof TypeElement t) {
                    if (t.getSimpleName().contentEquals(name)) {
                        return t;
                    }
                    TypeElement m = member(t, name);
                    if (m != null) {
                        return m;
                    }
                }
            }
            for (ImportTree i : unit.getImports()) {
                String q = i.getQualifiedIdentifier().toString();
                if (!i.isStatic() && q.endsWith("." + name)) {
                    TypeElement t = elements.getTypeElement(q);
                    if (t != null) {
                        return t;
                    }
                }
            }
            PackageElement pkg = elements.getPackageOf(type);
            String here = pkg.isUnnamed() ? name : pkg.getQualifiedName() + "." + name;
            TypeElement same = elements.getTypeElement(here);
            if (same != null) {
                return same;
            }
            for (ImportTree i : unit.getImports()) {
                String q = i.getQualifiedIdentifier().toString();
                if (!i.isStatic() && q.endsWith(".*")) {
                    TypeElement t = elements.getTypeElement(q.substring(0, q.length() - 1) + name);
                    if (t != null) {
                        return t;
                    }
                }
            }
            return elements.getTypeElement("java.lang." + name);
        }

        private TypeElement member(TypeElement outer, String name) {
            for (TypeElement t : ElementFilter.typesIn(outer.getEnclosedElements())) {
                if (t.getSimpleName().contentEquals(name)) {
                    return t;
                }
            }
            return null;
        }
    }
}
