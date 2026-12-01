package com.bs.approval.domain.business;

import com.bs.approval.domain.travel.TravelFailure;
import java.time.LocalDate;
import java.util.List;

public final class BusinessRules {
    public static final long MAX_CENTS = 100_000_000_000_000L;
    private BusinessRules() {}
    public static String text(String value, int max) {
        if (value == null) return null;
        String clean = value.strip();
        if (clean.length() > max) throw invalid("字段长度超过限制");
        return clean.isEmpty() ? null : clean;
    }
    public static void required(Object value, String field) {
        if (value == null) throw invalid(field + "必填");
    }
    public static void money(Long value, boolean positive) {
        if (value != null && (value < (positive ? 1 : 0) || value > MAX_CENTS)) throw invalid("金额超出有效范围");
    }
    public static long add(long left, long right) {
        try { long result = Math.addExact(left, right); money(result, false); return result; }
        catch (ArithmeticException failure) { throw invalid("金额合计溢出"); }
    }
    public static void date(LocalDate date) {
        if (date != null && (date.getYear() < 2000 || date.getYear() > 2100)) throw invalid("日期超出有效范围");
    }
    public static <T> List<T> items(List<T> items, int limit) {
        if (items == null) return List.of();
        if (items.size() > limit || items.stream().anyMatch(java.util.Objects::isNull)) throw invalid("明细数量或内容无效");
        return List.copyOf(items);
    }
    public static String id(String value) {
        if (value != null && !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid("资源 ID 无效");
        return value;
    }
    public static TravelFailure invalid(String message) { return new TravelFailure(TravelFailure.Kind.INVALID, message); }
}
