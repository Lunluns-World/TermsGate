package tw527e.termsgate.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.spongepowered.configurate.ConfigurationNode;

/**
 * 訊息檔（messages/&lt;language&gt;.yml）的內容。所有玩家看得到的文字都從這裡取得。
 * 每則訊息都可以使用 {@code <prefix>}，其餘佔位符由呼叫端提供。
 */
public final class Messages {

    static final String FILE_NAME = "messages.yml";
    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private final Map<String, String> raw;
    private final Component prefix;

    Messages(Map<String, String> raw) {
        this.raw = Map.copyOf(raw);
        this.prefix = MINI.deserialize(raw.getOrDefault("prefix", ""));
    }

    static Messages parse(ConfigurationNode root) throws ConfigException {
        if (!root.isMap()) {
            throw new ConfigException(FILE_NAME, List.of("訊息檔根節點必須是鍵值對（YAML map）"));
        }
        List<String> problems = new ArrayList<>();
        ConfigParser.validateVersionNode(root, problems, YamlFiles.MESSAGES_VERSION_KEY, YamlFiles.CURRENT_MESSAGES_VERSION);

        Map<String, String> flat = new LinkedHashMap<>();
        flatten(root, "", flat, problems);
        flat.remove(YamlFiles.MESSAGES_VERSION_KEY);
        if (!problems.isEmpty()) {
            throw new ConfigException(FILE_NAME, problems);
        }
        return new Messages(flat);
    }

    private static void flatten(ConfigurationNode node, String prefix, Map<String, String> out, List<String> problems) {
        if (node.isMap()) {
            node.childrenMap().forEach((key, child) ->
                    flatten(child, prefix.isEmpty() ? key.toString() : prefix + "." + key, out, problems));
        } else if (node.isList()) {
            // 多行訊息可以寫成清單，以換行連接
            List<String> lines = new ArrayList<>();
            for (ConfigurationNode child : node.childrenList()) {
                Object raw = child.raw();
                if (!(raw instanceof String text)) {
                    problems.add(prefix + " 清單內只能包含文字");
                    continue;
                }
                lines.add(text);
            }
            out.put(prefix, String.join("\n", lines));
        } else if (!node.isNull()) {
            if (YamlFiles.MESSAGES_VERSION_KEY.equals(prefix)) {
                return;
            }
            Object value = node.raw();
            if (!(value instanceof String)) {
                problems.add(prefix + " 必須是文字或文字清單");
                return;
            }
            out.put(prefix, (String) value);
        }
    }

    /** 取得原始 MiniMessage 字串；不存在時回傳 null。 */
    public String raw(String key) {
        return raw.get(key);
    }

    /** 取得訊息並套用佔位符。鍵不存在時直接顯示鍵名，方便發現漏寫的訊息。 */
    public Component get(String key, TagResolver... resolvers) {
        String template = raw.get(key);
        if (template == null) {
            return Component.text(key);
        }
        TagResolver all = TagResolver.builder()
                .resolver(Placeholder.component("prefix", prefix))
                .resolvers(resolvers)
                .build();
        return MINI.deserialize(template, all);
    }
}
