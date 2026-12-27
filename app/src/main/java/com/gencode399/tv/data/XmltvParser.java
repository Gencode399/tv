package com.gencode399.tv.data;

import android.util.Xml;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.xmlpull.v1.XmlPullParser;

import java.io.InputStream;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * XMLTV (EPG) ayristirici - AOSP androidtv-sample-inputs XmlTvParser deseninde,
 * sadelestirilmis hali. Kanal eslemesi tvg-id / kanal adi uzerinden yapilir
 * (bkz. EpgSyncJobService).
 */
public final class XmltvParser {

    /** XMLTV programme kaydi. start/stop UTC epoch ms. channelId = XMLTV channel id. */
    public static final class EpgProgram {
        @NonNull public final String channelId;
        @NonNull public final String title;
        @Nullable public final String description;
        public final long startMs;
        public final long endMs;

        public EpgProgram(@NonNull String channelId, @NonNull String title,
                          @Nullable String description, long startMs, long endMs) {
            this.channelId = channelId;
            this.title = title;
            this.description = description;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    private XmltvParser() {
    }

    @NonNull
    public static List<EpgProgram> parse(@NonNull InputStream in) throws Exception {
        List<EpgProgram> out = new ArrayList<>();
        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        parser.setInput(in, "UTF-8");

        String channelId = null;
        long start = 0;
        long stop = 0;
        String title = null;
        String desc = null;

        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                if ("programme".equals(tag)) {
                    channelId = parser.getAttributeValue(null, "channel");
                    start = parseXmltvTime(parser.getAttributeValue(null, "start"));
                    stop = parseXmltvTime(parser.getAttributeValue(null, "stop"));
                    title = null;
                    desc = null;
                } else if (channelId != null && "title".equals(tag)) {
                    title = readText(parser);
                } else if (channelId != null && "desc".equals(tag)) {
                    desc = readText(parser);
                }
            } else if (event == XmlPullParser.END_TAG) {
                if ("programme".equals(parser.getName()) && channelId != null
                        && title != null && stop > start) {
                    out.add(new EpgProgram(channelId, title, desc, start, stop));
                    channelId = null;
                }
            }
            event = parser.next();
        }
        return out;
    }

    @Nullable
    private static String readText(@NonNull XmlPullParser parser) throws Exception {
        StringBuilder sb = new StringBuilder();
        int event = parser.next();
        while (event != XmlPullParser.END_TAG && event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.TEXT) {
                sb.append(parser.getText());
            }
            event = parser.next();
        }
        String s = sb.toString().trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * XMLTV zaman bicimi: "20260101120000 +0300" veya "20260101120000Z".
     * Donus: UTC epoch ms (parse edilemezse 0).
     */
    public static long parseXmltvTime(@Nullable String raw) {
        if (raw == null || raw.length() < 14) return 0;
        String s = raw.trim();
        String tzPart = "+0000";
        String digits = s;
        int space = s.indexOf(' ');
        if (space > 0) {
            digits = s.substring(0, space);
            tzPart = s.substring(space + 1).replace(":", "");
        } else if (s.endsWith("Z") || s.endsWith("z")) {
            digits = s.substring(0, s.length() - 1);
        }
        if (digits.length() > 14) digits = digits.substring(0, 14);
        if (digits.length() < 14) return 0;
        String pattern = "yyyyMMddHHmmssZ";
        SimpleDateFormat fmt = new SimpleDateFormat(pattern, Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("GMT"));
        try {
            Date d = fmt.parse(digits + tzPart);
            return d != null ? d.getTime() : 0;
        } catch (ParseException e) {
            return 0;
        }
    }
}
