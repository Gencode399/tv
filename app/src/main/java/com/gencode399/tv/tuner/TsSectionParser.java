package com.gencode399.tv.tuner;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DVB TS bolum (section) ayristirici: PAT (tablo 0x00), PMT (0x02), SDT (0x42/0x46).
 *
 * <p>Uydu taramasi bu sinfin uzerine kuruludur: frontend kilitlendikten sonra
 * TS akisindan PAT->PMT pid'leri, PMT->video/audio PID'leri, SDT->kanal isimleri
 * cikarilir ve her servis bir {@link DiscoveredService} olur.
 *
 * <p>TS paketleri 188 bayt; bolumler paketlere bolunmus olabilir
 * (payload_unit_start_indicator + pointer_field). Sinif artan sekilde beslenir,
 * bolum tamamina erisince parse eder. PID basina bir assembly tamponu tutar.
 *
 * <p>Saf Java'dir (Android bagimliligi yok) - JVM unit testleri ile dogrulanabilir.
 */
public final class TsSectionParser {

    private static final int TS_PACKET_SIZE = 188;
    private static final int PID_PAT = 0x0000;
    private static final int PID_SDT = 0x0011;
    private static final int PID_NIT = 0x0010;

    /** Tarama sonucu bir servis (kanal adayi). */
    public static final class DiscoveredService {
        public int transportStreamId;
        public int originalNetworkId;
        public int serviceId;
        public int pmtPid = -1;
        public int pcrPid = -1;
        public int videoPid = -1;
        public int audioPid = -1;
        @NonNull public String name = "";
        public boolean hasVideoOrAudio() {
            return videoPid >= 0 || audioPid >= 0;
        }
    }

    private final Map<Integer, DiscoveredService> mServices = new HashMap<>();
    private int mTransportStreamId;
    private int mOriginalNetworkId;

    private final Map<Integer, ByteArrayOutputStream> mSectionBuffers = new HashMap<>();
    private byte[] mLeftover = new byte[0];

    /** Ham TS blogu besle (boyut siniri yok, paket bazli calisir). */
    public void feed(@NonNull byte[] data, int offset, int length) {
        if (length <= 0) return;
        byte[] joined = new byte[mLeftover.length + length];
        System.arraycopy(mLeftover, 0, joined, 0, mLeftover.length);
        System.arraycopy(data, offset, joined, mLeftover.length, length);

        int i = 0;
        while (i + TS_PACKET_SIZE <= joined.length) {
            if ((joined[i] & 0xFF) != 0x47) {
                i++; // senkron kaybi: sonraki bayta ilerle
                continue;
            }
            onPacket(joined, i);
            i += TS_PACKET_SIZE;
        }
        int rem = joined.length - i;
        mLeftover = new byte[rem];
        if (rem > 0) System.arraycopy(joined, i, mLeftover, 0, rem);
    }

    private void onPacket(@NonNull byte[] pkt, int base) {
        int pid = ((pkt[base + 1] & 0x1F) << 8) | (pkt[base + 2] & 0xFF);
        if (pid != PID_PAT && pid != PID_SDT && pid != PID_NIT
                && !isKnownPmtPid(pid)) {
            return;
        }
        int adaptationControl = (pkt[base + 3] >> 6) & 0x03;
        if (adaptationControl == 0) return; // adaptasyon-only paket, payload yok
        int payloadOffset = base + 4;
        if (adaptationControl == 3) {
            int adaptationLength = pkt[base + 4] & 0xFF;
            payloadOffset += 1 + adaptationLength;
        }
        int payloadLength = TS_PACKET_SIZE - (payloadOffset - base);
        if (payloadLength <= 0) return;

        boolean unitStart = (pkt[base + 1] & 0x40) != 0;
        ByteArrayOutputStream buf = mSectionBuffers.get(pid);
        if (buf == null) {
            buf = new ByteArrayOutputStream();
            mSectionBuffers.put(pid, buf);
        }

        int start = payloadOffset;
        if (unitStart) {
            int pointer = pkt[payloadOffset] & 0xFF;
            // pointer_field baytlari onceki bolumun devami
            int tailEnd = Math.min(payloadOffset + 1 + pointer, base + TS_PACKET_SIZE);
            if (pointer > 0 && tailEnd > payloadOffset + 1) {
                buf.write(pkt, payloadOffset + 1, tailEnd - (payloadOffset + 1));
                drainCompleteSections(pid, buf);
            } else {
                buf.reset();
            }
            start = payloadOffset + 1 + pointer;
        }
        if (start < base + TS_PACKET_SIZE) {
            buf.write(pkt, start, base + TS_PACKET_SIZE - start);
        }
        drainCompleteSections(pid, buf);
    }

    private boolean isKnownPmtPid(int pid) {
        for (DiscoveredService s : mServices.values()) {
            if (s.pmtPid == pid) return true;
        }
        return false;
    }

    private void drainCompleteSections(int pid, @NonNull ByteArrayOutputStream buf) {
        while (true) {
            byte[] bytes = buf.toByteArray();
            if (bytes.length < 3) return;
            int sectionLength = ((bytes[1] & 0x0F) << 8) | (bytes[2] & 0xFF);
            int total = 3 + sectionLength;
            if (bytes.length < total) return;
            byte[] section = new byte[total];
            System.arraycopy(bytes, 0, section, 0, total);
            buf.reset();
            buf.write(bytes, total, bytes.length - total);
            onSection(pid, section);
            if (buf.size() == 0) return;
        }
    }

    private void onSection(int pid, @NonNull byte[] s) {
        int tableId = s[0] & 0xFF;
        if (pid == PID_PAT && tableId == 0x00) {
            parsePat(s);
        } else if (tableId == 0x02) {
            parsePmt(s);
        } else if (pid == PID_SDT && (tableId == 0x42 || tableId == 0x46)) {
            parseSdt(s);
        }
    }

    /** PAT: program_number -> PMT PID eslemesi (program 0 = NIT, atlanir). */
    private void parsePat(@NonNull byte[] s) {
        // header: table_id(1) section_length(2) ts_id(2) version(1) section(1) last(1) = 8
        if (s.length >= 12) {
            mTransportStreamId = ((s[3] & 0xFF) << 8) | (s[4] & 0xFF);
        }
        int crcEnd = s.length - 4;
        for (int i = 8; i + 4 <= crcEnd; i += 4) {
            int programNumber = ((s[i] & 0xFF) << 8) | (s[i + 1] & 0xFF);
            int pmtPid = ((s[i + 2] & 0x1F) << 8) | (s[i + 3] & 0xFF);
            if (programNumber == 0) continue;
            DiscoveredService svc = service(programNumber);
            svc.pmtPid = pmtPid;
            svc.transportStreamId = mTransportStreamId;
        }
    }

    /** PMT: stream_type + elementary_pid listesi. Ilk video ve ilk audio alinir. */
    @SuppressWarnings("checkstyle:MagicNumber")
    private void parsePmt(@NonNull byte[] s) {
        // header(3) program_number(2) version/flags(1) section(1) last(1) PCR_PID(2) program_info_length(2) = 12
        if (s.length < 12) return;
        int programNumber = ((s[3] & 0xFF) << 8) | (s[4] & 0xFF);
        DiscoveredService svc = service(programNumber);
        svc.pcrPid = ((s[8] & 0x1F) << 8) | (s[9] & 0xFF);
        int programInfoLength = ((s[10] & 0x0F) << 8) | (s[11] & 0xFF);
        int pos = 12 + programInfoLength;
        int crcEnd = s.length - 4;
        while (pos + 5 <= crcEnd) {
            int streamType = s[pos] & 0xFF;
            int elementaryPid = ((s[pos + 1] & 0x1F) << 8) | (s[pos + 2] & 0xFF);
            int esInfoLength = ((s[pos + 3] & 0x0F) << 8) | (s[pos + 4] & 0xFF);
            if (isVideoStreamType(streamType) && svc.videoPid < 0) {
                svc.videoPid = elementaryPid;
            } else if (isAudioStreamType(streamType) && svc.audioPid < 0) {
                svc.audioPid = elementaryPid;
            }
            pos += 5 + esInfoLength;
        }
    }

    /** SDT actual/other: service_id -> provider/service adi (descriptor 0x48). */
    private void parseSdt(@NonNull byte[] s) {
        // header(3) ts_id(2) version(1) section(1) last(1) on_id(2) = 10 bayt (indeks 0-9), servis 10'dan baslar
        if (s.length < 11) return;
        int tsId = ((s[3] & 0xFF) << 8) | (s[4] & 0xFF);
        int onId = ((s[8] & 0xFF) << 8) | (s[9] & 0xFF);
        mTransportStreamId = tsId;
        mOriginalNetworkId = onId;
        int crcEnd = s.length - 4;
        int pos = 10; // servis dongusu on_id'den hemen sonra baslar
        while (pos + 5 <= crcEnd) {
            int serviceId = ((s[pos] & 0xFF) << 8) | (s[pos + 1] & 0xFF);
            int descriptorsLoopLength = ((s[pos + 3] & 0x0F) << 8) | (s[pos + 4] & 0xFF);
            int descStart = pos + 5;
            int descEnd = Math.min(descStart + descriptorsLoopLength, crcEnd);
            int d = descStart;
            while (d + 2 <= descEnd) {
                int tag = s[d] & 0xFF;
                int len = s[d + 1] & 0xFF;
                if (tag == 0x48 && len >= 2 && d + 2 + len <= descEnd) {
                    // service_type(1) + provider_name_length(1) + provider + name_length(1) + name
                    int providerLen = s[d + 3] & 0xFF;
                    int nameLenPos = d + 4 + providerLen;
                    if (nameLenPos < descEnd) {
                        int nameLen = s[nameLenPos] & 0xFF;
                        int nameStart = nameLenPos + 1;
                        if (nameStart + nameLen <= descEnd) {
                            service(serviceId).name = cleanServiceName(
                                    s, nameStart, nameLen);
                        }
                    }
                    break;
                }
                d += 2 + len;
            }
            DiscoveredService svc = service(serviceId);
            if (svc.transportStreamId == 0) svc.transportStreamId = tsId;
            if (svc.originalNetworkId == 0) svc.originalNetworkId = onId;
            pos = descStart + descriptorsLoopLength;
        }
    }

    @NonNull
    private DiscoveredService service(int serviceId) {
        DiscoveredService s = mServices.get(serviceId);
        if (s == null) {
            s = new DiscoveredService();
            s.serviceId = serviceId;
            s.transportStreamId = mTransportStreamId;
            s.originalNetworkId = mOriginalNetworkId;
            mServices.put(serviceId, s);
        }
        return s;
    }

    @NonNull
    public List<DiscoveredService> getServices() {
        List<DiscoveredService> out = new ArrayList<>(mServices.values());
        out.sort((a, b) -> Integer.compare(a.serviceId, b.serviceId));
        return out;
    }

    public int getTransportStreamId() {
        return mTransportStreamId;
    }

    public int getOriginalNetworkId() {
        return mOriginalNetworkId;
    }

    /** Video stream_type'lari: MPEG1/2 video, H.264(0x1B), HEVC(0x24), VC-1, MPEG4(0x10) */
    static boolean isVideoStreamType(int t) {
        return t == 0x01 || t == 0x02 || t == 0x10 || t == 0x1B
                || t == 0x24 || t == 0x42 || t == 0xEA;
    }

    /** Audio stream_type'lari: MP1/MP2(0x03/04), AAC(0x0F/0x11), AC3(0x06/0x81), E-AC3(0x87) */
    static boolean isAudioStreamType(int t) {
        return t == 0x03 || t == 0x04 || t == 0x06 || t == 0x0F
                || t == 0x11 || t == 0x81 || t == 0x87;
    }

    /**
     * SDT isimleri genelde ISO-8859-9 (Turkce icin dogru kodlama) gonderilir;
     * bazi yayincilar UTF-8 kullanir. Once gecersiz kontrol karakteri varsa
     * ISO-8859-9'a dusulur, bogus karakterler temizlenir.
     */
    @NonNull
    static String cleanServiceName(@NonNull byte[] data, int offset, int length) {
        Charset cs = StandardCharsets.UTF_8;
        String s = new String(data, offset, length, cs);
        boolean looksBinary = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\uFFFD' || (Character.isISOControl(c) && c != ' ')) {
                looksBinary = true;
                break;
            }
        }
        if (looksBinary) {
            try {
                cs = Charset.forName("ISO-8859-9");
                s = new String(data, offset, length, cs);
            } catch (Exception ignored) {
                // UTF-8 hali kalir
            }
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isISOControl(c) && c != '\uFFFD') sb.append(c);
        }
        return sb.toString().trim();
    }
}
