package tw527e.termsgate.config;

import java.util.List;

/** config.yml 解析並驗證後的內容，建立後不可變。 */
public record PluginConfig(
        String githubRepo,
        List<String> requiredDocuments,
        String limboServer,
        int checkIntervalMinutes,
        int reminderIntervalMinutes,
        int limboTimeoutMinutes,
        boolean failOpen,
        int changelogMaxLines,
        DatabaseConfig database) {

    public PluginConfig {
        requiredDocuments = List.copyOf(requiredDocuments);
    }
}
