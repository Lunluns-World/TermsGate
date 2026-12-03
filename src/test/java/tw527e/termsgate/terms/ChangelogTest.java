package tw527e.termsgate.terms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static tw527e.termsgate.terms.Fixtures.v;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ChangelogTest {

    private static final String REPO = "Lunluns-World/Rules-Terms";
    private static final String URL = "https://github.com/" + REPO + "/releases/tag/v2";

    private static final String BODY = """
            ## 全平台通用服務條款
            <!-- general -->
            - 調整定義 (1234abc)

            ## Minecraft 服務條款
            <!-- minecraft -->
            - 新增公共建築規範 (a1b2c3d)
            - 修正第 3 條錯字 (e4f5a6b)
            - 第三項 (0123456789abcdef0123456789abcdef01234567)
            - 第四項
            - 第五項 (deadbee)
            ## 其他
            - 不屬於 minecraft
            """;

    private static final TermsVersion V1 = v("2026.12.01", "2026-11-24", "2026-12-01", true);
    private static final TermsVersion V2 = v("2026.12.15", "2026-12-15", "2026-12-22", true);

    private static LoadedDocument loaded(String tag, TermsVersion... versions) {
        return new LoadedDocument(REPO, tag, Fixtures.doc(versions), "{}");
    }

    private static Optional<ReleaseInfo> release(String body) {
        return Optional.of(new ReleaseInfo(REPO, "v2", body, URL));
    }

    @Test
    void 取出段落到下一個標題為止並去掉commit編號() {
        assertEquals(List.of("新增公共建築規範", "修正第 3 條錯字", "第三項", "第四項", "第五項"),
                Changelog.items(BODY, "minecraft"));
        assertEquals(List.of("調整定義"), Changelog.items(BODY, "general"));
    }

    @Test
    void 只去掉符合格式的commit編號() {
        String body = """
                <!-- minecraft -->
                - 括號是說明 (第 3 條)
                - 大寫不算 (ABCDEF1)
                - 太短 (abc12)
                - 沒有空白(abcdef1)
                - 非16進位 (e4f5g6h)
                - 結尾 (abcdef1)
                """;
        assertEquals(List.of("括號是說明 (第 3 條)", "大寫不算 (ABCDEF1)", "太短 (abc12)", "沒有空白(abcdef1)",
                "非16進位 (e4f5g6h)", "結尾"), Changelog.items(body, "minecraft"));
    }

    @Test
    void 只算清單項目且子項目也算一項_markdown照原文() {
        String body = """
                <!-- minecraft -->
                說明文字

                * 星號項目 (abcdef1)
                  - 子項目
                - **粗體** 與 [連結](https://example.com)
                -
                """;
        assertEquals(List.of("星號項目", "子項目", "**粗體** 與 [連結](https://example.com)"),
                Changelog.items(body, "minecraft"));
    }

    @Test
    void 沒有段落時為空() {
        assertTrue(Changelog.items(BODY, "discord").isEmpty());
        assertTrue(Changelog.items("", "minecraft").isEmpty());
        assertTrue(Changelog.items(null, "minecraft").isEmpty());
        // 代號不可被當成正規表示式
        assertTrue(Changelog.items("<!-- mine.raft -->\n- x", "mine-raft").isEmpty());
    }

    @Test
    void 超過上限時顯示剩餘數與連結() {
        Changelog c = Changelog.forDocument(release(BODY), loaded("v2", V1, V2), V2, 3).orElseThrow();
        assertEquals(List.of("新增公共建築規範", "修正第 3 條錯字", "第三項"), c.shown());
        assertEquals(2, c.remaining());
        assertEquals(Optional.of(URL), c.fullUrl());
    }

    @Test
    void 沒超過上限時沒有連結() {
        Changelog c = Changelog.forDocument(release(BODY), loaded("v2", V1, V2), V2, 5).orElseThrow();
        assertEquals(5, c.shown().size());
        assertEquals(0, c.remaining());
        assertTrue(c.fullUrl().isEmpty());
    }

    @Test
    void 上限為零時不顯示() {
        assertTrue(Changelog.forDocument(release(BODY), loaded("v2", V1, V2), V2, 0).isEmpty());
    }

    @Test
    void 資料不是來自最新tag或顯示的不是最大版本時不顯示() {
        // 沿用舊 tag 的資料
        assertTrue(Changelog.forDocument(release(BODY), loaded("v1", V1, V2), V2, 3).isEmpty());
        // 最大版本尚未公告，提示顯示的是舊版本
        assertTrue(Changelog.forDocument(release(BODY), loaded("v2", V1, V2), V1, 3).isEmpty());
        // 沒有 Release 資訊
        assertTrue(Changelog.forDocument(Optional.empty(), loaded("v2", V1, V2), V2, 3).isEmpty());
        // 不同倉庫
        assertTrue(Changelog.forDocument(Optional.of(new ReleaseInfo("Other/Repo", "v2", BODY, URL)),
                loaded("v2", V1, V2), V2, 3).isEmpty());
    }

    @Test
    void 網址不是該倉庫的release頁面時不顯示連結() {
        Optional<ReleaseInfo> bad = Optional.of(new ReleaseInfo(REPO, "v2", BODY, "https://evil.example/releases/"));
        Changelog c = Changelog.forDocument(bad, loaded("v2", V1, V2), V2, 3).orElseThrow();
        assertEquals(2, c.remaining());
        assertTrue(c.fullUrl().isEmpty());
        assertFalse(Changelog.isReleaseUrl("https://github.com/" + REPO + "/releases/tag/v 2", REPO));
        assertFalse(Changelog.isReleaseUrl("https://github.com/" + REPO + "-fork/releases/tag/v2", REPO));
        assertFalse(Changelog.isReleaseUrl("https://github.com/" + REPO + "/releases/../../other/repo", REPO));
        assertFalse(Changelog.isReleaseUrl("https://github.com/" + REPO + "/releases/%2e%2e/issues", REPO));
        assertFalse(Changelog.isReleaseUrl("https://github.com/" + REPO + "/releases/tag/v2?x=1", REPO));
        assertTrue(Changelog.isReleaseUrl(URL, REPO));
    }
}
