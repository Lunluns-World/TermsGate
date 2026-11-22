package tw527e.termsgate.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigManagerTest {

    @TempDir
    Path dir;

    @Test
    void 第一次啟動會建立預設檔並讀取() throws Exception {
        ConfigManager manager = new ConfigManager(dir);
        manager.reload();

        assertTrue(Files.exists(dir.resolve("config.yml")));
        assertTrue(Files.exists(dir.resolve("messages.yml")));
        PluginConfig config = manager.config();
        assertEquals("Lunluns-World/Rules-Terms", config.githubRepo());
        assertEquals(List.of("general", "minecraft"), config.requiredDocuments());
        assertEquals("limbo", config.limboServer());
        assertEquals(30, config.checkIntervalMinutes());
        assertEquals(10, config.limboTimeoutMinutes());
        assertTrue(config.failOpen());
        assertEquals(3306, config.database().port());
        assertEquals("", config.database().password());
    }

    @Test
    void 缺少的鍵用預設值補上() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "limbo_server: \"waiting\"\nfail_open: false\n");
        ConfigManager manager = new ConfigManager(dir);
        manager.reload();

        assertEquals("waiting", manager.config().limboServer());
        assertFalse(manager.config().failOpen());
        assertEquals(30, manager.config().reminderIntervalMinutes());
        // 使用者的檔案不會被改寫
        assertEquals("limbo_server: \"waiting\"\nfail_open: false\n", Files.readString(dir.resolve("config.yml")));
    }

    @Test
    void 重新讀取失敗時沿用上一份設定() throws Exception {
        ConfigManager manager = new ConfigManager(dir);
        manager.reload();

        Files.writeString(dir.resolve("config.yml"), "check_interval_minutes: 0\n");
        ConfigException e = assertThrows(ConfigException.class, manager::reload);
        assertTrue(e.getMessage().contains("check_interval_minutes"));
        assertEquals(30, manager.config().checkIntervalMinutes());
    }

    @Test
    void YAML格式錯誤會回報() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "github_repo: [unclosed\n");
        assertThrows(ConfigException.class, new ConfigManager(dir)::reload);
    }

    @Test
    void 訊息檔可以讀取並套用前綴() throws Exception {
        ConfigManager manager = new ConfigManager(dir);
        manager.reload();
        String text = PlainTextComponentSerializer.plainText().serialize(manager.messages().get("terms.not_loaded"));
        assertEquals("[Lunlun's World] 條款資料尚未載入，請稍後再試。", text);
    }
}
