package tw527e.termsgate.gate;

import java.security.SecureRandom;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;
import tw527e.termsgate.config.ChatAcceptConfig;

/**
 * 單次條款提示對應的聊天輸入驗證挑戰。不依賴 Velocity。
 *
 * @param mode 聊天同意模式
 * @param expectedText 需要輸入的文字；{@link ChatAcceptConfig.Mode#ANY} 時為空
 * @param ignoreCase 比對時是否忽略英文大小寫
 */
public record ChatChallenge(ChatAcceptConfig.Mode mode, Optional<String> expectedText, boolean ignoreCase) {

    private static final SecureRandom RANDOM = new SecureRandom();

    /** 判斷此情境下是否應啟用聊天輸入同意。 */
    public static boolean applies(ChatAcceptConfig config, boolean inLimbo, boolean hasLimbo, boolean hasConsent) {
        if (config == null || !config.enabled() || !hasConsent) {
            return false;
        }
        return inLimbo || !config.onlyInLimbo() || !hasLimbo;
    }

    /** 檢查此挑戰是否仍符合目前的聊天同意設定（設定檔重載後舊挑戰會失效）。 */
    public boolean isValidFor(ChatAcceptConfig config) {
        if (config == null || !config.enabled() || config.mode() != mode) {
            return false;
        }
        return switch (mode) {
            case DISABLED -> false;
            case ANY -> true;
            case FIXED -> ignoreCase == config.ignoreCase()
                    && expectedText.isPresent()
                    && expectedText.get().equals(config.fixedText());
            case RANDOM -> ignoreCase == config.ignoreCase() && isReusableRandom(this, config);
            case LIST -> ignoreCase == config.ignoreCase()
                    && expectedText.filter(config.phrases()::contains).isPresent();
        };
    }

    /**
     * 依設定產生挑戰；若已有相同模式且仍符合目前設定的舊挑戰（例如每分鐘重發同一份提示），
     * 會沿用原本的驗證文字，避免玩家打到一半文字突然更換。
     */
    public static Optional<ChatChallenge> forConfig(ChatAcceptConfig config, Optional<ChatChallenge> previous) {
        return forConfig(config, previous, RANDOM);
    }

    static Optional<ChatChallenge> forConfig(ChatAcceptConfig config, Optional<ChatChallenge> previous,
                                             RandomGenerator random) {
        if (config == null || !config.enabled()) {
            return Optional.empty();
        }
        return switch (config.mode()) {
            case DISABLED -> Optional.empty();
            case ANY -> Optional.of(new ChatChallenge(ChatAcceptConfig.Mode.ANY, Optional.empty(), false));
            case FIXED -> Optional.of(new ChatChallenge(
                    ChatAcceptConfig.Mode.FIXED, Optional.of(config.fixedText()), config.ignoreCase()));
            case RANDOM -> {
                if (previous.isPresent() && isReusableRandom(previous.get(), config)) {
                    yield Optional.of(new ChatChallenge(
                            ChatAcceptConfig.Mode.RANDOM, previous.get().expectedText(), config.ignoreCase()));
                }
                yield Optional.of(new ChatChallenge(
                        ChatAcceptConfig.Mode.RANDOM,
                        Optional.of(generateRandom(config.randomLength(), config.randomCharset(), random)),
                        config.ignoreCase()));
            }
            case LIST -> {
                List<String> phrases = config.phrases();
                if (phrases.isEmpty()) {
                    yield Optional.empty();
                }
                if (previous.isPresent()
                        && previous.get().mode() == ChatAcceptConfig.Mode.LIST
                        && previous.get().expectedText().filter(phrases::contains).isPresent()) {
                    yield Optional.of(new ChatChallenge(
                            ChatAcceptConfig.Mode.LIST, previous.get().expectedText(), config.ignoreCase()));
                }
                String chosen = phrases.get(random.nextInt(phrases.size()));
                yield Optional.of(new ChatChallenge(
                        ChatAcceptConfig.Mode.LIST, Optional.of(chosen), config.ignoreCase()));
            }
        };
    }

    /** 檢查玩家輸入的聊天內容是否符合此次挑戰（使用 Unicode strip 避免全形空白誤判）。 */
    public boolean matches(String message) {
        if (message == null) {
            return false;
        }
        String stripped = message.strip();
        if (stripped.isEmpty()) {
            return false;
        }
        if (mode == ChatAcceptConfig.Mode.ANY) {
            return true;
        }
        if (expectedText.isEmpty()) {
            return false;
        }
        String expected = expectedText.get();
        return ignoreCase ? stripped.equalsIgnoreCase(expected) : stripped.equals(expected);
    }

    private static boolean isReusableRandom(ChatChallenge previous, ChatAcceptConfig config) {
        if (previous.mode() != ChatAcceptConfig.Mode.RANDOM || previous.expectedText().isEmpty()) {
            return false;
        }
        String text = previous.expectedText().get();
        int[] textPoints = text.codePoints().toArray();
        if (textPoints.length != config.randomLength()) {
            return false;
        }
        int[] charsetPoints = config.randomCharset().codePoints().toArray();
        for (int cp : textPoints) {
            boolean found = false;
            for (int allowed : charsetPoints) {
                if (cp == allowed) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private static String generateRandom(int length, String charset, RandomGenerator random) {
        int[] codePoints = charset.codePoints().toArray();
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.appendCodePoint(codePoints[random.nextInt(codePoints.length)]);
        }
        return sb.toString();
    }
}
