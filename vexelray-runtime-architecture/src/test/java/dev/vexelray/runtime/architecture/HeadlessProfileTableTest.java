package dev.vexelray.runtime.architecture;

import dev.vexelray.runtime.core.Host;
import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.processor.HeadlessProfile;
import dev.vexelray.runtime.spi.Profile;
import dev.vexelray.runtime.spi.Stage;
import dev.vexelray.runtime.testing.ProfileTableTest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The headless profile's strings held against the classes they name, as vexelray-framework's
 * {@code FrameworkTableTest} holds its table against {@code Shell}: a profile and its host are a pair (plan §2.8). The
 * checks every profile owes are {@link ProfileTableTest}'s; these are the runtime's own.
 */
final class HeadlessProfileTableTest extends ProfileTableTest {

    @Override
    protected Profile profile() {
        return new HeadlessProfile();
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
    }
}
