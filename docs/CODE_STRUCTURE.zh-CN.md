# 质感文件增强版 · 代码结构分析

> 覆盖范围：MaterialFiles（原版，zhanghai/MaterialFiles）+ 本分支增强（WebDAV 重定向、OpenList 内嵌引擎、内置音频播放）。
> 本文档为代码结构参考，先讲整体分层，再讲每层职责与关键文件。

---

## 1. 总体架构

```
┌───────────────────────────────────────────────────────────────┐
│  UI 层（app/.../filelist, storage, settings, ui, viewer...）    │
│  Activity/Fragment + ViewModel + LiveData/StateFlow            │
├───────────────────────────────────────────────────────────────┤
│  领域层（app/.../file, fileaction, filejob, navigation）        │
│  文件操作、异步任务、导航状态                                    │
├───────────────────────────────────────────────────────────────┤
│  存储抽象层（app/.../storage/Storage.kt 体系）                  │
│  OpenListStorage / WebDavServer / FtpServer / SmbServer / ...  │
├───────────────────────────────────────────────────────────────┤
│  文件系统 Provider 层（app/.../provider/*，Java NIO2 SPI）      │
│  local/linux/root/document/content/archive/                    │
│  webdav/ftp/sftp/smb/remote/…                                 │
├───────────────────────────────────────────────────────────────┤
│  网络/系统层                                                   │
│  dav4jvm（WebDAV）、SMBJ、SSHJ、Apache FtpServer、JNI syscall   │
├───────────────────────────────────────────────────────────────┤
│  内嵌 OpenList 核心（Go → gomobile AAR，openlistlib.*）         │
│  87 存储驱动 + 回环 WebDAV 端点（127.0.0.1:15244）              │
└───────────────────────────────────────────────────────────────┘
```

核心设计：**一切存储皆 Path**。不管是本地文件、SMB 还是 115 云盘，对上层 filelist 都是 `java8.nio.file.Path`，通过 NIO2 FileSystemProvider 统一读写。

---

## 2. 包结构逐层说明

### 2.1 app/（应用骨架）
| 包 | 职责 | 关键文件 |
|----|------|---------|
| `app/` | Application、初始化、Activity 基类 | `AppInitializers.kt`（OpenList 预热入口）、`AppActivity.kt` |
| `about/` | 关于页 | `AboutFragment.kt`（原作者/分支作者卡片） |
| `settings/` | 类型化偏好存储 | `Settings.kt`（`STORAGES` 等 SettingLiveData）、`ParcelValueSettingLiveData` |
| `theme/` `ui/` | 主题、通用控件 | `UnfilteredArrayAdapter`、`CoordinatorAppBarLayout` |
| `util/` | 扩展函数工具箱 | `ContextExtensions.getColorByAttr`、`ActionState` |

### 2.2 storage/（存储配置层，本分支增强重点）
每个「存储后端」一个配置实体 + 一套编辑 UI：

- **基类**：`Storage.kt` —— `id/customName/path/iconRes`，实现 Parcelable，被 `Settings.STORAGES`（Parcel）持久化。
- **原版存储**：`WebDavServer`、`FtpServer`、`SftpServer`、`SmbServer`、`DeviceStorage`、`DocumentTree`、`CloudSubdirectory`…
- **本分支新增**：
  - `OpenListStorage.kt` —— OpenList 驱动存储实体。`path` 指向核心回环 WebDAV 的 `dav/<mountPath>`，复用原版 WebDAV Provider，零新增文件系统代码。
  - `AddOpenListStorageActivity/Fragment.kt` —— 驱动选择页（87 驱动、中英搜索、ActivityResultContract 流程）。
  - `EditOpenListStorageActivity/Fragment/ViewModel.kt` —— 动态表单（由驱动元数据生成）、保存回写自动生成字段、必填校验、教程入口。
- **`Storages.kt`** —— 存储列表的增删改（写回 `Settings.STORAGES`）。

### 2.3 provider/（文件系统 Provider 层，最大子系统，251 文件）
Java NIO2 SPI：每种后端实现 `FileSystemProvider/FileSystem/Path/DirectoryStream/...`。

| 子包 | 后端 | 依赖 |
|------|------|------|
| `local/` `linux/` `root/` | 本机文件、Linux syscall（JNI `hiddenapi.c`/liblinux） | libc |
| `content/` `document/` | MediaStore、SAF | Android API |
| `archive/` | 压缩包（zip/7z/tar…） | commons-compress 等 |
| `webdav/` | WebDAV（**OpenList 文件访问也走这里**） | dav4jvm |
| `ftp/` `sftp/` `smb/` | FTP/SFTP/SMB | Apache FtpServer/SSHJ/SMBJ |
| `remote/` | 跨进程（客户端进程 → 服务进程）Binder | AIDL |
| `common/` | 通用实现基类（`FileSystemObject`、`AttributeView`…） | — |

**重定向感知补丁**（本分支）：外部 WebDAV 使用 `webdav/client/WebDavRedirectInterceptor.kt` 发现真实端点，并维持 MOVE/COPY `Destination` 一致性；FTP/SFTP/SMB 使用 `HostRedirectResolver.kt` 在客户端探测主机重定向。自 v1.5.3 起，内置 OpenList 由 `Client` 依据 `WebDavServerAuthenticator` 识别并直连回环端点，不做外部 WebDAV 的 HEAD/GET 端点探测；`EmbeddedOpenListRedirectInterceptor` 只允许 GET/HEAD 跟随下载地址，保留 Range 且不携带回环认证请求头。属性查询（PROPFIND）和写操作不会重放到下载地址。

### 2.4 filelist/、fileaction/、filejob/、fileproperties/（文件管理 UI）

- 列表缩略图显式标记为独立请求；Coil 在 IO 调度器读取和解码，限流覆盖整个执行链，远端最多并发两项、内置 OpenList 最多一项。同一文件版本和尺寸的并发请求串行进入 Coil，以复用成功结果；失败退避 15 秒，记录最多 256 项。停止或回收视图时由 Coil 取消请求。
- WebDAV（包括内置 OpenList）、FTP、SFTP 仅给具有写入意图的字节通道注册修改通知；只读通道关闭不会触发目录观察器。实际写入仍正常通知文件列表。
- `filelist/`：文件列表页（面包屑、多选、排序、搜索入口）。
- `fileaction/`：剪切/复制/删除/压缩等动作。
- `filejob/`：异步任务（复制进度、通知栏）。
- `viewer/`：内置查看器（图片、文本、MIME 打开逻辑）。

### 2.5 navigation/、ftpserver/
导航抽屉数据源（存储条目、书签、应用入口）；内置 FTP 服务器（对外共享）。

### 2.6 audio/（本地与远端音频）

文件列表的迷你播放条与新增菜单分别测量并贴近底部。展开菜单时隐藏迷你条容器而不解绑媒体控制器；菜单关闭后，播放或暂停中的队列可继续显示。`AudioPlayerActivity` 的停止按钮执行暂停、停止和回到当前曲目起点，取消睡眠定时，保留队列；停止后的 `STATE_IDLE` 隐藏迷你条，在播放页重新播放时会先调用 `prepare()`。横屏工具栏将停止、收藏和清空队列放在同一行。

`AdaptiveAudioLoadControl` 使用列表中已有的文件大小和 Media3 解封装后得到的时长，不为起播另开元数据探测。平均数据率不高于 64 KiB/s 时，初次起播阈值取曲目时长的 1/80，限制在 0.3–1 秒；较高数据率或时长/大小未知时沿用 1 秒。判定考虑播放速度，真正的再缓冲仍用原 3 秒恢复策略，本机和直播交给 Media3 默认规则。WebDAV 播放 MP3 的专用只读通道首段为 128 KiB，随后逐步增至 1 MiB；其他格式及一般文件读取不改分段策略。

迷你播放条和横屏播放页通过 `colorAudioMiniPlayerSurface`、`colorAudioPlayerDivider` 取得卡片背景和分隔线颜色。经典 Material Components 与 Material 3 各自在基础主题中提供映射，避免关闭「质感设计 3」重建界面时解析到未定义的 Material 3 色彩属性。
`AudioPlayback` 从 `FileItem.path` 判断本机来源，队列经 MediaSession 交给 `AudioPlaybackService`。非本机来源由服务转换成内部播放 URI；原内容 URI 仍用于歌词、封面、元数据和收藏。

`RoutingAudioDataSource` 将本机交给原 Media3 数据源。远端通过 `RemoteAudioDataSource` 读取：WebDAV（包括 OpenList）、FTP、SFTP、SMB 使用各自可定位的只读通道，其余内容提供器继续用 Android 内容 URI。只读 WebDAV 不发用于探测写能力的 `OPTIONS`，写通道仍保留该请求。新增窗口每个打开源最多 256 KiB、惰性分配、无磁盘缓存；Media3 另有按音频轨道计算的采样缓冲及网络加载重试。拖动、切歌、清空队列和服务释放时，由 Media3 关闭不再使用的数据源、回收读取窗口和底层通道，并尽力取消在途读取。

WebDAV 通道检查 `206 Content-Range` 的偏移和长度，只有 `416` 提供 `bytes */N` 且请求偏移不小于 `N` 时才视为 EOF。内置 OpenList 将上游读取名额暂时耗尽映射为 `503`（`Retry-After: 1`），不把已通过本地范围校验的上游 `416` 当作本地文件尾。内置端点的同源范围请求只在 `503` 且 `Retry-After` 为 1–2 秒时重试相同范围，最多两次；外部 WebDAV 与下载跳转目标不适用此重试。重试及跳转共用单次范围读取的 15 秒预算。中断读取或取消已发出的预读时，通道会取消活动的 HTTP 请求或提前结束重试等待。播放器对内部远端 URI 的零字节 `UnrecognizedInputFormatException` 额外等待 500 ms 重试一次，其他错误沿用 Media3 策略。

远端封面和标签使用 Media3 当前曲目的实时元数据，播放页和迷你条不再用 `MediaMetadataRetriever` 重开同一个网络文件；未播放的远端队列项先显示文件名。本机仍保留独立标签读取。

歌词读取使用与播放分开的通道：已知网络协议采用独立的顺序流；本机与其他内容提供器沿用 `ContentResolver`。`AudioPlayerActivity` 先读同名 LRC（最多 256 Ki 字符），再由 `EmbeddedLyrics` 读取音频头（最多 256 KiB）；切歌或关闭播放器界面会取消旧歌词任务，并拒绝显示过期结果。

---

## 3. OpenList 内嵌引擎（本分支核心改造）

### 3.1 数据流
```
用户填表 → EditOpenListStorageViewModel.save()
        → OpenListApi.upsertStorage(JSON)          [Kotlin → gomobile 绑定]
        → openlistlib.UpsertStorage()              [Go: op.CreateStorage/UpdateStorage]
        → driver.Init() 生成字段（令牌/验证ID）→ MustSaveDriverStorage 入库(SQLite)
        → 返回完整记录 JSON → 表单原地刷新
文件浏览 → OpenListStorage.path = webdav://127.0.0.1:15244/dav/<mount>
        → 原版 WebDAV Provider（Basic 认证 admin/生成密码）
        → 核心回环 WebDAV（internal/bootstrap 的 net/http + server/webdav.Handler）
        → internal/op + internal/fs → 各云盘驱动 API
```

### 3.2 Go 侧（openlist-core-src/openlistlib/）
| 文件 | 职责 |
|------|------|
| `runtime.go` | 生命周期：init/start/shutdown、事件回调、状态、JWT |
| `server.go` | 启动选项解析（local 模式） |
| `drivers.go` | `drivers.go` blank-import 全量注册 87 驱动；DriverNamesJson/DriverInfoJson |
| `storage.go` | UpsertStorage/DeleteStorage/SyncStorages（返回驱动处理后记录） |
| `settings.go` | 管理员密码设置（已去 cmd 依赖） |
| `admin.go` `common.go` | 管理令牌、日志桥（原绑定层） |
| `internal/bootstrap/run.go` | **逻辑层精简**：剥离 gin/S3/FTP/SFTP/QUIC/检索/多数据库，仅保留 LoadStorages+TaskManager+回环 WebDAV |

自 v1.5.4 起，`openlistlib/admin.go` 仅为旧版默认内置管理员补齐缺失的 WebDAV 管理位，使经授权的 `PUT` 能进入存储驱动。`OPTIONS` 不再跳过 Basic 认证和用户上下文注入；`server/webdav/webdav.go` 显式设置无正文响应的 HTTP 200，并返回 `DAV` / `Allow` 头。WebDAV 的可定位字节通道仍要求 `206 Partial Content`。内置阿里云盘开放平台的 Range GET 不再跳往签名下载端，而是复用驱动代理；若上游返回完整 `200`，驱动按请求偏移截取字节，由回环 WebDAV 返回 `206` 和 `Content-Range`。普通下载及其他挂载的策略不变。对于不支持 Range 的上游，较大偏移仍可能增加读取耗时。

### 3.3 Kotlin 侧（app/.../openlist/）
| 文件 | 职责 |
|------|------|
| `OpenListRuntime.kt` | 核心单例：init/start、配置生成（config.json/jwt/密码）、日志桥 |
| `OpenListApi.kt` | 绑定调用封装（驱动清单/元数据/upsert/delete/sync） |
| `OpenListModels.kt` | DriverInfo/DriverItem 数据模型 |
| `OpenListI18n.kt` | 87 驱动名 + 150+ 字段 + 选项值中文映射 |
| `OpenListDocs.kt` | 驱动名 → doc.oplist.org.cn 教程页 slug 映射 |
| `OpenListGuideActivity.kt` | 教程 WebView（运行时加载，保持内容最新） |

---

## 4. 构建与产物

- **Gradle**：`app/build.gradle` —— minSdk 23 / target 36，abiFilters（当前 arm64-v8a + armeabi-v7a），release 开 R8+资源收缩，proguard 保护 `openlistlib.**`/storage 模型（Parcel 持久化类名不可混淆）。
- **AAR**：`scripts/build_openlist_aar.ps1` 固定上游 OpenList 提交与 `golang.org/x/mobile` 版本，应用同目录的 `openlist-embedded.patch`（AGPL-3.0 核心源码及测试改动）。脚本用 Go、NDK 和 JDK 生成双 ABI AAR；生成产物不入库。Gradle 默认读取 `app/libs/openlistlib.aar`，也可用 `-PopenlistAar=/path/to/openlistlib.aar` 显式指定。
- **原生**：`app/src/main/jni/hiddenapi.c`（hidden API 访问）+ CMake，全 ABI 通用。

---

## 5. 已知边界与风险

1. **Storage 持久化用 Parcel**：新增 Storage 子类/字段必须 `@Parcelize` + 保持类名（R8 keepnames 已配）。
2. **OpenList 核心单端口**：127.0.0.1:15244 固定（可从 runtimeStatus 读回）；多实例需端口协商。
3. **Provider 注册在 `FileSystemProviders.kt`**：新协议需在此注册 SPI。
4. **viewer/MIME 打开逻辑**：目前内置（图片/文本/压缩/音频）。
5. **进程模型**：`provider/remote/` 允许 Provider 跨进程（root 文件服务使用）。
