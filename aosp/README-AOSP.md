# AOSP / Tam Sistem Erişimi (Privileged Kurulum)

Bu uygulama iki modda çalışır:

| Mod | İmza | Ne çalışır? |
|---|---|---|
| Normal APK (GitHub Actions üretir) | debug/release kullanıcı imzası | OwnTV arayüzü + IPTV/M3U (yerel dosya dahil) + kendi TvInput kanalları (kendi paketine kilitli) |
| **`/system/priv-app` + platform imzası** | AOSP **platform key** | Yukarıdakilerin tamamı **+ DVB-S/S2 tuner (Tuner Framework)** + `ACCESS_ALL_EPG_DATA` ile tüm kanallar |

Tuner Framework sınıfları (`android.media.tv.tuner.*`) AOSP'da `@SystemApi` (@hide) olduğu için
public SDK ile derlenemez ve kullanıcı imzalı uygulama runtime'da da erişemez.
`TunerBridge` bu yüzden reflection kullanır; platform imzalı kurulumda hidden-API muafiyetiyle çalışır.
Doğrudan (direct) sürüm `aosp/direct/DvbTunerBackend.java` dosyadadır — AOSP ağacında derlerken
reflection yerine onu kullanın (dosya başındaki açıklamaya bakın).

## Seçenek 1 — Hazır APK'yı priv-app olarak paketleme (önerilen)

AOSP ağacınızda bir `Android.bp` ile:

```bp
android_app_import {
    name: "OwnTVSatellite",
    apk: "OwnTVSatellite.apk",          // Actions artifact'ından indirdiğiniz APK
    certificate: "platform",            // <<< tam sistem erişimi buradan gelir
    privileged: true,
    dex_preopt: {
        enabled: false,
    },
}
```

Sonra `PRODUCT_PACKAGES += OwnTVSatellite` (veya vendor device.mk) ekleyin.
İzin whitelist'ini de `/system/etc/permissions/` altına koyun:

```
PRODUCT_COPY_FILES += \
    vendor/tv/privapp-permissions-tv.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/permissions/privapp-permissions-tv.xml
```

## Seçenek 2 — Kaynaktan platform build

Uygulamayı `packages/apps/` altına koyup platform_apis ile derlemek de mümkündür
(`Android.bp`'de `platform_apis: true` + `certificate: "platform"`).
Bu modda `aosp/direct/DvbTunerBackend.java`'daki doğrudan Tuner çağrıları
`TunerBridge` reflection'ının yerini alır. Uygulama kodunun geri kalanı (UI, TvProvider, player)
aynı kalır.

## SELinux notu

`system_app` domain'i Tuner HAL cihazına (`tuner_device` / vendor tuner HAL) erişemiyorsa
board'unuzun sepolicy'sinde izin tanımlamanız gerekir (tipik):

```
allow system_app tuner_device:chr_file rw_file_perms;
allow system_app hal_tv_tuner_client:fd use;
```

(Kesin etiketler kernel/HAL sürümüne göre değişir; `audit2allow` çıktısına bakın.)

## Doğrulama

```
adb shell dumpsys package tv.own.owntv | grep -i -A30 grantedPermissions
# MODIFY_TV_INPUTS ve ACCESS_TV_TUNER "granted=true" olmalı
adb shell dumpsys tv_input
# com.gencode399.tv.SatelliteTvInputService input olarak listelenmeli
adb logcat -s TunerBridge:D DvbScanner:D SatelliteTvInput:D ZapLatency:D
```

Zap gecikmesi her geçişte `ZapLatency` etiketiyle loglanır (`prewarmed=true/false` + ms).
