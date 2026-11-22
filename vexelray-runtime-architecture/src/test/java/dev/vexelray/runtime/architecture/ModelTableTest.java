package dev.vexelray.runtime.architecture;

import dev.vexelray.runtime.core.Lifecycle;
import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.processor.HeadlessProfile;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The wiring model names the runtime's types by string, as a profile names its host: these hold each string against
 * the class it names, so a rename on the runtime path is a failing test and not a rule that silently stops applying.
 */
final class ModelTableTest {

    @Test
    void everyTypeTheModelNamesExists() throws Exception {
        for (String name : new String[] {Environment.SENDER, Environment.INBOX, Environment.ALL,
                Environment.OPTIONAL}) {
            assertNotNull(Class.forName(name), name);
        }
        for (String refused : Environment.RUNTIME_REFUSED.keySet()) {
            assertNotNull(Class.forName(refused), refused);
        }
    }

    @Test
    void theModelsDefaultLaneIsTheApis() {
        assertEquals(dev.vexelray.runtime.api.Component.DEFAULT_LANE,
                dev.vexelray.runtime.model.Part.Component.DEFAULT_LANE);
    }

    @Test
    void theModelsBuiltInStagesAreTheLifecycles() {
        assertEquals(Lifecycle.BUILT_IN.stream().map(Lifecycle.Stage::name).toList(), Environment.BUILT_IN_STAGES);
    }

    @Test
    void theHeadlessProfileStatesAnEnvironment() {
        Environment env = new HeadlessProfile().environment();
        assertEquals(new HeadlessProfile().phases(), env.phases());
        assertEquals("", env.viewFloor());
        assertEquals(true, env.applicationMainThread());
    }
}
