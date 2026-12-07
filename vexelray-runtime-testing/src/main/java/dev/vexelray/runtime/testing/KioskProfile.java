package dev.vexelray.runtime.testing;

import dev.vexelray.runtime.model.Entry;
import dev.vexelray.runtime.model.Generator;
import dev.vexelray.runtime.model.Plan;
import dev.vexelray.runtime.spi.Check;
import dev.vexelray.runtime.spi.HandBack;
import dev.vexelray.runtime.spi.Profile;
import dev.vexelray.runtime.spi.Root;
import dev.vexelray.runtime.spi.SettingSource;
import dev.vexelray.runtime.spi.Stage;
import dev.vexelray.runtime.spi.ViewDriver;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A kind of executable that does not exist: a kiosk, a screen of views. The runtime's second profile after the
 * headless one, written to show what a profile with views can do through the SPI, as the GUI's will (framework
 * migration plan M1): it drives views, adds members to the wiring from its entry's own annotation members, and adds a
 * check over Java bodies. A profile author reads it as an example; the runtime's tests compile with it through
 * {@code new RuntimeProcessor(new KioskProfile())}, with {@link #SOURCES} beside the application's.
 *
 * <p>Its run-time half is {@link #SOURCES}, written as source rather than shipped, since nothing runs it: the entry
 * annotation {@code @Kiosk}, the wiring base {@code KioskWiring} with a {@code screen} phase between {@code config} and
 * {@code run}, the host {@code KioskHost} that owns the {@code Screen}, and {@code Screens}, the drainer a view's mail is
 * given to.
 *
 * <ul>
 *   <li><b>Views</b> are built from the {@code screen} phase and may take the {@code Screen}, a main-thread value: a
 *       view is drained on the main thread here, as a window's is.</li>
 *   <li><b>Members</b>: {@code title()} from {@code @Kiosk(title)}, always; {@code fullScreen()} only when
 *       {@code @Kiosk(fullScreen = true)}, so the base's {@code false} stands otherwise.</li>
 * </ul>
 */
public final class KioskProfile implements Profile {

    public static final String PACKAGE = "example.kiosk";
    public static final String ENTRY = PACKAGE + ".Kiosk";
    static final String CORE = "dev.vexelray.runtime.core.";

    /** The profile's run-time half, for a compilation to hold beside the application's sources. */
    public static final List<String> SOURCES = List.of(
            """
            package example.kiosk;
            import java.lang.annotation.*;
            /** The kiosk's entry. */
            @Retention(RetentionPolicy.CLASS) @Target(ElementType.TYPE)
            public @interface Kiosk {
                String name();
                String[] formerNames() default {};
                Class<?>[] starters() default {};
                String title() default "Kiosk";
                boolean fullScreen() default false;
            }
            """,
            """
            package example.kiosk;
            /** What the kiosk's screen is: a main-thread value, as a window is. */
            public final class Screen {
            }
            """,
            """
            package example.kiosk;
            /** The kiosk's host: the runtime's, with the screen it owns. */
            public class KioskHost extends dev.vexelray.runtime.core.Host {
                private final Screen screen = new Screen();
                public KioskHost(dev.vexelray.runtime.core.Launch launch, dev.vexelray.runtime.core.RuntimeInfo info) {
                    super(launch, info);
                }
                public Screen screen() {
                    return screen;
                }
            }
            """,
            """
            package example.kiosk;
            /** The kiosk's wiring: a screen phase between the runtime's two, and the members the profile writes. */
            public abstract class KioskWiring extends dev.vexelray.runtime.core.Wiring {
                public void config(KioskHost host) {
                }
                public void screen(KioskHost host) {
                }
                public void run(KioskHost host) {
                }
                public String title() {
                    return "";
                }
                public boolean fullScreen() {
                    return false;
                }
            }
            """,
            """
            package example.kiosk;
            /** Where a view's mail goes: drained on the screen's thread, in a real kiosk. */
            public final class Screens {
                private Screens() {
                }
                public static <T> void mailbox(KioskHost host, String mailbox, sibarum.atchung.Topic<T> topic,
                                               java.util.function.Consumer<T> subscriber, int capacity,
                                               Object... keys) {
                }
            }
            """);

    /** {@link #SOURCES} with {@code more} after them, for {@code Compilation.of}. */
    public static String[] with(String... more) {
        List<String> all = new ArrayList<>(SOURCES);
        all.addAll(List.of(more));
        return all.toArray(String[]::new);
    }

    @Override
    public String entry() {
        return ENTRY;
    }

    @Override
    public List<String> phases() {
        return List.of("config", "screen", "run");
    }

    @Override
    public String wiringBase() {
        return PACKAGE + ".KioskWiring";
    }

    @Override
    public String phaseMethod(String phase) {
        return phase;
    }

    @Override
    public String hostType() {
        return PACKAGE + ".KioskHost";
    }

    @Override
    public List<Root> roots() {
        return List.of(
                new Root(PACKAGE + ".KioskHost", "", "run", false, true),
                new Root(CORE + "Launch", "launch", "config", false, false),
                new Root(PACKAGE + ".Screen", "screen", "screen", true, true));
    }

    @Override
    public List<HandBack> handBacks() {
        return List.of();
    }

    @Override
    public Map<String, String> refused() {
        return Map.of();
    }

    @Override
    public boolean mainThreadForApplication() {
        return false;
    }

    @Override
    public SettingSource settings() {
        return SettingSource.HOST;
    }

    @Override
    public ViewDriver views() {
        return new ViewDriver("screen", Set.of(PACKAGE + ".Screen"), PACKAGE + ".Screens", Set.of(), true);
    }

    @Override
    public Set<String> trustedValues() {
        return Set.of();
    }

    @Override
    public Set<String> annotations() {
        return Set.of();
    }

    @Override
    public List<Check> checks() {
        return List.of();
    }

    @Override
    public List<String> modes() {
        return List.of("session", "fixed");
    }

    @Override
    public List<Stage> stages() {
        return List.of();
    }

    @Override
    public List<Generator.Member> members(Plan plan, Entry entry) {
        List<Generator.Member> out = new ArrayList<>();
        out.add(Generator.Member.returning("String", "title", entry.member("title")));
        if (entry.isTrue("fullScreen")) {
            out.add(Generator.Member.returning("boolean", "fullScreen", "true"));
        }
        return out;
    }
}
