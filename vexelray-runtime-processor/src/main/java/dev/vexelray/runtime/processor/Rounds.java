package dev.vexelray.runtime.processor;

import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The rounds a compilation has had so far, as one: what a profile's {@code Check} is handed (framework migration plan
 * D8). A check runs once, when the processor knows which profile the compilation runs, which may be a round after the
 * one its annotations were in, or the last, empty round of a library.
 */
final class Rounds implements RoundEnvironment {

    private final List<RoundEnvironment> rounds = new ArrayList<>();

    void add(RoundEnvironment round) {
        rounds.add(round);
    }

    @Override
    public boolean processingOver() {
        return !rounds.isEmpty() && rounds.get(rounds.size() - 1).processingOver();
    }

    @Override
    public boolean errorRaised() {
        return rounds.stream().anyMatch(RoundEnvironment::errorRaised);
    }

    @Override
    public Set<? extends Element> getRootElements() {
        Set<Element> out = new LinkedHashSet<>();
        rounds.forEach(r -> out.addAll(r.getRootElements()));
        return out;
    }

    @Override
    public Set<? extends Element> getElementsAnnotatedWith(TypeElement a) {
        Set<Element> out = new LinkedHashSet<>();
        rounds.forEach(r -> out.addAll(r.getElementsAnnotatedWith(a)));
        return out;
    }

    @Override
    public Set<? extends Element> getElementsAnnotatedWith(Class<? extends Annotation> a) {
        Set<Element> out = new LinkedHashSet<>();
        rounds.forEach(r -> out.addAll(r.getElementsAnnotatedWith(a)));
        return out;
    }
}
