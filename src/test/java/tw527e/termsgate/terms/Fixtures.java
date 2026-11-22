package tw527e.termsgate.terms;

import java.time.LocalDate;
import java.util.List;

/** 測試用的條款資料。 */
final class Fixtures {

    private Fixtures() {
    }

    static TermsVersion v(String version, String published, String effective, boolean require) {
        return new TermsVersion(version, LocalDate.parse(published), LocalDate.parse(effective), require, "摘要 " + version);
    }

    static TermsDocument doc(TermsVersion... versions) {
        return new TermsDocument("minecraft", "Minecraft 服務條款", "Minecraft.md", List.of(versions));
    }

    static String json(String document, String version) {
        return """
                {
                  "document": "%s",
                  "title": "%s 條款",
                  "file": "%s.md",
                  "versions": [
                    {"version": "%s", "published_at": "2026-11-24", "effective_at": "2026-12-01",
                     "require_accept": true, "summary": "首次發布"}
                  ]
                }
                """.formatted(document, document, document, version);
    }
}
