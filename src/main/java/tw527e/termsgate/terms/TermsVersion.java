package tw527e.termsgate.terms;

import java.time.LocalDate;

/**
 * 條款的一個版本。版本號固定為 {@code YYYY.MM.DD}（補零），可直接以字串比較大小。
 */
public record TermsVersion(
        String version,
        LocalDate publishedAt,
        LocalDate effectiveAt,
        boolean requireAccept,
        String summary) {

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
