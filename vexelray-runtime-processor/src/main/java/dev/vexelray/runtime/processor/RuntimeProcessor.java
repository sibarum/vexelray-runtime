package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.model.Entry;
import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.model.Generator;
import dev.vexelray.runtime.model.Model;
import dev.vexelray.runtime.model.Problem;
import dev.vexelray.runtime.spi.Profile;
import dev.vexelray.runtime.spi.Vouch;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.ElementFilter;
import javax.tools.Diagnostic;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The annotation processor: the wiring model's first front end (clean-slate plan §2.10, R3).
 *
 * <p>It reads the round's declarations ({@link Reader}), runs the model's checks and the active profile's rules,
 * reports each problem at the Java element it is about, and, for a compilation that holds a runtime's entry, writes its
 * wiring beside the entry as {@code <Entry>Wiring}, in the round the entry is seen, so javac compiles it in the next.
 *
 * <p><b>Which profile</b> (plan §2.1): the one whose entry annotation the compilation uses. Two entries, or an entry
 * whose profile is not on the processor path, is an error. A compilation with no entry is a library: it gets the model's
 * checks that do not need the whole program, under every loaded profile's modes, and no wiring.
 *
 * <p><b>A profile's own</b> (framework migration plan D8): its {@code Check}s run once, over every round so far, when
 * the profile is known (every loaded profile's, for a library), and may read bodies through {@link BodyCheck#watch}.
 * Its {@code annotations()} are this processor's too, and one met under another profile is an error at each use.
 *
 * <p><b>Not here yet</b>: the checks that read Java bodies ({@code StepCheck}'s ledger and delivery rules), deep
 * immutability beyond a declaration's own fields ({@code Shareable}), destinations, and bound
 * state (bindings plan B2).
 */
public final class RuntimeProcessor extends AbstractProcessor {

    /**
     * Entries of profiles that may not be on the path, with the artifact that ships each. Empty: the runtime names no
     * profile it does not ship (the architecture guards hold it to that), so an entry whose profile is missing is not
     * seen at all. A profile that wants that said ships a small marker profile.
     */
    static final Map<String, String> KNOWN_ENTRIES = Map.of();

    private static final List<String> PARTS = List.of(Reader.COMPONENT, Reader.VIEW, Reader.JOB, Reader.SOURCE,
            Reader.DESTINATION, Reader.DAEMON);

    private Profiles profiles;
    private List<Vouch> vouches;
    /** Profiles handed to this instance besides those on the path: a test's, which no service file names. */
    private final List<Profile> extra;

    /** The processor javac finds on the processor path, with the profiles found beside it. */
    public RuntimeProcessor() {
        this(new Profile[0]);
    }

    /**
     * The processor with {@code profiles} too, as if each were on the path: for a profile's own tests, which compile
     * with it through {@code Compilation.processors} rather than ship a service file in a test jar.
     */
    public RuntimeProcessor(Profile... profiles) {
        this.extra = List.of(profiles);
    }
    private final Set<TypeElement> configurations = new LinkedHashSet<>();
    private final Set<TypeElement> parts = new LinkedHashSet<>();
    private final Set<TypeElement> flows = new LinkedHashSet<>();
    private final Map<String, Set<TypeElement>> entries = new LinkedHashMap<>();
    /** Every round until the processor is done: what a profile's checks are handed. */
    private final Rounds rounds = new Rounds();
    private boolean done;

    /** Also listens for each class javac analyzes, to read the bodies the model cannot see ({@link BodyCheck}). */
    @Override
    public synchronized void init(javax.annotation.processing.ProcessingEnvironment env) {
        super.init(env);
        BodyCheck.install(env);
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        Set<String> out = new LinkedHashSet<>();
        out.add(Reader.API + "*");
        out.addAll(profiles().entries());
        out.addAll(KNOWN_ENTRIES.keySet());
        for (Profile p : profiles().all()) {
            out.addAll(p.annotations());
        }
        return out;
    }

    /**
     * What {@code profiles} accept on a type's own contract, together, and what every library on the processor path
     * vouches for ({@link Vouch}), whatever the profile.
     */
    Shareable.Trust trust(java.util.Collection<Profile> profiles) {
        return trust(profiles, vouches());
    }

    /** As {@link #trust(java.util.Collection)}, with {@code vouches} for the libraries'. */
    static Shareable.Trust trust(java.util.Collection<Profile> profiles, java.util.Collection<Vouch> vouches) {
        Shareable.Trust trust = Shareable.Trust.NONE;
        for (Vouch v : vouches) {
            trust = trust.and(new Shareable.Trust(v.values(), v.handles()));
        }
        for (Profile p : profiles) {
            trust = trust.and(new Shareable.Trust(p.trustedValues(), p.trustedHandles()));
        }
        return trust;
    }

    /** The libraries' vouches on the processor path, found once. */
    private List<Vouch> vouches() {
        if (vouches == null) {
            List<Vouch> found = new ArrayList<>();
            java.util.ServiceLoader.load(Vouch.class, RuntimeProcessor.class.getClassLoader()).forEach(found::add);
            vouches = List.copyOf(found);
        }
        return vouches;
    }

    private Profiles profiles() {
        if (profiles == null) {
            profiles = Profiles.load(RuntimeProcessor.class.getClassLoader(), extra);
        }
        return profiles;
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        // Written in the round the record is seen, so javac compiles the interface with it (RecordWithers).
        TypeElement withers = processingEnv.getElementUtils().getTypeElement(Reader.API + "Withers");
        if (withers != null) {
            RecordWithers writer = new RecordWithers(processingEnv.getMessager(), processingEnv.getFiler());
            for (TypeElement record : ElementFilter.typesIn(round.getElementsAnnotatedWith(withers))) {
                writer.write(record);
            }
        }
        if (done) {
            return false;
        }
        rounds.add(round);
        // A type the wiring reads that does not resolve: said once, and nothing else checked or written (Unresolved).
        if (new Unresolved(processingEnv.getMessager(), processingEnv.getElementUtils()).report(round)) {
            done = true;
            return false;
        }
        declarations(round);
        for (TypeElement a : annotations) {
            String name = a.getQualifiedName().toString();
            Set<TypeElement> annotated = new LinkedHashSet<>(ElementFilter.typesIn(round.getElementsAnnotatedWith(a)));
            if (name.equals(Reader.CONFIGURATION)) {
                configurations.addAll(annotated);
            } else if (PARTS.contains(name)) {
                parts.addAll(annotated);
            } else if (name.equals(Reader.FLOWS)) {
                flows.addAll(annotated);
            } else if (profiles().entries().contains(name) || KNOWN_ENTRIES.containsKey(name)) {
                entries.computeIfAbsent(name, k -> new LinkedHashSet<>()).addAll(annotated);
            }
        }
        if (!entries.isEmpty()) {
            done = true;
            runtime();
        } else if (round.processingOver() && !(configurations.isEmpty() && parts.isEmpty() && flows.isEmpty())) {
            done = true;
            library();
        }
        return false;
    }

    /** The checks one declaration settles alone, each reported where it is found, in the round it is found in. */
    private void declarations(RoundEnvironment round) {
        // Before a profile is chosen: every loaded profile's trust, which refuses no more than the chosen one's.
        Declarations declarations = new Declarations(processingEnv.getMessager(), trust(profiles().all()));
        Set<TypeElement> parts = new LinkedHashSet<>();
        for (String kind : PARTS) {
            parts.addAll(ElementFilter.typesIn(annotated(round, kind)));
        }
        for (TypeElement type : parts) {
            declarations.kinds(type);
        }
        for (String kind : List.of(Reader.COMPONENT, Reader.VIEW, Reader.DAEMON)) {
            for (TypeElement type : ElementFilter.typesIn(annotated(round, kind))) {
                if (!(kind.equals(Reader.VIEW) && Reader.has(type, Reader.COMPONENT))
                        && !(kind.equals(Reader.DAEMON) && (Reader.has(type, Reader.COMPONENT)
                        || Reader.has(type, Reader.VIEW)))) {
                    declarations.component(type);
                }
            }
        }
        for (TypeElement type : ElementFilter.typesIn(annotated(round, Reader.JOB))) {
            declarations.job(type);
        }
        for (TypeElement type : ElementFilter.typesIn(annotated(round, Reader.SOURCE))) {
            declarations.source(type);
        }
        for (TypeElement type : ElementFilter.typesIn(annotated(round, Reader.CONFIGURATION))) {
            declarations.configuration(type);
            declarations.listed(type);
        }
        for (var m : ElementFilter.methodsIn(annotated(round, Reader.PROVIDES))) {
            declarations.provides(m);
        }
        for (var m : ElementFilter.methodsIn(annotated(round, Reader.DEFAULT))) {
            declarations.orphanDefault(m);
        }
        for (var p : annotated(round, Reader.SETTING)) {
            if (p instanceof javax.lang.model.element.VariableElement v) {
                declarations.setting(v);
            }
        }
        for (var m : ElementFilter.methodsIn(annotated(round, Reader.SUBSCRIBE))) {
            declarations.subscribe(m);
        }
    }

    private Set<? extends Element> annotated(RoundEnvironment round, String annotation) {
        TypeElement a = processingEnv.getElementUtils().getTypeElement(annotation);
        return a == null ? Set.of() : round.getElementsAnnotatedWith(a);
    }

    /** The compilation holds an entry: the whole program is in view, so it is checked as one and its wiring written. */
    private void runtime() {
        Profiles.Selected selected = profiles().select(entries.keySet(), KNOWN_ENTRIES);
        if (!(selected instanceof Profiles.Selected.One one)) {
            String why = selected instanceof Profiles.Selected.Refused r ? r.why() : "no entry";
            for (Set<TypeElement> es : entries.values()) {
                for (TypeElement e : es) {
                    report(new Problem(true, Reader.where(e, Reader.simple(e)), why));
                }
            }
            return;
        }
        Profile profile = one.profile();
        Set<TypeElement> found = entries.get(profile.entry());
        if (found.size() > 1) {
            for (TypeElement e : found) {
                report(new Problem(true, Reader.where(e, Reader.simple(e)), "one runtime entry per compilation, and"
                        + " this one has " + found.size()));
            }
            return;
        }
        TypeElement entry = found.iterator().next();
        foreign(profile);
        check(profile);
        Reader reader = new Reader(processingEnv, trust(List.of(profile)));
        Model model = reader.read(profile.environment(), entry, profile.entry(), configurations, parts, flows);
        reader.problems().forEach(this::report);
        Model.Outcome outcome = model.check(profile.rules());
        outcome.problems().forEach(this::report);
        if (reader.problems().stream().anyMatch(Problem::error) || outcome.plan() == null) {
            return;
        }
        AnnotationMirror annotation = Reader.find(entry, profile.entry());
        String name = Reader.string(annotation, "name");
        Entry read = entry(entry, annotation, profile.entry(), name);
        Generator.Result wiring = Generator.write(model, outcome.plan(),
                profile.target(entry.getQualifiedName() + "Wiring", name)
                        .formerNames(List.copyOf(Reader.strings(annotation, "formerNames")))
                        .with(profile.members(model, outcome.plan(), read))
                        .after(profile.after(model, outcome.plan(), read)));
        wiring.problems().forEach(this::report);
        if (wiring.failed()) {
            return;
        }
        try (Writer out = processingEnv.getFiler().createSourceFile(wiring.className(), entry).openWriter()) {
            out.write(wiring.source());
        } catch (IOException e) {
            report(new Problem(true, Reader.where(entry, Reader.simple(entry)), "could not write "
                    + wiring.className() + ": " + e.getMessage()));
        }
    }

    /**
     * A profile-only annotation ({@link Profile#annotations()}) met under another profile: an error at each use, since
     * nothing here would read it and its rules would silently not hold (clean-slate plan §2.2).
     */
    private void foreign(Profile selected) {
        for (Profile other : profiles().all()) {
            if (other == selected) {
                continue;
            }
            for (String a : other.annotations()) {
                TypeElement type = processingEnv.getElementUtils().getTypeElement(a);
                if (type == null || selected.annotations().contains(a)) {
                    continue;
                }
                for (Element e : rounds.getElementsAnnotatedWith(type)) {
                    processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, "@" + type.getSimpleName()
                            + " belongs to the profile of @" + simple(other.entry()) + ", and this compilation runs"
                            + " @" + simple(selected.entry()) + "'s, which does not know it: remove it, or compile"
                            + " this class where @" + simple(other.entry()) + " is the entry", e);
                }
            }
        }
    }

    /**
     * Run {@code profile}'s own checks over the rounds so far (framework migration plan D8): once, as a check may
     * register with {@link BodyCheck#watch} to read bodies once javac has analyzed them.
     */
    private void check(Profile profile) {
        dev.vexelray.runtime.spi.Check.Context context = new dev.vexelray.runtime.spi.Check.Context() {
            @Override
            public javax.annotation.processing.ProcessingEnvironment env() {
                return processingEnv;
            }

            @Override
            public RoundEnvironment round() {
                return rounds;
            }

            @Override
            public Profile profile() {
                return profile;
            }

            @Override
            public void error(Element at, String message) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, at);
            }

            @Override
            public void note(Element at, String message) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.NOTE, message, at);
            }
        };
        for (dev.vexelray.runtime.spi.Check c : profile.checks()) {
            c.check(context);
        }
    }

    private static String simple(String canonical) {
        return canonical.substring(canonical.lastIndexOf('.') + 1);
    }

    /**
     * The entry as the model gives it to the profile (framework migration plan D4): every member of its annotation,
     * defaults included, as source text, so a profile reads its own ({@code @VexelApp}'s {@code icon}) without javac.
     */
    private Entry entry(TypeElement entry, AnnotationMirror annotation, String type, String name) {
        Map<String, String> members = new LinkedHashMap<>();
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> m
                : processingEnv.getElementUtils().getElementValuesWithDefaults(annotation).entrySet()) {
            members.put(m.getKey().getSimpleName().toString(), m.getValue().toString());
        }
        return new Entry(entry.getQualifiedName().toString(), type, name, members, Reader.where(entry,
                Reader.simple(entry)));
    }

    /**
     * No entry: a library, allowed to need what another module supplies. Its modes are every loaded profile's, since
     * which executable it ends up in is the application's question.
     */
    private void library() {
        Environment headless = new HeadlessProfile().environment();
        Set<String> modes = new LinkedHashSet<>(headless.modes());
        List<Environment.Stage> stages = new ArrayList<>(headless.stages());
        for (String entry : profiles().entries()) {
            Profile p = profiles().forEntry(entry).orElseThrow();
            modes.addAll(p.modes());
            p.stages().forEach(s -> stages.add(new Environment.Stage(s.name(), s.payload(), s.each())));
        }
        Environment env = new Environment(headless.phases(), List.copyOf(modes), headless.roots(),
                headless.handBacks(), headless.refused(), headless.applicationMainThread(), headless.viewFloor(),
                stages);
        for (Profile p : profiles().all()) {
            check(p);
        }
        Reader reader = new Reader(processingEnv, trust(profiles().all()));
        Model model = reader.read(env, null, null, configurations, parts, flows);
        reader.problems().forEach(this::report);
        model.check().problems().forEach(this::report);
    }

    private void report(Problem p) {
        Diagnostic.Kind kind = p.error() ? Diagnostic.Kind.ERROR : Diagnostic.Kind.NOTE;
        if (p.where().origin() instanceof Element e) {
            processingEnv.getMessager().printMessage(kind, p.message(), e);
        } else {
            processingEnv.getMessager().printMessage(kind, p.where().name() + ": " + p.message());
        }
    }
}
