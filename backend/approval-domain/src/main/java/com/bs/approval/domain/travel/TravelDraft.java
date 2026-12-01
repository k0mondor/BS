package com.bs.approval.domain.travel;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/** 草稿允许未填字段；已填写的字段仍须合法。行程时间统一按北京时间解释。 */
public record TravelDraft(String title, String departure, String destination,
        LocalDateTime startAt, LocalDateTime endAt, String purpose,
        String companions, String transport, Long budgetCents, String notes) {

    public TravelDraft {
        title = text(title, 200);
        departure = text(departure, 200);
        destination = text(destination, 200);
        purpose = text(purpose, 2000);
        companions = text(companions, 1000);
        transport = text(transport, 100);
        notes = text(notes, 2000);
        checkTime(startAt);
        checkTime(endAt);
        if (startAt != null && endAt != null && endAt.isBefore(startAt)) {
            throw invalid("结束时间不能早于开始时间");
        }
        // 上限使金额保持在前端安全整数范围内；全程使用整数分，不经过浮点数。
        if (budgetCents != null && (budgetCents < 0 || budgetCents > 100_000_000_000_000L)) {
            throw invalid("预算必须为有效的非负整数分");
        }
    }

    public Long durationDays() {
        return startAt == null || endAt == null ? null
                : ChronoUnit.DAYS.between(startAt.toLocalDate(), endAt.toLocalDate()) + 1;
    }

    private static String text(String value, int max) {
        if (value == null) return null;
        String stripped = value.strip();
        if (stripped.length() > max) throw invalid("字段长度超过限制");
        return stripped.isEmpty() ? null : stripped;
    }

    private static void checkTime(LocalDateTime time) {
        if (time != null && (time.getYear() < 2000 || time.getYear() > 2100 || time.getNano() != 0)) {
            throw invalid("行程时间须在 2000 至 2100 年内，精确到秒");
        }
    }

    private static TravelFailure invalid(String message) {
        return new TravelFailure(TravelFailure.Kind.INVALID, message);
    }
}
