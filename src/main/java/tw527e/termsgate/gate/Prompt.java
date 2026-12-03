package tw527e.termsgate.gate;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 顯示給某位玩家的提示內容：唯一提示識別碼、各條款當時顯示的版本、要「同意」還是「知道了」，
 * 以及可選的聊天輸入挑戰與是否於 limbo 中顯示。
 */
public record Prompt(
        String id,
        Map<String, Line> lines,
        Optional<ChatChallenge> chatChallenge,
        boolean inLimbo) {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public record Line(String document, String version, boolean consent, String revision) {
        public Line(String document, String version, boolean consent) {
            this(document, version, consent, "");
        }

        public Line {
            revision = revision == null ? "" : revision;
        }
    }

    public Prompt(Map<String, Line> lines) {
        this(newId(), lines, Optional.empty(), false);
    }

    public Prompt(Map<String, Line> lines, Optional<ChatChallenge> chatChallenge) {
        this(newId(), lines, chatChallenge, false);
    }

    public Prompt {
        id = (id == null || id.isBlank()) ? newId() : id;
        lines = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(lines));
        chatChallenge = chatChallenge == null ? Optional.empty() : chatChallenge;
    }

    public static String newId() {
        byte[] bytes = new byte[4];
        RANDOM.nextBytes(bytes);
        char[] out = new char[8];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    public static Prompt of(Evaluation evaluation) {
        return of(evaluation, Optional.empty());
    }

    public static Prompt of(Evaluation evaluation, Optional<ChatChallenge> chatChallenge) {
        return of(newId(), evaluation, chatChallenge, false);
    }

    public static Prompt of(String id, Evaluation evaluation, Optional<ChatChallenge> chatChallenge, boolean inLimbo) {
        Map<String, Line> lines = new LinkedHashMap<>();
        for (DocumentState state : evaluation.promptDocuments()) {
            var latest = state.latest().orElseThrow();
            String rev = state.loaded().revisionKey(latest);
            lines.put(state.document(), new Line(state.document(), latest.version(), state.consent(), rev));
        }
        return new Prompt(id, lines, chatChallenge, inLimbo);
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    /** 提示中是否包含至少一份需要「同意」的條款。 */
    public boolean hasConsent() {
        return lines.values().stream().anyMatch(Line::consent);
    }

    public Optional<Line> line(String document) {
        return Optional.ofNullable(lines.get(document));
    }

    /** 移除已處理的條款代號；若已無需同意的條款，同時清除聊天挑戰。 */
    public Prompt without(List<String> documents) {
        Map<String, Line> next = new LinkedHashMap<>(lines);
        documents.forEach(next::remove);
        boolean stillHasConsent = next.values().stream().anyMatch(Line::consent);
        return new Prompt(id, next, stillHasConsent ? chatChallenge : Optional.empty(), inLimbo);
    }

    /**
     * 僅移除與本次成功寫入「完全相同版本」的條款，避免寫入期間已更新的新版提示被誤刪。
     */
    public Prompt withoutAccepted(List<Line> accepted) {
        Map<String, Line> next = new LinkedHashMap<>(lines);
        for (Line line : accepted) {
            Line existing = next.get(line.document());
            if (existing != null && existing.version().equals(line.version())
                    && (line.revision().isEmpty() || existing.revision().equals(line.revision()))) {
                next.remove(line.document());
            }
        }
        boolean stillHasConsent = next.values().stream().anyMatch(Line::consent);
        return new Prompt(id, next, stillHasConsent ? chatChallenge : Optional.empty(), inLimbo);
    }

    /** 清除已失效的聊天挑戰（例如設定重載後模式改變）。 */
    public Prompt withoutChatChallenge() {
        return new Prompt(id, lines, Optional.empty(), inLimbo);
    }
}
