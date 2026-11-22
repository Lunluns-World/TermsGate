package tw527e.termsgate.config;

import java.nio.file.Path;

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

    /** 讀取兩個檔案；任一失敗則整體不套用，並丟出例外。 */
    public synchronized void reload() throws ConfigException {
        PluginConfig config = ConfigParser.parse(YamlFiles.loadWithDefaults(dataDirectory, ConfigParser.FILE_NAME));
        Messages messages = Messages.parse(YamlFiles.loadWithDefaults(dataDirectory, Messages.FILE_NAME));
        current = new Loaded(config, messages);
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
