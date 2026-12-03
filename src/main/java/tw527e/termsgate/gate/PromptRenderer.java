package tw527e.termsgate.gate;

import java.time.format.DateTimeFormatter;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import tw527e.termsgate.command.TermsOverview;
import tw527e.termsgate.config.ChatAcceptConfig;
import tw527e.termsgate.config.GitHubConfig;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.terms.Changelog;
import tw527e.termsgate.terms.ReleaseInfo;
import tw527e.termsgate.terms.TermsVersion;

/** 組出條款提示訊息。 */
public final class PromptRenderer {

    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("MM/dd");

    private PromptRenderer() {
    }

    /**
     * 總標題 → 每份條款一個區塊（標題、摘要、修改紀錄、按鈕）→（選填）聊天同意提示 →（limbo 中）結尾說明。
     */
    public static Component render(Messages messages, Evaluation evaluation, boolean inLimbo,
                                   Optional<ReleaseInfo> release, int changelogMaxLines) {
        return render(messages, evaluation, inLimbo, true, release, changelogMaxLines,
                GitHubConfig.DEFAULT_WEB_BASE_URL, Optional.empty(), Optional.empty());
    }

    public static Component render(Messages messages, Evaluation evaluation, boolean inLimbo, boolean hasLimbo,
                                   Optional<ReleaseInfo> release, int changelogMaxLines, String webBaseUrl,
                                   Optional<ChatChallenge> chatChallenge) {
        return render(messages, evaluation, inLimbo, hasLimbo, release, changelogMaxLines,
                webBaseUrl, chatChallenge, Optional.empty());
    }

    public static Component render(Messages messages, Evaluation evaluation, boolean inLimbo, boolean hasLimbo,
                                   Optional<ReleaseInfo> release, int changelogMaxLines, String webBaseUrl,
                                   Optional<ChatChallenge> chatChallenge, Optional<String> promptId) {
        Component result = messages.get(header(evaluation, inLimbo, hasLimbo));
        for (DocumentState state : evaluation.promptDocuments()) {
            result = result.append(Component.newline())
                    .append(block(messages, state, release, changelogMaxLines, webBaseUrl, promptId));
        }
        if (chatChallenge.isPresent()) {
            result = result.append(Component.newline()).append(chatHint(messages, chatChallenge.get()));
        }
        if (inLimbo) {
            result = result.append(Component.newline()).append(messages.get("prompt.limbo_footer"));
        }
        return result;
    }

    /** 一般更新、在 limbo 中必須同意、無 limbo 模式必須同意、遊玩中有新版本生效，各用不同的標題。 */
    static String header(Evaluation evaluation, boolean inLimbo) {
        return header(evaluation, inLimbo, true);
    }

    static String header(Evaluation evaluation, boolean inLimbo, boolean hasLimbo) {
        if (!evaluation.hasRequired()) {
            return "prompt.header_notice";
        }
        if (inLimbo) {
            return "prompt.header_required";
        }
        return hasLimbo ? "prompt.header_in_game" : "prompt.header_no_limbo";
    }

    private static Component chatHint(Messages messages, ChatChallenge challenge) {
        if (challenge.mode() == ChatAcceptConfig.Mode.ANY) {
            return messages.get("prompt.chat_accept_any");
        }
        return messages.get("prompt.chat_accept_text",
                Placeholder.unparsed("text", challenge.expectedText().orElse("")));
    }

    private static Component block(Messages messages, DocumentState state, Optional<ReleaseInfo> release,
                                   int changelogMaxLines, String webBaseUrl, Optional<String> promptId) {
        TermsVersion v = state.latest().orElseThrow();
        Component block = messages.get("prompt.document_header",
                Placeholder.unparsed("title", state.loaded().document().title()),
                Placeholder.unparsed("version", v.version()),
                Placeholder.unparsed("effective", v.effectiveAt().format(SHORT_DATE)));
        block = block.append(Component.newline())
                .append(messages.get("prompt.summary", Placeholder.unparsed("summary", v.summary())));

        Optional<Changelog> changelog = Changelog.forDocument(release, state.loaded(), v, changelogMaxLines, webBaseUrl);
        if (changelog.isPresent()) {
            block = block.append(changelog(messages, changelog.get()));
        }

        String tokenSuffix = promptId.map(id -> " " + id).orElse("");
        Component action = state.consent()
                ? button(messages, "buttons.accept", "buttons.accept_hover",
                        "/terms accept " + state.document() + tokenSuffix)
                : button(messages, "buttons.acknowledge", "buttons.acknowledge_hover",
                        "/terms acknowledge " + state.document() + tokenSuffix);
        return block.append(Component.newline()).append(messages.get("prompt.actions",
                Placeholder.component("view", TermsOverview.viewButton(messages, state.loaded().fullTextUrl(webBaseUrl, v))),
                Placeholder.component("action", action)));
    }

    /** 修改紀錄的內容一律當純文字插入（unparsed），不經 MiniMessage 解析。 */
    private static Component changelog(Messages messages, Changelog changelog) {
        Component result = Component.empty();
        for (String item : changelog.shown()) {
            result = result.append(Component.newline())
                    .append(messages.get("prompt.changelog_item", Placeholder.unparsed("item", item)));
        }
        if (changelog.remaining() > 0) {
            Component more = messages.get("prompt.changelog_more",
                    Placeholder.unparsed("count", Integer.toString(changelog.remaining())));
            if (changelog.fullUrl().isPresent()) {
                more = more.append(Component.space()).append(messages.get("buttons.changelog")
                        .clickEvent(ClickEvent.openUrl(changelog.fullUrl().get()))
                        .hoverEvent(HoverEvent.showText(messages.get("buttons.changelog_hover"))));
            }
            result = result.append(Component.newline()).append(more);
        }
        return result;
    }

    /** 只把指令填入聊天欄，玩家要自己按 Enter 送出（不可用 runCommand）。 */
    private static Component button(Messages messages, String label, String hover, String command) {
        return messages.get(label)
                .clickEvent(ClickEvent.suggestCommand(command))
                .hoverEvent(HoverEvent.showText(messages.get(hover)));
    }
}
