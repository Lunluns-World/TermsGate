package tw527e.termsgate.terms;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.Optional;

/**
 * 版本判斷邏輯，不依賴 Velocity。
 *
 * <ul>
 *   <li>最低必要版本：{@code require_accept == true} 且 {@code effective_at <= 今天} 的版本中最大者</li>
 *   <li>最新已公告版本：{@code published_at <= 今天} 的版本中最大者</li>
 *   <li>玩家版本：資料庫中該玩家、該條款最大的版本（由呼叫端提供，沒有紀錄時為空）</li>
 * </ul>
 */
public final class VersionEvaluator {

    private static final Comparator<TermsVersion> BY_VERSION =
            (a, b) -> TermsVersion.compare(a.version(), b.version());

    private VersionEvaluator() {
    }

    public static Optional<TermsVersion> minimumRequired(TermsDocument document, LocalDate today) {
        return document.versions().stream()
                .filter(v -> v.requireAccept() && v.isEffectiveOn(today))
                .max(BY_VERSION);
    }

    public static Optional<TermsVersion> latestPublished(TermsDocument document, LocalDate today) {
        return document.versions().stream()
                .filter(v -> v.isPublishedOn(today))
                .max(BY_VERSION);
    }

    public static TermsStatus status(TermsDocument document, Optional<String> playerVersion, LocalDate today) {
        Optional<TermsVersion> minimum = minimumRequired(document, today);
        Optional<TermsVersion> latest = latestPublished(document, today);
        if (minimum.isEmpty() && latest.isEmpty()) {
            // 還沒有任何版本公告或生效，沒有東西可以同意
            return TermsStatus.UP_TO_DATE;
        }
        if (playerVersion.isEmpty()) {
            return TermsStatus.REQUIRED;
        }
        String player = playerVersion.get();
        if (minimum.isPresent() && minimum.get().isNewerThan(player)) {
            return TermsStatus.REQUIRED;
        }
        if (latest.isPresent() && latest.get().isNewerThan(player)) {
            return TermsStatus.NOTICE;
        }
        return TermsStatus.UP_TO_DATE;
    }

    /**
     * 提示中該條款要放「同意」還是「知道了」。玩家沒有紀錄，或玩家版本與最新已公告版本之間
     * 有任何需要同意的已公告版本（包含尚未生效的）時，必須「同意」；否則只要「知道了」。
     */
    public static boolean requiresConsent(TermsDocument document, Optional<String> playerVersion, LocalDate today) {
        if (playerVersion.isEmpty()) {
            return true;
        }
        String player = playerVersion.get();
        return document.versions().stream()
                .anyMatch(v -> v.requireAccept() && v.isPublishedOn(today) && v.isNewerThan(player));
    }
}
