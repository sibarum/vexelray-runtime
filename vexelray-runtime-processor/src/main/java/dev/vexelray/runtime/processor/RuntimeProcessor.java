package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.model.Generator;
import dev.vexelray.runtime.model.Model;
import dev.vexelray.runtime.model.Problem;
import dev.vexelray.runtime.spi.Profile;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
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
 * <p><b>Not here yet</b>: the checks that read Java bodies ({@code StepCheck}'s ledger and delivery rules, a profile's
 * {@code Check}s), deep immutability beyond a declaration's own fields ({@code Shareable}), destinations, and bound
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
    private final Set<TypeElement> configurations = new LinkedHashSet<>();
    private final Set<TypeElement> parts = new LinkedHashSet<>();
    private final Map<String, Set<TypeElement>> entries = new LinkedHashMap<>();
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
        return out;
    }

    private Profiles profiles() {
        if (profiles == null) {
            profiles = Profiles.load(RuntimeProcessor.class.getClassLoader());
        }
        return profiles;
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        if (done) {
            return false;
        }
        for (TypeElement a : annotations) {
            String name = a.getQualifiedName().toString();
            Set<TypeElement> annotated = new LinkedHashSet<>(ElementFilter.typesIn(round.getElementsAnnotatedWith(a)));
            if (name.equals(Reader.CONFIGURATION)) {
                configurations.addAll(annotated);
            } else if (PARTS.contains(name)) {
                parts.addAll(annotated);
            } else if (profiles().entries().contains(name) || KNOWN_ENTRIES.containsKey(name)) {
                entries.computeIfAbsent(name, k -> new LinkedHashSet<>()).addAll(annotated);
            }
        }
        if (!entries.isEmpty()) {
            done = true;
            runtime();
        } else if (round.processingOver() && !(configurations.isEmpty() && parts.isEmpty())) {
            done = true;
            library();
        }
        return false;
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
        Reader reader = new Reader(processingEnv);
        Model model = reader.read(profile.environment(), entry, profile.entry(), configurations, parts);
        reader.problems().forEach(this::report);
        Model.Outcome outcome = model.check(profile.rules());
        outcome.problems().forEach(this::report);
        if (!reader.problems().isEmpty() || outcome.plan() == null) {
            return;
        }
        String name = Reader.string(Reader.find(entry, profile.entry()), "name");
        Generator.Result wiring = Generator.write(model, outcome.plan(),
                profile.target(entry.getQualifiedName() + "Wiring", name));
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
        Reader reader = new Reader(processingEnv);
        Model model = reader.read(env, null, null, configurations, parts);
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
