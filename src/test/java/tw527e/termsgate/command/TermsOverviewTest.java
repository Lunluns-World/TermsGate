package tw527e.termsgate.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.terms.LoadedDocument;
import tw527e.termsgate.terms.TermsDocument;
import tw527e.termsgate.terms.TermsSnapshot;
import tw527e.termsgate.terms.TermsVersion;

class TermsOverviewTest {

    @TempDir
    Path dir;

    @Test
    void 顯示最新已公告版本與連結() throws Exception {
        ConfigManager configs = new ConfigManager(dir);
        configs.reload();
        TermsDocument doc = new TermsDocument("minecraft", "Minecraft 服務條款", "Minecraft.md", List.of(
                new TermsVersion("2026.12.01", LocalDate.parse("2026-11-24"), LocalDate.parse("2026-12-01"), true, "首次發布"),
                new TermsVersion("2027.01.01", LocalDate.parse("2026-12-20"), LocalDate.parse("2027-01-01"), true, "<red>改版")));
        TermsSnapshot snapshot = new TermsSnapshot(Map.of("minecraft",
                new LoadedDocument("Lunluns-World/Rules-Terms", "v1", doc, "{}")));

        Component c = TermsOverview.render(configs.messages(), snapshot, List.of("general", "minecraft"),
                LocalDate.parse("2026-11-30"));
        String text = PlainTextComponentSerializer.plainText().serialize(c);
        assertEquals("""
                [Lunlun's World] 目前的服務條款
                - general：目前無法讀取條款資料
                - Minecraft 服務條款 2026.12.01（12/01 起生效）：首次發布 [查看條款]""", text);

        String later = PlainTextComponentSerializer.plainText().serialize(TermsOverview.render(
                configs.messages(), snapshot, List.of("minecraft"), LocalDate.parse("2026-12-20")));
        // 摘要中的 MiniMessage 標籤不會被解析
        assertTrue(later.contains("2027.01.01（01/01 起生效）：<red>改版"), later);

        assertTrue(containsClick(c, "https://github.com/Lunluns-World/Rules-Terms/blob/v1/Minecraft.md"));
    }

    private static boolean containsClick(Component c, String url) {
        ClickEvent click = c.clickEvent();
        if (click != null && click.action() == ClickEvent.Action.OPEN_URL) {
            // Adventure 5 的 payload 為 ClickEvent.Payload.Text
            if (click.payload().toString().contains(url)) {
                return true;
            }
        }
        return c.children().stream().anyMatch(child -> containsClick(child, url));
    }
}
