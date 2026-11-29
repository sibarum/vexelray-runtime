package dev.vexelray.runtime.testing;

import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.spi.HandBack;
import dev.vexelray.runtime.spi.Profile;
import dev.vexelray.runtime.spi.Root;
import dev.vexelray.runtime.spi.Stage;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A profile's strings held against the classes they name: a profile names its host and its host's types by string,
 * so that nothing on the runtime path is on the processor path, and this is what keeps the strings true (clean-slate
 * plan §2.8, "a profile and its host are a pair"). vexelray-framework's {@code FrameworkTableTest} did this for the GUI
 * by hand; a profile's test extends this, with its host on the test class path, and adds what is its own.
 *
 * <pre>{@code
 * final class HeadlessProfileTableTest extends ProfileTableTest {
 *     protected Profile profile() { return new HeadlessProfile(); }
 * }
 * }</pre>
 */
public abstract class ProfileTableTest {

    /** The profile under test. */
    protected abstract Profile profile();

    @Test
    public void theEntryIsAnAnnotation() throws Exception {
        assertTrue(Class.forName(profile().entry()).isAnnotation(), profile().entry());
    }

    @Test
    public void everyPhaseIsAWiringMethodTakingTheHost() throws Exception {
        Profile p = profile();
        Class<?> wiring = Class.forName(p.wiringBase());
        Class<?> host = Class.forName(p.hostType());
        for (String phase : p.phases()) {
            Method m = wiring.getMethod(p.phaseMethod(phase), host);
            assertEquals(void.class, m.getReturnType(), phase);
        }
    }

    @Test
    public void everyRootIsAHostAccessorOfItsTypeFromAPhaseThatExists() throws Exception {
        Profile p = profile();
        Class<?> host = Class.forName(p.hostType());
        for (Root r : p.roots()) {
            Class<?> type = Class.forName(r.type());
            assertTrue(p.phases().contains(r.phase()), r.toString());
            if (r.accessor().isEmpty()) {
                assertTrue(type.isAssignableFrom(host), r.type());
                continue;
            }
            Method m = host.getMethod(r.accessor());
            assertTrue(type.isAssignableFrom(m.getReturnType()), r + " returns " + m.getReturnType());
        }
    }

    @Test
    public void everyHandBackIsAHostMethodTakingItsType() throws Exception {
        Profile p = profile();
        Class<?> host = Class.forName(p.hostType());
        for (HandBack h : p.handBacks()) {
            assertNotNull(host.getMethod(h.method(), Class.forName(h.type())), h.toString());
            assertTrue(p.phases().contains(h.lastPhase()), h.toString());
        }
    }

    @Test
    public void everyStagesHookIsAnAnnotation() throws Exception {
        for (Stage s : profile().stages()) {
            assertTrue(Class.forName(s.hook()).isAnnotation(), s.hook());
            if (!s.payload().isEmpty()) {
                assertNotNull(Class.forName(s.payload()), s.name() + "'s payload " + s.payload());
            }
        }
    }

    @Test
    public void everyRefusedTypeExists() throws Exception {
        for (String refused : profile().refused().keySet()) {
            assertNotNull(Class.forName(refused), refused);
        }
    }

    /** The model reads the profile as an environment, and the generator writes for it, without a throw. */
    @Test
    public void theModelAndTheGeneratorTakeIt() {
        Environment env = profile().environment();
        assertEquals(profile().phases(), env.phases());
        assertEquals(profile().modes(), env.modes());
        assertEquals(profile().phases().size(), profile().target("app.AppWiring", "app").phaseMethods().size());
    }
}
