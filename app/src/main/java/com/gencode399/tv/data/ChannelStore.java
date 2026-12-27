package com.gencode399.tv.data;

import android.content.ContentProviderOperation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.OperationApplicationException;
import android.database.Cursor;
import android.net.Uri;
import android.media.tv.TvContract;
import android.os.RemoteException;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * TvProvider (android.media.tv authority) katmani.
 *
 * <p>Kanallar buradan {@link TvContract.Channels} tablosuna yazilir; boylece
 * hem Google LiveChannels / Android TV Home hem de kendi MainActivity'miz
 * ayni listeyi gorur. AOSP deseni: companionlibrary TvContractUtils.
 *
 * <p>Neighbours (komşu kanallar): PreTunePool'un on-isitma listesi.
 * Kanal numarasi (display_number) sirasina gore o anki kanalın +-N komsusudur.
 */
public final class ChannelStore {

    private static final String TAG = "ChannelStore";

    private static final String[] CHANNEL_PROJECTION = {
            TvContract.Channels._ID,
            "name", // COLUMN_NAME API 37'de kaldirildi
            TvContract.Channels.COLUMN_DISPLAY_NUMBER,
            TvContract.Channels.COLUMN_DISPLAY_NAME,
            TvContract.Channels.COLUMN_DESCRIPTION,
            TvContract.Channels.COLUMN_TYPE,
            TvContract.Channels.COLUMN_ORIGINAL_NETWORK_ID,
            TvContract.Channels.COLUMN_TRANSPORT_STREAM_ID,
            TvContract.Channels.COLUMN_SERVICE_ID,
            TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA,
    };

    private final Context mContext;
    private final String mInputId;

    public ChannelStore(@NonNull Context context) {
        mContext = context.getApplicationContext();
        mInputId = inputId(context);
    }

    /** TIF input id: "<paket>/<servis tam adi>" formati LiveChannels tarafindan beklenir. */
    @NonNull
    public static String inputId(@NonNull Context context) {
        return context.getPackageName() + "/"
                + SatelliteTvInputServiceClassNameHolder.CLASS_NAME;
    }

    // SatelliteTvInputService sinif adini paket icinde sabit tutmak icin kucuk holder:
    // dongusel bagimlilik yaratmadan inputId uretimi.
    private static final class SatelliteTvInputServiceClassNameHolder {
        static final String CLASS_NAME = "com.gencode399.tv.SatelliteTvInputService";
    }

    @NonNull
    public String getInputId() {
        return mInputId;
    }

    /**
     * Kanallari TvProvider'a yazar/gunceller. Ayni (tsId,svcId) veya url'ye sahip
     * kanal varsa update, yoksa insert. Toplu islem tek transaction'da gider;
     * tarama sonrasi binlerce kanal yazmak bile hızlı olur.
     *
     * @return yazilan kanal sayisi
     */
    public int syncChannels(@NonNull List<Channel> channels) {
        if (channels.isEmpty()) return 0;
        List<Channel> existing = queryAllChannels();
        ArrayList<ContentProviderOperation> ops = new ArrayList<>(channels.size());

        for (Channel ch : channels) {
            ContentValues values = ch.toContentValues(mInputId);
            Channel match = findMatch(existing, ch);
            if (match != null && match.tvId != 0) {
                Uri uri = TvContract.Channels.CONTENT_URI;
                ops.add(ContentProviderOperation.newUpdate(
                                ContentUris.withAppendedId(uri, match.tvId))
                        .withValues(values).build());
                ch.tvId = match.tvId;
            } else {
                ops.add(ContentProviderOperation.newInsert(TvContract.Channels.CONTENT_URI)
                        .withValues(values).build());
            }
        }
        try {
            mContext.getContentResolver().applyBatch(TvContract.AUTHORITY, ops);
        } catch (RemoteException | OperationApplicationException e) {
            Log.e(TAG, "syncChannels failed", e);
            return 0;
        }
        Log.i(TAG, "synced " + channels.size() + " channels");
        return channels.size();
    }

    @Nullable
    private Channel findMatch(@NonNull List<Channel> existing, @NonNull Channel candidate) {
        for (Channel e : existing) {
            if (e.isDvb() && candidate.isDvb()
                    && e.transportStreamId == candidate.transportStreamId
                    && e.serviceId == candidate.serviceId
                    && e.frequencyHz == candidate.frequencyHz) {
                return e;
            }
            if (!e.isDvb() && !candidate.isDvb()
                    && e.url != null && e.url.equals(candidate.url)) {
                return e;
            }
        }
        return null;
    }

    /** Bu input'a ait tum kanallar, kanal numarasi sirali. */
    @NonNull
    public List<Channel> queryAllChannels() {
        List<Channel> out = new ArrayList<>();
        Cursor c = null;
        try {
            c = mContext.getContentResolver().query(
                    TvContract.Channels.CONTENT_URI,
                    CHANNEL_PROJECTION,
                    TvContract.Channels.COLUMN_INPUT_ID + "=?",
                    new String[]{mInputId},
                    TvContract.Channels.COLUMN_DISPLAY_NUMBER + " ASC");
            if (c != null) {
                while (c.moveToNext()) {
                    out.add(Channel.fromCursor(c));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "queryAllChannels failed", e);
        } finally {
            if (c != null) c.close();
        }
        sortByDisplayNumber(out);
        return out;
    }

    /** Tek kanali TvProvider id'siyle getirir (Session.onTune yolu). */
    @Nullable
    public Channel getChannelByTvId(long tvId) {
        Uri uri = ContentUris.withAppendedId(TvContract.Channels.CONTENT_URI, tvId);
        Cursor c = null;
        try {
            c = mContext.getContentResolver().query(uri, CHANNEL_PROJECTION, null, null, null);
            if (c != null && c.moveToFirst()) {
                return Channel.fromCursor(c);
            }
        } catch (Exception e) {
            Log.w(TAG, "getChannelByTvId failed", e);
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    @NonNull
    public Uri buildChannelUri(long tvId) {
        return ContentUris.withAppendedId(TvContract.Channels.CONTENT_URI, tvId);
    }

    /**
     * On-isitma icin komsu kanallar: {@code current} dahil listede +-window.
     * Current's kendisi haric doner, displayNumber sirasinda.
     */
    @NonNull
    public List<Channel> neighborsOf(@NonNull Channel current, int window) {
        if (window <= 0) return Collections.emptyList();
        List<Channel> all = queryAllChannels();
        int idx = -1;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).tvId == current.tvId) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return Collections.emptyList();
        List<Channel> out = new ArrayList<>();
        for (int d = -window; d <= window; d++) {
            if (d == 0) continue;
            int j = idx + d;
            if (j >= 0 && j < all.size()) {
                out.add(all.get(j));
            }
        }
        return out;
    }

    public int channelCount() {
        return queryAllChannels().size();
    }

    /** "1", "2", "10" gibi numaralari sayisal siralar; sayisal degilse sona atar. */
    static void sortByDisplayNumber(@NonNull List<Channel> channels) {
        Collections.sort(channels, new Comparator<Channel>() {
            @Override
            public int compare(Channel a, Channel b) {
                long na = parseDisplayNumber(a.displayNumber);
                long nb = parseDisplayNumber(b.displayNumber);
                if (na != nb) return Long.compare(na, nb);
                return a.name.compareToIgnoreCase(b.name);
            }
        });
    }

    static long parseDisplayNumber(@Nullable String s) {
        if (s == null) return Long.MAX_VALUE;
        try {
            // "1.1" gibi alt kanal numaralarini da destekle: ana parca * 100 + alt
            String[] parts = s.trim().split("\\.");
            long main = Long.parseLong(parts[0]);
            long sub = parts.length > 1 ? Long.parseLong(parts[1]) : 0;
            return main * 100 + sub;
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }
}
