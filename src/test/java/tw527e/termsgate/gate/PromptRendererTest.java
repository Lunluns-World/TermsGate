package tw527e.termsgate.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.terms.LoadedDocument;
import tw527e.termsgate.terms.ReleaseInfo;
import tw527e.termsgate.terms.TermsDocument;
import tw527e.termsgate.terms.TermsSnapshot;
import tw527e.termsgate.terms.TermsVersion;

class PromptRendererTest {

    private static final String REPO = "Lunluns-World/Rules-Terms";
    private static final String URL = "https://github.com/" + REPO + "/releases/tag/v2";
    private static final List<String> REQUIRED = List.of("general", "minecraft");
    private static final LocalDate DEC_15 = LocalDate.parse("2026-12-15");

    private static final String BODY = """
            ## Minecraft 服務條款
            <!-- minecraft -->
            - 新增公共建築規範 (a1b2c3d)
            - 修正第 3 條錯字 (e4f5a6b)
            - <red>第三項</red> (1111111)
            - 第四項
            - 第五項
            - 第六項
            """;

    @TempDir
    Path dir;
    Messages messages;

    @BeforeEach
    void setUp() throws Exception {
        ConfigManager configs = new ConfigManager(dir);
        configs.reload();
        messages = configs.messages();
    }

    private static TermsVersion v(String version, String published, String effective, String summary) {
        return new TermsVersion(version, LocalDate.parse(published), LocalDate.parse(effective), true, summary);
    }

    private static Evaluation evaluation(String minecraftTag) {
        Map<String, LoadedDocument> docs = new LinkedHashMap<>();
        docs.put("general", new LoadedDocument(REPO, "v1", new TermsDocument("general", "全平台通用服務條款",
                "General.md", List.of(v("2026.12.01", "2026-11-24", "2026-12-01", "首次發布"))), "{}"));
        docs.put("minecraft", new LoadedDocument(REPO, minecraftTag, new TermsDocument("minecraft", "Minecraft 服務條款",
                "Minecraft.md", List.of(v("2026.12.15", "2026-12-15", "2026-12-22", "新增公共建築規範"))), "{}"));
        return GateEvaluator.evaluate(new TermsSnapshot(docs), REQUIRED, Optional.of(Map.of()), true, DEC_15);
    }

    private static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    @Test
    void limbo中每份條款一個區塊並保留總標題與結尾() {
        Component c = PromptRenderer.render(messages, evaluation("v2"), true,
                Optional.of(new ReleaseInfo(REPO, "v2", BODY, URL)), 3);
        assertEquals("""
                [Lunlun's World] 服務條款已更新，請同意後再進入伺服器
                全平台通用服務條款已更新（2026.12.01），12/01 起生效
                摘要：首次發布
                [查看條款] [同意]
                Minecraft 服務條款已更新（2026.12.15），12/22 起生效
                摘要：新增公共建築規範
                - 新增公共建築規範
                - 修正第 3 條錯字
                - <red>第三項</red>
                …還有 3 項 [查看完整修改紀錄]
                [查看條款] [同意]
                點 [同意] 後按 Enter 送出；不同意請輸入 /terms decline。""", plain(c));
        assertTrue(containsOpenUrl(c, URL));
    }

    @Test
    void 沿用舊tag的條款只顯示摘要() {
        Component c = PromptRenderer.render(messages, evaluation("v1"), false,
                Optional.of(new ReleaseInfo(REPO, "v2", BODY, URL)), 3);
        String text = plain(c);
        assertTrue(text.startsWith("[Lunlun's World] 服務條款有新版本已生效"), text);
        assertFalse(text.contains("新增公共建築規範\n- "), text);
        assertFalse(text.contains("還有"), text);
        assertFalse(text.contains("/terms decline"), text);
    }

    @Test
    void 上限為零時不顯示修改紀錄() {
        String text = plain(PromptRenderer.render(messages, evaluation("v2"), true,
                Optional.of(new ReleaseInfo(REPO, "v2", BODY, URL)), 0));
        assertFalse(text.contains("修正第 3 條錯字"), text);
        assertFalse(text.contains("還有"), text);
    }

    @Test
    void 聊天同意提示會以純文字插入並支援無limbo標題() {
        ChatChallenge fixed = new ChatChallenge(
                tw527e.termsgate.config.ChatAcceptConfig.Mode.FIXED, Optional.of("<red>同意"), true);
        String withText = plain(PromptRenderer.render(messages, evaluation("v2"), false, false,
                Optional.of(new ReleaseInfo(REPO, "v2", BODY, URL)), 0, "https://git.example.com",
                Optional.of(fixed)));
        assertTrue(withText.startsWith("[Lunlun's World] 服務條款已更新，請閱讀並同意以下條款"), withText);
        assertTrue(withText.contains("也可以直接在聊天欄輸入 <red>同意 同意所有條款。"), withText);
        assertFalse(withText.contains("/terms decline"), withText);

        ChatChallenge any = new ChatChallenge(
                tw527e.termsgate.config.ChatAcceptConfig.Mode.ANY, Optional.empty(), false);
        String withAny = plain(PromptRenderer.render(messages, evaluation("v2"), true, true,
                Optional.empty(), 0, "https://github.com", Optional.of(any)));
        assertTrue(withAny.contains("任意文字"), withAny);
        assertTrue(withAny.contains("/terms decline"), withAny);
    }

    private static boolean containsOpenUrl(Component c, String url) {
        ClickEvent click = c.clickEvent();
        if (click != null && click.action() == ClickEvent.Action.OPEN_URL && click.payload().toString().contains(url)) {
            return true;
        }
        return c.children().stream().anyMatch(child -> containsOpenUrl(child, url));
    }
}
