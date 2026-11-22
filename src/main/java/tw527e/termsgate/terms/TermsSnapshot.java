package tw527e.termsgate.terms;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** 目前有效的條款資料。不可變；更新時整份替換。 */
public record TermsSnapshot(Map<String, LoadedDocument> documents) {

    public static final TermsSnapshot EMPTY = new TermsSnapshot(Map.of());

    public TermsSnapshot {
        documents = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(documents));
    }

    public Optional<LoadedDocument> get(String document) {
        return Optional.ofNullable(documents.get(document));
    }
}
