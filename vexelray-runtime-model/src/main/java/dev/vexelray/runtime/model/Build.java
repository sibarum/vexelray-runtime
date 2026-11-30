package dev.vexelray.runtime.model;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a runtime was built from, as its front end read it (clean-slate plan Q6, ruled 2026-11-30): the annotation
 * processor from the bill {@code vexelray-build-maven-plugin} writes into the class output, another front end from
 * its own build. Optional on the {@link Model}: without it, the generated wiring leaves {@code Wiring.build()} unknown.
 *
 * <p>The fields are {@code BuildInfo}'s, which the generator writes them into, as plain data so that the model needs
 * nothing from {@code -core}.
 *
 * @param group    the Maven groupId, or {@code -}
 * @param artifact the Maven artifactId, or {@code -}
 * @param version  the Maven version, or {@code -}
 * @param source   the exact source: the commit, plus {@code +dirty.<digest>} of any uncommitted change
 * @param stack    each stamped part it was built with, as {@code group:artifact:version@source}
 * @param name     the proper name, or empty
 * @param built    when this identity was first built, as an ISO-8601 instant, or empty
 * @param notices  where its third-party notices are read, or empty
 * @param issues   where problems are reported, by {@code group:artifact}, in the bill's order
 */
public record Build(String group, String artifact, String version, String source, List<String> stack, String name,
                    String built, String notices, Map<String, String> issues) {

    public Build {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(artifact, "artifact");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(source, "source");
        stack = List.copyOf(stack);
        name = name == null ? "" : name;
        built = built == null ? "" : built;
        notices = notices == null ? "" : notices;
        // Kept in the bill's order, which is the order the generated wiring lists them in.
        issues = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(issues == null ? Map.of() : issues));
    }
}
