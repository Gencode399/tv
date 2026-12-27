package com.gencode399.tv.data;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * assets/channels.json icindeki demo/test kanallarini TvProvider'a kurar.
 * Uydu kanallari DVB taramasindan, IPTV kanallari kullanicinin M3U'sundan gelir;
 * bu dosya yalniz "uygulama calisiyor mu" kaniti olan test akislarini icerir.
 */
public final class ChannelLoader {

    private static final String TAG = "ChannelLoader";

    private ChannelLoader() {
    }

    @NonNull
    public static List<Channel> loadDemoChannels(@NonNull Context context) {
        List<Channel> out = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open("channels.json"), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            JSONObject root = new JSONObject(sb.toString());
            JSONArray arr = root.optJSONArray("channels");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Channel ch = new Channel();
                ch.name = o.optString("name", "Kanal " + (i + 1));
                ch.displayName = ch.name;
                ch.displayNumber = o.optString("displayNumber", String.valueOf(i + 1));
                ch.description = o.optString("description", null);
                ch.kind = o.optString("kind", Channel.KIND_IPTV);
                ch.url = o.optString("url", null);
                ch.logoUri = o.optString("logo", null);
                if (ch.url != null && !ch.url.isEmpty()) {
                    out.add(ch);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "demo kanallar yuklenemedi", e);
        }
        return out;
    }

    /** Demo kanallari TvProvider'a senkronla. */
    public static int installDemoChannels(@NonNull Context context) {
        List<Channel> demo = loadDemoChannels(context);
        return new ChannelStore(context).syncChannels(demo);
    }
}
