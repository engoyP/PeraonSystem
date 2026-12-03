package com.peraon.platform.production;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.peraon.platform.core.HttpError;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ProductionRulesTest {

    @Test
    void validatesPlanStatusTransitionsPerDesign() {
        assertDoesNotThrow(() -> ProductionService.validateTransition("DRAFT", "RELEASED"));
        assertDoesNotThrow(() -> ProductionService.validateTransition("DRAFT", "CANCELLED"));
        assertDoesNotThrow(() -> ProductionService.validateTransition("RELEASED", "SCHEDULED"));
        assertDoesNotThrow(() -> ProductionService.validateTransition("SCHEDULED", "IN_PROGRESS"));
        assertDoesNotThrow(() -> ProductionService.validateTransition("IN_PROGRESS", "PAUSED"));
        assertDoesNotThrow(() -> ProductionService.validateTransition("PAUSED", "IN_PROGRESS"));
        assertDoesNotThrow(() -> ProductionService.validateTransition("IN_PROGRESS", "COMPLETED"));
        assertDoesNotThrow(() -> ProductionService.validateTransition("COMPLETED", "CLOSED"));

        HttpError invalid = assertThrows(HttpError.class,
            () -> ProductionService.validateTransition("DRAFT", "COMPLETED"));
        assertEquals(HttpStatus.BAD_REQUEST, invalid.status());

        assertThrows(HttpError.class, () -> ProductionService.validateTransition("CLOSED", "IN_PROGRESS"));
    }

    @Test
    void flagsOverloadWhenPastDueOrExceedingDailyCapacity() {
        LocalDate due = LocalDate.of(2026, 11, 28);
        OffsetDateTime onTime = LocalDate.of(2026, 11, 28).atTime(16, 0).atOffset(ProductionService.SHANGHAI);
        OffsetDateTime late = LocalDate.of(2026, 11, 29).atTime(9, 0).atOffset(ProductionService.SHANGHAI);

        assertFalse(ProductionService.isOverload(onTime, due, 240, BigDecimal.valueOf(8)));
        assertTrue(ProductionService.isOverload(late, due, 240, BigDecimal.valueOf(8)));
        assertTrue(ProductionService.isOverload(onTime, due, 600, BigDecimal.valueOf(8)));
    }

    @Test
    void detectsScrapAlertThreshold() {
        assertFalse(ProductionService.isScrapAlert(100, 0, 0));
        assertFalse(ProductionService.isScrapAlert(100, 2, 0));
        assertTrue(ProductionService.isScrapAlert(100, 5, 0));
        assertTrue(ProductionService.isScrapAlert(10, 1, 0)); // 9.1% >= 5%
    }
}
