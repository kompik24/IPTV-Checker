package com.kompik.cleanup;

import java.util.Locale;

/** Форматирование и разбор без зависимостей от Android — проверяется обычными юнит-тестами. */
final class Fmt {
    private Fmt() {}

    /** 1536 МБ -> «1.5 ГБ», 620 МБ -> «620 МБ». */
    static String size(long bytes) {
        if (bytes < 0) bytes = 0;
        if (bytes >= (1L << 30)) {
            return String.format(Locale.US, "%.1f ГБ", bytes / (double) (1L << 30));
        }
        return (bytes >> 20) + " МБ";
    }

    /** Доля занятого в процентах, 0..100. */
    static int usedPercent(long total, long available) {
        if (total <= 0) return 0;
        long used = total - available;
        if (used < 0) used = 0;
        if (used > total) used = total;
        return (int) (used * 100 / total);
    }

    /** Читает «MemTotal: 2047612 kB» из /proc/meminfo; возвращает байты или -1. */
    static long parseMemTotalBytes(String meminfo) {
        if (meminfo == null) return -1;
        for (String line : meminfo.split("\n")) {
            if (line.startsWith("MemTotal:")) {
                StringBuilder digits = new StringBuilder();
                for (int i = 9; i < line.length(); i++) {
                    char c = line.charAt(i);
                    if (c >= '0' && c <= '9') digits.append(c);
                    else if (digits.length() > 0) break;
                }
                if (digits.length() == 0) return -1;
                try {
                    return Long.parseLong(digits.toString()) * 1024L;
                } catch (NumberFormatException e) {
                    return -1;
                }
            }
        }
        return -1;
    }
}
