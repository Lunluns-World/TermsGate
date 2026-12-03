package tw527e.termsgate.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import org.spongepowered.configurate.CommentedConfigurationNode;
import org.spongepowered.configurate.ConfigurateException;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.yaml.NodeStyle;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

/**
 * 讀取並自動遷移資料夾中的 YAML 檔：
 * <ul>
 *   <li>檔案不存在時從 jar 複製預設檔</li>
 *   <li>偵測到舊版（版本號低於目前版本）時，先以不覆寫方式備份原檔，保留使用者既有設定並補齊新鍵後原子寫回</li>
 *   <li>含敏感憑證的 {@code config.yml} 備份與遷移會繼承原有 POSIX 權限（預設保護為 0600）</li>
 *   <li>舊版根目錄 {@code messages.yml} 會在載入預設語言時自動遷移到 {@code messages/zh_TW.yml} 並備份原檔</li>
 * </ul>
 */
final class YamlFiles {

    static final int CURRENT_CONFIG_VERSION = 2;
    static final int CURRENT_MESSAGES_VERSION = 2;
    static final String CONFIG_VERSION_KEY = "config_version";
    static final String MESSAGES_VERSION_KEY = "messages_version";

    private static final DateTimeFormatter BACKUP_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    private static final Set<PosixFilePermission> OWNER_READ_WRITE = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    private YamlFiles() {
    }

    record LoadedFile(CommentedConfigurationNode node, Migration commit, Rollback rollback) {
    }

    @FunctionalInterface
    interface Migration {
        void apply() throws ConfigException;
    }

    @FunctionalInterface
    interface Rollback {
        void undo() throws ConfigException;
    }

    private static final Migration NOOP = () -> { };
    private static final Rollback NOOP_UNDO = () -> { };

    static LoadedFile loadConfig(Path dataDirectory, List<String> notices) throws ConfigException {
        URL resource = resource(ConfigParser.FILE_NAME);
        Path file = dataDirectory.resolve(ConfigParser.FILE_NAME);
        boolean created = copyIfAbsent(resource, file, ConfigParser.FILE_NAME, true);
        CommentedConfigurationNode node = loadNode(file, ConfigParser.FILE_NAME);
        if (!node.isMap()) {
            return new LoadedFile(node, NOOP, NOOP_UNDO);
        }
        CommentedConfigurationNode defaults = loadUrl(resource, ConfigParser.FILE_NAME);

        int existingVersion = readVersionOrValidate(node, CONFIG_VERSION_KEY, CURRENT_CONFIG_VERSION,
                ConfigParser.FILE_NAME);
        node.mergeFrom(defaults);
        if (!created && existingVersion < CURRENT_CONFIG_VERSION) {
            setVersion(node, CONFIG_VERSION_KEY, CURRENT_CONFIG_VERSION, ConfigParser.FILE_NAME);
            final Path[] backupHolder = new Path[1];
            final Set<PosixFilePermission>[] permsHolder = new Set[1];
            return new LoadedFile(node, () -> {
                Set<PosixFilePermission> perms = readPosixPermissions(file);
                permsHolder[0] = perms;
                Path backup = backupUnique(file, existingVersion, ConfigParser.FILE_NAME, perms, true);
                backupHolder[0] = backup;
                saveAtomic(node, file, ConfigParser.FILE_NAME, perms, true);
                notices.add("已自動遷移 " + ConfigParser.FILE_NAME + "（版本 " + existingVersion + " -> "
                        + CURRENT_CONFIG_VERSION + "），原檔備份於 " + backup.getFileName());
            }, () -> {
                if (backupHolder[0] != null && Files.exists(backupHolder[0])) {
                    restoreAtomic(backupHolder[0], file, ConfigParser.FILE_NAME, permsHolder[0], true);
                }
            });
        }
        return new LoadedFile(node, NOOP, NOOP_UNDO);
    }

    static LoadedFile loadMessages(Path dataDirectory, String language, List<String> notices)
            throws ConfigException {
        String defaultResourcePath = "messages/" + PluginConfig.DEFAULT_LANGUAGE + ".yml";
        URL fallbackResource = resource(defaultResourcePath);
        String langResourcePath = "messages/" + language + ".yml";
        URL bundled = YamlFiles.class.getClassLoader().getResource(langResourcePath);
        Path langFile = dataDirectory.resolve("messages").resolve(language + ".yml");
        Path legacyFile = dataDirectory.resolve(Messages.FILE_NAME);

        // 舊版根目錄 messages.yml 自動遷移至 messages/zh_TW.yml，並將舊檔不覆寫備份
        if (PluginConfig.DEFAULT_LANGUAGE.equals(language)
                && Files.notExists(langFile)
                && Files.exists(legacyFile)) {
            CommentedConfigurationNode legacyNode = loadNode(legacyFile, Messages.FILE_NAME);
            if (!legacyNode.isMap()) {
                return new LoadedFile(legacyNode, NOOP, NOOP_UNDO);
            }
            int oldVersion = readVersionOrValidate(legacyNode, MESSAGES_VERSION_KEY, CURRENT_MESSAGES_VERSION,
                    Messages.FILE_NAME);
            legacyNode.mergeFrom(loadUrl(fallbackResource, defaultResourcePath));
            setVersion(legacyNode, MESSAGES_VERSION_KEY, CURRENT_MESSAGES_VERSION, langResourcePath);
            return new LoadedFile(legacyNode, () -> {
                Set<PosixFilePermission> perms = readPosixPermissions(legacyFile);
                saveAtomic(legacyNode, langFile, langResourcePath, perms, false);
                try {
                    Path legacyBackup = moveToUniqueBackup(legacyFile, oldVersion, Messages.FILE_NAME);
                    notices.add("已將舊版 " + Messages.FILE_NAME + " 自動遷移至 " + langResourcePath
                            + "，原檔備份於 " + legacyBackup.getFileName());
                } catch (ConfigException e) {
                    try {
                        Files.deleteIfExists(langFile);
                    } catch (IOException deleteErr) {
                        e.addSuppressed(deleteErr);
                    }
                    throw e;
                }
            }, NOOP_UNDO);
        }

        if (bundled != null) {
            boolean created = copyIfAbsent(bundled, langFile, langResourcePath, false);
            CommentedConfigurationNode node = loadNode(langFile, langResourcePath);
            if (!node.isMap()) {
                return new LoadedFile(node, NOOP, NOOP_UNDO);
            }
            int existingVersion = readVersionOrValidate(node, MESSAGES_VERSION_KEY, CURRENT_MESSAGES_VERSION,
                    langResourcePath);
            node.mergeFrom(loadUrl(bundled, langResourcePath));
            if (!langResourcePath.equals(defaultResourcePath)) {
                node.mergeFrom(loadUrl(fallbackResource, defaultResourcePath));
            }
            if (!created && existingVersion < CURRENT_MESSAGES_VERSION) {
                setVersion(node, MESSAGES_VERSION_KEY, CURRENT_MESSAGES_VERSION, langResourcePath);
                return new LoadedFile(node, () -> {
                    Set<PosixFilePermission> perms = readPosixPermissions(langFile);
                    Path backup = backupUnique(langFile, existingVersion, langResourcePath, perms, false);
                    saveAtomic(node, langFile, langResourcePath, perms, false);
                    notices.add("已自動遷移 " + langResourcePath + "（版本 " + existingVersion + " -> "
                            + CURRENT_MESSAGES_VERSION + "），原檔備份於 " + backup.getFileName());
                }, NOOP_UNDO);
            }
            return new LoadedFile(node, NOOP, NOOP_UNDO);
        }

        if (Files.exists(langFile)) {
            CommentedConfigurationNode node = loadNode(langFile, langResourcePath);
            if (!node.isMap()) {
                return new LoadedFile(node, NOOP, NOOP_UNDO);
            }
            int existingVersion = readVersionOrValidate(node, MESSAGES_VERSION_KEY, CURRENT_MESSAGES_VERSION,
                    langResourcePath);
            node.mergeFrom(loadUrl(fallbackResource, defaultResourcePath));
            if (existingVersion < CURRENT_MESSAGES_VERSION) {
                setVersion(node, MESSAGES_VERSION_KEY, CURRENT_MESSAGES_VERSION, langResourcePath);
                return new LoadedFile(node, () -> {
                    Set<PosixFilePermission> perms = readPosixPermissions(langFile);
                    Path backup = backupUnique(langFile, existingVersion, langResourcePath, perms, false);
                    saveAtomic(node, langFile, langResourcePath, perms, false);
                    notices.add("已自動遷移自訂語言檔 " + langResourcePath + "（版本 " + existingVersion + " -> "
                            + CURRENT_MESSAGES_VERSION + "），原檔備份於 " + backup.getFileName());
                }, NOOP_UNDO);
            }
            return new LoadedFile(node, NOOP, NOOP_UNDO);
        }

        notices.add("找不到語言檔 " + langResourcePath + "，改用預設語言 " + PluginConfig.DEFAULT_LANGUAGE);
        return loadMessages(dataDirectory, PluginConfig.DEFAULT_LANGUAGE, notices);
    }

    private static int readVersionOrValidate(CommentedConfigurationNode root, String key, int maxVersion,
                                             String displayName) throws ConfigException {
        ConfigurationNode node = root.node(key);
        if (node.virtual() || node.isNull()) {
            return 1;
        }
        Object raw = node.raw();
        if (!(raw instanceof Integer || raw instanceof Long)) {
            throw new ConfigException(displayName, List.of(key + " 必須是正整數"));
        }
        long value = ((Number) raw).longValue();
        if (value < 1 || value > maxVersion) {
            throw new ConfigException(displayName,
                    List.of(key + " 必須介於 1 到 " + maxVersion + "（目前為 " + value + "，可能來自較新版本插件）"));
        }
        return (int) value;
    }

    private static void setVersion(CommentedConfigurationNode root, String key, int version, String displayName)
            throws ConfigException {
        try {
            root.node(key).set(version);
        } catch (ConfigurateException e) {
            throw new ConfigException(displayName, "無法設定檔案版本號：" + e.getMessage(), e);
        }
    }

    private static URL resource(String name) throws ConfigException {
        URL url = YamlFiles.class.getClassLoader().getResource(name);
        if (url == null) {
            throw new ConfigException(name, "jar 中找不到預設檔", null);
        }
        return url;
    }

    private static boolean copyIfAbsent(URL resource, Path file, String displayName, boolean restrictPermissions)
            throws ConfigException {
        try {
            if (Files.notExists(file)) {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try (InputStream in = resource.openStream()) {
                    Files.copy(in, file);
                }
                if (restrictPermissions) {
                    applyPosixPermissions(file, OWNER_READ_WRITE, true);
                }
                return true;
            }
            return false;
        } catch (IOException e) {
            throw new ConfigException(displayName, "無法建立預設檔：" + e.getMessage(), e);
        }
    }

    private static Path backupUnique(Path file, int version, String displayName,
                                     Set<PosixFilePermission> perms, boolean sensitive) throws ConfigException {
        String base = file.getFileName() + ".v" + Math.max(1, version) + ".bak";
        Path candidate = file.resolveSibling(base);
        try {
            return copyCreateNew(file, candidate, perms, sensitive);
        } catch (FileAlreadyExistsException exists) {
            String stamped = file.getFileName() + ".v" + Math.max(1, version) + "."
                    + BACKUP_TS.format(Instant.now()) + ".bak";
            for (int i = 0; i < 1000; i++) {
                Path target = file.resolveSibling(i == 0 ? stamped : stamped + "." + i);
                try {
                    return copyCreateNew(file, target, perms, sensitive);
                } catch (FileAlreadyExistsException ignored) {
                    // 嘗試下一個序號，永不覆寫既有備份
                } catch (IOException e) {
                    throw new ConfigException(displayName, "無法建立遷移備份檔：" + e.getMessage(), e);
                }
            }
            throw new ConfigException(displayName, "無法建立唯一遷移備份檔（備份檔數量過多）", null);
        } catch (IOException e) {
            throw new ConfigException(displayName, "無法建立遷移備份檔：" + e.getMessage(), e);
        }
    }

    private static Path copyCreateNew(Path source, Path target, Set<PosixFilePermission> perms, boolean sensitive)
            throws IOException {
        Files.copy(source, target);
        applyEffectivePermissions(target, perms, sensitive);
        return target;
    }

    private static Path moveToUniqueBackup(Path file, int version, String displayName) throws ConfigException {
        String base = file.getFileName() + ".v" + Math.max(1, version) + ".bak";
        Path candidate = file.resolveSibling(base);
        if (Files.notExists(candidate)) {
            try {
                Files.move(file, candidate);
                return candidate;
            } catch (FileAlreadyExistsException ignored) {
                // 改用含時間戳記的唯一備份檔名
            } catch (IOException e) {
                throw new ConfigException(displayName, "無法備份舊設定檔：" + e.getMessage(), e);
            }
        }
        String stamped = file.getFileName() + ".v" + Math.max(1, version) + "."
                + BACKUP_TS.format(Instant.now()) + ".bak";
        for (int i = 0; i < 1000; i++) {
            Path target = file.resolveSibling(i == 0 ? stamped : stamped + "." + i);
            if (Files.exists(target)) {
                continue;
            }
            try {
                Files.move(file, target);
                return target;
            } catch (FileAlreadyExistsException ignored) {
                // 嘗試下一個序號
            } catch (IOException e) {
                throw new ConfigException(displayName, "無法備份舊設定檔：" + e.getMessage(), e);
            }
        }
        throw new ConfigException(displayName, "無法建立唯一備份檔（備份檔數量過多）", null);
    }

    private static void saveAtomic(CommentedConfigurationNode node, Path file, String displayName,
                                   Set<PosixFilePermission> perms, boolean sensitive) throws ConfigException {
        Path tmp = null;
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            tmp = Files.createTempFile(parent, file.getFileName().toString() + ".", ".tmp");
            applyEffectivePermissions(tmp, perms, sensitive);
            YamlConfigurationLoader.builder()
                    .path(tmp)
                    .nodeStyle(NodeStyle.BLOCK)
                    .indent(2)
                    .build()
                    .save(node);
            applyEffectivePermissions(tmp, perms, sensitive);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
        } catch (IOException e) {
            throw new ConfigException(displayName, "無法寫入遷移後的設定檔：" + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 清理暫存檔失敗可略過
                }
            }
        }
    }

    private static void restoreAtomic(Path backup, Path target, String displayName,
                                      Set<PosixFilePermission> perms, boolean sensitive) throws ConfigException {
        Path tmp = null;
        try {
            tmp = Files.createTempFile(target.getParent(), target.getFileName().toString() + ".rollback.", ".tmp");
            Files.copy(backup, tmp, StandardCopyOption.REPLACE_EXISTING);
            applyEffectivePermissions(tmp, perms, sensitive);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
        } catch (IOException e) {
            throw new ConfigException(displayName, "回滾設定檔失敗（原檔備份仍保留於 " + backup.getFileName() + "）：" + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 清理暫存檔失敗可略過
                }
            }
        }
    }

    private static Set<PosixFilePermission> readPosixPermissions(Path file) {
        try {
            return Files.getPosixFilePermissions(file);
        } catch (UnsupportedOperationException | IOException e) {
            return null;
        }
    }

    private static void applyEffectivePermissions(Path file, Set<PosixFilePermission> inherited, boolean sensitive)
            throws IOException {
        if (inherited != null) {
            applyPosixPermissions(file, inherited, sensitive);
        } else if (sensitive) {
            applyPosixPermissions(file, OWNER_READ_WRITE, true);
        }
    }

    private static void applyPosixPermissions(Path file, Set<PosixFilePermission> perms, boolean sensitive)
            throws IOException {
        try {
            Files.setPosixFilePermissions(file, perms);
        } catch (UnsupportedOperationException ignored) {
            // 非 POSIX 檔案系統（例如 Windows）略過
        } catch (IOException e) {
            if (sensitive) {
                throw e;
            }
        }
    }

    private static CommentedConfigurationNode loadNode(Path file, String displayName) throws ConfigException {
        try {
            return YamlConfigurationLoader.builder().path(file).build().load();
        } catch (ConfigurateException e) {
            throw new ConfigException(displayName, "YAML 格式錯誤：" + e.getMessage(), e);
        }
    }

    private static CommentedConfigurationNode loadUrl(URL url, String displayName) throws ConfigException {
        try {
            return YamlConfigurationLoader.builder().url(url).build().load();
        } catch (ConfigurateException e) {
            throw new ConfigException(displayName, "YAML 格式錯誤：" + e.getMessage(), e);
        }
    }
}
