package tw527e.termsgate.gate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * /terms accept 與 /terms acknowledge 的暫存比對。記錄的是提示當時顯示的版本；
 * 若提示識別碼不符（例如點到舊按鈕或舊聊天挑戰）或顯示的版本已不是最新，不記錄，改為重新顯示提示。
 */
public final class PromptCheck {

    public sealed interface Result {
    }

    /** 沒有暫存提示（例如直接手打指令）→ 先顯示提示，不記錄。 */
    public record NoPrompt() implements Result {
    }

    /** 提示中沒有這份條款，或這份條款不能用這個指令處理。 */
    public record NotInPrompt(String document) implements Result {
    }

    /** 提示已過期（或點到舊版提示的按鈕／舊聊天挑戰）→ 重新顯示最新提示，不記錄。 */
    public record Stale() implements Result {
    }

    /** 可以記錄這些條款與版本。 */
    public record Accepted(List<Prompt.Line> lines) implements Result {
    }

    private PromptCheck() {
    }

    /**
     * @param document 指定的條款；空表示同意提示中的所有條款（機器人或聊天輸入使用）
     */
    public static Result accept(Optional<Prompt> prompt, Optional<String> document, Evaluation current) {
        return accept(prompt, document, Optional.empty(), current);
    }

    public static Result accept(Optional<Prompt> prompt, Optional<String> document,
                                Optional<String> expectedPromptId, Evaluation current) {
        if (prompt.isEmpty() || prompt.get().isEmpty()) {
            return new NoPrompt();
        }
        if (expectedPromptId.isPresent() && !prompt.get().id().equals(expectedPromptId.get())) {
            return new Stale();
        }
        List<Prompt.Line> lines = new ArrayList<>();
        if (document.isPresent()) {
            Optional<Prompt.Line> line = prompt.get().line(document.get());
            if (line.isEmpty()) {
                return new NotInPrompt(document.get());
            }
            lines.add(line.get());
        } else {
            lines.addAll(prompt.get().lines().values());
        }
        for (Prompt.Line line : lines) {
            if (!isCurrent(line, current)) {
                return new Stale();
            }
        }
        return new Accepted(List.copyOf(lines));
    }

    /** 「知道了」只能用在不需同意的一般更新。 */
    public static Result acknowledge(Optional<Prompt> prompt, String document, Evaluation current) {
        return acknowledge(prompt, document, Optional.empty(), current);
    }

    public static Result acknowledge(Optional<Prompt> prompt, String document,
                                     Optional<String> expectedPromptId, Evaluation current) {
        if (prompt.isEmpty() || prompt.get().isEmpty()) {
            return new NoPrompt();
        }
        if (expectedPromptId.isPresent() && !prompt.get().id().equals(expectedPromptId.get())) {
            return new Stale();
        }
        Optional<Prompt.Line> line = prompt.get().line(document);
        if (line.isEmpty() || line.get().consent()) {
            return new NotInPrompt(document);
        }
        if (!isCurrent(line.get(), current)) {
            return new Stale();
        }
        // 提示顯示後若變成需要同意（例如新公告了需同意的版本），也不能再用「知道了」
        Optional<DocumentState> state = current.document(document);
        if (state.isEmpty() || state.get().consent()) {
            return new Stale();
        }
        return new Accepted(List.of(line.get()));
    }

    private static boolean isCurrent(Prompt.Line line, Evaluation current) {
        return current.document(line.document())
                .map(state -> state.latest()
                        .map(latest -> latest.version().equals(line.version())
                                && (line.revision().isEmpty()
                                        || state.loaded().revisionKey(latest).equals(line.revision())))
                        .orElse(false))
                .orElse(false);
    }
}
