package com.peraon.platform.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

class QualityTimingTest {

    @Test
    void formatsYcAndKhNumbersWithProductType() {
        assertEquals("BT-YC-2611-01", QualityService.formatTicketNumber("BT", "YC", "2611", 1));
        assertEquals("ZJ-KH-2611-12", QualityService.formatTicketNumber("ZJ", "KH", "2611", 12));
        assertEquals("LGJ-YC-2611-105", QualityService.formatTicketNumber("LGJ", "YC", "2611", 105));
        assertEquals("BT-YC-2611-03", QualityService.formatTicketNumber(null, "YC", "2611", 3));
        assertEquals("BT-KH-2611-04", QualityService.formatTicketNumber("UNKNOWN", "KH", "2611", 4));
    }

    @Test
    void calculatesHourAndMinuteStageDeadlines() {
        Instant start = ZonedDateTime.of(2026, 11, 26, 9, 30, 0, 0, QualityTimingService.ZONE).toInstant();
        assertEquals(start.plusSeconds(2 * 3600), QualityTimingService.calculateDueAt("ACCEPTANCE", "COMPLAINT", start));
        assertEquals(start.plusSeconds(30 * 60), QualityTimingService.calculateDueAt("ACCEPTANCE", "INTERNAL", start));
        assertEquals(start.plusSeconds(4 * 3600), QualityTimingService.calculateDueAt("CONFIRMATION", "COMPLAINT", start));
        assertEquals(start.plusSeconds(2 * 3600), QualityTimingService.calculateDueAt("CONFIRMATION", "INTERNAL", start));
        assertEquals(start.plusSeconds(4 * 3600), QualityTimingService.calculateDueAt("RESPONSIBILITY", "COMPLAINT", start));
        assertEquals(start.plusSeconds(2 * 3600), QualityTimingService.calculateDueAt("RESPONSIBILITY", "INTERNAL", start));
    }

    @Test
    void skipsSundayOnlyAndPreservesTimeOfDayForSixWorkdays() {
        // 2026-11-26 is Thursday. +6 workdays skipping Sunday (Nov 29) -> Thu Dec 3 (Fri 27, Sat 28, [Sun 29 skipped], Mon 30, Tue 1, Wed 2, Thu 3)
        ZonedDateTime start = ZonedDateTime.of(2026, 11, 26, 14, 15, 0, 0, QualityTimingService.ZONE);
        ZonedDateTime expected = ZonedDateTime.of(2026, 12, 3, 14, 15, 0, 0, QualityTimingService.ZONE);
        assertEquals(expected.toInstant(), QualityTimingService.calculateDueAt("IMPROVEMENT", "COMPLAINT", start.toInstant()));
    }

    @Test
    void skipsSundaysForTwelveWorkdaysArchiveReview() {
        // 2026-11-26 is Thursday. +12 workdays skipping Sundays (Nov 29, Dec 6) -> Thu Dec 10
        ZonedDateTime start = ZonedDateTime.of(2026, 11, 26, 10, 0, 0, 0, QualityTimingService.ZONE);
        ZonedDateTime expected = ZonedDateTime.of(2026, 12, 10, 10, 0, 0, 0, QualityTimingService.ZONE);
        assertEquals(expected.toInstant(), QualityTimingService.calculateDueAt("ARCHIVE_REVIEW", "INTERNAL", start.toInstant()));
    }
}
