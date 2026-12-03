package tw527e.termsgate.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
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
        List<String> notices = manager.reload();

        assertTrue(notices.isEmpty(), notices.toString());
        assertTrue(Files.exists(dir.resolve("config.yml")));
        assertTrue(Files.exists(dir.resolve("messages/zh_TW.yml")));
        PluginConfig config = manager.config();
        assertEquals("zh_TW", config.language());
        assertEquals(ZoneId.of("Asia/Taipei"), config.timezone());
        assertEquals("Lunluns-World/Rules-Terms", config.githubRepo());
        assertEquals(List.of("general", "minecraft"), config.requiredDocuments());
        assertTrue(config.hasLimbo());
        assertEquals("limbo", config.limboServer());
        assertEquals(30, config.checkIntervalMinutes());
        assertEquals(10, config.limboTimeoutMinutes());
        assertTrue(config.failOpen());
        assertEquals(3306, config.database().port());
        assertEquals("", config.database().password());
        assertEquals("terms_acceptance", config.database().table());
    }

    @Test
    void 舊版設定檔自動遷移並備份原檔且保留使用者設定() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "limbo_server: \"waiting\"\nfail_open: false\n");
        ConfigManager manager = new ConfigManager(dir);
        List<String> notices = manager.reload();

        assertEquals("waiting", manager.config().limboServer());
        assertFalse(manager.config().failOpen());
        assertEquals(30, manager.config().reminderIntervalMinutes());
        assertTrue(notices.stream().anyMatch(n -> n.contains("已自動遷移 config.yml")), notices.toString());
        assertTrue(Files.exists(dir.resolve("config.yml.v1.bak")));
        assertEquals("limbo_server: \"waiting\"\nfail_open: false\n",
                Files.readString(dir.resolve("config.yml.v1.bak")));
        String migrated = Files.readString(dir.resolve("config.yml"));
        assertTrue(migrated.contains("config_version: 2"), migrated);
        assertTrue(migrated.contains("chat_accept"), migrated);
        assertTrue(migrated.contains("notifications"), migrated);

        // 再次重新讀取不再重複遷移
        List<String> second = manager.reload();
        assertTrue(second.isEmpty(), second.toString());
    }

    @Test
    void 切換內建語言會載入對應語系檔() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "config_version: 2\nlanguage: \"en_US\"\n");
        ConfigManager manager = new ConfigManager(dir);
        List<String> warnings = manager.reload();

        assertTrue(warnings.isEmpty(), warnings.toString());
        assertTrue(Files.exists(dir.resolve("messages/en_US.yml")));
        String en = PlainTextComponentSerializer.plainText().serialize(manager.messages().get("terms.overview_header"));
        assertEquals("[TermsGate] Current Terms of Service", en);

        Files.writeString(dir.resolve("config.yml"), "config_version: 2\nlanguage: \"zh_CN\"\n");
        warnings = manager.reload();
        assertTrue(warnings.isEmpty(), warnings.toString());
        assertTrue(Files.exists(dir.resolve("messages/zh_CN.yml")));
        String cn = PlainTextComponentSerializer.plainText().serialize(manager.messages().get("terms.overview_header"));
        assertEquals("[TermsGate] 当前的服务条款", cn);
    }

    @Test
    void 自訂語言檔缺少鍵時自動補上與遷移_找不到時警告並回退() throws Exception {
        Files.createDirectories(dir.resolve("messages"));
        Files.writeString(dir.resolve("messages/ja_JP.yml"),
                "prefix: \"<gold>[JP]</gold>\"\nterms:\n  overview_header: \"<prefix> 利用規約\"\n");
        Files.writeString(dir.resolve("config.yml"), "config_version: 2\nlanguage: \"ja_JP\"\n");

        ConfigManager manager = new ConfigManager(dir);
        List<String> notices = manager.reload();
        assertTrue(notices.stream().anyMatch(n -> n.contains("ja_JP.yml")), notices.toString());
        assertTrue(Files.exists(dir.resolve("messages/ja_JP.yml.v1.bak")));
        assertEquals("[JP] 利用規約",
                PlainTextComponentSerializer.plainText().serialize(manager.messages().get("terms.overview_header")));
        assertTrue(manager.messages().raw("kick.declined") != null);

        Files.writeString(dir.resolve("config.yml"), "config_version: 2\nlanguage: \"fr_FR\"\n");
        List<String> warnings = manager.reload();
        assertTrue(warnings.stream().anyMatch(w -> w.contains("fr_FR")), warnings.toString());
    }

    @Test
    void 舊版根目錄messages檔自動遷移至messages資料夾並備份() throws Exception {
        Files.writeString(dir.resolve("messages.yml"),
                "prefix: \"<gold>[Legacy]</gold>\"\nterms:\n  overview_header: \"<prefix> 自訂標題\"\n");
        ConfigManager manager = new ConfigManager(dir);
        List<String> notices = manager.reload();

        assertTrue(notices.stream().anyMatch(n -> n.contains("messages.yml")), notices.toString());
        assertTrue(Files.notExists(dir.resolve("messages.yml")));
        assertTrue(Files.exists(dir.resolve("messages.yml.v1.bak")));
        assertTrue(Files.exists(dir.resolve("messages/zh_TW.yml")));
        assertEquals("[Legacy] 自訂標題",
                PlainTextComponentSerializer.plainText().serialize(manager.messages().get("terms.overview_header")));
        assertTrue(manager.messages().raw("notifications.title") != null);
    }

    @Test
    void 重新讀取失敗時沿用上一份設定且不遷移壞檔() throws Exception {
        ConfigManager manager = new ConfigManager(dir);
        manager.reload();

        Files.writeString(dir.resolve("config.yml"), "check_interval_minutes: 0\n");
        ConfigException e = assertThrows(ConfigException.class, manager::reload);
        assertTrue(e.getMessage().contains("check_interval_minutes"));
        assertEquals(30, manager.config().checkIntervalMinutes());
        assertFalse(Files.exists(dir.resolve("config.yml.v1.bak")));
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
        String text = PlainTextComponentSerializer.plainText().serialize(manager.messages().get("terms.overview_header"));
        assertEquals("[Lunlun's World] 目前的服務條款", text);
    }

    @Test
    void 遷移保留設定檔POSIX權限且不覆寫既有備份並拒絕壞語系檔() throws Exception {
        Path cfg = dir.resolve("config.yml");
        Files.writeString(cfg, "limbo_server: \"waiting\"\n");
        try {
            Files.setPosixFilePermissions(cfg, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // 非 POSIX 檔案系統略過
        }
        Files.writeString(dir.resolve("config.yml.v1.bak"), "older-backup");
        ConfigManager manager = new ConfigManager(dir);
        manager.reload();

        assertEquals("older-backup", Files.readString(dir.resolve("config.yml.v1.bak")));
        try (var stream = Files.list(dir)) {
            long extraBackups = stream
                    .map(p -> p.getFileName().toString())
                    .filter(name -> name.startsWith("config.yml.v1.") && name.endsWith(".bak")
                            && !name.equals("config.yml.v1.bak"))
                    .count();
            assertEquals(1, extraBackups);
        }
        try {
            assertEquals("rw-------",
                    java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(cfg)));
        } catch (UnsupportedOperationException ignored) {
            // 非 POSIX 檔案系統略過
        }

        // 語系檔結構錯誤時拒絕重載並沿用舊語系
        Files.writeString(dir.resolve("messages/zh_TW.yml"), "messages_version: 99\nprefix: \"x\"\n");
        assertThrows(ConfigException.class, manager::reload);
        assertEquals("waiting", manager.config().limboServer());
    }
}
