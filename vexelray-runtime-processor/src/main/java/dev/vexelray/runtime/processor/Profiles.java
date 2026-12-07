package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.spi.Profile;
import dev.vexelray.runtime.spi.Stage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;

/**
 * The profiles on the processor path, and which one a compilation runs (clean-slate plan §2.1).
 *
 * <p>Loaded with {@code ServiceLoader} from javac's path, which is not the application's class path at run time: the
 * runtime's <i>nothing is discovered</i> is about the binary, and a profile never reaches it.
 *
 * <p><b>The rule:</b> each profile declares an entry annotation, and a compilation runs the profile whose entry it
 * uses. No entry (a library, a starter, daemons compiled alone) gets the runtime's checks only. Two entries in one
 * compilation, or an entry whose profile is not on the processor path, is a compile error naming the artifact to add.
 */
public final class Profiles {

    /** What selecting a profile came to: a profile, none (a library), or a reason it can't be compiled. */
    public sealed interface Selected {
        record One(Profile profile) implements Selected {
        }

        record None() implements Selected {
        }

        record Refused(String why) implements Selected {
        }
    }

    private final Map<String, Profile> byEntry;

    private Profiles(Map<String, Profile> byEntry) {
        this.byEntry = byEntry;
    }

    /** The profiles {@code loader} can see, the built-in headless one always among them. */
    public static Profiles load(ClassLoader loader) {
        return load(loader, List.of());
    }

    /** As {@link #load(ClassLoader)}, with {@code extra} besides, as if each were on the path. */
    public static Profiles load(ClassLoader loader, List<Profile> extra) {
        List<Profile> found = new ArrayList<>();
        found.add(new HeadlessProfile());
        for (Profile p : ServiceLoader.load(Profile.class, loader)) {
            if (!(p instanceof HeadlessProfile)) {
                found.add(p);
            }
        }
        found.addAll(extra);
        return of(found);
    }

    /** These profiles, checked: one per entry annotation, and stage names unique per profile and not built-in. */
    public static Profiles of(List<Profile> profiles) {
        Map<String, Profile> byEntry = new LinkedHashMap<>();
        for (Profile p : profiles) {
            Profile was = byEntry.putIfAbsent(p.entry(), p);
            if (was != null) {
                throw new IllegalStateException("two profiles claim the entry @" + simple(p.entry()) + ": "
                        + was.getClass().getName() + " and " + p.getClass().getName());
            }
            Set<String> names = new TreeSet<>();
            Stage.BUILT_IN.forEach(s -> names.add(s.name()));
            for (Stage s : p.stages()) {
                if (!names.add(s.name())) {
                    throw new IllegalStateException(p.getClass().getName() + " declares stage '" + s.name()
                            + "' twice, or a built-in one again");
                }
            }
        }
        return new Profiles(byEntry);
    }

    /** The profile for {@code entry}, if one is on the path. */
    public Optional<Profile> forEntry(String entry) {
        return Optional.ofNullable(byEntry.get(entry));
    }

    /** Every entry annotation a profile on the path claims. */
    public Set<String> entries() {
        return byEntry.keySet();
    }

    /** Every profile on the path, the headless one first. */
    public java.util.Collection<Profile> all() {
        return byEntry.values();
    }

    /**
     * Which profile a compilation runs, given the canonical names of the entry annotations it uses.
     *
     * @param used     entry annotations found on classes in the compilation (known or not)
     * @param artifact what to suggest adding for an entry no profile on the path claims
     */
    public Selected select(Set<String> used, Map<String, String> artifact) {
        if (used.isEmpty()) {
            return new Selected.None();
        }
        if (used.size() > 1) {
            List<String> names = used.stream().map(Profiles::simple).sorted().toList();
            return new Selected.Refused("one entry per compilation, and this one has " + String.join(" and ", names)
                    + ": a module shared by two kinds of executable is compiled with no entry, and each host module"
                    + " with its own (clean-slate plan Q9)");
        }
        String entry = used.iterator().next();
        Profile p = byEntry.get(entry);
        if (p == null) {
            String add = artifact.getOrDefault(entry, "the artifact that ships its profile");
            return new Selected.Refused("@" + simple(entry) + " needs its profile on the processor path: add " + add
                    + " to <annotationProcessorPaths>");
        }
        return new Selected.One(p);
    }

    private static String simple(String canonical) {
        return canonical.substring(canonical.lastIndexOf('.') + 1);
    }
}
