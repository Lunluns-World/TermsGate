package tw527e.termsgate.gate;

import java.time.format.DateTimeFormatter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import tw527e.termsgate.command.TermsOverview;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.terms.TermsVersion;

/** 組出條款提示訊息。 */
public final class PromptRenderer {

    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("MM/dd");

    private PromptRenderer() {
    }

    /**
     * @param inLimbo 在 limbo 中時加上說明如何離開的結尾
     */
    public static Component render(Messages messages, Evaluation evaluation, boolean inLimbo) {
        Component result = messages.get(header(evaluation, inLimbo));
        for (DocumentState state : evaluation.promptDocuments()) {
            result = result.append(Component.newline()).append(line(messages, state));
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

    private static Component line(Messages messages, DocumentState state) {
        TermsVersion v = state.latest().orElseThrow();
        Component action = state.consent()
                ? button(messages, "buttons.accept", "buttons.accept_hover", "/terms accept " + state.document())
                : button(messages, "buttons.acknowledge", "buttons.acknowledge_hover",
                        "/terms acknowledge " + state.document());
        return messages.get("prompt.line",
                Placeholder.unparsed("title", state.loaded().document().title()),
                Placeholder.unparsed("version", v.version()),
                Placeholder.unparsed("effective", v.effectiveAt().format(SHORT_DATE)),
                Placeholder.unparsed("summary", v.summary()),
                Placeholder.component("view", TermsOverview.viewButton(messages, state.loaded().fullTextUrl())),
                Placeholder.component("action", action));
    }

    /** 只把指令填入聊天欄，玩家要自己按 Enter 送出（不可用 runCommand）。 */
    private static Component button(Messages messages, String label, String hover, String command) {
        return messages.get(label)
                .clickEvent(ClickEvent.suggestCommand(command))
                .hoverEvent(HoverEvent.showText(messages.get(hover)));
    }
}
