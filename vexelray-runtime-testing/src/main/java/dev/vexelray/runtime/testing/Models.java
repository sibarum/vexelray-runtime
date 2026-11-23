package dev.vexelray.runtime.testing;

import dev.vexelray.runtime.model.Environment;
import dev.vexelray.runtime.model.Hook;
import dev.vexelray.runtime.model.Mailbox;
import dev.vexelray.runtime.model.Model;
import dev.vexelray.runtime.model.Param;
import dev.vexelray.runtime.model.Part;
import dev.vexelray.runtime.model.Problem;
import dev.vexelray.runtime.model.Type;
import dev.vexelray.runtime.model.Where;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Short spellings for a wiring model written by hand in a test (clean-slate plan §2.10's third front end), with the
 * common case as the default: a part in every mode, with no hooks, at a place named after it.
 *
 * <pre>{@code
 * Model m = Model.in(profile.environment())
 *         .part(Models.recipe("app.Config", "store", Models.type("app.Store")))
 *         .part(Models.component("app.Editor", Models.param("store", Models.type("app.Store"))))
 *         .build();
 * Models.clean(m.check());
 * }</pre>
 */
public final class Models {

    private Models() {
    }

    public static Type type(String name, Type... args) {
        return Type.of(name, args);
    }

    public static Type sender(Type payload) {
        return Type.of(Environment.SENDER, payload);
    }

    public static Type all(Type piece) {
        return Type.of(Environment.ALL, piece);
    }

    public static Param param(String name, Type type) {
        return Param.of(name, type);
    }

    /** A {@code @Provides} instance method of {@code configuration}, in every mode. */
    public static Part.Provider recipe(String configuration, String method, Type returns, Param... params) {
        return new Part.Provider(configuration, method, returns, List.of(params), false, false, Set.of(),
                Where.named(simple(configuration) + "." + method + "()"));
    }

    /** A {@code @Component} on the logic lane, hearing in {@code mailboxes}. */
    public static Part.Component component(String type, List<Mailbox> mailboxes, Param... params) {
        Type t = Type.of(type);
        return new Part.Component(t, Part.Component.DEFAULT_LANE, false, List.of(), List.of(params), mailboxes,
                List.of(), List.of(), Set.of(), Where.named(t.simple()));
    }

    public static Part.Component component(String type, Param... params) {
        return component(type, List.of(), params);
    }

    /** A {@code @Job} on the shared lane: {@code run(request)} answering {@code reply}, or nothing when null. */
    public static Part.Job job(String type, Type request, Type reply, Param... params) {
        Type t = Type.of(type);
        return new Part.Job(t, Part.Job.Kind.JOB, request, reply, List.of(params), List.of(), List.of(), Set.of(),
                Where.named(t.simple()));
    }

    /** A {@code @Daemon} named after its class, hearing in {@code mailboxes}, with {@code hooks}. */
    public static Part.Daemon daemon(String type, List<Mailbox> mailboxes, List<Hook> hooks, Param... params) {
        Type t = Type.of(type);
        return new Part.Daemon(t, false, List.of(params), mailboxes, List.of(), hooks, Set.of(), Where.named(t.simple()));
    }

    /** Fail with every problem unless {@code outcome} has no error. */
    public static Model.Outcome clean(Model.Outcome outcome) {
        if (outcome.failed()) {
            fail(String.join("\n", outcome.problems().stream().map(Problem::toString).toList()));
        }
        return outcome;
    }

    private static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
