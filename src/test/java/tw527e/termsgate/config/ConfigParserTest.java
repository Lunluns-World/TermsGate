package tw527e.termsgate.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

class ConfigParserTest {

    private static final String VALID = """
            github_repo: "Lunluns-World/Rules-Terms"
            required_documents: ["general", "minecraft"]
            limbo_server: "limbo"
            check_interval_minutes: 30
            reminder_interval_minutes: 30
            limbo_timeout_minutes: 10
            fail_open: true
            changelog_max_lines: 3
            database:
              host: "localhost"
              port: 3306
              name: "termsgate"
              user: "termsgate"
              password: ""
            """;

    private static ConfigurationNode yaml(String text) throws Exception {
        return YamlConfigurationLoader.builder().buildAndLoadString(text);
    }

    private static List<String> problems(String text) throws Exception {
        return assertThrows(ConfigException.class, () -> ConfigParser.parse(yaml(text))).problems();
    }

    @Test
    void 正確的設定可以解析() throws Exception {
        PluginConfig config = ConfigParser.parse(yaml(VALID));
        assertEquals(List.of("general", "minecraft"), config.requiredDocuments());
        assertEquals("termsgate", config.database().name());
    }

    @Test
    void 數字欄位不可為零或非整數() throws Exception {
        List<String> p = problems(VALID
                .replace("check_interval_minutes: 30", "check_interval_minutes: 0")
                .replace("limbo_timeout_minutes: 10", "limbo_timeout_minutes: \"十\""));
        assertEquals(2, p.size(), p.toString());
    }

    @Test
    void changelog_max_lines超出範圍時套用邊界值並警告() throws Exception {
        List<String> warnings = new java.util.ArrayList<>();
        assertEquals(20, ConfigParser.parse(yaml(VALID.replace("changelog_max_lines: 3", "changelog_max_lines: 50")),
                warnings).changelogMaxLines());
        assertEquals(1, warnings.size(), warnings.toString());
        warnings.clear();
        assertEquals(0, ConfigParser.parse(yaml(VALID.replace("changelog_max_lines: 3", "changelog_max_lines: -2")),
                warnings).changelogMaxLines());
        assertEquals(1, warnings.size(), warnings.toString());
        warnings.clear();
        assertEquals(0, ConfigParser.parse(yaml(VALID.replace("changelog_max_lines: 3", "changelog_max_lines: 0")),
                warnings).changelogMaxLines());
        assertTrue(warnings.isEmpty(), warnings.toString());
        assertTrue(problems(VALID.replace("changelog_max_lines: 3", "changelog_max_lines: \"三\"")).getFirst()
                .contains("changelog_max_lines"));
    }

    @Test
    void fail_open必須是布林值() throws Exception {
        List<String> p = problems(VALID.replace("fail_open: true", "fail_open: \"yes\""));
        assertTrue(p.getFirst().contains("fail_open"), p.toString());
    }

    @Test
    void 條款代號只允許安全字元且不可重複() throws Exception {
        assertEquals(1, problems(VALID.replace("[\"general\", \"minecraft\"]", "[\"../etc\"]")).size());
        assertEquals(1, problems(VALID.replace("[\"general\", \"minecraft\"]", "[\"general\", \"general\"]")).size());
        assertEquals(1, problems(VALID.replace("[\"general\", \"minecraft\"]", "[]")).size());
    }

    @Test
    void 倉庫格式錯誤() throws Exception {
        assertEquals(1, problems(VALID.replace("Lunluns-World/Rules-Terms", "https://github.com/x")).size());
    }

    @Test
    void 連接埠範圍() throws Exception {
        assertEquals(1, problems(VALID.replace("port: 3306", "port: 70000")).size());
    }

    @Test
    void 資料庫主機與名稱不可改變JDBC網址() throws Exception {
        assertEquals(1, problems(VALID.replace("host: \"localhost\"", "host: \"evil/x?a=b\"")).size());
        assertEquals(1, problems(VALID.replace("name: \"termsgate\"", "name: \"db?allowLocalInfile=true\"")).size());
        ConfigParser.parse(yaml(VALID.replace("host: \"localhost\"", "host: \"[::1]\"")));
        ConfigParser.parse(yaml(VALID.replace("host: \"localhost\"", "host: \"db.example-1.local\"")));
    }

    @Test
    void 密碼不會出現在toString() throws Exception {
        PluginConfig config = ConfigParser.parse(yaml(VALID.replace("password: \"\"", "password: \"secret\"")));
        assertTrue(!config.toString().contains("secret"));
    }
}
