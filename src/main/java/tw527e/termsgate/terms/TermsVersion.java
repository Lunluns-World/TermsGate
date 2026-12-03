package tw527e.termsgate.terms;

import java.time.LocalDate;
import java.util.Optional;

/**
 * 條款的一個版本。版本號固定為 {@code YYYY.MM.DD}（補零），可直接以字串比較大小。
 * 可選填 {@code file} 覆寫該版本的全文路徑，避免同一 Release 中預告未來版本時全文與舊版不一致。
 */
public record TermsVersion(
        String version,
        LocalDate publishedAt,
        LocalDate effectiveAt,
        boolean requireAccept,
        String summary,
        Optional<String> file) {

    public TermsVersion(String version, LocalDate publishedAt, LocalDate effectiveAt,
                        boolean requireAccept, String summary) {
        this(version, publishedAt, effectiveAt, requireAccept, summary, Optional.empty());
    }

    public TermsVersion {
        file = file == null ? Optional.empty() : file;
    }

    /** 版本號比較；回傳值意義同 {@link Comparable#compareTo}。 */
    public static int compare(String a, String b) {
        return a.compareTo(b);
    }

    public boolean isNewerThan(String other) {
        return compare(version, other) > 0;
    }

    public boolean isPublishedOn(LocalDate today) {
        return !publishedAt.isAfter(today);
    }

    public boolean isEffectiveOn(LocalDate today) {
        return !effectiveAt.isAfter(today);
    }
}
