package tw527e.termsgate.command;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.gate.StatusReport;
import tw527e.termsgate.storage.AcceptanceRecord;
import tw527e.termsgate.terms.TermsDates;

/** 把 {@link StatusReport} 組成訊息。時間依設定的時區顯示。 */
public final class StatusRenderer {

    private static final DateTimeFormatter BASE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private StatusRenderer() {
    }

    public static Component render(Messages messages, StatusReport report) {
        return render(messages, report, TermsDates.ZONE);
    }

    public static Component render(Messages messages, StatusReport report, ZoneId zone) {
        DateTimeFormatter time = BASE_TIME.withZone(zone == null ? TermsDates.ZONE : zone);
        Component result = messages.get("status.header",
                Placeholder.unparsed("name", report.name()),
                Placeholder.unparsed("uuid", report.uuid().toString()));
        for (StatusReport.Entry entry : report.entries()) {
            String state = entry.status()
                    .map(s -> "status.state." + s.name().toLowerCase(java.util.Locale.ROOT))
                    .orElse("status.state.unknown");
            result = result.append(Component.newline()).append(messages.get("status.document",
                    Placeholder.unparsed("title", entry.title()),
                    Placeholder.unparsed("document", entry.document()),
                    Placeholder.component("state", messages.get(state))));
            if (entry.records().isEmpty()) {
                result = result.append(Component.newline()).append(messages.get("status.no_records"));
            }
            for (AcceptanceRecord record : entry.records()) {
                result = result.append(Component.newline()).append(messages.get("status.record",
                        Placeholder.unparsed("version", record.version()),
                        Placeholder.unparsed("time", time.format(record.acceptedAt())),
                        Placeholder.component("method", messages.get("status.method." + record.method().id())),
                        Placeholder.unparsed("name", record.name())));
            }
        }
        return result;
    }
}
