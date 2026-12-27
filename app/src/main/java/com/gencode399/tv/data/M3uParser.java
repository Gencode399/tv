package com.gencode399.tv.data;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M3U/M3U8 playlist ayristirici (#EXTINF). IPTV kanal listelerini
 * TvProvider kanallarina cevirir. Pur Java, test edilebilir.
 *
 * <p>Desteklenen: tvg-id, tvg-logo, group-title nitelikleri ve sonraki satirdaki URL.
 */
public final class M3uParser {

    private static final Pattern EXTINF_ATTR =
            Pattern.compile("([\\w\\-]+)=\"([^\"]*)\"");

    private M3uParser() {
    }

    @NonNull
    public static List<Channel> parse(@NonNull InputStream in, int startDisplayNumber)
            throws Exception {
        List<Channel> out = new ArrayList<>();
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8));

        String pendingName = null;
        String pendingLogo = null;
        String pendingGroup = null;
        int nextNumber = startDisplayNumber;

        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF")) {
                pendingName = null;
                pendingLogo = null;
                pendingGroup = null;
                int comma = line.indexOf(',');
                if (comma >= 0 && comma + 1 < line.length()) {
                    pendingName = line.substring(comma + 1).trim();
                }
                Matcher m = EXTINF_ATTR.matcher(line.substring(0, Math.max(comma, 0)));
                while (m.find()) {
                    String key = m.group(1).toLowerCase();
                    String val = m.group(2);
                    if ("tvg-logo".equals(key)) pendingLogo = val;
                    else if ("group-title".equals(key)) pendingGroup = val;
                }
            } else if (line.startsWith("#")) {
                continue; // diger direktifler (EXTVLCOPT vb.) atlanir
            } else {
                // URL satiri
                Channel ch = new Channel();
                ch.kind = Channel.KIND_IPTV;
                ch.type = Channel.TYPE_STREAM;
                ch.url = line;
                ch.name = pendingName != null && !pendingName.isEmpty()
                        ? pendingName : ("Kanal " + nextNumber);
                ch.displayName = ch.name;
                ch.displayNumber = String.valueOf(nextNumber);
                ch.logoUri = pendingLogo;
                ch.description = pendingGroup;
                out.add(ch);
                nextNumber++;
                pendingName = null;
                pendingLogo = null;
                pendingGroup = null;
            }
        }
        return out;
    }

    /** URL veya yerel dosyadan M3U indir/oku. */
    @NonNull
    public static List<Channel> parseFromSource(@NonNull String source, int startDisplayNumber)
            throws Exception {
        if (source.startsWith("http://") || source.startsWith("https://")) {
            HttpURLConnection conn = (HttpURLConnection) new URL(source).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "SatelliteLiveChannels/1.0");
            try {
                return parse(conn.getInputStream(), startDisplayNumber);
            } finally {
                conn.disconnect();
            }
        }
        File f = new File(source.replaceFirst("^file://", ""));
        try (InputStream in = new FileInputStream(f)) {
            return parse(in, startDisplayNumber);
        }
    }

    @Nullable
    public static String groupOf(@NonNull Channel channel) {
        return channel.description;
    }
}
