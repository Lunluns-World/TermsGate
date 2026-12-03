package tw527e.termsgate.config;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 管理 config.yml 與 messages.yml。重新讀取失敗時沿用上一份有效內容。
 * 讀取方法可從任何執行緒呼叫；取得的物件皆不可變。
 */
public final class ConfigManager {

    private final Path dataDirectory;
    private volatile Loaded current;

    public ConfigManager(Path dataDirectory) {
        this.dataDirectory = dataDirectory;
    }

    /**
     * 讀取兩個檔案；任一失敗則整體不套用，並丟出例外。
     *
     * @return 不影響套用、但需要在後台提醒的問題
     */
    public synchronized List<String> reload() throws ConfigException {
        List<String> warnings = new ArrayList<>();
        YamlFiles.LoadedFile configFile = YamlFiles.loadConfig(dataDirectory, warnings);
        PluginConfig config = ConfigParser.parse(configFile.node(), warnings);
        YamlFiles.LoadedFile messagesFile = YamlFiles.loadMessages(dataDirectory, config.language(), warnings);
        Messages messages = Messages.parse(messagesFile.node());
        // 兩個檔案都通過驗證後才寫回遷移結果；若語系檔寫入失敗則回復 config.yml 避免磁碟半遷移
        configFile.commit().apply();
        try {
            messagesFile.commit().apply();
        } catch (ConfigException e) {
            try {
                configFile.rollback().undo();
            } catch (ConfigException rollbackErr) {
                e.addSuppressed(rollbackErr);
            }
            throw e;
        }
        current = new Loaded(config, messages);
        return List.copyOf(warnings);
    }

    public boolean isLoaded() {
        return current != null;
    }

    public PluginConfig config() {
        return require().config();
    }

    public Messages messages() {
        return require().messages();
    }

    private Loaded require() {
        Loaded loaded = current;
        if (loaded == null) {
            throw new IllegalStateException("設定檔尚未載入");
        }
        return loaded;
    }

    private record Loaded(PluginConfig config, Messages messages) {
    }
}
