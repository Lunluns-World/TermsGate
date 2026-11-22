package tw527e.termsgate.terms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class TermsParserTest {

    private static final String SPEC_EXAMPLE = """
            {
              "document": "minecraft",
              "title": "Minecraft 服務條款",
              "file": "Minecraft.md",
              "versions": [
                {
                  "version": "2026.12.01",
                  "published_at": "2026-11-24",
                  "effective_at": "2026-12-01",
                  "require_accept": true,
                  "summary": "首次發布"
                }
              ]
            }
            """;

    private static String broken(String from, String to) {
        assertTrue(SPEC_EXAMPLE.contains(from), from);
        return SPEC_EXAMPLE.replace(from, to);
    }

    private static void rejects(String json) {
        assertThrows(TermsParseException.class, () -> TermsParser.parse(json, "minecraft"));
    }

    @Test
    void 規格範例可以解析() throws Exception {
        TermsDocument doc = TermsParser.parse(SPEC_EXAMPLE, "minecraft");
        assertEquals("Minecraft 服務條款", doc.title());
        assertEquals("Minecraft.md", doc.file());
        TermsVersion v = doc.versions().getFirst();
        assertEquals("2026.12.01", v.version());
        assertEquals(LocalDate.of(2026, 11, 24), v.publishedAt());
        assertEquals(LocalDate.of(2026, 12, 1), v.effectiveAt());
        assertTrue(v.requireAccept());
        assertEquals("首次發布", v.summary());
    }

    @Test
    void 版本依版本號排序() throws Exception {
        String json = SPEC_EXAMPLE.replace("""
                  ]
                }""", """
                  ,{"version": "2026.06.01", "published_at": "2026-05-01", "effective_at": "2026-06-01",
                    "require_accept": false, "summary": "舊版"}
                  ]
                }""");
        TermsDocument doc = TermsParser.parse(json, "minecraft");
        assertEquals("2026.06.01", doc.versions().get(0).version());
        assertEquals("2026.12.01", doc.versions().get(1).version());
    }

    @Test
    void 不是json() {
        rejects("{not json");
        rejects("[]");
        rejects("");
    }

    @Test
    void document必須和預期相同() {
        rejects(broken("\"document\": \"minecraft\"", "\"document\": \"general\""));
    }

    @Test
    void 版本號格式() {
        rejects(broken("\"version\": \"2026.12.01\"", "\"version\": \"2026.12.1\""));
        rejects(broken("\"version\": \"2026.12.01\"", "\"version\": \"2026.13.01\""));
        rejects(broken("\"version\": \"2026.12.01\"", "\"version\": 20261201"));
    }

    @Test
    void 日期格式() {
        rejects(broken("\"published_at\": \"2026-11-24\"", "\"published_at\": \"2026-02-30\""));
        rejects(broken("\"effective_at\": \"2026-12-01\"", "\"effective_at\": \"12/01\""));
    }

    @Test
    void 生效日不可早於公告日() {
        rejects(broken("\"effective_at\": \"2026-12-01\"", "\"effective_at\": \"2026-11-01\""));
    }

    @Test
    void require_accept必須是布林值() {
        rejects(broken("\"require_accept\": true", "\"require_accept\": \"true\""));
    }

    @Test
    void 缺少欄位() {
        rejects(broken("\"summary\": \"首次發布\"", "\"note\": \"首次發布\""));
        rejects(broken("\"title\": \"Minecraft 服務條款\",", ""));
        rejects(broken("\"title\": \"Minecraft 服務條款\"", "\"title\": \"  \""));
    }

    @Test
    void 版本不可重複() {
        rejects(SPEC_EXAMPLE.replace("""
                  ]
                }""", """
                  ,{"version": "2026.12.01", "published_at": "2026-11-24", "effective_at": "2026-12-01",
                    "require_accept": true, "summary": "重複"}
                  ]
                }"""));
    }

    @Test
    void file必須是安全的相對路徑() {
        rejects(broken("\"file\": \"Minecraft.md\"", "\"file\": \"../secret.md\""));
        rejects(broken("\"file\": \"Minecraft.md\"", "\"file\": \"/etc/passwd\""));
        rejects(broken("\"file\": \"Minecraft.md\"", "\"file\": \"a?b=c\""));
    }

    @Test
    void 沒有版本也算有效() throws Exception {
        String json = """
                {"document": "minecraft", "title": "T", "file": "M.md", "versions": []}
                """;
        assertTrue(TermsParser.parse(json, "minecraft").versions().isEmpty());
    }
}
