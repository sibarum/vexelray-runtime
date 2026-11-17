package dev.vexelray.runtime.architecture;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.processor.HeadlessProfile;
import dev.vexelray.runtime.spi.Profile;
import dev.vexelray.runtime.spi.Root;
import dev.vexelray.runtime.spi.Stage;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The headless profile's strings held against the classes they name, as vexelray-framework's
 * {@code FrameworkTableTest} holds its table against {@code Shell}: a profile and its host are a pair (plan §2.8).
 * Written to be the base every profile's table test reuses once {@code -testing} exists.
 */
final class HeadlessProfileTableTest {

    private final Profile profile = new HeadlessProfile();

    @Test
    void everyPhaseIsAWiringMethodTakingTheHost() throws Exception {
        Class<?> wiring = Class.forName(profile.wiringBase());
        Class<?> host = Class.forName(profile.hostType());
        for (String phase : profile.phases()) {
            Method m = wiring.getMethod(profile.phaseMethod(phase), host);
            assertEquals(void.class, m.getReturnType(), phase);
        }
    }

    @Test
    void everyRootIsAHostAccessorOfItsType() throws Exception {
        Class<?> host = Class.forName(profile.hostType());
        for (Root r : profile.roots()) {
            Class<?> type = Class.forName(r.type());
            if (r.accessor().isEmpty()) {
                assertTrue(type.isAssignableFrom(host), r.type());
                continue;
            }
            Method m = host.getMethod(r.accessor());
            assertTrue(type.isAssignableFrom(m.getReturnType()), r + " returns " + m.getReturnType());
            assertTrue(profile.phases().contains(r.phase()), r.toString());
        }
    }

    /** The processor's view of the built-in stages and the runtime's must agree, name, order and failure. */
    @Test
    void theBuiltInStagesAgreeWithTheLifecycle() throws Exception {
        List<Lifecycle.Stage> runtime = Lifecycle.BUILT_IN;
        assertEquals(runtime.size(), Stage.BUILT_IN.size());
        for (int i = 0; i < runtime.size(); i++) {
            Lifecycle.Stage r = runtime.get(i);
            Stage s = Stage.BUILT_IN.get(i);
            assertEquals(r.name(), s.name());
            assertEquals(r.order() == Lifecycle.Order.REVERSE, s.reverse(), s.name());
            assertEquals(r.failure() == Lifecycle.Failure.HALT, s.haltOnFailure(), s.name());
            assertTrue(Class.forName(s.hook()).isAnnotation(), s.hook());
            // @Hook is CLASS-retained, so its value is read from the pool: the stage's name is a constant there.
            assertTrue(ConstantPool.of(Class.forName(s.hook())).contains("Ldev/vexelray/runtime/api/Hook;"), s.hook());
        }
    }

    @Test
    void theHeadlessHostIsAHost() throws Exception {
        assertTrue(Host.class.isAssignableFrom(Class.forName("dev.vexelray.runtime.host.HeadlessHost")));
        assertTrue(Class.forName(profile.entry()).isAnnotation());
    }
}
