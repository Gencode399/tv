package com.gencode399.tv.player;

import java.io.IOException;
import java.io.InputStream;

/**
 * Tuner TS verisi icin halka (ring-buffer) tampon.
 *
 * <p>Neden PipedInputStream degil? PipedOutputStream.write() okuyucu yoksa/
 * tampon doluysa BLOKLAR. Tuner callback thread'i bloklanirsa HAL tarafinda
 * filtre tasmasi (STATUS_OVERFLOW) ve donen goruntu olur. Bu sinif:
 * <ul>
 *   <li>yazici (tuner callback) hic bloklanmaz; tampon doluysa EN ESKI veriyi atar</li>
 *   <li>okuyucu (ExoPlayer loader thread) veri yoksa veriyi bekler</li>
 *   <li>close() sonrasi okuyucu EOF (-1) gorur</li>
 * </ul>
 * On-isitilmis (standby) player'lar pause edilse bile akis akmaya devam eder;
 * tampon son ~1-2 saniyelik TS'yi tutar, zap aninda player hazir veriyle baslar.
 */
public final class TunerPipeInputStream extends InputStream {

    private final byte[] mBuffer;
    private final int mMask;
    private int mWritePos;
    private int mReadPos;
    private int mSize;
    private volatile boolean mClosed;

    public TunerPipeInputStream(int capacityBytes) {
        int cap = 1;
        while (cap < capacityBytes) cap <<= 1;
        mBuffer = new byte[cap];
        mMask = cap - 1;
    }

    public TunerPipeInputStream() {
        this(4 * 1024 * 1024); // 4 MiB ~ DVB-S2 40Mbit/s'de yaklasik 0.8 sn
    }

    /** Tuner thread'inden cagrilir; asla bloklamaz, tasma durumunda eski veriyi ezer. */
    public synchronized void write(byte[] data, int offset, int length) {
        if (mClosed) return;
        for (int i = 0; i < length; i++) {
            mBuffer[mWritePos] = data[offset + i];
            mWritePos = (mWritePos + 1) & mMask;
            if (mSize == mBuffer.length) {
                // Buffer dolu: en eski byte'i at (okuyucu sonraki paket basindan devam eder)
                mReadPos = (mReadPos + 1) & mMask;
            } else {
                mSize++;
            }
        }
        notifyAll();
    }

    @Override
    public synchronized int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n < 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public synchronized int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        while (mSize == 0) {
            if (mClosed) return -1;
            try {
                wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (mClosed) return -1;
            }
        }
        int n = Math.min(len, mSize);
        for (int i = 0; i < n; i++) {
            b[off + i] = mBuffer[mReadPos];
            mReadPos = (mReadPos + 1) & mMask;
        }
        mSize -= n;
        return n;
    }

    @Override
    public synchronized int available() {
        return mSize;
    }

    /** Birikmis veriyi at (zap sonrasi eski transponder artiklari icin). */
    public synchronized void discard() {
        mReadPos = mWritePos;
        mSize = 0;
    }

    @Override
    public synchronized void close() {
        mClosed = true;
        notifyAll();
    }

    public boolean isClosed() {
        return mClosed;
    }
}
