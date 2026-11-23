package tw527e.termsgate.config;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.serialize.SerializationException;

/** 把 config.yml 的節點轉成 {@link PluginConfig}，並一次回報所有錯誤。 */
public final class ConfigParser {

    static final String FILE_NAME = "config.yml";

    /** GitHub 的 owner/name 格式。 */
    private static final Pattern REPO = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}");

    /** 條款代號會出現在網址與資料庫（VARCHAR(32)）中，只允許安全字元。 */
    private static final Pattern DOCUMENT = Pattern.compile("[a-z0-9_-]{1,32}");

    /** 資料庫主機與名稱會放進 JDBC 網址，只允許不會改變網址結構的字元。 */
    private static final Pattern DB_HOST = Pattern.compile("[A-Za-z0-9._-]{1,253}|\\[[0-9A-Fa-f:.]{2,45}]");
    private static final Pattern DB_NAME = Pattern.compile("[A-Za-z0-9_$-]{1,64}");

    /** changelog_max_lines 的範圍；超出時套用邊界值並警告。 */
    static final int CHANGELOG_MIN = 0;
    static final int CHANGELOG_MAX = 20;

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

        String repo = string(root, problems, "github_repo");
        if (repo != null && !REPO.matcher(repo).matches()) {
            problems.add("github_repo 必須是 owner/name 格式：" + repo);
        }

        List<String> documents = documents(root, problems);

        String limbo = string(root, problems, "limbo_server");
        int check = positiveInt(root, problems, "check_interval_minutes");
        int reminder = positiveInt(root, problems, "reminder_interval_minutes");
        int timeout = positiveInt(root, problems, "limbo_timeout_minutes");
        Boolean failOpen = bool(root, problems, "fail_open");
        Integer changelog = integer(root, problems, "changelog_max_lines");
        if (changelog != null && (changelog < CHANGELOG_MIN || changelog > CHANGELOG_MAX)) {
            int clamped = Math.clamp(changelog, CHANGELOG_MIN, CHANGELOG_MAX);
            warnings.add("changelog_max_lines 必須介於 " + CHANGELOG_MIN + " 到 " + CHANGELOG_MAX
                    + "，目前為 " + changelog + "，改用 " + clamped);
            changelog = clamped;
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

        if (!problems.isEmpty()) {
            throw new ConfigException(FILE_NAME, problems);
        }
        return new PluginConfig(repo, documents, limbo, check, reminder, timeout, failOpen, changelog,
                new DatabaseConfig(host, port, dbName, user, password));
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
            String value = child.getString();
            if (value == null || !DOCUMENT.matcher(value).matches()) {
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
        return value == null ? null : value.trim();
    }

    /** 讀取字串，允許空字串（例如資料庫密碼）。 */
    private static String rawString(ConfigurationNode root, List<String> problems, Object... path) {
        ConfigurationNode node = root.node(path);
        if (node.virtual() || node.isNull()) {
            problems.add("缺少 " + path(path));
            return null;
        }
        if (node.isMap() || node.isList()) {
            problems.add(path(path) + " 必須是文字");
            return null;
        }
        return node.getString();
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

    private static Boolean bool(ConfigurationNode root, List<String> problems, Object... path) {
        ConfigurationNode node = root.node(path);
        if (!(node.raw() instanceof Boolean b)) {
            problems.add(path(path) + " 必須是 true 或 false");
            return null;
        }
        return b;
    }
}
