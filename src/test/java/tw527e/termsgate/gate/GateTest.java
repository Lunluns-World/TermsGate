package tw527e.termsgate.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tw527e.termsgate.terms.LoadedDocument;
import tw527e.termsgate.terms.TermsDocument;
import tw527e.termsgate.terms.TermsSnapshot;
import tw527e.termsgate.terms.TermsStatus;
import tw527e.termsgate.terms.TermsVersion;

class GateTest {

    private static final List<String> REQUIRED = List.of("general", "minecraft");

    private static TermsVersion v(String version, String published, String effective, boolean require) {
        return new TermsVersion(version, LocalDate.parse(published), LocalDate.parse(effective), require, "摘要");
    }

    private static LoadedDocument loaded(String doc, TermsVersion... versions) {
        return new LoadedDocument("o/r", "v1", new TermsDocument(doc, doc, doc + ".md", List.of(versions)), "{}");
    }

    /** general：12/01 需同意；minecraft：12/01 需同意、12/10 一般更新。 */
    private static TermsSnapshot snapshot() {
        Map<String, LoadedDocument> docs = new LinkedHashMap<>();
        docs.put("general", loaded("general", v("2026.12.01", "2026-11-24", "2026-12-01", true)));
        docs.put("minecraft", loaded("minecraft",
                v("2026.12.01", "2026-11-24", "2026-12-01", true),
                v("2026.12.10", "2026-12-10", "2026-12-10", false)));
        return new TermsSnapshot(docs);
    }

    private static final LocalDate DEC_15 = LocalDate.parse("2026-12-15");

    private static Evaluation eval(Map<String, String> versions) {
        return GateEvaluator.evaluate(snapshot(), REQUIRED, Optional.of(versions), true, DEC_15);
    }

    @Test
    void 新玩家必須同意兩份條款() {
        Evaluation e = eval(Map.of());
        assertEquals(Evaluation.Kind.REQUIRE_ACCEPT, e.kind());
        assertEquals(2, e.promptDocuments().size());
        assertTrue(e.promptDocuments().stream().allMatch(DocumentState::consent));
        // 同意時記錄最新已公告版本
        assertEquals("2026.12.10", e.document("minecraft").orElseThrow().latest().orElseThrow().version());
    }

    @Test
    void 只有一般更新時放行並顯示知道了() {
        Evaluation e = eval(Map.of("general", "2026.12.01", "minecraft", "2026.12.01"));
        assertEquals(Evaluation.Kind.ALLOW, e.kind());
        List<DocumentState> prompt = e.promptDocuments();
        assertEquals(1, prompt.size());
        assertEquals("minecraft", prompt.getFirst().document());
        assertEquals(TermsStatus.NOTICE, prompt.getFirst().status());
        assertFalse(prompt.getFirst().consent());
    }

    @Test
    void 全部最新時沒有提示() {
        Evaluation e = eval(Map.of("general", "2026.12.01", "minecraft", "2026.12.10"));
        assertEquals(Evaluation.Kind.ALLOW, e.kind());
        assertTrue(e.promptDocuments().isEmpty());
    }

    @Test
    void 資料庫讀取失敗依fail_open() {
        assertEquals(Evaluation.Kind.ALLOW,
                GateEvaluator.evaluate(snapshot(), REQUIRED, Optional.empty(), true, DEC_15).kind());
        assertEquals(Evaluation.Kind.UNVERIFIABLE,
                GateEvaluator.evaluate(snapshot(), REQUIRED, Optional.empty(), false, DEC_15).kind());
    }

    @Test
    void 條款資料不存在依fail_open() {
        List<String> withMissing = List.of("general", "minecraft", "discord");
        Evaluation open = GateEvaluator.evaluate(snapshot(), withMissing, Optional.of(Map.of()), true, DEC_15);
        assertEquals(Evaluation.Kind.REQUIRE_ACCEPT, open.kind());
        assertTrue(open.document("discord").isEmpty());
        Evaluation closed = GateEvaluator.evaluate(snapshot(), withMissing, Optional.of(Map.of()), false, DEC_15);
        assertEquals(Evaluation.Kind.UNVERIFIABLE, closed.kind());
    }

    @Test
    void 暫存比對_沒有提示() {
        assertInstanceOf(PromptCheck.NoPrompt.class, PromptCheck.accept(Optional.empty(), Optional.empty(), eval(Map.of())));
    }

    @Test
    void 暫存比對_同意單一條款記錄顯示的版本() {
        Evaluation e = eval(Map.of());
        Prompt prompt = Prompt.of(e);
        var result = PromptCheck.accept(Optional.of(prompt), Optional.of("minecraft"), e);
        var accepted = assertInstanceOf(PromptCheck.Accepted.class, result);
        assertEquals(List.of(new Prompt.Line("minecraft", "2026.12.10", true)), accepted.lines());
    }

    @Test
    void 暫存比對_不帶名稱同意全部() {
        Evaluation e = eval(Map.of());
        var accepted = assertInstanceOf(PromptCheck.Accepted.class,
                PromptCheck.accept(Optional.of(Prompt.of(e)), Optional.empty(), e));
        assertEquals(2, accepted.lines().size());
    }

    @Test
    void 暫存比對_提示中沒有的條款() {
        Evaluation e = eval(Map.of("general", "2026.12.01", "minecraft", "2026.12.01"));
        assertInstanceOf(PromptCheck.NotInPrompt.class,
                PromptCheck.accept(Optional.of(Prompt.of(e)), Optional.of("general"), e));
    }

    @Test
    void 暫存比對_送出前有新版本就不記錄() {
        // 提示時 minecraft 最新為 12/01
        Evaluation before = GateEvaluator.evaluate(snapshot(), REQUIRED, Optional.of(Map.of()), true,
                LocalDate.parse("2026-12-05"));
        Prompt prompt = Prompt.of(before);
        assertEquals("2026.12.01", prompt.line("minecraft").orElseThrow().version());
        // 送出時已公告 12/10
        Evaluation now = eval(Map.of());
        assertInstanceOf(PromptCheck.Stale.class, PromptCheck.accept(Optional.of(prompt), Optional.of("minecraft"), now));
        assertInstanceOf(PromptCheck.Stale.class, PromptCheck.accept(Optional.of(prompt), Optional.empty(), now));
        // general 沒變，單獨同意 general 仍可以
        assertInstanceOf(PromptCheck.Accepted.class, PromptCheck.accept(Optional.of(prompt), Optional.of("general"), now));
    }

    @Test
    void 知道了只能用於一般更新() {
        Evaluation notice = eval(Map.of("general", "2026.12.01", "minecraft", "2026.12.01"));
        Prompt prompt = Prompt.of(notice);
        assertInstanceOf(PromptCheck.Accepted.class, PromptCheck.acknowledge(Optional.of(prompt), "minecraft", notice));

        Evaluation required = eval(Map.of());
        assertInstanceOf(PromptCheck.NotInPrompt.class,
                PromptCheck.acknowledge(Optional.of(Prompt.of(required)), "minecraft", required));
    }

    @Test
    void 移除已處理的條款() {
        Prompt prompt = Prompt.of(eval(Map.of()));
        assertEquals(List.of("general"), List.copyOf(prompt.without(List.of("minecraft")).lines().keySet()));
    }
}
