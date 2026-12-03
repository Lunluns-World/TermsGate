package tw527e.termsgate.config;

import java.util.List;

/** 在聊天欄直接輸入文字同意所有條款的設定。 */
public record ChatAcceptConfig(
        Mode mode,
        boolean onlyInLimbo,
        boolean ignoreCase,
        String fixedText,
        int randomLength,
        String randomCharset,
        List<String> phrases) {

    public enum Mode {
        /** 停用聊天同意。 */
        DISABLED,
        /** 輸入指定的固定文字。 */
        FIXED,
        /** 輸入任意非空白文字。 */
        ANY,
        /** 為每位玩家隨機產生一組驗證字元。 */
        RANDOM,
        /** 從設定清單中隨機抽出一組文字。 */
        LIST
    }

    public static final String DEFAULT_FIXED_TEXT = "我同意";
    public static final int DEFAULT_RANDOM_LENGTH = 6;
    public static final String DEFAULT_RANDOM_CHARSET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    public static final List<String> DEFAULT_PHRASES = List.of("我已閱讀並同意條款", "同意服務條款", "我接受伺服器規範");

    public static final ChatAcceptConfig DEFAULT = new ChatAcceptConfig(
            Mode.DISABLED, true, true, DEFAULT_FIXED_TEXT, DEFAULT_RANDOM_LENGTH,
            DEFAULT_RANDOM_CHARSET, DEFAULT_PHRASES);

    public ChatAcceptConfig {
        phrases = List.copyOf(phrases);
    }

    public boolean enabled() {
        return mode != Mode.DISABLED;
    }
}
