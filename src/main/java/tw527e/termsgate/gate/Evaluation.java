package tw527e.termsgate.gate;

import java.util.List;
import java.util.Optional;
import tw527e.termsgate.terms.TermsStatus;

/** 一位玩家所有必要條款的判斷結果。 */
public record Evaluation(Kind kind, List<DocumentState> documents) {

    public enum Kind {
        /** 放行（可能仍有一般更新的通知）。 */
        ALLOW,
        /** 有條款必須同意 → limbo 流程。 */
        REQUIRE_ACCEPT,
        /** 讀不到資料且 fail_open 為 false → 拒絕。 */
        UNVERIFIABLE
    }

    public Evaluation {
        documents = List.copyOf(documents);
    }

    /** 提示中要列出的條款（必須同意與顯示通知）。 */
    public List<DocumentState> promptDocuments() {
        return documents.stream().filter(DocumentState::needsPrompt).toList();
    }

    public Optional<DocumentState> document(String document) {
        return documents.stream().filter(d -> d.document().equals(document)).findFirst();
    }

    public boolean hasRequired() {
        return documents.stream().anyMatch(d -> d.status() == TermsStatus.REQUIRED);
    }
}
