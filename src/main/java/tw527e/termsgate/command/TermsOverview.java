package tw527e.termsgate.command;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.terms.LoadedDocument;
import tw527e.termsgate.terms.TermsSnapshot;
import tw527e.termsgate.terms.TermsVersion;
import tw527e.termsgate.terms.VersionEvaluator;

/** /terms 顯示的內容：各條款目前（最新已公告）版本與連結。 */
public final class TermsOverview {

    static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("MM/dd");

    private TermsOverview() {
    }

    public static Component render(Messages messages, TermsSnapshot snapshot, List<String> documents, LocalDate today) {
        return render(messages, snapshot, documents, today,
                tw527e.termsgate.config.GitHubConfig.DEFAULT_WEB_BASE_URL);
    }

    public static Component render(Messages messages, TermsSnapshot snapshot, List<String> documents,
                                   LocalDate today, String webBaseUrl) {
        Component result = messages.get("terms.overview_header");
        for (String document : documents) {
            result = result.append(Component.newline())
                    .append(line(messages, snapshot.get(document), document, today, webBaseUrl));
        }
        return result;
    }

    private static Component line(Messages messages, Optional<LoadedDocument> loaded, String document,
                                  LocalDate today, String webBaseUrl) {
        if (loaded.isEmpty()) {
            return messages.get("terms.overview_unavailable", Placeholder.unparsed("document", document));
        }
        LoadedDocument doc = loaded.get();
        Optional<TermsVersion> latest = VersionEvaluator.latestPublished(doc.document(), today);
        if (latest.isEmpty()) {
            return messages.get("terms.overview_unpublished", Placeholder.unparsed("title", doc.document().title()));
        }
        TermsVersion v = latest.get();
        return messages.get("terms.overview_line",
                Placeholder.unparsed("title", doc.document().title()),
                Placeholder.unparsed("version", v.version()),
                Placeholder.unparsed("effective", v.effectiveAt().format(SHORT_DATE)),
                Placeholder.unparsed("summary", v.summary()),
                Placeholder.component("view", viewButton(messages, doc.fullTextUrl(webBaseUrl, v))));
    }

    /** [查看條款]：開啟該版本 tag 的條款全文。 */
    public static Component viewButton(Messages messages, String url) {
        return messages.get("buttons.view")
                .clickEvent(ClickEvent.openUrl(url))
                .hoverEvent(HoverEvent.showText(messages.get("buttons.view_hover")));
    }
}
