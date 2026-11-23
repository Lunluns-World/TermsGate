package tw527e.termsgate.terms;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 目前有效的條款資料。不可變；更新時整份替換。
 *
 * @param release 最新一次讀到的 Release（修改紀錄用）；從未讀到時為空
 */
public record TermsSnapshot(Map<String, LoadedDocument> documents, Optional<ReleaseInfo> release) {

    public static final TermsSnapshot EMPTY = new TermsSnapshot(Map.of());

    public TermsSnapshot {
        documents = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(documents));
        java.util.Objects.requireNonNull(release, "release");
    }

    public TermsSnapshot(Map<String, LoadedDocument> documents) {
        this(documents, Optional.empty());
    }

    public Optional<LoadedDocument> get(String document) {
        return Optional.ofNullable(documents.get(document));
    }
}
