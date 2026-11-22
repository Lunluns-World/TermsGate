package tw527e.termsgate.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import org.spongepowered.configurate.CommentedConfigurationNode;
import org.spongepowered.configurate.ConfigurateException;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

/** 讀取資料夾中的 YAML 檔；檔案不存在時從 jar 內複製預設檔，缺少的鍵用預設值補上（只在記憶體中補，不改寫使用者的檔案）。 */
final class YamlFiles {

    private YamlFiles() {
    }

    static CommentedConfigurationNode loadWithDefaults(Path dataDirectory, String fileName) throws ConfigException {
        URL resource = YamlFiles.class.getClassLoader().getResource(fileName);
        if (resource == null) {
            throw new ConfigException(fileName, "jar 中找不到預設檔", null);
        }
        Path file = dataDirectory.resolve(fileName);
        try {
            if (Files.notExists(file)) {
                Files.createDirectories(dataDirectory);
                try (InputStream in = resource.openStream()) {
                    Files.copy(in, file);
                }
            }
        } catch (IOException e) {
            throw new ConfigException(fileName, "無法建立預設檔：" + e.getMessage(), e);
        }

        try {
            CommentedConfigurationNode node = YamlConfigurationLoader.builder().path(file).build().load();
            CommentedConfigurationNode defaults = YamlConfigurationLoader.builder().url(resource).build().load();
            node.mergeFrom(defaults);
            return node;
        } catch (ConfigurateException e) {
            throw new ConfigException(fileName, "YAML 格式錯誤：" + e.getMessage(), e);
        }
    }
}
