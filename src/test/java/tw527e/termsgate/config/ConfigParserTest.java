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

    @Test
    void 允許沒有limbo伺服器() throws Exception {
        String noLimbo = VALID.replace("limbo_server: \"limbo\"\n", "limbo_enabled: false\nlimbo_server: \"\"\n")
                .replace("limbo_timeout_minutes: 10\n", "");
        PluginConfig config = ConfigParser.parse(yaml(noLimbo));
        assertTrue(!config.limboEnabled());
        assertTrue(!config.hasLimbo());

        PluginConfig blankServer = ConfigParser.parse(yaml(VALID.replace("limbo_server: \"limbo\"", "limbo_server: \"\"")));
        assertTrue(!blankServer.hasLimbo());
    }

    @Test
    void 語言與時區驗證() throws Exception {
        assertEquals(1, problems(VALID + "language: \"../etc\"\n").size());
        assertEquals(1, problems(VALID + "timezone: \"Not/A_Zone\"\n").size());
        PluginConfig ok = ConfigParser.parse(yaml(VALID + "language: \"en_US\"\ntimezone: \"UTC\"\n"));
        assertEquals("en_US", ok.language());
        assertEquals(java.time.ZoneId.of("UTC"), ok.timezone());
    }

    @Test
    void github進階設定驗證與token遮罩() throws Exception {
        String custom = VALID + """
                github:
                  web_base_url: "https://git.example.com/"
                  api_base_url: "https://api.git.example.com/"
                  raw_base_url: "https://raw.git.example.com/"
                  terms_path_template: "legal/{document}.json"
                  token: "ghp_super_secret_token"
                  connect_timeout_seconds: 5
                  request_timeout_seconds: 20
                  max_response_bytes: 65536
                """;
        PluginConfig config = ConfigParser.parse(yaml(custom));
        assertEquals("https://git.example.com", config.github().webBaseUrl());
        assertEquals("legal/minecraft.json", config.github().resolveTermsPath("minecraft"));
        assertTrue(config.github().hasToken());
        assertTrue(!config.toString().contains("ghp_super_secret_token"));

        assertEquals(1, problems(VALID + "github:\n  api_base_url: \"http://insecure.example\"\n").size());
        List<String> userInfoProblems = problems(VALID + "github:\n  raw_base_url: \"https://user:s3cr3t@example.com\"\n");
        assertEquals(1, userInfoProblems.size());
        assertTrue(!userInfoProblems.getFirst().contains("s3cr3t"), userInfoProblems.toString());
        assertEquals(1, problems(VALID + "github:\n  terms_path_template: \"../{document}.json\"\n").size());
        assertEquals(1, problems(VALID + "github:\n  terms_path_template: \"terms/fixed.json\"\n").size());
        assertEquals(1, problems(VALID + "github:\n  terms_path_template: \"terms/{document}/{other}.json\"\n").size());
        List<String> tokenProblems = problems(VALID + "github:\n  token: \"bad token\\nsecret\"\n");
        assertEquals(1, tokenProblems.size());
        assertTrue(!tokenProblems.getFirst().contains("secret"), tokenProblems.toString());
    }

    @Test
    void 嚴格驗證區塊型別與版本號與ssl_mode與指令前綴() throws Exception {
        assertEquals(1, problems(VALID + "config_version: 99\n").size());
        assertEquals(1, problems(VALID + "config_version: \"two\"\n").size());
        assertEquals(1, problems(VALID + "chat_accept: \"yes\"\n").size());
        assertEquals(1, problems(VALID + "notifications: 123\n").size());
        assertEquals(1, problems(VALID + "github: \"nope\"\n").size());
        assertEquals(1, problems(VALID + "chat_accept:\n  mode: \"fixed\"\n  fixed_text: \"/terms accept\"\n").size());
        List<String> listSlashProblems = problems(VALID + "chat_accept:\n  mode: \"list\"\n  phrases: [\"/agree\"]\n");
        assertTrue(listSlashProblems.stream().anyMatch(p -> p.contains("/")), listSlashProblems.toString());
        assertEquals(1, problems(VALID + "chat_accept:\n  mode: \"random\"\n  random_charset: \"/ABC\"\n").size());
        assertEquals(1, problems(VALID.replace("password: \"\"", "password: \"\"\n  ssl_mode: \"invalid\"")).size());
        PluginConfig tls = ConfigParser.parse(yaml(VALID.replace("password: \"\"", "password: \"\"\n  ssl_mode: \"verify-full\"")));
        assertEquals("verify-full", tls.database().sslMode());
        // 不允許 YAML 布林或數字被自動轉型成條款代號
        assertEquals(2, problems(VALID.replace("[\"general\", \"minecraft\"]", "[false, 42]")).size());
    }

    @Test
    void 聊天同意設定驗證() throws Exception {
        PluginConfig random = ConfigParser.parse(yaml(VALID + """
                chat_accept:
                  mode: "random"
                  only_in_limbo: false
                  ignore_case: false
                  random_length: 8
                  random_charset: "ABCD1234"
                """));
        assertEquals(ChatAcceptConfig.Mode.RANDOM, random.chatAccept().mode());
        assertEquals(8, random.chatAccept().randomLength());

        assertEquals(1, problems(VALID + "chat_accept:\n  mode: \"invalid\"\n").size());
        assertEquals(1, problems(VALID + "chat_accept:\n  mode: \"fixed\"\n  fixed_text: \"   \"\n").size());
        assertEquals(1, problems(VALID + "chat_accept:\n  mode: \"list\"\n  phrases: []\n").size());
        assertEquals(1, problems(VALID + "chat_accept:\n  mode: \"random\"\n  random_length: 1\n").size());
        assertEquals(1, problems(VALID + "chat_accept:\n  mode: \"random\"\n  random_charset: \"A B\"\n").size());
    }

    @Test
    void 提醒設定與指令別名與資料表名稱驗證() throws Exception {
        assertEquals(1, problems(VALID + "notifications:\n  boss_bar:\n    color: \"ORANGE\"\n").size());
        assertEquals(1, problems(VALID + "notifications:\n  sound:\n    name: \"BAD KEY!!\"\n").size());
        assertEquals(1, problems(VALID + "command_aliases: [\"terms\"]\n").size());
        assertEquals(1, problems(VALID + "command_aliases: [\"rules\", \"rules\"]\n").size());
        assertEquals(1, problems(VALID.replace("password: \"\"", "password: \"\"\n  table: \"bad;DROP TABLE\"")).size());
    }
}
