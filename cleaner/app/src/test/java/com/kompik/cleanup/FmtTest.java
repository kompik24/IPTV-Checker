package com.kompik.cleanup;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class FmtTest {
    @Test
    public void sizeFormatting() {
        assertEquals("620 МБ", Fmt.size(620L << 20));
        assertEquals("0 МБ", Fmt.size(-5));
        assertEquals("1.5 ГБ", Fmt.size(1536L << 20));
        assertEquals("2.0 ГБ", Fmt.size(2L << 30));
        assertEquals("1023 МБ", Fmt.size((1L << 30) - 1));
    }

    @Test
    public void usedPercent() {
        assertEquals(0, Fmt.usedPercent(0, 0));
        assertEquals(75, Fmt.usedPercent(2000, 500));
        assertEquals(0, Fmt.usedPercent(1000, 1500));     // свободно больше «всего» — не уходим в минус
        assertEquals(100, Fmt.usedPercent(1000, -5));
    }

    @Test
    public void parsesMeminfo() {
        String info = "MemTotal:        2047612 kB\nMemFree:          100000 kB\n";
        assertEquals(2047612L * 1024, Fmt.parseMemTotalBytes(info));
        assertEquals(-1, Fmt.parseMemTotalBytes("MemFree: 1 kB\n"));
        assertEquals(-1, Fmt.parseMemTotalBytes("MemTotal: kB\n"));
        assertEquals(-1, Fmt.parseMemTotalBytes(null));
        assertEquals(1024L, Fmt.parseMemTotalBytes("Foo: 1\nMemTotal:   1 kB"));
    }
}
