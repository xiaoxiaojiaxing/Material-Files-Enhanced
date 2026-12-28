# 质感文件增强版 (Material Files Enhanced)

[中文版](README_zh-CN.md)

[![Release](https://img.shields.io/github/v/release/xiaoxiaojiaxing/MaterialFiles)](https://github.com/xiaoxiaojiaxing/MaterialFiles/releases) [![License](https://img.shields.io/github/license/zhanghai/MaterialFiles?color=blue)](LICENSE)

**质感文件增强版** (Material Files Enhanced) is a fork of [zhanghai/MaterialFiles](https://github.com/zhanghai/MaterialFiles). It keeps the original Material Design file manager and enhances redirect-aware network storage (WebDAV, FTP, SFTP, SMB), built-in OpenList storage, a fully localized Chinese UI, official OpenList setup guides, and native audio playback.

## What's new in v1.5.8

- Remote audio adapts its initial playout buffer to file size and track duration (0.3–1 second of playable audio, not a network wait limit). High average data rates or unknown sizes/durations keep the existing threshold; local playback and stall recovery keep their existing behavior.
- WebDAV/OpenList MP3 starts reading with a 128 KiB range and grows sequential ranges up to the existing 1 MiB limit. Other formats keep their existing read range. No disk audio cache or larger buffer allocation is required.

## What's new in v1.5.7

- Fixed remote thumbnail reads incorrectly reporting file changes and reloading the directory. Thumbnail fetch and decode run in the background with at most two remote list requests at a time (one for embedded OpenList). Failed thumbnails temporarily keep the file-type icon instead of retrying on every rebind.

[Release notes and downloads](https://github.com/xiaoxiaojiaxing/MaterialFiles/releases/tag/v1.5.7)

## What's new in v1.5.6

- Fixed a crash when turning off Material Design 3. The mini player and landscape player now resolve their colors in both the classic and Material 3 themes.

[Release notes and downloads](https://github.com/xiaoxiaojiaxing/MaterialFiles/releases/tag/v1.5.6)

## What's new in v1.5.5

- Remote audio now uses a separate streaming path with a 256 KiB read-ahead window per open stream and no on-disk cache. Media3 keeps a 15–45 second streaming buffer, subject to its audio byte target. Local playback is unchanged.
- Remote cover art and track tags come from Media3's playback stream. The player, mini player and queue no longer open extra remote streams for cosmetic metadata; unplayed remote queue entries show their file names.
- WebDAV, FTP, SFTP and SMB audio use their existing read-only file channels directly. Read-only WebDAV opens no longer probe write capabilities; closing the source releases its channel and read window, with best-effort cancellation of in-flight reads. The original file URI is retained for artwork, lyrics and favorites.
- WebDAV range reads reject responses with invalid or mismatched `Content-Range`. HTTP `416` counts as end of file only when it confirms that the requested offset is at or beyond the file length. Embedded OpenList reports temporary read-capacity exhaustion as `503`, not as end of file. For that response, the app can retry the same range up to twice after a short server-specified delay. Canceling a WebDAV range read also cancels the active HTTP request or retry wait. Remote audio format detection retries once if it fails before receiving any bytes.
- Remote lyrics use a bounded sequential read, separate from playback seeks. Same-name LRC takes priority over embedded lyrics, and switching tracks discards the previous lyrics request.

[Release notes and downloads](https://github.com/xiaoxiaojiaxing/MaterialFiles/releases/tag/v1.5.5) · [v1.5.4 Aliyun upload and playback fixes](https://github.com/xiaoxiaojiaxing/MaterialFiles/releases/tag/v1.5.4) · [v1.5.3 download/copy fix](https://github.com/xiaoxiaojiaxing/MaterialFiles/releases/tag/v1.5.3)

## About

Material Files is an open source Material Design file manager for Android. It manages local files, root-access files, archives and network storages with a clean, consistent interface.

This enhanced fork adds three major capabilities:

1. **Redirect-aware network storage**: when a configured hostname redirects to another address, the app resolves the redirect and connects to the effective host instead of failing.
2. **Built-in OpenList storage**: the [OpenList](https://github.com/OpenListTeam/OpenList) core is embedded in the app, so supported storage drivers can be added directly and browsed like local directories.
3. **Native audio playback (Gramophone-class experience)**: select audio files in local, WebDAV, FTP, SFTP, SMB or OpenList directories to play them with a same-folder queue. A **mini now-playing bar** stays at the bottom-right corner of the file list. The full player adapts to any screen form: in portrait, scrolling the queue **collapses the album art upward** to give space to the list; in landscape, a **two-pane split** shows cover/controls on the left and the queue on the right. Control buttons scale proportionally to fit any width. Immersive status-bar handling. Favorites, playback speed (0.5×–2×), sleep timer, shuffle/repeat, ±15 s seek and background playback with system media controls are all included. Playback streams from the original storage instead of copying entire remote files first.

## Main features

- **Material Design interface**: breadcrumbs, customizable colors, night mode and optional true black theme.
- **Local and root file management**: browse, copy, move, rename, delete and edit files; root access where available.
- **Archive support**: view, extract and create common compressed formats.
- **Linux-aware**: symbolic links, file permissions and SELinux context.
- **Network storages**:
  - WebDAV (`dav` / `davs`) with none, password (Basic/Digest) or access token (Bearer) authentication.
  - FTP / FTPS, SFTP and SMB.
- **OpenList cloud storages (built-in)**: add any storage driver supported by OpenList — cloud drives (115 Cloud, Aliyun Drive, Baidu Netdisk, 123 Pan, PikPak, Thunder, Quark, UC, Weiyun and more), object storages (S3, Azure Blob, B2, MinIO, Tencent COS, Alibaba OSS, Huawei OBS and more), and remote/local drivers. Each driver provides its own configuration form generated from the driver metadata (required fields marked, multi-step login flows with auto-filled tokens/verification IDs, and an online setup guide per driver); files are browsed through the embedded core's local WebDAV endpoint.
- **Redirect-aware connections**:
  - WebDAV: follows HTTP 301/302/303/307/308 redirects, including HTTPS → HTTP; preserves WebDAV methods, request bodies and query strings; discovers the real WebDAV endpoint when a front end strips the original path prefix; keeps MOVE/COPY `Destination` consistent with the effective host.
  - FTP, SFTP and SMB: probes `https://<host>/` and `http://<host>/`, follows redirects, and uses the resolved host for the protocol connection. Re-checks on every new connection so changed redirect targets are picked up.
- **Credentials**: external WebDAV can re-authenticate against the effective host after a redirect. Embedded OpenList credentials stay on the loopback endpoint and are not sent to redirected download servers.
- **Built-in audio playback (Gramophone features integrated)**: tap-to-play with same-folder queues, a persistent **mini now-playing bar**, and a full player with cover art, live tag metadata, queue management, favorites, speed control, sleep timer, shuffle and repeat. A Media3 service provides background and system media controls. Local playback retains Android content access; supported remote storages stream through their NIO2 read channels.
- **Solid foundation**: Java NIO2 file API, LiveData/ViewModel, and Linux syscalls rather than parsing `ls` output.

## Installation

### Stable package

Download the APK matching your device CPU architecture (arm64-v8a or armeabi-v7a) from the [Releases page](https://github.com/xiaoxiaojiaxing/MaterialFiles/releases) and install it on an Android device. When installing outside a store, allow installation from unknown sources for the installer you use.

The upstream project is also available on [Google Play](https://play.google.com/store/apps/details?id=me.zhanghai.android.files) and [F-Droid](https://f-droid.org/packages/me.zhanghai.android.files). Those builds do not contain this fork's redirect changes.

### Build from source

Requirements:

- JDK 21
- Android SDK Platform 37.2
- Android SDK Build-Tools 37.0.0
- NDK 30.0.16248370
- CMake 3.22.1
- Android minSdk 23 (Android 6.0+)
- Go 1.27.4 and PowerShell (`powershell` on Windows or `pwsh` on Linux/macOS) to build the embedded core.

Set `JAVA_HOME`, `ANDROID_HOME` and `sdk.dir` in `local.properties` as appropriate. From the repository root, run `pwsh -File scripts/build_openlist_aar.ps1 -Test` (or `powershell -File scripts/build_openlist_aar.ps1 -Test` on Windows). The script checks out the pinned OpenList source, applies [`scripts/openlist-embedded.patch`](scripts/openlist-embedded.patch), and writes a dual-ABI `app/libs/openlistlib.aar`. It does not overwrite an existing source directory or AAR; use `-CoreDir` and `-Output` to select new paths if needed. If using a different AAR path, pass `-PopenlistAar=/path/to/openlistlib.aar` to Gradle.

The Android code is covered by [GPL-3.0](LICENSE). The embedded OpenList core and its patch retain the [upstream AGPL-3.0 license](https://github.com/OpenListTeam/OpenList/blob/0497ee853853eff5fc0ada9f21684a990887de83/LICENSE).

Then run:

```bash
./gradlew assembleDebug
```

The architecture-specific debug APKs are written to `app/build/outputs/apk/debug/`.

Run unit tests with:

```bash
./gradlew testDebugUnitTest
```

## Usage

1. Open Material Files and grant storage access when prompted. On Android 11+, all-files access is required for full local file management.
2. Open the navigation drawer and select **Add storage**.
3. Choose the storage type:
   - **WebDAV**: enter host, port, path, protocol (`dav` or `davs`) and authentication method. For redirecting front ends, keep the hostname and path you normally use in a browser; the app resolves the redirect automatically.
   - **FTP / SFTP / SMB**: enter host, port, path/share, username and credentials. If the hostname redirects, the app connects to the resolved host while keeping the service port you configured.
   - **OpenList storage**: pick any cloud drive or object-storage driver from the list (searchable), fill in the driver's configuration form (cookies, access keys, bucket settings and so on), set a mount path and save. The storage appears in the navigation drawer and can be browsed like a local directory.
4. Tap **Connect and add**. Once connected, the storage appears in the navigation drawer and can be browsed like a local directory.

## Configuration requirements

- **Android version**: 6.0 (API 23) or newer.
- **Network access**: the device must be able to reach both the configured host and the redirect target.
- **Cleartext traffic**: WebDAV redirects to plain HTTP are supported intentionally. The app manifest permits cleartext traffic; use this only with trusted servers.
- **WebDAV authentication**:
  - None: no credentials are sent.
  - Password: Basic or Digest, depending on the server challenge.
  - Access token: sent as `Authorization: Bearer <token>` to the effective host.
- **FTP/SFTP/SMB redirect behavior**: only the host is replaced by the redirect result; the port remains the one configured for the service because the port in an HTTP redirect belongs to the HTTP front end.
- **Permissions**: network storage does not require all-files access, but local file management does on recent Android versions.

## Known limitations

- FTP, SFTP and SMB do not have native HTTP-style redirects. Their redirect support relies on an HTTP(S) front end on the same hostname.
- Authentication credentials are sent to the redirect target host. Only configure storages you trust.
- SMB DFS referrals are not implemented by this fork.

## Contributing

Contributions are welcome.

1. Fork this repository and create a topic branch from `master`.
2. Make focused changes and add or update unit tests where practical.
3. Run `./gradlew testDebugUnitTest assembleDebug` before submitting.
4. Open a pull request describing the problem, the fix and how you verified it.

Please report bugs with the storage type, Android version, app version, configured parameters (without secrets) and the exact error message. Translation improvements are welcome through the upstream Transifex project and should be sent upstream when possible.

## License

This project is licensed under the [GNU General Public License v3.0 or later](LICENSE). Upstream copyright belongs to Hai Zhang and contributors.
