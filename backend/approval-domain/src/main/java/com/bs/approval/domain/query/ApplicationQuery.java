package com.bs.approval.domain.query;

import com.bs.approval.domain.travel.TravelFailure;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Set;

/** 日期由北京时间转换为 UTC 左闭右开边界；不在索引列上施加日期函数。 */
public final class ApplicationQuery {
    private ApplicationQuery() {}
    public enum Scope { PERSONAL, DEPARTMENT }
    public enum DateBy { SUBMITTED, CREATED }
    public record Filter(String type, String status, LocalDate from, LocalDate to, String keyword, DateBy dateBy) {
        public Filter {
            if (type != null && !Set.of("TRAVEL","PURCHASE","REIMBURSEMENT").contains(type)) throw invalid("业务类型无效");
            if (status != null && !Set.of("DRAFT","IN_REVIEW","APPROVED","REJECTED","WITHDRAWN").contains(status)) throw invalid("状态无效");
            if ((from == null) != (to == null)) throw invalid("开始和结束日期需同时填写");
            if (from != null && (from.getYear() < 2000 || to.getYear() > 2100 || to.isBefore(from)
                    || ChronoUnit.DAYS.between(from,to) >= 366)) throw invalid("日期范围需在 2000–2100 年内且不超过 366 天");
            keyword = keyword == null || keyword.isBlank() ? null : keyword.strip();
            if (keyword != null && keyword.length() > 100) throw invalid("关键词最多 100 字符");
            dateBy = dateBy == null ? DateBy.SUBMITTED : dateBy;
        }
        public LocalDateTime startUtc() { return utc(from); }
        public LocalDateTime endUtc() { return utc(to == null ? null : to.plusDays(1)); }
        private static LocalDateTime utc(LocalDate date) {
            return date == null ? null : LocalDateTime.ofInstant(date.atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant(),ZoneOffset.UTC);
        }
    }
    public static TravelFailure invalid(String message) { return new TravelFailure(TravelFailure.Kind.INVALID,message); }
}
