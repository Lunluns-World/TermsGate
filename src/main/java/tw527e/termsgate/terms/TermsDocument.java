package tw527e.termsgate.terms;

import java.util.List;

/**
 * 一份條款（對應倉庫中 terms/{document}.json），版本依版本號由小到大排序。
 */
public record TermsDocument(String document, String title, String file, List<TermsVersion> versions) {

    public TermsDocument {
        versions = versions.stream()
                .sorted((a, b) -> TermsVersion.compare(a.version(), b.version()))
                .toList();
    }
}
