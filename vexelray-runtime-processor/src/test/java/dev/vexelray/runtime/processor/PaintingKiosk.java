package dev.vexelray.runtime.processor;

import dev.vexelray.runtime.model.Entry;
import dev.vexelray.runtime.model.Generator;
import dev.vexelray.runtime.model.Plan;
import dev.vexelray.runtime.spi.Check;
import dev.vexelray.runtime.testing.KioskProfile;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.ElementFilter;
import java.util.ArrayList;
import java.util.List;

/**
 * The kiosk with its painters checked and registered (framework migration plan D8, D9): what the GUI profile does for
 * {@code @Draw}, on a made-up annotation, through the SPI alone.
 *
 * <ul>
 *   <li><b>Its check</b> reads each {@code @Paint} method's shape from the rounds, and registers with
 *       {@link BodyCheck#watch} to read its body once javac has analyzed it, held to a {@link BodyCheck.Frame}: it
 *       allocates nothing, logs nothing, and calls no {@code System}.</li>
 *   <li><b>Its {@code after}</b> hands each painter to the screen once its view is built:
 *       {@code Screens.paint(host, canvas -> Board.paint(board.state, canvas));}, the view's state read on each
 *       frame.</li>
 * </ul>
 *
 * Here rather than in {@code -testing}, beside {@link KioskProfile}: a check that reads bodies needs {@code BodyCheck},
 * and this module's tests depend on that one.
 */
final class PaintingKiosk extends KioskProfile {

    /** A painter found: the view, its static method, and the view's one field the painter is handed. */
    record Painter(String view, String method, String field) {
    }

    static final BodyCheck.Frame FRAME = new BodyCheck.Frame("build it in the view's @Subscribe method and keep it in"
            + " the state", List.of(new BodyCheck.Refused("java.lang.System", "A painter is handed its time with its"
            + " state, and never asks the clock", "keep what it needs in the view's state")));

    private final List<Painter> painters = new ArrayList<>();

    @Override
    public List<Check> checks() {
        return List.of(this::check);
    }

    @Override
    public List<Generator.After> after(Plan plan, Entry entry) {
        List<Generator.After> out = new ArrayList<>();
        for (Painter p : painters) {
            out.add(new Generator.After(p.view(), PACKAGE + ".Screens.paint(host, canvas -> " + p.view() + "."
                    + p.method() + "(" + Generator.After.FIELD + "." + p.field() + ", canvas));"));
        }
        return out;
    }

    private void check(Check.Context context) {
        TypeElement paint = context.env().getElementUtils().getTypeElement(PAINT);
        if (paint == null) {
            return;
        }
        for (Element e : context.round().getElementsAnnotatedWith(paint)) {
            if (e instanceof ExecutableElement m) {
                shape(context, m);
            }
        }
        // By name: javac enters a round's classes afresh, so the elements a round gave are not the ones analyzed.
        BodyCheck.watch(context.env(), (type, bodies) -> {
            for (Painter p : painters) {
                if (p.view().equals(type.getQualifiedName().toString())) {
                    for (ExecutableElement m : ElementFilter.methodsIn(type.getEnclosedElements())) {
                        if (m.getSimpleName().contentEquals(p.method())) {
                            bodies.read(m, rules(m));
                        }
                    }
                }
            }
        });
    }

    /** Whether {@code m} is a painter (static, void, on a view, taking its state and the Canvas), kept if it is. */
    private boolean shape(Check.Context context, ExecutableElement m) {
        TypeElement view = (TypeElement) m.getEnclosingElement();
        String where = "@Paint " + view.getSimpleName() + "." + m.getSimpleName();
        if (!Reader.has(view, Reader.VIEW)) {
            context.error(m, where + " is not on a @View: a painter draws a view's state");
            return false;
        }
        if (!m.getModifiers().contains(Modifier.STATIC) || m.getReturnType().getKind() != TypeKind.VOID
                || m.getParameters().size() != 2
                || !m.getParameters().get(1).asType().toString().equals(PACKAGE + ".Canvas")) {
            context.error(m, where + " must be static void (state, Canvas)");
            return false;
        }
        List<VariableElement> holders = new ArrayList<>();
        for (VariableElement f : ElementFilter.fieldsIn(view.getEnclosedElements())) {
            if (!f.getModifiers().contains(Modifier.STATIC) && context.env().getTypeUtils().isSameType(f.asType(),
                    m.getParameters().get(0).asType())) {
                holders.add(f);
            }
        }
        if (holders.size() != 1) {
            context.error(m, where + " takes a " + m.getParameters().get(0).asType() + ", and " + view.getSimpleName()
                    + " has " + holders.size() + " fields of it, where the wiring needs one to read");
            return false;
        }
        painters.add(new Painter(view.getQualifiedName().toString(), m.getSimpleName().toString(),
                holders.get(0).getSimpleName().toString()));
        return true;
    }

    static BodyCheck.Rules rules(ExecutableElement m) {
        return new BodyCheck.Rules("@Paint " + m.getEnclosingElement().getSimpleName() + "." + m.getSimpleName(),
                "A painter runs on every frame and reads only what it is handed (example.kiosk.Paint)",
                "take it from the view's state", "do it in the view's @Subscribe method",
                "send from the view's @Subscribe method", true, true, false, true, true, true, FRAME);
    }
}
