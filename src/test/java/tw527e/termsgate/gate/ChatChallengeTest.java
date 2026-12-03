package tw527e.termsgate.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;
import tw527e.termsgate.config.ChatAcceptConfig;

class ChatChallengeTest {

    @Test
    void fixed模式支援忽略與區分大小寫() {
        ChatAcceptConfig ci = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.FIXED, true, true, "I Agree", 6, "ABCD", List.of("x"));
        ChatChallenge challenge = ChatChallenge.forConfig(ci, Optional.empty()).orElseThrow();
        assertTrue(challenge.matches("i agree"));
        assertTrue(challenge.matches("  I AGREE  "));
        assertFalse(challenge.matches("agree"));
        assertFalse(challenge.matches("   "));

        ChatAcceptConfig cs = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.FIXED, true, false, "I Agree", 6, "ABCD", List.of("x"));
        ChatChallenge strict = ChatChallenge.forConfig(cs, Optional.empty()).orElseThrow();
        assertTrue(strict.matches("I Agree"));
        assertFalse(strict.matches("i agree"));
    }

    @Test
    void any模式接受任何非空白文字() {
        ChatAcceptConfig any = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.ANY, true, true, "x", 6, "ABCD", List.of("x"));
        ChatChallenge challenge = ChatChallenge.forConfig(any, Optional.empty()).orElseThrow();
        assertTrue(challenge.expectedText().isEmpty());
        assertTrue(challenge.matches("ok"));
        assertTrue(challenge.matches("隨便打字"));
        assertFalse(challenge.matches(""));
        assertFalse(challenge.matches("   \t  "));
        assertFalse(challenge.matches("\u3000\u3000"));
        assertFalse(challenge.matches(null));
    }

    @Test
    void random模式產生指定長度並在相同設定下沿用舊驗證碼() {
        ChatAcceptConfig cfg = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.RANDOM, true, true, "x", 6, "ABCDEF23", List.of("x"));
        ChatChallenge first = ChatChallenge.forConfig(cfg, Optional.empty(), new Random(42)).orElseThrow();
        String code = first.expectedText().orElseThrow();
        assertEquals(6, code.length());
        assertTrue(first.matches(code.toLowerCase()));

        // 重發同一份提示時保留同一組隨機碼
        ChatChallenge reused = ChatChallenge.forConfig(cfg, Optional.of(first), new Random(99)).orElseThrow();
        assertEquals(code, reused.expectedText().orElseThrow());

        // 長度或字元集改變時重新產生
        ChatAcceptConfig changed = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.RANDOM, true, true, "x", 8, "ABCDEF23", List.of("x"));
        ChatChallenge next = ChatChallenge.forConfig(changed, Optional.of(first), new Random(99)).orElseThrow();
        assertEquals(8, next.expectedText().orElseThrow().length());
    }

    @Test
    void list模式從清單抽一組並於清單未變時沿用() {
        List<String> phrases = List.of("同意條款", "我已閱讀並同意", "ACCEPT");
        ChatAcceptConfig cfg = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.LIST, true, true, "x", 6, "ABCD", phrases);
        ChatChallenge first = ChatChallenge.forConfig(cfg, Optional.empty(), new Random(7)).orElseThrow();
        String chosen = first.expectedText().orElseThrow();
        assertTrue(phrases.contains(chosen));
        assertTrue(first.matches(chosen));

        ChatChallenge reused = ChatChallenge.forConfig(cfg, Optional.of(first), new Random(123)).orElseThrow();
        assertEquals(chosen, reused.expectedText().orElseThrow());

        // 若原本抽到的句子已不在清單中則重抽
        ChatAcceptConfig narrowed = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.LIST, true, true, "x", 6, "ABCD", List.of("全新條款語句"));
        ChatChallenge updated = ChatChallenge.forConfig(narrowed, Optional.of(first), new Random(1)).orElseThrow();
        assertEquals("全新條款語句", updated.expectedText().orElseThrow());
    }

    @Test
    void applies依limbo模式與onlyInLimbo決定是否生效() {
        ChatAcceptConfig limboOnly = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.FIXED, true, true, "同意", 6, "ABCD", List.of("同意"));
        assertTrue(ChatChallenge.applies(limboOnly, true, true, true));
        assertFalse(ChatChallenge.applies(limboOnly, false, true, true));
        // 無 limbo 模式時自動允許在一般分流使用
        assertTrue(ChatChallenge.applies(limboOnly, false, false, true));
        // 沒有需要同意的條款（只有一般通知）時不啟用
        assertFalse(ChatChallenge.applies(limboOnly, false, false, false));

        ChatAcceptConfig everywhere = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.FIXED, false, true, "同意", 6, "ABCD", List.of("同意"));
        assertTrue(ChatChallenge.applies(everywhere, false, true, true));
        assertFalse(ChatChallenge.applies(ChatAcceptConfig.DEFAULT, true, true, true));
    }

    @Test
    void random支援UnicodeCodePoint且isValidFor偵測設定變更() {
        ChatAcceptConfig emojiCfg = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.RANDOM, true, true, "x", 4, "😀😎🚀🔥", List.of("x"));
        ChatChallenge challenge = ChatChallenge.forConfig(emojiCfg, Optional.empty(), new Random(1)).orElseThrow();
        String code = challenge.expectedText().orElseThrow();
        assertEquals(4, code.codePointCount(0, code.length()));
        assertTrue(challenge.isValidFor(emojiCfg));

        ChatAcceptConfig different = new ChatAcceptConfig(
                ChatAcceptConfig.Mode.FIXED, true, true, "我同意", 4, "😀😎🚀🔥", List.of("x"));
        assertFalse(challenge.isValidFor(different));
    }
}
