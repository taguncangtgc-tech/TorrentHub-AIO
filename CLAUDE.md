# CLAUDE.md — TorrentHub AIO

## Aturan kerja

- Gunakan bahasa Indonesia untuk penjelasan.
- Jangan membaca, menampilkan, atau men-commit isi `keystore.properties` dan `torrenthub-release.jks`. Keduanya (juga `local.properties`) diabaikan lewat `.gitignore`.
- Teks UI wajib dua bahasa: `res/values/strings.xml` (ID) dan `res/values-en/strings.xml` (EN).
- Warna memakai `AppTheme.palette` (tema Light/Dark/AMOLED), bukan warna latar/teks yang ditulis mati.

## Build

Toolchain lokal ada di `C:\dev` (tidak ada Gradle wrapper di repo, `JAVA_HOME` tidak diset global).

- Gradle: `C:\dev\gradle-8.9`
- JDK: `C:\dev\jdkx`
- Android SDK: `C:\dev\android-sdk` (dari `local.properties`)

```powershell
$env:JAVA_HOME = (Get-ChildItem C:\dev\jdkx -Directory | Select-Object -First 1).FullName; $env:JAVA_TOOL_OPTIONS = '-Djdk.net.unixdomain.tmpdir=C:\dev\tmp'; C:\dev\gradle-8.9\bin\gradle.bat assembleDebug
```

Tanpa opsi `jdk.net.unixdomain.tmpdir` (folder `C:\dev\tmp` harus ada), build di mesin ini gagal dengan `Unable to establish loopback connection`.

Tidak ada tes otomatis; verifikasi = kompilasi + uji manual di perangkat.

## Konfigurasi Gradle

| Item | Nilai |
|---|---|
| Root project / modul | `TorrentHubAIO` / `:app` |
| Android Gradle Plugin | 8.5.2 |
| Kotlin + plugin Compose | 2.0.21 |
| `namespace` / `applicationId` | `com.torrenthub.aio` |
| `compileSdk` / `targetSdk` / `minSdk` | 35 / 35 / 26 |
| `versionName` / `versionCode` | 1.5.2 / 9 |
| JVM target | 17 |
| Release | R8 minify + shrink resources; signing dari `keystore.properties`, jatuh ke debug key bila tidak ada |
| `gradle.properties` | `-Xmx2560m`, AndroidX, `nonTransitiveRClass` |
| Repositori | google, mirror Maven Central (googleapis), mavenCentral |

Dependensi utama: Compose BOM 2024.10.01 (Material 3, icons-extended), activity-compose 1.9.3, lifecycle 2.8.7, DataStore Preferences 1.1.1, coroutines 1.9.0, OkHttp 4.12.0 (+ dnsoverhttps), Media3 1.4.1 (exoplayer, hls, datasource-okhttp, ui), Jsoup 1.18.1, Coil 2.7.0, androidx.webkit 1.12.1.

## Struktur package (`app/src/main/java/com/torrenthub/aio`)

| Package | Berkas | Isi |
|---|---|---|
| (root) | `MainActivity.kt` | Activity tunggal, `MainAppShell`: bottom bar + `HorizontalPager` |
| `data` | `PikPakClient` | API PikPak (lihat bagian di bawah) |
| | `TorrentRepository` | Pencarian 16 situs torrent, deduplikasi |
| | `SubtitleRepository` | Pencarian/unduh subtitle multi-sumber |
| | `GeminiEngine` | Terjemahan subtitle (Google, Gemini, DeepL, OpenAI) |
| | `SettingsRepository` | DataStore, kredensial, backup/restore |
| | `AppDownloadManager` | Download manager internal + notifikasi |
| | `RssRepository`, `PreviewRepository`, `UserscriptManager` | RSS, pratinjau, mesin userscript |
| | `AiChatClient`, `FingerprintCache` | Panggilan AI untuk AI Hub; cache sidik jari thumbnail |
| `model` | `Models.kt` | Semua data class dan enum bersama |
| `network` | `HttpClient.kt` | OkHttp + DoH, `HttpStatusException` |
| `ui` | `AppViewModel.kt` | Satu ViewModel untuk seluruh layar (±2.600 baris) |
| | layar & dialog | lihat tabel layar |
| `util` | `AdBlockHelper`, `AppSecurityHelper`, `ExternalPlayerHelper`, `Formatters`, `LocaleHelper`, `NotificationHelper`, `SafSubtitleHelper`, `StorageManagerHelper`, `SubtitleTools`, `TrackerManager`, `SmartRenamer`, `VisualFingerprint` | Pembantu |

## Layar

`currentTab` memakai id tetap; urutan visual diatur `TAB_ORDER` di `MainActivity.kt`.

| Urutan | `currentTab` | Composable | Berkas |
|---|---|---|---|
| 1 | 0 | `TorrentScreen` (+ `RssMonitorSection`) | `TorrentScreen.kt`, `RssMonitorSection.kt` |
| 2 | 4 | `BrowserScreen` (multi-tab) | `BrowserScreen.kt` (WebView per tab), `BrowserTabs.kt` (state), `BrowserTabsUi.kt` |
| 3 | 1 | `SubtitleScreen` | `SubtitleScreen.kt` |
| 4 | 2 | `GeminiScreen` | `GeminiScreen.kt` |
| 5 | 3 | `PikPakScreen` (akun) + `PikPakTasksSection` (kirim magnet, pantau tugas) + `PikPakFileBrowser` (browser My Drive, Grid/List) | `PikPakScreen.kt`, `PikPakTasksSection.kt`, `PikPakFileBrowser.kt`, `PikPakDriveCards.kt` |

Browser multi-tab: `AppViewModel.browserTabs` menyimpan daftar tab beserta `BrowserWebViewHolder` (cache WebView, dibungkus `MutableContextWrapper`). `webView.destroy()` dipanggil saat tab ditutup; saat shell dilepas WebView hanya dipisahkan dari Activity.

Pemutar video internal (Media3) adalah overlay layar penuh: `PlayerScreen.kt` (video, gestur, kontrol), `PlayerSheets.kt` (kualitas, pengaturan, subtitle), `PlayerSession.kt` (ExoPlayer dan state, disimpan di `AppViewModel.playerSession`); dibuka lewat `vm.openPlayer(item)`. Parser cue di `util/SubtitleCues.kt`. `MainActivity` menangani rotasi sendiri (`configChanges`).

AI Hub PikPak (dibuka dari toolbar browser file): `PikPakAiHubScreen.kt` + pane `PikPakRenamerPane.kt`, `PikPakOrganizePane.kt`, `PikPakDuplicatePane.kt`; state di `PikPakAiHub.kt` dan `PikPak{Renamer,Organize,Duplicate}State.kt` (`AppViewModel.pikpakAiHub`). Semua operasi tulis lewat pratinjau + konfirmasi; AI memakai API key dari tab penerjemah. Bahasa hasil AI mengikuti `hub.outputLanguage` (Auto = bahasa aplikasi; `util/AiOutputLanguage.kt`); prompt tidak boleh mengunci satu bahasa, dan pada mode Kustom instruksi pengguna menjadi prioritas.

Overlay: `AppLockScreen`, `SettingsDialog`, `DownloadManagerDialog`, `SubtitleEditorDialog`. Tema di `AppTheme.kt`.

Manifest: satu Activity (`singleTop`), `FileProvider`, izin INTERNET, ACCESS_NETWORK_STATE, POST_NOTIFICATIONS, biometrik; `usesCleartextTraffic=true`.

## API PikPak

Host: API drive `https://api-drive.mypikpak.com` (`PikPakCredentials.apiOrigin`), akun/shield `https://user.mypikpak.com`.

| Fungsi | Endpoint | Di `PikPakClient` |
|---|---|---|
| Sesi login | WebView `mypikpak.com/drive/all`, baca `localStorage`: `credentials_<clientId>`, `deviceid`, `captcha*` | `parseWebViewLocalStorageJson` |
| Refresh token | `POST user…/v1/auth/token` (`grant_type=refresh_token`) | `refreshAccessToken` |
| Token captcha | `POST user…/v1/shield/captcha/init`, `action` = `"METHOD:/path"` | `ensureCaptcha` |
| Daftar file/folder | `GET /drive/v1/files?parent_id=&limit=&filters=&page_token=&thumbnail_size=` → `files[]`, `next_page_token` | `listDirectoryPage` (browser, berhalaman); `listDirectoryItems`, `listFolders` (satu halaman, maks 100) |
| Detail + link | `GET /drive/v1/files/{id}?usage=FETCH` | `fetchFileLinks` |
| Magnet / upload | `POST /drive/v1/files` (`UPLOAD_TYPE_URL` / `UPLOAD_TYPE_FORM`) | `sendMagnetsToCloud`, `uploadSubtitleFile` |
| Tugas offline | `GET /drive/v1/tasks[/{id}]` | `listRecentOfflineTasks`, `pollOfflineTask` |
| Ganti nama / buat folder | `PATCH /drive/v1/files/{id}` / `POST /drive/v1/files` (`drive#folder`) | `renameFile`, `createFolder` |
| Pindah / Trash massal | `POST /drive/v1/files:batchMove` / `files:batchTrash` | `moveFiles`, `trashFiles` |
| Semua isi folder | daftar file, semua halaman | `listAllItems` |

Header: `Authorization: Bearer …`, `x-client-id`, `x-device-id`, `x-captcha-token`.

- Item daftar memetakan `thumbnail_link`, `icon_link`, dan durasi (`params.duration`, `video_media_metadata.duration`, `medias[].video.duration`). Sampul dan jumlah item folder diambil malas lewat `peekFolder` (`AppViewModel.pikpakFolderPreviews`), tanpa refresh token.
- Link streaming: `medias[].link.url`. Link unduhan: `web_content_link`, cadangan `links["application/octet-stream"].url`.
- WhatsLink (`GET whatslink.info/api/v1/link?url=`) hanya memberi `name`, `file_type`, `size`, `count`, `screenshots[]`, tanpa daftar nama file; kegagalan ditandai field `error`.
- `captcha_token` terikat pada satu aksi. Bila Shield meminta verifikasi manual, jangan diakali.
- Access token yang di-refresh harus disimpan lewat `AppViewModel.savePikPakCreds`.

Rujukan perilaku web: userscript `C:\antigravity\Scripth\pikpak-aio.user.js` (baca `C:\antigravity\Scripth\CLAUDE.md` dulu; jangan baca skripnya utuh dan jangan diubah).

## Catatan repo

- APK rilis (`TorrentHub-AIO-v*.apk`) di root ikut terlacak git.
- Branch utama: `main`.
