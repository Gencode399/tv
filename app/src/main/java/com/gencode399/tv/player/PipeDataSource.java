package com.gencode399.tv.player;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import java.io.IOException;
import java.io.InputStream;

/**
 * Tuner TS hatti (TunerPipeInputStream) icin ExoPlayer DataSource k\\u00f6pr\\u00fcs\\u00fc.
 * BaseDataSource yerine dogrudan DataSource arayuzu uygulanir (media3 surum farklarindan bagimsiz).
 * TsExtractor bu akisi seek edilemez canli akis olarak okur; okuma loader thread'inde
 * bloklanir, yazma tarafi (tuner callback) hic bloklanmaz (bkz. TunerPipeInputStream).
 */
public final class PipeDataSource implements DataSource {

    private final InputStream mInput;
    @Nullable private Uri mUri;
    private boolean mOpened;

    public PipeDataSource(@NonNull InputStream input) {
        mInput = input;
    }

    @Override
    public void addTransferListener(@NonNull TransferListener transferListener) {
        // Istatistik dinleyicisi gerekmiyor (zap olcumu uygulama katmaninda yapiliyor).
    }

    @Nullable
    @Override
    public Uri getUri() {
        return mUri;
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        mUri = dataSpec.uri;
        mOpened = true;
        return -1; // C.LENGTH_UNSET: canli akis, uzunluk bilinmiyor
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (!mOpened) throw new IOException("PipeDataSource acilmadi");
        return mInput.read(buffer, offset, length);
    }

    @Override
    public void close() throws IOException {
        if (mOpened) {
            mOpened = false;
            mInput.close();
        }
    }

    /** Her yukleme icin ayni (tek kullanimlik) hattin yeni ornegini uretir. */
    public static final class Factory implements DataSource.Factory {
        private final InputStream mInput;

        public Factory(@NonNull InputStream input) {
            mInput = input;
        }

        @NonNull
        @Override
        public PipeDataSource createDataSource() {
            return new PipeDataSource(mInput);
        }
    }
}
