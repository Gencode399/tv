package com.gencode399.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.gencode399.tv.tuner.TsSectionParser;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** PAT -> PMT -> SDT akisinin tarama sirasini dogrular (saf JVM). */
public class TsSectionParserTest {

    private static byte[] tsPacket(int pid, byte[] section) {
        byte[] pkt = new byte[188];
        pkt[0] = 0x47;
        pkt[1] = (byte) (0x40 | ((pid >> 8) & 0x1F)); // PUSI + pid hi
        pkt[2] = (byte) (pid & 0xFF);
        pkt[3] = 0x10; // payload only, continuity 0
        pkt[4] = 0x00; // pointer_field
        System.arraycopy(section, 0, pkt, 5, section.length);
        for (int i = 5 + section.length; i < pkt.length; i++) pkt[i] = (byte) 0xFF;
        return pkt;
    }

    private static byte[] patSection() {
        // ts_id=1, program 1 -> PMT pid 0x100
        return new byte[]{
                0x00, (byte) 0xB0, 13, 0, 1, (byte) 0xC1, 0, 0,
                0, 1, (byte) 0xE1, 0x00,
                0, 0, 0, 0};
    }

    private static byte[] pmtSection() {
        // program 1, pcr 0x101, video 0x1B/0x101, audio 0x03/0x102
        return new byte[]{
                0x02, (byte) 0xB0, 23, 0, 1, (byte) 0xC1, 0, 0,
                (byte) 0xE1, 0x01, (byte) 0xF0, 0x00,
                0x1B, (byte) 0xE1, 0x01, (byte) 0xF0, 0x00,
                0x03, (byte) 0xE1, 0x02, (byte) 0xF0, 0x00,
                0, 0, 0, 0};
    }

    private static byte[] sdtSection(String name) {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        // descriptor 0x48: type(1)=0x01, provider_len(1)=0, name_len(1), name
        int descLen = 1 + 1 + 1 + nameBytes.length;
        int sectionLen = 7 + 5 + (2 + descLen) + 4; // ts..onid(7) + svc hdr(5) + desc + crc
        byte[] s = new byte[3 + sectionLen];
        s[0] = 0x42;
        s[1] = (byte) (0xB0 | ((sectionLen >> 8) & 0x0F));
        s[2] = (byte) (sectionLen & 0xFF);
        s[3] = 0; s[4] = 1;          // ts_id
        s[5] = (byte) 0xC1;          // version
        s[6] = 0; s[7] = 0;          // section / last
        s[8] = 0; s[9] = 1;          // on_id
        s[10] = 0; s[11] = 1;        // service_id
        s[12] = 0;                   // EIT flags
        s[13] = (byte) (0xF0 | ((descLen + 2) >> 8));
        s[14] = (byte) ((descLen + 2) & 0xFF);
        s[15] = 0x48;                // service descriptor
        s[16] = (byte) descLen;
        s[17] = 0x01;                // service type
        s[18] = 0;                   // provider name len
        s[19] = (byte) nameBytes.length;
        System.arraycopy(nameBytes, 0, s, 20, nameBytes.length);
        return s;
    }

    @Test
    public void parsesPatPmtSdtIntoService() {
        TsSectionParser parser = new TsSectionParser();
        parser.feed(tsPacket(0x0000, patSection()), 0, 188);
        parser.feed(tsPacket(0x0100, pmtSection()), 0, 188);
        parser.feed(tsPacket(0x0011, sdtSection("TEST TV")), 0, 188);

        List<TsSectionParser.DiscoveredService> services = parser.getServices();
        assertEquals(1, services.size());
        TsSectionParser.DiscoveredService svc = services.get(0);
        assertEquals(1, svc.serviceId);
        assertEquals(0x100, svc.pmtPid);
        assertEquals(0x101, svc.videoPid);
        assertEquals(0x102, svc.audioPid);
        assertEquals("TEST TV", svc.name);
        assertEquals(1, parser.getTransportStreamId());
        assertEquals(1, parser.getOriginalNetworkId());
        assertTrue(svc.hasVideoOrAudio());
    }
}
