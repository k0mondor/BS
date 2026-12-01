package com.bs.approval.domain.travel;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** 扩展名、声明类型和文件特征交叉检查；不是病毒扫描或完整文档解析器。 */
public final class UploadRules {
    private static final byte[] PNG = {(byte)137, 80, 78, 71, 13, 10, 26, 10};
    private UploadRules() {}

    public static void validate(String name, String declaredType, byte[] bytes, long maxBytes) {
        if (name == null || name.isBlank() || name.length() > 200 || name.contains("/") || name.contains("\\")
                || name.codePoints().anyMatch(Character::isISOControl) || bytes == null
                || bytes.length == 0 || bytes.length > maxBytes) throw invalid();
        String lower = name.toLowerCase(Locale.ROOT);
        boolean png = lower.endsWith(".png") && "image/png".equalsIgnoreCase(declaredType)
                && bytes.length >= 20 && Arrays.equals(PNG, Arrays.copyOf(bytes, 8))
                && new String(bytes, bytes.length - 8, 4, StandardCharsets.US_ASCII).equals("IEND");
        boolean jpeg = (lower.endsWith(".jpg") || lower.endsWith(".jpeg"))
                && "image/jpeg".equalsIgnoreCase(declaredType) && bytes.length >= 5
                && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255
                && (bytes[bytes.length - 2] & 255) == 255 && (bytes[bytes.length - 1] & 255) == 217;
        boolean pdf = lower.endsWith(".pdf") && "application/pdf".equalsIgnoreCase(declaredType)
                && bytes.length >= 12 && new String(bytes, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")
                && new String(bytes, Math.max(0, bytes.length - 1024), Math.min(1024, bytes.length),
                        StandardCharsets.US_ASCII).contains("%%EOF");
        if (!png && !jpeg && !pdf) throw invalid();
    }

    private static TravelFailure invalid() {
        return new TravelFailure(TravelFailure.Kind.INVALID, "附件须为限额内的 JPEG、PNG 或 PDF，名称、类型与内容须一致");
    }
}
