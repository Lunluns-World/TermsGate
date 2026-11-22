package tw527e.termsgate.terms;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

/** 所有日期判斷一律使用 Asia/Taipei。 */
public final class TermsDates {

    public static final ZoneId ZONE = ZoneId.of("Asia/Taipei");

    private TermsDates() {
    }

    public static LocalDate today(Clock clock) {
        return LocalDate.now(clock.withZone(ZONE));
    }
}
