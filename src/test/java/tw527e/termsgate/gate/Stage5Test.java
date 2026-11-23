package tw527e.termsgate.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tw527e.termsgate.storage.AcceptanceMethod;
import tw527e.termsgate.storage.AcceptanceRecord;
import tw527e.termsgate.terms.LoadedDocument;
import tw527e.termsgate.terms.TermsDocument;
import tw527e.termsgate.terms.TermsSnapshot;
import tw527e.termsgate.terms.TermsStatus;
import tw527e.termsgate.terms.TermsVersion;

/** 階段五：遊戲中提醒、提示標題、/terms status 內容。 */
class Stage5Test {

    private static final List<String> REQUIRED = List.of("general", "minecraft");
    private static final LocalDate DEC_15 = LocalDate.parse("2026-12-15");
    private static final UUID PLAYER = UUID.fromString("fbfaa217-c3d3-37fa-b952-276be28a1f46");

    private static TermsVersion v(String version, String published, String effective, boolean require) {
        return new TermsVersion(version, LocalDate.parse(published), LocalDate.parse(effective), require, "摘要");
    }

    private static LoadedDocument loaded(String doc, String title, TermsVersion... versions) {
        return new LoadedDocument("o/r", "v1", new TermsDocument(doc, title, doc + ".md", List.of(versions)), "{}");
    }

    private static TermsSnapshot snapshot() {
        Map<String, LoadedDocument> docs = new LinkedHashMap<>();
        docs.put("general", loaded("general", "全平台通用服務條款", v("2026.12.01", "2026-11-24", "2026-12-01", true)));
        docs.put("minecraft", loaded("minecraft", "Minecraft 服務條款",
                v("2026.12.01", "2026-11-24", "2026-12-01", true),
                v("2026.12.10", "2026-12-10", "2026-12-10", false)));
        return new TermsSnapshot(docs);
    }

    private static Evaluation eval(Map<String, String> versions, boolean failOpen) {
        return GateEvaluator.evaluate(snapshot(), REQUIRED, Optional.of(versions), failOpen, DEC_15);
    }

    private static AcceptanceRecord record(String name, String doc, String version, long at, AcceptanceMethod method) {
        return new AcceptanceRecord(PLAYER, name, doc, version, Instant.ofEpochMilli(at), method);
    }

    @Test
    void 只在遊戲中且必須同意時提醒() {
        Evaluation required = eval(Map.of(), true);
        assertTrue(GateEvaluator.shouldRemind(required, false));
        // limbo 中由每分鐘的提示負責，不重複提醒
        assertFalse(GateEvaluator.shouldRemind(required, true));
        // 只有一般更新：登入時提示，不定時提醒
        assertFalse(GateEvaluator.shouldRemind(eval(Map.of("general", "2026.12.01", "minecraft", "2026.12.01"), true), false));
        // 全部最新
        assertFalse(GateEvaluator.shouldRemind(eval(Map.of("general", "2026.12.01", "minecraft", "2026.12.10"), true), false));
    }

    @Test
    void 提示標題依情境選擇() {
        Evaluation required = eval(Map.of(), true);
        assertEquals("prompt.header_required", PromptRenderer.header(required, true));
        assertEquals("prompt.header_in_game", PromptRenderer.header(required, false));
        Evaluation notice = eval(Map.of("general", "2026.12.01", "minecraft", "2026.12.01"), true);
        assertEquals("prompt.header_notice", PromptRenderer.header(notice, false));
    }

    @Test
    void status沒有紀錄時列出必要條款並顯示必須同意() {
        StatusReport report = StatusReport.build(PLAYER, "Steve", List.of(), snapshot(), REQUIRED, DEC_15);
        assertEquals("Steve", report.name());
        assertEquals(List.of("general", "minecraft"),
                report.entries().stream().map(StatusReport.Entry::document).toList());
        assertEquals("全平台通用服務條款", report.entries().getFirst().title());
        assertTrue(report.entries().stream()
                .allMatch(e -> e.status().equals(Optional.of(TermsStatus.REQUIRED)) && e.records().isEmpty()));
    }

    @Test
    void status使用最新紀錄的名稱並依版本排序() {
        List<AcceptanceRecord> history = List.of(
                record("NewName", "minecraft", "2026.12.10", 3000, AcceptanceMethod.ACKNOWLEDGED),
                record("OldName", "minecraft", "2026.12.01", 1000, AcceptanceMethod.LIMBO),
                record("OldName", "general", "2026.12.01", 1000, AcceptanceMethod.LIMBO),
                record("OldName", "legacy", "2025.01.01", 500, AcceptanceMethod.IN_GAME));
        StatusReport report = StatusReport.build(PLAYER, "query", history, snapshot(), REQUIRED, DEC_15);
        assertEquals("NewName", report.name());

        StatusReport.Entry minecraft = report.entries().get(1);
        assertEquals(List.of("2026.12.01", "2026.12.10"),
                minecraft.records().stream().map(AcceptanceRecord::version).toList());
        assertEquals(Optional.of(TermsStatus.UP_TO_DATE), minecraft.status());
        assertEquals(Optional.of(TermsStatus.UP_TO_DATE), report.entries().getFirst().status());

        // 已不在 required_documents 的條款仍列出紀錄，但沒有狀態
        StatusReport.Entry legacy = report.entries().get(2);
        assertEquals("legacy", legacy.document());
        assertEquals("legacy", legacy.title());
        assertEquals(Optional.empty(), legacy.status());
        assertEquals(1, legacy.records().size());
    }

    @Test
    void status有一般更新時顯示通知() {
        List<AcceptanceRecord> history = List.of(
                record("Steve", "general", "2026.12.01", 1000, AcceptanceMethod.LIMBO),
                record("Steve", "minecraft", "2026.12.01", 1000, AcceptanceMethod.LIMBO));
        StatusReport report = StatusReport.build(PLAYER, "Steve", history, snapshot(), REQUIRED, DEC_15);
        assertEquals(Optional.of(TermsStatus.NOTICE), report.entries().get(1).status());
    }
}
