// Copied from vexelray-framework c0d4fcb:vexelray-framework-shell/src/test/java/dev/vexelray/framework/shell/FaultPolicyTest.java
// Departs: the report's two tests only, keyed by RuntimeInfo; that an application is started on the policy stays the framework's test.
package dev.vexelray.runtime.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What {@link Faults} says when the bus cannot continue honestly: the sentence, which is what can be checked without the
 * policy, which halts the JVM, being run.
 */
final class FaultsTest {

    private static final RuntimeInfo DEMO = new RuntimeInfo("demo");

    /**
     * The sentence names the runtime and repeats what the fault said.
     *
     * <p>Both halves earn their place. A process on a desk running three of these applications produces a
     * report that has to say <em>which</em>; and a report that summarises the cause instead of quoting it is
     * a second description of a fault that already had one.
     */
    @Test
    void theReportNamesTheRuntimeAndTheCause() {
        String report = Faults.report(DEMO, new IllegalStateException("mailbox 'gui.mutations' full at 1024"));

        assertTrue(report.contains("demo"), report);
        assertTrue(report.contains("mailbox 'gui.mutations' full at 1024"), report);
    }

    /**
     * A cause with no message is named by its type.
     *
     * <p>The alternative is a report reading {@code ... past this: null}, which sends whoever is holding the
     * pager to the formatting code rather than to their own fault.
     */
    @Test
    void aSilentCauseIsStillIdentified() {
        String report = Faults.report(DEMO, new NullPointerException());

        assertTrue(report.contains("java.lang.NullPointerException"), report);
    }
}
