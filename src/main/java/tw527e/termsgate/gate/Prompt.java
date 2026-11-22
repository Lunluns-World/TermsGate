package tw527e.termsgate.gate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 顯示給某位玩家的提示內容：各條款當時顯示的版本，以及要「同意」還是「知道了」。 */
public record Prompt(Map<String, Line> lines) {

    public record Line(String document, String version, boolean consent) {
    }

    public Prompt {
        lines = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(lines));
    }

    public static Prompt of(Evaluation evaluation) {
        Map<String, Line> lines = new LinkedHashMap<>();
        for (DocumentState state : evaluation.promptDocuments()) {
            lines.put(state.document(), new Line(state.document(), state.latest().orElseThrow().version(), state.consent()));
        }
        return new Prompt(lines);
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    public Optional<Line> line(String document) {
        return Optional.ofNullable(lines.get(document));
    }

    /** 移除已處理的條款。 */
    public Prompt without(List<String> documents) {
        Map<String, Line> next = new LinkedHashMap<>(lines);
        documents.forEach(next::remove);
        return new Prompt(next);
    }
}
