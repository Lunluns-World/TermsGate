package tw527e.termsgate.config;

import java.net.URI;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.serialize.SerializationException;
import tw527e.termsgate.terms.TermsDates;

/** 把 config.yml 的節點轉成 {@link PluginConfig}，並一次回報所有錯誤。 */
public final class ConfigParser {

    static final String FILE_NAME = "config.yml";

    /** GitHub 的 owner/name 格式。 */
    private static final Pattern REPO = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}");

    /** 條款代號會出現在網址與資料庫（VARCHAR(32)）中，只允許安全字元。 */
    private static final Pattern DOCUMENT = Pattern.compile("[a-z0-9_-]{1,32}");

    /** 語言代碼會對應到檔名，只允許安全字元以防路徑穿越。 */
    private static final Pattern LANGUAGE = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    /** 指令別名只允許小寫英數、底線、連字號。 */
    private static final Pattern COMMAND_ALIAS = Pattern.compile("[a-z0-9_-]{1,32}");

    /** 條款路徑樣板：替換 {document} 後只允許安全相對路徑字元（不可留有未定義大括號）。 */
    private static final Pattern TERMS_PATH_RESOLVED = Pattern.compile("[A-Za-z0-9._\\-/]{1,200}");

    /** HTTP Bearer Token（RFC 6750 §2.1 b64token 字元集），避免 JDK header 例外外洩原文。 */
    private static final Pattern SAFE_TOKEN = Pattern.compile("[A-Za-z0-9._~+/=-]{1,256}");

    /** 資料庫主機、名稱與資料表名稱會放進 JDBC 網址或 SQL，只允許安全字元。 */
    private static final Pattern DB_HOST = Pattern.compile("[A-Za-z0-9._-]{1,253}|\\[[0-9A-Fa-f:.]{2,45}]");
    private static final Pattern DB_NAME = Pattern.compile("[A-Za-z0-9_$-]{1,64}");
    private static final Pattern DB_TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final Set<String> ALLOWED_SSL_MODES = Set.of("disable", "trust", "verify-ca", "verify-full");

    /** changelog_max_lines 的範圍；超出時套用邊界值並警告。 */
    static final int CHANGELOG_MIN = 0;
    static final int CHANGELOG_MAX = 20;

    static final int RANDOM_LENGTH_MIN = 2;
    static final int RANDOM_LENGTH_MAX = 32;
    static final int MAX_PHRASE_LENGTH = 256;
    static final int MIN_RESPONSE_BYTES = 16 * 1024;
    static final int MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    private ConfigParser() {
    }

    public static PluginConfig parse(ConfigurationNode root) throws ConfigException {
        return parse(root, new ArrayList<>());
    }

    /**
     * @param warnings 不影響啟用、但需要在後台提醒的問題會加到這裡
     */
    public static PluginConfig parse(ConfigurationNode root, List<String> warnings) throws ConfigException {
        List<String> problems = new ArrayList<>();
        if (!root.isMap()) {
            throw new ConfigException(FILE_NAME, List.of("設定檔根節點必須是鍵值對（YAML map）"));
        }
        validateVersionNode(root, problems, YamlFiles.CONFIG_VERSION_KEY, YamlFiles.CURRENT_CONFIG_VERSION);

        String language = optionalString(root, problems, PluginConfig.DEFAULT_LANGUAGE, "language");
        if (language != null && !LANGUAGE.matcher(language).matches()) {
            problems.add("language 只能使用英數、底線、連字號，長度 1 到 32：" + language);
        }

        ZoneId timezone = parseTimezone(root, problems);

        String repo = string(root, problems, "github_repo");
        if (repo != null && !REPO.matcher(repo).matches()) {
            problems.add("github_repo 必須是 owner/name 格式：" + repo);
        }
        GitHubConfig github = parseGitHub(root, problems);

        List<String> documents = documents(root, problems);
        if (isSafeTermsPathTemplate(github.termsPathTemplate())) {
            for (String doc : documents) {
                String resolved = github.resolveTermsPath(doc);
                if (!isSafeResolvedPath(resolved)) {
                    problems.add("github.terms_path_template 展開條款 " + doc + " 後超出安全路徑或長度限制");
                }
            }
        }

        Boolean limboEnabled = optionalBool(root, problems, true, "limbo_enabled");
        String limbo = optionalRawString(root, problems, "", "limbo_server");
        if (limbo != null) {
            limbo = limbo.strip();
        }
        int limboPromptRepeat = optionalIntInRange(root, problems,
                PluginConfig.DEFAULT_LIMBO_PROMPT_REPEAT_SECONDS, 5, 3600, "limbo_prompt_repeat_seconds");
        int limboPingTimeout = optionalIntInRange(root, problems,
                PluginConfig.DEFAULT_LIMBO_PING_TIMEOUT_SECONDS, 1, 30, "limbo_ping_timeout_seconds");
        int limboPingCache = optionalIntInRange(root, problems,
                PluginConfig.DEFAULT_LIMBO_PING_CACHE_SECONDS, 0, 300, "limbo_ping_cache_seconds");

        int check = positiveInt(root, problems, "check_interval_minutes");
        int reminder = positiveInt(root, problems, "reminder_interval_minutes");
        int timeout = (limboEnabled != null && !limboEnabled)
                ? optionalPositiveInt(root, problems, 10, "limbo_timeout_minutes")
                : positiveInt(root, problems, "limbo_timeout_minutes");
        Boolean failOpen = bool(root, problems, "fail_open");
        Integer changelog = integer(root, problems, "changelog_max_lines");
        if (changelog != null && (changelog < CHANGELOG_MIN || changelog > CHANGELOG_MAX)) {
            int clamped = Math.clamp(changelog, CHANGELOG_MIN, CHANGELOG_MAX);
            warnings.add("changelog_max_lines 必須介於 " + CHANGELOG_MIN + " 到 " + CHANGELOG_MAX
                    + "，目前為 " + changelog + "，改用 " + clamped);
            changelog = clamped;
        }

        List<String> commandAliases = parseCommandAliases(root, problems);
        ChatAcceptConfig chatAccept = parseChatAccept(root, problems);
        NotificationConfig notifications = parseNotifications(root, problems);
        DatabaseConfig database = parseDatabase(root, problems);

        if (!problems.isEmpty()) {
            throw new ConfigException(FILE_NAME, problems);
        }
        return new PluginConfig(
                language, timezone, repo, github, documents,
                limboEnabled, limbo, limboPromptRepeat, timeout, limboPingTimeout, limboPingCache,
                check, reminder, failOpen, changelog, commandAliases, chatAccept, notifications, database);
    }

    static void validateVersionNode(ConfigurationNode root, List<String> problems, String key, int maxVersion) {
        ConfigurationNode node = root.node(key);
        if (node.virtual() || node.isNull()) {
            return;
        }
        Object raw = node.raw();
        if (!(raw instanceof Integer || raw instanceof Long)) {
            problems.add(key + " 必須是正整數");
            return;
        }
        long value = ((Number) raw).longValue();
        if (value < 1 || value > maxVersion) {
            problems.add(key + " 必須介於 1 到 " + maxVersion + "（目前為 " + value + "，可能來自較新版本插件）");
        }
    }

    private static ZoneId parseTimezone(ConfigurationNode root, List<String> problems) {
        String value = optionalString(root, problems, TermsDates.ZONE.getId(), "timezone");
        if (value == null) {
            return TermsDates.ZONE;
        }
        try {
            return ZoneId.of(value);
        } catch (DateTimeException e) {
            problems.add("timezone 不是有效的 IANA 時區名稱：" + value);
            return TermsDates.ZONE;
        }
    }

    private static GitHubConfig parseGitHub(ConfigurationNode root, List<String> problems) {
        if (!checkOptionalMap(root, problems, "github")) {
            return GitHubConfig.DEFAULT;
        }
        String webBase = parseHttpsBaseUrl(root, problems, GitHubConfig.DEFAULT_WEB_BASE_URL, "github", "web_base_url");
        String apiBase = parseHttpsBaseUrl(root, problems, GitHubConfig.DEFAULT_API_BASE_URL, "github", "api_base_url");
        String rawBase = parseHttpsBaseUrl(root, problems, GitHubConfig.DEFAULT_RAW_BASE_URL, "github", "raw_base_url");
        String template = optionalString(root, problems, GitHubConfig.DEFAULT_TERMS_PATH_TEMPLATE,
                "github", "terms_path_template");
        if (template != null && !isSafeTermsPathTemplate(template)) {
            problems.add("github.terms_path_template 必須是只包含 {document} 佔位符的安全相對路徑：" + template);
        }
        String token = optionalRawString(root, problems, "", "github", "token");
        if (token != null) {
            token = token.strip();
            if (!token.isEmpty() && !SAFE_TOKEN.matcher(token).matches()) {
                // 不回顯 token 原文避免外洩至日誌
                problems.add("github.token 只能包含可見 ASCII 字元（不可含空白、控制字元或非 ASCII），長度最多 256");
            }
        }
        Boolean sendTokenToRaw = optionalBool(root, problems, false, "github", "send_token_to_raw");
        int connectTimeout = optionalIntInRange(root, problems,
                GitHubConfig.DEFAULT_CONNECT_TIMEOUT_SECONDS, 1, 60, "github", "connect_timeout_seconds");
        int requestTimeout = optionalIntInRange(root, problems,
                GitHubConfig.DEFAULT_REQUEST_TIMEOUT_SECONDS, 1, 120, "github", "request_timeout_seconds");
        int maxBytes = optionalIntInRange(root, problems,
                GitHubConfig.DEFAULT_MAX_RESPONSE_BYTES, MIN_RESPONSE_BYTES, MAX_RESPONSE_BYTES,
                "github", "max_response_bytes");
        return new GitHubConfig(webBase, apiBase, rawBase, template, token,
                Boolean.TRUE.equals(sendTokenToRaw), connectTimeout, requestTimeout, maxBytes);
    }

    private static boolean isSafeTermsPathTemplate(String template) {
        if (!template.contains("{document}")) {
            return false;
        }
        // 以條款代號最大長度（32 字元）檢驗展開後的總長度與路徑安全
        String maxDoc = "a".repeat(32);
        return isSafeResolvedPath(template.replace("{document}", maxDoc));
    }

    private static boolean isSafeResolvedPath(String resolved) {
        if (!TERMS_PATH_RESOLVED.matcher(resolved).matches()
                || resolved.startsWith("/")
                || resolved.endsWith("/")
                || resolved.contains("//")) {
            return false;
        }
        for (String segment : resolved.split("/")) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    private static String parseHttpsBaseUrl(ConfigurationNode root, List<String> problems, String fallback,
                                            Object... path) {
        String value = optionalString(root, problems, fallback, path);
        if (value == null) {
            return fallback;
        }
        String trimmed = value.replaceAll("/+$", "");
        if (trimmed.chars().anyMatch(c -> c <= ' ' || c == 0x7f)) {
            problems.add(path(path) + " 不可包含空白或控制字元");
            return fallback;
        }
        try {
            URI uri = URI.create(trimmed);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null || uri.getHost().isBlank()
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                // 不回顯原值，避免不小心填入帳密時被印進日誌
                problems.add(path(path) + " 必須是有效的 https 基底網址（不可含帳密、查詢字串或片段）");
                return fallback;
            }
            return trimmed;
        } catch (IllegalArgumentException e) {
            problems.add(path(path) + " 不是有效的 https 網址");
            return fallback;
        }
    }

    private static List<String> parseCommandAliases(ConfigurationNode root, List<String> problems) {
        ConfigurationNode node = root.node("command_aliases");
        if (node.virtual() || node.isNull()) {
            return PluginConfig.DEFAULT_COMMAND_ALIASES;
        }
        if (!node.isList()) {
            problems.add("command_aliases 必須是清單");
            return List.of();
        }
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ConfigurationNode child : node.childrenList()) {
            Object raw = child.raw();
            if (!(raw instanceof String value)) {
                problems.add("command_aliases 內的項目必須是文字");
                continue;
            }
            if (!COMMAND_ALIAS.matcher(value).matches()) {
                problems.add("command_aliases 只能使用小寫英數、底線、連字號，長度 1 到 32：" + value);
            } else if ("terms".equals(value)) {
                problems.add("command_aliases 不可包含主指令名稱 terms");
            } else if (!seen.add(value)) {
                problems.add("command_aliases 中有重複的別名：" + value);
            } else {
                result.add(value);
            }
        }
        return result;
    }

    private static ChatAcceptConfig parseChatAccept(ConfigurationNode root, List<String> problems) {
        if (!checkOptionalMap(root, problems, "chat_accept")) {
            return ChatAcceptConfig.DEFAULT;
        }
        ConfigurationNode section = root.node("chat_accept");
        if (section.virtual() || section.isNull()) {
            return ChatAcceptConfig.DEFAULT;
        }
        String modeRaw = optionalString(root, problems, "disabled", "chat_accept", "mode");
        ChatAcceptConfig.Mode mode = ChatAcceptConfig.Mode.DISABLED;
        if (modeRaw != null) {
            try {
                mode = ChatAcceptConfig.Mode.valueOf(modeRaw.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problems.add("chat_accept.mode 必須是 disabled、fixed、any、random 或 list：" + modeRaw);
            }
        }
        Boolean onlyInLimbo = optionalBool(root, problems, true, "chat_accept", "only_in_limbo");
        Boolean ignoreCase = optionalBool(root, problems, true, "chat_accept", "ignore_case");
        String fixedText = optionalRawString(root, problems, ChatAcceptConfig.DEFAULT_FIXED_TEXT,
                "chat_accept", "fixed_text");
        if (fixedText != null) {
            fixedText = fixedText.strip();
            if (hasControlChars(fixedText) || fixedText.length() > MAX_PHRASE_LENGTH) {
                problems.add("chat_accept.fixed_text 不可包含控制字元且長度不可超過 " + MAX_PHRASE_LENGTH);
            } else if (fixedText.startsWith("/")) {
                problems.add("chat_accept.fixed_text 不可由 / 開頭（Minecraft 會將其視為指令）");
            } else if (mode == ChatAcceptConfig.Mode.FIXED && fixedText.isEmpty()) {
                problems.add("chat_accept.mode 為 fixed 時，chat_accept.fixed_text 不可為空白");
            }
        }
        int randomLength = optionalIntInRange(root, problems, ChatAcceptConfig.DEFAULT_RANDOM_LENGTH,
                RANDOM_LENGTH_MIN, RANDOM_LENGTH_MAX, "chat_accept", "random_length");
        String charset = optionalRawString(root, problems, ChatAcceptConfig.DEFAULT_RANDOM_CHARSET,
                "chat_accept", "random_charset");
        if (charset != null) {
            int[] codePoints = charset.codePoints().toArray();
            if (codePoints.length == 0 || codePoints.length > 128
                    || charset.codePoints().anyMatch(cp -> Character.isWhitespace(cp) || Character.isISOControl(cp))
                    || charset.indexOf('/') >= 0) {
                problems.add("chat_accept.random_charset 不可為空、不可包含空白／控制字元／斜線 /，長度最多 128 字元");
            }
        }

        List<String> phrases = parsePhrases(root, problems, mode == ChatAcceptConfig.Mode.LIST);
        return new ChatAcceptConfig(
                mode,
                onlyInLimbo == null || onlyInLimbo,
                ignoreCase == null || ignoreCase,
                fixedText == null ? ChatAcceptConfig.DEFAULT_FIXED_TEXT : fixedText,
                randomLength,
                charset == null ? ChatAcceptConfig.DEFAULT_RANDOM_CHARSET : charset,
                phrases);
    }

    private static List<String> parsePhrases(ConfigurationNode root, List<String> problems, boolean required) {
        ConfigurationNode node = root.node("chat_accept", "phrases");
        if (node.virtual() || node.isNull()) {
            return ChatAcceptConfig.DEFAULT_PHRASES;
        }
        if (!node.isList()) {
            problems.add("chat_accept.phrases 必須是清單");
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (ConfigurationNode child : node.childrenList()) {
            Object raw = child.raw();
            if (!(raw instanceof String value)) {
                problems.add("chat_accept.phrases 內的項目必須是文字");
                continue;
            }
            if (value.isBlank()) {
                problems.add("chat_accept.phrases 不可包含空白項目");
            } else {
                String trimmed = value.strip();
                if (hasControlChars(trimmed) || trimmed.length() > MAX_PHRASE_LENGTH) {
                    problems.add("chat_accept.phrases 項目不可包含控制字元且長度不可超過 " + MAX_PHRASE_LENGTH);
                } else if (trimmed.startsWith("/")) {
                    problems.add("chat_accept.phrases 項目不可由 / 開頭（Minecraft 會將其視為指令）");
                } else {
                    result.add(trimmed);
                }
            }
        }
        if (required && result.isEmpty()) {
            problems.add("chat_accept.mode 為 list 時，chat_accept.phrases 至少要有一組文字");
        }
        return result;
    }

    private static NotificationConfig parseNotifications(ConfigurationNode root, List<String> problems) {
        if (!checkOptionalMap(root, problems, "notifications")) {
            return NotificationConfig.DEFAULT;
        }
        ConfigurationNode section = root.node("notifications");
        if (section.virtual() || section.isNull()) {
            return NotificationConfig.DEFAULT;
        }
        checkOptionalMap(root, problems, "notifications", "title");
        checkOptionalMap(root, problems, "notifications", "action_bar");
        checkOptionalMap(root, problems, "notifications", "boss_bar");
        checkOptionalMap(root, problems, "notifications", "sound");

        Boolean titleEnabled = optionalBool(root, problems, true, "notifications", "title", "enabled");
        int fadeIn = optionalIntInRange(root, problems, NotificationConfig.DEFAULT_FADE_IN_MS, 0, 10_000,
                "notifications", "title", "fade_in_ms");
        int stay = optionalIntInRange(root, problems, NotificationConfig.DEFAULT_STAY_MS, 0, 60_000,
                "notifications", "title", "stay_ms");
        int fadeOut = optionalIntInRange(root, problems, NotificationConfig.DEFAULT_FADE_OUT_MS, 0, 10_000,
                "notifications", "title", "fade_out_ms");

        Boolean actionBarEnabled = optionalBool(root, problems, true, "notifications", "action_bar", "enabled");

        Boolean bossBarEnabled = optionalBool(root, problems, true, "notifications", "boss_bar", "enabled");
        String colorRaw = optionalString(root, problems, NotificationConfig.DEFAULT_BOSS_BAR_COLOR.name(),
                "notifications", "boss_bar", "color");
        BossBar.Color color = NotificationConfig.DEFAULT_BOSS_BAR_COLOR;
        if (colorRaw != null) {
            try {
                color = BossBar.Color.valueOf(colorRaw.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problems.add("notifications.boss_bar.color 必須是 PINK、BLUE、RED、GREEN、YELLOW、PURPLE 或 WHITE：" + colorRaw);
            }
        }
        String overlayRaw = optionalString(root, problems, NotificationConfig.DEFAULT_BOSS_BAR_OVERLAY.name(),
                "notifications", "boss_bar", "overlay");
        BossBar.Overlay overlay = NotificationConfig.DEFAULT_BOSS_BAR_OVERLAY;
        if (overlayRaw != null) {
            try {
                overlay = BossBar.Overlay.valueOf(overlayRaw.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problems.add("notifications.boss_bar.overlay 必須是 PROGRESS、NOTCHED_6、NOTCHED_10、NOTCHED_12 或 NOTCHED_20：" + overlayRaw);
            }
        }

        Boolean soundEnabled = optionalBool(root, problems, true, "notifications", "sound", "enabled");
        String soundName = optionalRawString(root, problems, NotificationConfig.DEFAULT_SOUND_NAME,
                "notifications", "sound", "name");
        if (soundName != null) {
            soundName = soundName.strip();
            if (!soundName.isEmpty() && !Key.parseable(soundName)) {
                problems.add("notifications.sound.name 不是有效的 Minecraft 資源識別碼（例如 minecraft:block.note_block.pling）：" + soundName);
            }
        }
        float volume = optionalFloatInRange(root, problems, NotificationConfig.DEFAULT_SOUND_VOLUME, 0.0f, 2.0f,
                "notifications", "sound", "volume");
        float pitch = optionalFloatInRange(root, problems, NotificationConfig.DEFAULT_SOUND_PITCH, 0.5f, 2.0f,
                "notifications", "sound", "pitch");

        boolean actualSoundEnabled = (soundEnabled == null || soundEnabled)
                && soundName != null && !soundName.isEmpty();
        return new NotificationConfig(
                titleEnabled == null || titleEnabled,
                fadeIn, stay, fadeOut,
                actionBarEnabled == null || actionBarEnabled,
                bossBarEnabled == null || bossBarEnabled,
                color, overlay,
                actualSoundEnabled,
                soundName == null ? NotificationConfig.DEFAULT_SOUND_NAME : soundName,
                volume, pitch);
    }

    private static float optionalFloatInRange(ConfigurationNode root, List<String> problems, float fallback,
                                              float min, float max, Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            return fallback;
        }
        Object raw = node.raw();
        if (!(raw instanceof Number number)) {
            problems.add(path(path) + " 必須是數字：" + raw);
            return fallback;
        }
        float value = number.floatValue();
        if (Float.isNaN(value) || Float.isInfinite(value) || value < min || value > max) {
            problems.add(path(path) + " 必須介於 " + min + " 到 " + max + "：" + raw);
            return fallback;
        }
        return value;
    }

    private static DatabaseConfig parseDatabase(ConfigurationNode root, List<String> problems) {
        ConfigurationNode dbNode = root.node("database");
        if (dbNode.virtual() || dbNode.isNull() || !dbNode.isMap()) {
            problems.add("database 必須是設定區塊");
            return null;
        }
        String host = string(root, problems, "database", "host");
        if (host != null && !DB_HOST.matcher(host).matches()) {
            problems.add("database.host 含有不支援的字元：" + host);
        }
        Integer port = integer(root, problems, "database", "port");
        if (port != null && (port < 1 || port > 65535)) {
            problems.add("database.port 必須介於 1 到 65535：" + port);
        }
        String dbName = string(root, problems, "database", "name");
        if (dbName != null && !DB_NAME.matcher(dbName).matches()) {
            problems.add("database.name 只能使用英數、底線、$、連字號：" + dbName);
        }
        String user = string(root, problems, "database", "user");
        String password = rawString(root, problems, "database", "password");
        String table = optionalString(root, problems, DatabaseConfig.DEFAULT_TABLE, "database", "table");
        if (table != null && !DB_TABLE.matcher(table).matches()) {
            problems.add("database.table 只能使用英數與底線且不可由數字開頭，長度 1 到 64：" + table);
        }
        int poolSize = optionalIntInRange(root, problems, DatabaseConfig.DEFAULT_POOL_SIZE, 1, 32,
                "database", "pool_size");
        int connTimeout = optionalIntInRange(root, problems, DatabaseConfig.DEFAULT_CONNECTION_TIMEOUT_MS, 500, 60_000,
                "database", "connection_timeout_ms");
        int socketTimeout = optionalIntInRange(root, problems, DatabaseConfig.DEFAULT_SOCKET_TIMEOUT_MS, 1_000, 120_000,
                "database", "socket_timeout_ms");
        String sslMode = optionalString(root, problems, DatabaseConfig.DEFAULT_SSL_MODE, "database", "ssl_mode");
        if (sslMode != null) {
            sslMode = sslMode.toLowerCase(Locale.ROOT);
            if (!ALLOWED_SSL_MODES.contains(sslMode)) {
                problems.add("database.ssl_mode 必須是 disable、trust、verify-ca 或 verify-full：" + sslMode);
            }
        }
        if (!problems.isEmpty()) {
            return null;
        }
        return new DatabaseConfig(host, port, dbName, user, password, table, poolSize, connTimeout, socketTimeout,
                sslMode == null ? DatabaseConfig.DEFAULT_SSL_MODE : sslMode);
    }

    private static boolean checkOptionalMap(ConfigurationNode root, List<String> problems, Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            return true;
        }
        if (!node.isMap()) {
            problems.add(path(path) + " 必須是設定區塊");
            return false;
        }
        return true;
    }

    private static boolean hasControlChars(String value) {
        return value.codePoints().anyMatch(Character::isISOControl);
    }

    private static List<String> documents(ConfigurationNode root, List<String> problems) {
        ConfigurationNode node = root.node("required_documents");
        if (!node.isList()) {
            problems.add("required_documents 必須是清單");
            return List.of();
        }
        List<String> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ConfigurationNode child : node.childrenList()) {
            Object raw = child.raw();
            if (!(raw instanceof String value)) {
                problems.add("required_documents 中的條款代號必須是文字");
                continue;
            }
            if (!DOCUMENT.matcher(value).matches()) {
                problems.add("required_documents 中的條款代號只能使用小寫英數、底線、連字號，長度 1 到 32：" + value);
            } else if (!seen.add(value)) {
                problems.add("required_documents 中有重複的條款：" + value);
            } else {
                result.add(value);
            }
        }
        if (result.isEmpty() && problems.isEmpty()) {
            problems.add("required_documents 至少要有一份條款");
        }
        return result;
    }

    private static String path(Object... path) {
        StringBuilder sb = new StringBuilder();
        for (Object part : path) {
            if (!sb.isEmpty()) {
                sb.append('.');
            }
            sb.append(part);
        }
        return sb.toString();
    }

    /** 讀取非空白字串。 */
    private static String string(ConfigurationNode root, List<String> problems, Object... path) {
        String value = rawString(root, problems, path);
        if (value != null && value.isBlank()) {
            problems.add(path(path) + " 不可為空白");
            return null;
        }
        return value == null ? null : value.strip();
    }

    /** 讀取選填非空白字串；節點不存在時回傳預設值。 */
    private static String optionalString(ConfigurationNode root, List<String> problems, String fallback,
                                         Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            return fallback;
        }
        return string(root, problems, path);
    }

    /** 讀取字串，允許空字串（例如資料庫密碼）。 */
    private static String rawString(ConfigurationNode root, List<String> problems, Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            problems.add("缺少 " + path(path));
            return null;
        }
        Object raw = node.raw();
        if (!(raw instanceof String s)) {
            problems.add(path(path) + " 必須是文字");
            return null;
        }
        return s;
    }

    /** 讀取選填字串，允許空字串；節點不存在時回傳預設值。 */
    private static String optionalRawString(ConfigurationNode root, List<String> problems, String fallback,
                                            Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            return fallback;
        }
        return rawString(root, problems, path);
    }

    private static Integer integer(ConfigurationNode root, List<String> problems, Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            problems.add("缺少 " + path(path));
            return null;
        }
        Object raw = node.raw();
        if (!(raw instanceof Integer || raw instanceof Long)) {
            problems.add(path(path) + " 必須是整數：" + raw);
            return null;
        }
        try {
            return node.get(Integer.class);
        } catch (SerializationException e) {
            problems.add(path(path) + " 必須是整數：" + raw);
            return null;
        }
    }

    private static int positiveInt(ConfigurationNode root, List<String> problems, Object... path) {
        Integer value = integer(root, problems, path);
        if (value == null) {
            return 0;
        }
        if (value < 1) {
            problems.add(path(path) + " 必須大於 0：" + value);
        }
        return value;
    }

    private static int optionalPositiveInt(ConfigurationNode root, List<String> problems, int fallback,
                                           Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            return fallback;
        }
        return positiveInt(root, problems, path);
    }

    private static int optionalIntInRange(ConfigurationNode root, List<String> problems, int fallback,
                                          int min, int max, Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            return fallback;
        }
        Integer value = integer(root, problems, path);
        if (value == null) {
            return fallback;
        }
        if (value < min || value > max) {
            problems.add(path(path) + " 必須介於 " + min + " 到 " + max + "：" + value);
        }
        return value;
    }

    private static Boolean bool(ConfigurationNode root, List<String> problems, Object... path) {
        ConfigurationNode node = root.node(path);
        if (!(node.raw() instanceof Boolean b)) {
            problems.add(path(path) + " 必須是 true 或 false");
            return null;
        }
        return b;
    }

    private static Boolean optionalBool(ConfigurationNode root, List<String> problems, boolean fallback,
                                        Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            return fallback;
        }
        return bool(root, problems, path);
    }
}
