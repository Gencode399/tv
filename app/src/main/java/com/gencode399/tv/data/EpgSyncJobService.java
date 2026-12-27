package com.gencode399.tv.data;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.ContentProviderOperation;
import android.content.ContentValues;
import android.content.Context;
import android.content.OperationApplicationException;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.RemoteException;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * EPG (program bilgileri) arka plan senkronu.
 *
 * <p>JobScheduler ile periyodik (6 saatte bir) ve persisted calisir; boot sonrasi
 * da zamanlanir (BootReceiver). XMLTV URL'si Prefs'te tanimlansizsa sinir-izlemez:
 * o durumda kanallarin TvContract'a yazdigi "su an" bilgisiyle yetinilir.
 *
 * <p>XMLTV kanal eslemesi: XMLTV channel id == kanal adi veya displayNumber ise
 * o kanatin programlari yazilir (kucuk/buyuk harf duyarsiz).
 */
public final class EpgSyncJobService extends JobService {

    private static final String TAG = "EpgSync";
    private static final int JOB_ID = 42042;
    private static final long PERIODIC_MS = 6 * 60 * 60 * 1000L;

    /** Periyodik EPG isini zamanla (boot + kurulum sonrasi cagrilir). */
    public static void schedulePeriodic(@NonNull Context context) {
        JobScheduler scheduler =
                (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;
        JobInfo job = new JobInfo.Builder(JOB_ID,
                new ComponentName(context, EpgSyncJobService.class))
                .setPeriodic(PERIODIC_MS)
                .setRequiresDeviceIdle(false)
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build();
        scheduler.schedule(job);
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        final String url = Prefs.epgUrl(this);
        if (url == null || url.isEmpty()) {
            Log.i(TAG, "EPG URL tanimli degil, senkron atlandi");
            jobFinished(params, false);
            return false;
        }
        new AsyncTask<Void, Void, Integer>() {
            @Override
            protected Integer doInBackground(Void... voids) {
                try {
                    return syncEpg(url);
                } catch (Exception e) {
                    Log.e(TAG, "EPG senkron basarisiz", e);
                    return 0;
                }
            }

            @Override
            protected void onPostExecute(Integer written) {
                jobFinished(params, false);
            }
        }.execute();
        return true; // is arka planda suruyor
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true; // yeniden zamanlanmasi uygun
    }

    /** XMLTV indir + TvContract.Programs tablosuna yaz. Yazilan program sayisi doner. */
    public int syncEpg(@NonNull String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", "SatelliteLiveChannels/1.0");
        List<XmltvParser.EpgProgram> programs;
        try (InputStream in = conn.getInputStream()) {
            programs = XmltvParser.parse(in);
        } finally {
            conn.disconnect();
        }
        if (programs.isEmpty()) return 0;

        Map<String, Long> channelIdByKey = new HashMap<>();
        for (Channel ch : new ChannelStore(this).queryAllChannels()) {
            if (ch.tvId != 0) {
                channelIdByKey.put(ch.name.toLowerCase(), ch.tvId);
                channelIdByKey.put(ch.displayNumber.toLowerCase(), ch.tvId);
                channelIdByKey.put(String.valueOf(ch.serviceId), ch.tvId);
            }
        }

        long now = System.currentTimeMillis();
        long windowStart = now - 60 * 60 * 1000L;
        long windowEnd = now + 48 * 60 * 60 * 1000L;

        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        for (XmltvParser.EpgProgram p : programs) {
            Long channelId = channelIdByKey.get(p.channelId.toLowerCase());
            if (channelId == null) continue;
            if (p.endMs < windowStart || p.startMs > windowEnd) continue;
            ContentValues v = new ContentValues();
            v.put(TvContract.Programs.COLUMN_CHANNEL_ID, channelId);
            v.put(TvContract.Programs.COLUMN_TITLE, p.title);
            if (p.description != null) {
                v.put("description", p.description); // Programs.COLUMN_DESCRIPTION API 37'de yok
            }
            v.put(TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS, p.startMs);
            v.put(TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS, p.endMs);
            ops.add(ContentProviderOperation.newInsert(TvContract.Programs.CONTENT_URI)
                    .withValues(v).build());
            if (ops.size() >= 400) {
                applyOps(ops);
                ops.clear();
            }
        }
        if (!ops.isEmpty()) applyOps(ops);
        Log.i(TAG, "EPG yazildi: " + programs.size() + " program tarandi");
        return programs.size();
    }

    private void applyOps(@NonNull java.util.ArrayList<ContentProviderOperation> ops) {
        try {
            getContentResolver().applyBatch(TvContract.AUTHORITY, ops);
        } catch (RemoteException | OperationApplicationException e) {
            Log.e(TAG, "EPG batch basarisiz", e);
        }
    }

    /** Eski programlari temizle (TvProvider kendi cleanup servisinden ayri, hafif tutulur). */
    public void deleteStalePrograms() {
        long cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L;
        Uri uri = TvContract.Programs.CONTENT_URI;
        getContentResolver().delete(uri,
                TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS + "<?",
                new String[]{String.valueOf(cutoff)});
    }
}
