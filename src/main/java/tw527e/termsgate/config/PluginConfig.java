package tw527e.termsgate.config;

import java.time.ZoneId;
import java.util.List;

/** config.yml 解析並驗證後的內容，建立後不可變。 */
public record PluginConfig(
        String language,
        ZoneId timezone,
        String githubRepo,
        GitHubConfig github,
        List<String> requiredDocuments,
        boolean limboEnabled,
        String limboServer,
        int limboPromptRepeatSeconds,
        int limboTimeoutMinutes,
        int limboPingTimeoutSeconds,
        int limboPingCacheSeconds,
        int checkIntervalMinutes,
        int reminderIntervalMinutes,
        boolean failOpen,
        int changelogMaxLines,
        List<String> commandAliases,
        ChatAcceptConfig chatAccept,
        NotificationConfig notifications,
        DatabaseConfig database) {

    public static final String DEFAULT_LANGUAGE = "zh_TW";
    public static final int DEFAULT_LIMBO_PROMPT_REPEAT_SECONDS = 60;
    public static final int DEFAULT_LIMBO_PING_TIMEOUT_SECONDS = 3;
    public static final int DEFAULT_LIMBO_PING_CACHE_SECONDS = 10;
    public static final List<String> DEFAULT_COMMAND_ALIASES = List.of("rules");

    public PluginConfig {
        requiredDocuments = List.copyOf(requiredDocuments);
        commandAliases = List.copyOf(commandAliases);
    }

    /** 是否啟用 limbo 隔離流程（需同時啟用且有設定非空白伺服器名稱）。 */
    public boolean hasLimbo() {
        return limboEnabled && limboServer != null && !limboServer.isBlank();
    }
}
