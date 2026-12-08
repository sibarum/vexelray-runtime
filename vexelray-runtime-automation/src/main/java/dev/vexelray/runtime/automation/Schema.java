// Copied from vexelray-gui 4e5555ae:vexelray-gui-automation/src/main/java/dev/vexelray/gui/automation/Schema.java
// Departs: the verbs are read from the Commands served (Commands.help, changes, fields), so a host's own verbs are
// described by the host and the server holds no list of the GUI's; public, so a host reads its own schema.
package dev.vexelray.runtime.automation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The socket describing itself (flight-recorder.md §5, *Describing itself*): {@code help <verb>} for one verb's forms,
 * reply fields and units, and {@code help --schema} for every verb as one line of JSON, from which an adapter can
 * generate tool definitions (§7's MCP route).
 *
 * <p><b>The help text is the source.</b> Each verb's forms and description are read from the help lines the
 * commands served already print ({@link Commands#help}), so the schema cannot list a verb {@code help} does not, or the reverse. What
 * the help lines do not say is added here: whether the verb reads or acts, which capability it needs (the same
 * answer the server enforces), and, for the instrument verbs whose first reply line is {@code key=value} pairs, the
 * keys a script can assert on. A verb whose reply is not such a line says {@code "reply":"text"}.
 */
public final class Schema {

    /** {@code hello}'s first-line keys: the server answers it, so they are the server's to say. */
    private static final Map<String, List<String>> FIELDS = Map.of("hello", List.of("protocol", "app", "pid", "port",
            "serves", "connections", "hand", "this", "file"));

    private Schema() {
    }

    /** One verb as the help lines describe it, plus what they do not say. */
    public record Verb(String name, List<String> forms, String description, boolean acts, Capability needs,
                List<String> fields) {
    }

    /** {@code help --schema}, or {@code help <verb>}, over the verbs {@code commands} serves. */
    public static String answer(String rest, Commands commands) {
        String arg = rest.trim();
        Map<String, Verb> verbs = verbs(commands);
        if (arg.equalsIgnoreCase("--schema")) {
            StringBuilder sb = new StringBuilder("ok verbs=").append(verbs.size()).append(" format=jsonl");
            verbs.values().forEach(v -> sb.append('\n').append(json(v)));
            return sb.toString();
        }
        Verb v = verbs.get(arg.toLowerCase(Locale.ROOT).split("\\s+")[0]);
        if (v == null) {
            return "err no verb '" + arg + "'; help lists them, help --schema describes them";
        }
        StringBuilder sb = new StringBuilder("ok verb=").append(v.name())
                .append(" does=").append(v.acts() ? "acts" : "reads")
                .append(" needs=").append(v.needs().name().toLowerCase(Locale.ROOT))
                .append(" reply=").append(v.fields().isEmpty() ? "text" : String.join(",", v.fields()));
        for (String form : v.forms()) {
            sb.append("\nform    ").append(form);
        }
        return sb.append("\nmeans   ").append(v.description()).toString();
    }

    /** Every verb, in help's order, with its forms gathered from every help line that begins with it. */
    public static Map<String, Verb> verbs(Commands commands) {
        List<String> sources = new ArrayList<>(commands.help());
        sources.add(AutomationServer.HAND_HELP);
        Map<String, List<String>> fields = new LinkedHashMap<>(FIELDS);
        fields.putAll(commands.fields());
        Map<String, List<String>> forms = new LinkedHashMap<>();
        Map<String, StringBuilder> descriptions = new LinkedHashMap<>();
        String current = null;
        for (String source : sources) {
            for (String line : source.split("\n")) {
                if (line.isBlank() || line.equals("ok")) {
                    continue;
                }
                if (Character.isWhitespace(line.charAt(0))) {
                    if (current != null) {
                        descriptions.get(current).append(' ').append(line.trim());
                    }
                    continue;
                }
                String head = line.split("\\s+", 2)[0];
                if (head.startsWith("<")) {
                    current = null;     // a note on targets, not a verb
                    continue;
                }
                int gap = line.indexOf("  ");
                String form = (gap < 0 ? line : line.substring(0, gap)).trim();
                String said = gap < 0 ? "" : line.substring(gap).trim();
                current = head.toLowerCase(Locale.ROOT);
                forms.computeIfAbsent(current, k -> new ArrayList<>()).add(form);
                StringBuilder d = descriptions.computeIfAbsent(current, k -> new StringBuilder());
                if (!said.isEmpty()) {
                    d.append(d.isEmpty() ? "" : "; ").append(said);
                }
            }
        }
        Map<String, Verb> out = new LinkedHashMap<>();
        forms.forEach((name, f) -> {
            String example = f.get(0).contains(" ") ? f.get(0) : name + " x";
            String rest = example.substring(example.indexOf(' ') + 1);
            boolean acts = commands.drives(name + " x") || commands.changes(name) || name.equals("hand");
            Capability needs = name.equals("hello") || name.equals("help") ? Capability.DIAGNOSTICS
                    : name.equals("hand") ? Capability.CONTROL : commands.needs(name + " " + rest);
            out.put(name, new Verb(name, List.copyOf(f), descriptions.get(name).toString(), acts, needs,
                    fields.getOrDefault(name, List.of())));
        });
        return out;
    }

    private static String json(Verb v) {
        StringBuilder sb = new StringBuilder("{\"verb\":").append(str(v.name())).append(",\"forms\":[");
        for (int i = 0; i < v.forms().size(); i++) {
            sb.append(i == 0 ? "" : ",").append(str(v.forms().get(i)));
        }
        sb.append("],\"does\":").append(str(v.acts() ? "acts" : "reads"))
                .append(",\"needs\":").append(str(v.needs().name().toLowerCase(Locale.ROOT)))
                .append(",\"reply\":");
        if (v.fields().isEmpty()) {
            sb.append("\"text\"");
        } else {
            sb.append('[');
            for (int i = 0; i < v.fields().size(); i++) {
                sb.append(i == 0 ? "" : ",").append(str(v.fields().get(i)));
            }
            sb.append(']');
        }
        return sb.append(",\"means\":").append(str(v.description())).append('}').toString();
    }

    private static String str(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
