# 质感文件增强版（Material Files Enhanced）

[English](README.md)

[![Release](https://img.shields.io/github/v/release/xiaoxiaojiaxing/Material-Files-Enhanced)](https://github.com/xiaoxiaojiaxing/Material-Files-Enhanced/releases) [![License](https://img.shields.io/github/license/zhanghai/MaterialFiles?color=blue)](LICENSE)

**质感文件增强版（Material Files Enhanced）** 源自 Hai Zhang 的开源项目 [Material Files（zhanghai/MaterialFiles）](https://github.com/zhanghai/MaterialFiles)。本项目最初复刻自该仓库，由增强版维护者单独维护，保留原有的 Material Design 文件管理体验，并提供网络存储增强、内置 OpenList、中文界面与内置音频播放。

## 关于

Material Files 是一款开源的 Material Design Android 文件管理器。它以简洁、一致的界面管理本地文件、Root 权限文件、压缩包和网络存储。

本项目提供三项主要增强能力：

1. **重定向感知的网络存储**：当配置的主机名只是转发到另一个地址的前端时，应用会解析重定向并连接到实际生效的主机，而不是直接失败。这对于位于域名前端或重定向服务之后的自托管服务尤其有用。
2. **内置 OpenList 存储**：应用内嵌 [OpenList](https://github.com/OpenListTeam/OpenList) 核心，支持的驱动可直接从“添加存储空间”对话框配置，并像本地目录一样浏览。
3. **内置音频播放器**：使用 [FoedusProgramme/Gramophone](https://github.com/FoedusProgramme/Gramophone) 项目的部分代码实现应用内播放。在本地、WebDAV、FTP、SFTP、SMB 与 OpenList 目录选择音频文件即可播放；文件列表底部常驻**缩小的正在播放控件条**（封面/曲名/播放暂停/下一首，点按展开全屏）。播放页整合留声机式能力：内嵌封面与标签元数据、队列管理（点歌/长按移除/清空）、收藏、倍速（0.5×–2×）、定时关闭、随机/循环（单曲/列表）、±15 秒、进度拖动、后台播放与系统媒体控制。播放时从源存储流式读取，不需要先把整首远程音频复制到本地。

## 主要功能

- **Material Design 界面**：面包屑导航、可自定义颜色、夜间模式以及可选的纯黑主题。
- **本地与 Root 文件管理**：浏览、复制、移动、重命名、删除和编辑文件；在可用时支持 Root 权限。
- **压缩包支持**：查看、提取和创建常见的压缩格式。
- **Linux 友好**：支持符号链接、文件权限和 SELinux 上下文。
- **网络存储**：
  - WebDAV（`dav` / `davs`），支持无验证、密码（Basic/Digest）或访问令牌（Bearer）认证。
  - FTP / FTPS、SFTP 和 SMB。
- **OpenList 云存储（内置）**：可添加 OpenList 支持的任意存储驱动——网盘（115 云、阿里云盘、百度网盘、123 盘、PikPak、迅雷、夸克、UC、微云等）、对象存储（S3、Azure Blob、B2、MinIO、腾讯云 COS、阿里云 OSS、华为云 OBS 等）以及远程/本地驱动。每个驱动提供由驱动元数据生成的专属配置表单（必填项红星标记、多步登录时自动生成并回填令牌/验证 ID、可在线查看对应驱动的官方添加教程）；文件通过内嵌核心的本地 WebDAV 端点浏览。
- **重定向感知连接**：
  - WebDAV：跟随 HTTP 301/302/303/307/308 重定向，包括 HTTPS → HTTP；保留 WebDAV 方法、请求体和查询字符串；当前端剥离原始路径前缀时，自动发现真实的 WebDAV 端点；使 MOVE/COPY 的 `Destination` 与实际生效主机保持一致。
  - FTP、SFTP 和 SMB：探测 `https://<host>/` 和 `http://<host>/`，跟随重定向，并将解析出的主机用于协议连接。每次新建连接时都会重新检测，以便捕获变更后的重定向目标。
- **凭据处理**：外部 WebDAV 跳转后可能在目标主机重新认证。内置 OpenList 的凭据仅用于本机回环端点，不会转发给跳转后的下载服务器。
- **音频播放（内置，留声机功能整合）**：点击音频即播、同目录自动组队列；底部**迷你播放条**可随时控制。全屏播放页自适应多形态屏幕：竖屏下滑队列时**专辑图自动向上收缩**让出空间，横屏自动切换**左右分栏**（左封面/控制、右队列）；控制按钮等比排布适配任意宽度；状态栏沉浸式处理。支持封面提取、实时标签元数据、队列管理、收藏、倍速、定时关闭、随机与循环。停止播放会隐藏迷你播放条，但保留队列；暂停时仍可从迷你播放条继续。Media3 后台服务提供锁屏和通知媒体控制；本机保留 Android 内容访问，支持的远端存储通过 NIO2 只读通道流式读取。
- **坚实的技术基础**：Java NIO2 文件 API、LiveData/ViewModel，以及 Linux 系统调用（而非解析 `ls` 输出）。

## 安装

### 稳定安装包

从 [Releases 页面](https://github.com/xiaoxiaojiaxing/Material-Files-Enhanced/releases) 下载与你设备 CPU 架构对应的 APK（arm64-v8a 或 armeabi-v7a），并安装到 Android 设备。在应用商店之外安装时，请为所用安装器允许安装未知来源应用。

上游项目也发布于 [Google Play](https://play.google.com/store/apps/details?id=me.zhanghai.android.files) 和 [F-Droid](https://f-droid.org/packages/me.zhanghai.android.files)。上游安装包不包含本项目的增强功能。

### 从源代码构建

环境要求：

- JDK 21
- Android SDK Platform 37.2
- Android SDK Build-Tools 37.0.0
- NDK 30.0.16248370
- CMake 3.22.1
- Android minSdk 23（Android 6.0 及以上）
- Go 1.27.4 和 PowerShell（Windows 可用 `powershell`，Linux/macOS 用 `pwsh`），用于构建内置核心。

设置 `JAVA_HOME`、`ANDROID_HOME`，并在 `local.properties` 中指定 `sdk.dir`。在仓库根目录执行 `pwsh -File scripts/build_openlist_aar.ps1 -Test`（Windows 也可用 `powershell -File scripts/build_openlist_aar.ps1 -Test`）。脚本检出固定的 OpenList 上游源码，应用 [`scripts/openlist-embedded.patch`](scripts/openlist-embedded.patch)，生成双 ABI 的 `app/libs/openlistlib.aar`。脚本不覆盖已有源码目录或 AAR；如需重新生成，可用 `-CoreDir` 和 `-Output` 指定新路径。使用其他 AAR 路径时，向 Gradle 传入 `-PopenlistAar=/path/to/openlistlib.aar`。

Android 源码采用 [GPL-3.0](LICENSE)，内置 OpenList 核心及其补丁保留[上游 AGPL-3.0 许可](https://github.com/OpenListTeam/OpenList/blob/0497ee853853eff5fc0ada9f21684a990887de83/LICENSE)。

然后运行：

```bash
./gradlew assembleDebug
```

分架构的调试 APK 输出到 `app/build/outputs/apk/debug/`。

运行单元测试：

```bash
./gradlew testDebugUnitTest
```

## 使用方法

1. 打开 Material Files，按提示授予存储权限。在 Android 11 及以上，完整的本地文件管理需要"所有文件访问"权限。
2. 打开导航抽屉，选择 **添加存储**。
3. 选择存储类型：
   - **WebDAV**：填写主机、端口、路径、协议（`dav` 或 `davs`）和验证方式。对于会重定向的前端，保留你在浏览器中常用的主机名和路径即可，应用会自动解析重定向。
   - **FTP / SFTP / SMB**：填写主机、端口、路径/共享名、用户名和凭据。若主机名存在重定向，应用会连接到解析出的主机，同时保留你配置的服务端口。
   - **OpenList 存储**：从列表（可搜索）中选择任意网盘或对象存储驱动，填写该驱动的配置表单（Cookie、访问密钥、存储桶设置等），设置挂载路径并保存。存储会出现在导航抽屉中，可以像本地目录一样浏览。
4. 点击 **连接并添加**。连接成功后，存储会出现在导航抽屉中，可以像本地目录一样浏览。

## 配置要求

- **Android 版本**：6.0（API 23）或更高。
- **网络访问**：设备必须能够同时访问配置的主机和重定向目标。
- **明文流量**：WebDAV 重定向到纯 HTTP 属于有意支持的行为。应用清单允许明文流量；请仅对可信服务器使用。
- **WebDAV 认证**：
  - 无：不发送凭据。
  - 密码：Basic 或 Digest，取决于服务器的质询方式。
  - 访问令牌：以 `Authorization: Bearer <token>` 的形式发送到实际生效的主机。
- **FTP/SFTP/SMB 的重定向行为**：仅将主机替换为重定向结果；端口保持为你配置的服务端口，因为 HTTP 重定向中的端口属于 HTTP 前端。
- **权限**：网络存储不需要"所有文件访问"权限，但新版 Android 上的本地文件管理需要。

## 已知限制

- FTP、SFTP 和 SMB 没有原生的 HTTP 式重定向。它们的重定向支持依赖同一主机名上的 HTTP(S) 前端。
- 认证凭据会被发送到重定向目标主机。请只配置你信任的存储。
- 本项目未实现 SMB DFS 引用。

## 贡献

欢迎贡献代码。

1. Fork 本仓库，并从 `master` 创建主题分支。
2. 做出聚焦的修改，并在可行时添加或更新单元测试。
3. 提交前运行 `./gradlew testDebugUnitTest assembleDebug`。
4. 发起 Pull Request，说明问题、修复方式以及你是如何验证的。

报告问题时，请提供存储类型、Android 版本、应用版本、配置参数（不含密钥）以及确切的错误信息。翻译改进欢迎通过上游 Transifex 项目进行，并应尽可能提交给上游。

## 许可证

本项目采用 [GNU General Public License v3.0 或更高版本](LICENSE) 许可。上游版权归 Hai Zhang 及贡献者所有。
