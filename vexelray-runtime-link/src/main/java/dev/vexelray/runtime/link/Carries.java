package dev.vexelray.runtime.link;

import sibarum.intrabuf.SchemaInfo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What an end carries, as a {@link Hello} sends it, and the accept end's judgment of a peer's list against its own
 * (clean-slate plan Q23): by topic name, direction and intrabuf schema, before any message crosses. Directions are the
 * accept end's: {@code up} from the peer, {@code down} to it.
 *
 * <p>A peer may carry fewer topics than the accept end: what it does not hear is not sent to it. Each topic it does
 * carry must be one the end carries, the same way, with the same schema: the same name, id, major and compatibility,
 * and at one minor either the same fingerprint, or another minor the reader can read. A {@code STRICT} schema reads its
 * own minor only; a {@code BACKWARD} reader reads its minor and older ones; {@code FULL} reads any minor.
 */
final class Carries {

    /** One carried topic. */
    record Line(String direction, String topic, String schema, int id, int major, int minor, String compat,
                long fingerprint) {

        String write() {
            return String.join(" ", direction, topic, schema, Integer.toString(id), Integer.toString(major),
                    Integer.toString(minor), compat, Long.toString(fingerprint));
        }
    }

    static final String UP = "up";
    static final String DOWN = "down";

    private Carries() {
    }

    /** The lines for an end's topics, in the accept end's directions. */
    static List<Line> of(List<Link.Carried<?>> up, List<Link.Carried<?>> down) {
        List<Line> lines = new ArrayList<>();
        for (Link.Carried<?> c : up) {
            lines.add(line(UP, c));
        }
        for (Link.Carried<?> c : down) {
            lines.add(line(DOWN, c));
        }
        return List.copyOf(lines);
    }

    private static Line line(String direction, Link.Carried<?> c) {
        SchemaInfo s = c.type().schema();
        if (c.topic().name().contains(" ") || s.name().contains(" ")) {
            throw new IllegalArgumentException("a topic a link carries is named without spaces: " + c.topic().name());
        }
        return new Line(direction, c.topic().name(), s.name(), s.id(), s.major(), s.minor(), s.compat().name(),
                s.fingerprint());
    }

    static String write(List<Line> lines) {
        StringBuilder out = new StringBuilder();
        for (Line l : lines) {
            out.append(l.write()).append('\n');
        }
        return out.toString();
    }

    /** {@code text} read back; {@code null} when it is not what {@link #write} writes. */
    static List<Line> read(String text) {
        List<Line> lines = new ArrayList<>();
        for (String row : text.split("\n")) {
            if (row.isBlank()) {
                continue;
            }
            String[] f = row.split(" ");
            if (f.length != 8 || !(f[0].equals(UP) || f[0].equals(DOWN))) {
                return null;
            }
            try {
                lines.add(new Line(f[0], f[1], f[2], Integer.parseInt(f[3]), Integer.parseInt(f[4]),
                        Integer.parseInt(f[5]), f[6], Long.parseLong(f[7])));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return lines;
    }

    /**
     * Why {@code runtime}'s list {@code theirs} does not match {@code ours}, naming the topic; {@code null} when it
     * does, and then {@code hears} has the topics it hears from the end.
     */
    static String judge(String end, String runtime, List<Line> theirs, List<Line> ours, Set<String> hears) {
        if (theirs == null) {
            return runtime + "'s hello is not one this build of " + end + " reads";
        }
        Map<String, Line> mine = new LinkedHashMap<>();
        for (Line l : ours) {
            mine.put(l.direction() + " " + l.topic(), l);
        }
        Set<String> heard = new TreeSet<>();
        for (Line t : theirs) {
            Line m = mine.get(t.direction() + " " + t.topic());
            String topic = t.topic();
            if (m == null) {
                String other = t.direction().equals(UP) ? DOWN : UP;
                return mine.containsKey(other + " " + topic)
                        ? topic + ": " + runtime + " carries it " + t.direction() + ", and " + end + " carries it " + other
                        : topic + ": " + runtime + " carries it, and " + end + " does not";
            }
            if (!m.schema().equals(t.schema()) || m.id() != t.id()) {
                return topic + ": " + runtime + " carries it as " + t.schema() + " (" + t.id() + "), and " + end
                        + " as " + m.schema() + " (" + m.id() + ")";
            }
            if (m.major() != t.major()) {
                return topic + ": " + t.schema() + " is at major " + t.major() + " in " + runtime + " and "
                        + m.major() + " in " + end + ": a major version does not read another";
            }
            if (!m.compat().equals(t.compat())) {
                return topic + ": " + t.schema() + " is " + t.compat() + " in " + runtime + " and " + m.compat()
                        + " in " + end;
            }
            if (m.minor() == t.minor()) {
                if (m.fingerprint() != t.fingerprint()) {
                    return topic + ": " + t.schema() + " " + t.major() + "." + t.minor() + " has another shape in "
                            + runtime + " than in " + end + ", at the same version: one changed it without a new"
                            + " minor";
                }
            } else {
                // The writer is the end that sends it: the peer for up, this end for down.
                int writer = t.direction().equals(UP) ? t.minor() : m.minor();
                int reader = t.direction().equals(UP) ? m.minor() : t.minor();
                boolean reads = switch (m.compat()) {
                    case "FULL" -> true;
                    case "BACKWARD" -> reader > writer;
                    default -> false;
                };
                if (!reads) {
                    return topic + ": " + t.schema() + " is " + m.compat() + ", and a reader at minor " + reader
                            + " does not read a writer at minor " + writer + " (" + runtime + " is at "
                            + t.minor() + ", " + end + " at " + m.minor() + ")";
                }
            }
            if (t.direction().equals(DOWN)) {
                heard.add(topic);
            }
        }
        hears.addAll(heard);
        return null;
    }
}
