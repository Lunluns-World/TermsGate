package tw527e.termsgate.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

class MessagesTest {

    private static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    private static Messages load(String yaml) throws Exception {
        return Messages.parse(YamlConfigurationLoader.builder().buildAndLoadString(yaml));
    }

    @Test
    void 巢狀鍵與前綴() throws Exception {
        Messages m = load("prefix: \"<gold>[P]</gold>\"\na:\n  b: \"<prefix> 你好\"\n");
        assertEquals("[P] 你好", plain(m.get("a.b")));
    }

    @Test
    void 清單會以換行連接() throws Exception {
        Messages m = load("x:\n  - \"第一行\"\n  - \"第二行\"\n");
        assertEquals("第一行\n第二行", plain(m.get("x")));
    }

    @Test
    void 不存在的鍵顯示鍵名() throws Exception {
        assertEquals("no.such.key", plain(load("a: b\n").get("no.such.key")));
    }

    @Test
    void unparsed佔位符不會被當成MiniMessage標籤() throws Exception {
        Messages m = load("e: \"錯誤：<error>\"\n");
        assertEquals("錯誤：<red>x", plain(m.get("e", Placeholder.unparsed("error", "<red>x"))));
    }
}
