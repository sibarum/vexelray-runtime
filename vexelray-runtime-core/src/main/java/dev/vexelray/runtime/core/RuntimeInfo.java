// Shape copied from vexelray-framework 3aded73:vexelray-framework-shell/src/main/java/dev/vexelray/framework/shell/AppInfo.java
// Departs: title, width and height are the window's and stay with AppInfo; formerNames moved in from Wiring.
package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Stability;

import java.util.List;
import java.util.Set;

/**
 * The facts from a runtime's entry ({@code @VexelRuntime}, or the identity half of {@code @VexelApp}), as a constant:
 * nothing reads the annotation at run time.
 *
 * <p>{@code AppInfo} is this plus a window's title and size. When vexelray-framework moves onto the runtime, it can
 * hold one of these, or the GUI host can build one from it.
 *
 * @param name        the runtime's name: its home directory, its log names
 * @param formerNames what it was called before
 * @param settingKeys every {@code @Setting} key it declares, so {@code --key=value} is checked against them
 */
@Stability(Stability.Level.EXPERIMENTAL)
public record RuntimeInfo(String name, List<String> formerNames, Set<String> settingKeys) {

    public RuntimeInfo {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("a runtime needs a name: it is its home directory");
        }
        formerNames = List.copyOf(formerNames == null ? List.of() : formerNames);
        settingKeys = Set.copyOf(settingKeys == null ? Set.of() : settingKeys);
    }

    public RuntimeInfo(String name) {
        this(name, List.of(), Set.of());
    }

    public RuntimeInfo(String name, Set<String> settingKeys) {
        this(name, List.of(), settingKeys);
    }
}
