package net.thevpc.naru.desktop.util;

import net.thevpc.naru.desktop.model.EventLogModel;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.elem.NElementFormatterStyle;
import net.thevpc.nuts.elem.NElementWriter;
import net.thevpc.nuts.elem.NObjectElementBuilder;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Text for the desktop event-log panel. Kept out of the widget so the row/detail wording can be
 * tested without Swing, and so the live log and any future headless host read the same thing.
 */
public final class EventLogText {

    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final int MAX_ROW_PAYLOAD = 120;

    private EventLogText() {
    }

    /** One list line: sequence, name, source and a bounded payload preview. */
    public static String rowLabel(EventLogModel.Row row) {
        if (row == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('#').append(row.seq()).append("  ")
                .append(row.name() == null || row.name().isBlank() ? "(unnamed)" : row.name())
                .append("  ·  ").append(row.sessionScoped() ? "session" : "task #" + row.sourceTid());
        if (row.firedAt() != null) {
            sb.append("  ·  ").append(CLOCK.format(row.firedAt()));
        }
        String payload = preview(row.payload());
        if (!payload.isEmpty()) {
            sb.append("  ·  ").append(payload);
        }
        return sb.toString();
    }

    /** The complete detail block: identity, provenance, delivery counts and full payload. */
    public static String detail(EventLogModel.Row row) {
        if (row == null) {
            return "Select an event to read its payload.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%-12s #%d%n", "sequence", row.seq()));
        sb.append(String.format("%-12s %s%n", "name", row.name() == null ? "—" : row.name()));
        sb.append(String.format("%-12s %s%n", "fired",
                row.firedAt() == null ? "—" : row.firedAt() + " (" + CLOCK.format(row.firedAt()) + ")"));
        sb.append(String.format("%-12s %s%n", "source",
                row.sourceTid() < 0 ? "(session)" : "task #" + row.sourceTid()));
        sb.append(String.format("%-12s %s%n", "parent",
                row.sourcePid() < 0 ? "—" : "task #" + row.sourcePid()));
        sb.append(String.format("%-12s visited by %d task(s), consumed by %d task(s)%n",
                "delivery", row.visited(), row.consumed()));
        sb.append('\n').append("payload\n");
        if (row.payload() == null || row.payload().isEmpty()) {
            sb.append("  (empty)\n");
        } else {
            NObjectElementBuilder object = NElement.ofObjectBuilder();
            for (Map.Entry<String, NElement> e : row.payload().entrySet()) {
                object.set(e.getKey(), e.getValue());
            }
            String formatted;
            try {
                formatted = NElementWriter.ofJson()
                        .formatter(NElementFormatterStyle.PRETTY)
                        .formatPlain(object.build());
            } catch (RuntimeException ex) {
                formatted = String.valueOf(row.payload());
            }
            for (String line : formatted.split("\\R", -1)) {
                sb.append("  ").append(line).append('\n');
            }
        }
        return sb.toString();
    }

    private static String preview(Map<String, NElement> payload) {
        if (payload == null || payload.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, NElement> e : payload.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(e.getKey()).append('=').append(singleLine(String.valueOf(e.getValue())));
        }
        String text = sb.append('}').toString();
        return text.length() <= MAX_ROW_PAYLOAD
                ? text : text.substring(0, MAX_ROW_PAYLOAD) + "…";
    }

    private static String singleLine(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\r', ' ').replace('\n', ' ');
        return flat.length() <= 80 ? flat : flat.substring(0, 80) + "…";
    }
}
