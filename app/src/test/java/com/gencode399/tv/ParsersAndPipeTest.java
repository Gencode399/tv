package com.gencode399.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.gencode399.tv.data.Channel;
import com.gencode399.tv.data.M3uParser;
import com.gencode399.tv.data.XmltvParser;
import com.gencode399.tv.player.TunerPipeInputStream;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.TimeZone;

/** M3U, XMLTV zaman ve tuner pipe davranis testleri (saf JVM). */
public class ParsersAndPipeTest {

    @Test
    public void m3uParsesNameLogoAndUrl() throws Exception {
        String m3u = "#EXTM3U\n"
                + "#EXTINF:-1 tvg-id=\"trt1\" tvg-logo=\"http://x/logo.png\" group-title=\"Haber\",TRT 1 HD\n"
                + "http://ornek.tv/trt1.m3u8\n"
                + "#EXTINF:-1,ATV\n"
                + "http://ornek.tv/atv.ts\n";
        List<Channel> channels = M3uParser.parse(
                new ByteArrayInputStream(m3u.getBytes(StandardCharsets.UTF_8)), 5);
        assertEquals(2, channels.size());
        assertEquals("TRT 1 HD", channels.get(0).name);
        assertEquals("http://x/logo.png", channels.get(0).logoUri);
        assertEquals("5", channels.get(0).displayNumber);
        assertEquals("6", channels.get(1).displayNumber);
        assertEquals("http://ornek.tv/atv.ts", channels.get(1).url);
    }

    @Test
    public void xmltvTimeWithTimezoneOffset() {
        Calendar cal = new GregorianCalendar(TimeZone.getTimeZone("GMT"));
        cal.clear();
        cal.set(2026, Calendar.JANUARY, 1, 9, 0, 0); // 12:00 +0300 == 09:00 UTC
        long expected = cal.getTimeInMillis();
        assertEquals(expected, XmltvParser.parseXmltvTime("20260101120000 +0300"));
        assertEquals(expected, XmltvParser.parseXmltvTime("20260101090000 +0000"));
    }

    @Test
    public void pipeBuffersAndOverflowsOldestFirst() throws Exception {
        TunerPipeInputStream pipe = new TunerPipeInputStream(16);
        pipe.write(new byte[]{1, 2, 3, 4}, 0, 4);
        assertEquals(4, pipe.available());
        assertEquals(1, pipe.read());
        assertEquals(2, pipe.read());
        // Kapasiteyi as: en eski veri ezilir, okuyucu kaldigi yerden devam eder
        byte[] big = new byte[32];
        for (int i = 0; i < big.length; i++) big[i] = (byte) i;
        pipe.write(big, 0, big.length);
        assertEquals(16, pipe.available());
        assertTrue(pipe.read() >= 0);
        pipe.close();
    }

    @Test
    public void pipeEofAfterClose() throws Exception {
        TunerPipeInputStream pipe = new TunerPipeInputStream(64);
        pipe.write(new byte[]{9}, 0, 1);
        pipe.close();
        assertEquals(9, pipe.read());
        assertEquals(-1, pipe.read());
    }
}
