package tw527e.termsgate.terms;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

/** 日期判斷工具，預設使用 Asia/Taipei，可依設定檔切換時區。 */
public final class TermsDates {

    public static final ZoneId ZONE = ZoneId.of("Asia/Taipei");

    private TermsDates() {
    }

    public static LocalDate today(Clock clock) {
        return today(clock, ZONE);
    }

    public static LocalDate today(Clock clock, ZoneId zone) {
        return LocalDate.now(clock.withZone(zone == null ? ZONE : zone));
    }
}
