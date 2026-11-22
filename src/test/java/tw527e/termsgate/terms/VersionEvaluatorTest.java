package tw527e.termsgate.terms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static tw527e.termsgate.terms.Fixtures.doc;
import static tw527e.termsgate.terms.Fixtures.v;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class VersionEvaluatorTest {

    /** 12/01 首次發布（需同意）、12/10 一般更新、12/20 公告且 2027/01/01 生效的需同意版本。 */
    private static final TermsDocument DOC = doc(
            v("2026.12.01", "2026-11-24", "2026-12-01", true),
            v("2026.12.10", "2026-12-10", "2026-12-10", false),
            v("2027.01.01", "2026-12-20", "2027-01-01", true));

    private static LocalDate d(String date) {
        return LocalDate.parse(date);
    }

    private static Optional<String> none() {
        return Optional.empty();
    }

    private static Optional<String> has(String version) {
        return Optional.of(version);
    }

    @Test
    void 最低必要版本() {
        assertEquals(Optional.empty(), VersionEvaluator.minimumRequired(DOC, d("2026-11-30")));
        assertEquals("2026.12.01", VersionEvaluator.minimumRequired(DOC, d("2026-12-01")).orElseThrow().version());
        // 12/10 的一般更新不需同意，不影響最低必要版本
        assertEquals("2026.12.01", VersionEvaluator.minimumRequired(DOC, d("2026-12-31")).orElseThrow().version());
        assertEquals("2027.01.01", VersionEvaluator.minimumRequired(DOC, d("2027-01-01")).orElseThrow().version());
    }

    @Test
    void 最新已公告版本() {
        assertEquals(Optional.empty(), VersionEvaluator.latestPublished(DOC, d("2026-11-23")));
        assertEquals("2026.12.01", VersionEvaluator.latestPublished(DOC, d("2026-11-24")).orElseThrow().version());
        assertEquals("2026.12.10", VersionEvaluator.latestPublished(DOC, d("2026-12-19")).orElseThrow().version());
        // 已公告但尚未生效，也算最新已公告版本
        assertEquals("2027.01.01", VersionEvaluator.latestPublished(DOC, d("2026-12-20")).orElseThrow().version());
    }

    @Test
    void 還沒有任何版本公告時不處理() {
        assertEquals(TermsStatus.UP_TO_DATE, VersionEvaluator.status(DOC, none(), d("2026-11-23")));
    }

    @Test
    void 沒有紀錄就必須同意() {
        // 公告後、生效前，沒有紀錄的玩家也必須同意（規格：玩家沒有紀錄 → 必須同意）
        assertEquals(TermsStatus.REQUIRED, VersionEvaluator.status(DOC, none(), d("2026-11-24")));
        assertEquals(TermsStatus.REQUIRED, VersionEvaluator.status(DOC, none(), d("2026-12-15")));
    }

    @Test
    void 新版生效後舊版玩家必須同意() {
        assertEquals(TermsStatus.NOTICE, VersionEvaluator.status(DOC, has("2026.12.10"), d("2026-12-31")));
        assertEquals(TermsStatus.REQUIRED, VersionEvaluator.status(DOC, has("2026.12.10"), d("2027-01-01")));
    }

    @Test
    void 一般更新只顯示通知() {
        assertEquals(TermsStatus.NOTICE, VersionEvaluator.status(DOC, has("2026.12.01"), d("2026-12-10")));
    }

    @Test
    void 已是最新() {
        assertEquals(TermsStatus.UP_TO_DATE, VersionEvaluator.status(DOC, has("2026.12.01"), d("2026-12-09")));
        assertEquals(TermsStatus.UP_TO_DATE, VersionEvaluator.status(DOC, has("2027.01.01"), d("2027-06-01")));
    }

    @Test
    void 同意新版即涵蓋舊版() {
        // 玩家直接同意 2026.12.10（例如首次登入時），即使從未同意 2026.12.01 也算符合
        assertEquals(TermsStatus.UP_TO_DATE, VersionEvaluator.status(DOC, has("2026.12.10"), d("2026-12-15")));
    }

    @Test
    void 同意或知道了的判斷() {
        // 沒有紀錄 → 同意
        assertTrue(VersionEvaluator.requiresConsent(DOC, none(), d("2026-12-10")));
        // 12/01 → 12/10 中間只有一般更新 → 知道了
        assertFalse(VersionEvaluator.requiresConsent(DOC, has("2026.12.01"), d("2026-12-15")));
        // 12/20 公告了需同意的 2027.01.01（尚未生效）→ 同意
        assertTrue(VersionEvaluator.requiresConsent(DOC, has("2026.12.01"), d("2026-12-20")));
        assertTrue(VersionEvaluator.requiresConsent(DOC, has("2026.12.10"), d("2026-12-20")));
    }

    @Test
    void 跳過需同意版本時仍要同意() {
        // 需同意的 12/05 版尚未生效，之後又公告了一般更新 12/10：
        // 最新已公告版本是 12/10（不需同意），但中間夾著需同意的 12/05，不能用「知道了」帶過
        TermsDocument doc = doc(
                v("2026.12.01", "2026-11-24", "2026-12-01", true),
                v("2026.12.05", "2026-12-02", "2026-12-20", true),
                v("2026.12.10", "2026-12-10", "2026-12-10", false));
        assertTrue(VersionEvaluator.requiresConsent(doc, has("2026.12.01"), d("2026-12-15")));
    }

    @Test
    void 今天以台北時區計算() {
        // UTC 11/23 16:00 = 台北 11/24 00:00
        Clock clock = Clock.fixed(Instant.parse("2026-11-23T16:00:00Z"), ZoneOffset.UTC);
        assertEquals(d("2026-11-24"), TermsDates.today(clock));
        Clock before = Clock.fixed(Instant.parse("2026-11-23T15:59:59Z"), ZoneOffset.UTC);
        assertEquals(d("2026-11-23"), TermsDates.today(before));
    }
}
