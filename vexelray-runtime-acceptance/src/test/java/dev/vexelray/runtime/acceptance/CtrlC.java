package dev.vexelray.runtime.acceptance;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Arrays;

/**
 * Ctrl+C on Windows, as a person at a console gives it, for a test. Two commands, each a process of its own, since each
 * changes its process's console:
 *
 * <ul>
 *   <li>{@code launch <command...>} runs the command with Ctrl+C <b>enabled</b>, its output passed through, and exits
 *       with its status. A process started with Ctrl+C disabled (a new process group, as a build tool or an agent may
 *       start its children) passes that on to everything it starts, so a runtime under it would never see the event;
 *       a terminal's does. This launcher puts back the terminal's case.</li>
 *   <li>{@code press <pid>} leaves its own console, joins that process's, ignores the event itself and sends Ctrl+C to
 *       the console. A process started by {@code ProcessBuilder} has a console of its own with no window, so only it
 *       hears.</li>
 * </ul>
 *
 * <p>Through the foreign function API, so nothing native is built.
 */
public final class CtrlC {

    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup KERNEL32 = SymbolLookup.libraryLookup("kernel32", Arena.global());

    private CtrlC() {
    }

    private static MethodHandle kernel32(String name, FunctionDescriptor d) {
        return LINKER.downcallHandle(KERNEL32.find(name).orElseThrow(), d);
    }

    public static void main(String[] args) throws Throwable {
        MethodHandle handler = kernel32("SetConsoleCtrlHandler",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        if (args[0].equals("launch")) {
            if ((int) handler.invokeExact(MemorySegment.NULL, 0) == 0) {    // Ctrl+C enabled, and inherited so
                System.exit(3);
            }
            // Piped, not inherited: a child given pipes gets a console of its own (no window), which {@code press} joins.
            Process p = new ProcessBuilder(Arrays.copyOfRange(args, 1, args.length)).redirectErrorStream(true).start();
            p.getInputStream().transferTo(System.out);
            System.out.flush();
            System.exit(p.waitFor());
        }
        int pid = Integer.parseInt(args[1]);
        MethodHandle free = kernel32("FreeConsole", FunctionDescriptor.of(ValueLayout.JAVA_INT));
        MethodHandle attach = kernel32("AttachConsole",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        MethodHandle generate = kernel32("GenerateConsoleCtrlEvent",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        int ignored = (int) free.invokeExact();
        if ((int) attach.invokeExact(pid) == 0) {
            System.err.println("could not attach to the console of " + pid);
            System.exit(2);
        }
        if ((int) handler.invokeExact(MemorySegment.NULL, 1) == 0) {     // this process ignores what it sends
            System.exit(3);
        }
        if ((int) generate.invokeExact(0, 0) == 0) {                      // CTRL_C_EVENT, to the whole console
            System.exit(4);
        }
        Thread.sleep(500);      // the event is delivered on a thread of the target's; stay on its console till then
        System.exit(0);
    }
}
