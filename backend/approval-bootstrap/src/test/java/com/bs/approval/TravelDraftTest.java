package com.bs.approval;

import com.bs.approval.domain.travel.TravelDraft;
import com.bs.approval.domain.travel.TravelFailure;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TravelDraftTest {
    private TravelDraft draft(LocalDateTime start, LocalDateTime end, Long budget) {
        return new TravelDraft("  客户拜访  ", null, null, start, end, null, null, null, budget, "  ");
    }

    @Test
    void incompleteDraftRetainsUnknownAmountAndDuration() {
        var draft = draft(null, null, null);
        assertEquals("客户拜访", draft.title());
        assertNull(draft.notes());
        assertNull(draft.budgetCents());
        assertNull(draft.durationDays());
    }

    @Test
    void durationUsesInclusiveBeijingCalendarDays() {
        var start = LocalDateTime.of(2026, 12, 1, 23, 59);
        assertEquals(1L, draft(start, start, 0L).durationDays());
        assertEquals(2L, draft(start, start.plusMinutes(2), 12345L).durationDays());
        assertThrows(TravelFailure.class, () -> draft(start, start.minusSeconds(1), 0L));
    }

    @Test
    void rejectsInvalidAmountPrecisionAndTimeRange() {
        assertThrows(TravelFailure.class, () -> draft(null, null, -1L));
        assertThrows(TravelFailure.class, () -> draft(null, null, 100_000_000_000_001L));
        assertThrows(TravelFailure.class, () -> draft(LocalDateTime.of(1999, 1, 1, 0, 0), null, null));
        assertThrows(TravelFailure.class, () -> draft(LocalDateTime.of(2026, 1, 1, 0, 0).plusNanos(1), null, null));
    }
}
