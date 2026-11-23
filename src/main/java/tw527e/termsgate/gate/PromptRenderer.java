package tw527e.termsgate.gate;

import java.time.format.DateTimeFormatter;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import tw527e.termsgate.command.TermsOverview;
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
     * 總標題 → 每份條款一個區塊（標題、摘要、修改紀錄、按鈕）→（limbo 中）結尾說明。
     *
     * @param inLimbo 在 limbo 中時加上說明如何離開的結尾
     * @param release 最新 Release，用來顯示修改紀錄
     * @param changelogMaxLines 每份條款最多顯示幾項修改紀錄
     */
    public static Component render(Messages messages, Evaluation evaluation, boolean inLimbo,
                                   Optional<ReleaseInfo> release, int changelogMaxLines) {
        Component result = messages.get(header(evaluation, inLimbo));
        for (DocumentState state : evaluation.promptDocuments()) {
            result = result.append(Component.newline()).append(block(messages, state, release, changelogMaxLines));
        }
        if (inLimbo) {
            result = result.append(Component.newline()).append(messages.get("prompt.limbo_footer"));
        }
        return result;
    }

    /** 一般更新、在 limbo 中必須同意、遊玩中有新版本生效，各用不同的標題。 */
    static String header(Evaluation evaluation, boolean inLimbo) {
        if (!evaluation.hasRequired()) {
            return "prompt.header_notice";
        }
        return inLimbo ? "prompt.header_required" : "prompt.header_in_game";
    }

    private static Component block(Messages messages, DocumentState state, Optional<ReleaseInfo> release,
                                   int changelogMaxLines) {
        TermsVersion v = state.latest().orElseThrow();
        Component block = messages.get("prompt.document_header",
                Placeholder.unparsed("title", state.loaded().document().title()),
                Placeholder.unparsed("version", v.version()),
                Placeholder.unparsed("effective", v.effectiveAt().format(SHORT_DATE)));
        block = block.append(Component.newline())
                .append(messages.get("prompt.summary", Placeholder.unparsed("summary", v.summary())));

        Optional<Changelog> changelog = Changelog.forDocument(release, state.loaded(), v, changelogMaxLines);
        if (changelog.isPresent()) {
            block = block.append(changelog(messages, changelog.get()));
        }

        Component action = state.consent()
                ? button(messages, "buttons.accept", "buttons.accept_hover", "/terms accept " + state.document())
                : button(messages, "buttons.acknowledge", "buttons.acknowledge_hover",
                        "/terms acknowledge " + state.document());
        return block.append(Component.newline()).append(messages.get("prompt.actions",
                Placeholder.component("view", TermsOverview.viewButton(messages, state.loaded().fullTextUrl())),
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
