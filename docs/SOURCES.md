# Kaynaklar ve Lisanslar

Bu repo, **OwnTV** (GPLv3) fork'u üzerine uydu (DVB) eklentileri içerir.
Birleşik uygulama **GPLv3** altında dağıtılır; `LICENSE` dosyası aynen korunmuştur.

## OwnTV (arayüz + uygulama iskeleti)

- Repo: https://github.com/ahXN00/OwnTV
- Alınan commit: `fcbea647788d5ecb46c97b0c90c0edda70be66b7` (tag v5.2.3)
- Lisans: GNU GPLv3 (`LICENSE`)
- Kullanılan: Compose for TV arayüzü (Home/Live/Guide/More ekranları), player
  motorları (libmpv + ExoPlayer, core Maven paketinden), M3U/Xtream/Stalker
  kaynaklar, kanal özelleştirme/sıralama ekranları (`features/customize`).
- Bizim eklediğimiz: More menüsüne **Uydu (DVB)** sayfası
  (`features/more/MoreScreen.kt` içindeki `SATELLITE` öğesi), uydu tarama /
  sıralama / izleme ekranları ve TvInputService katmanı (aşağıda).

## AOSP (Apache-2.0) — desen ve API referansı için incelenen kaynaklar

Doğrudan kod kopyası yapılmadı; mimari ve imzalar bu kaynaklardan doğrulandı:

| Kaynak | Ne için |
|---|---|
| `platform_packages_providers_TvProvider` (commit `5cbd0e9b8cc40bf16c17dd07b37a5b64b1f9ab88` mirror) | TvContract/TvProvider şeması, `COLUMN_INTERNAL_PROVIDER_DATA`, izinler |
| `platform_frameworks_base` (android14-release) `android/media/tv/TvInputService.java`, `TvInputManager.java`, `TvView.java`, `tuner/Tuner.java`, `tuner/filter/*`, `tuner/frontend/DvbsFrontendSettings.java` | TIF Session imzaları, Tuner Framework API (tune/openFilter/read), PriorityHint use-case sabitleri |
| `googlesamples/androidtv-sample-inputs` (commit `5fdbe0ab28c3deb2f01a88f28633234afbde0206`) | TvInputService/EPG deseni, `RichTvInputService`, XMLTV akışı |
| `android/tv-samples` (commit `c2987fd91dc64e4e9249bf421bef1860840f3898`) | Leanback/TV UI desenleri |
| AOSP dokümantasyonu (source.android.com) "TV Input Framework" ve "Tuner framework" | Mimari: TIF + TvProvider + Tuner HAL ilişkisi |

## Bizim kod

`app/src/main/java/com/gencode399/tv/` altındaki Java kodu bu repo için yazılmıştır:

- `SatelliteTvInputService` + `PreTunePool` — hızlı zap (arka planda komşu kanal ön-ısıtma)
- `tuner/TunerBridge` (reflection köprüsü) + `aosp/direct/DvbTunerBackend.java` (AOSP platform build için doğrudan sürüm)
- `tuner/TsSectionParser`, `tuner/DvbScanner`, `tuner/TsBroadcaster` — DVB tarama motoru
- `data/ChannelStore`, `data/M3uParser`, `data/XmltvParser`, `data/EpgSyncJobService` — TvProvider/EPG katmanı
- `ui/SatelliteSetupActivity`, `ui/SatelliteWatchActivity` — tarama/sıralama/izleme ekranları

GPLv3 gereği bu kod da GPLv3 ile lisanslanır; kaynak kodu bu repodan edinilebilir.
