<div align="center">

# Media Downloader · 媒体下载器

**X (Twitter) / Instagram / Bluesky 图片视频下载器 — Android 原生应用**

Kotlin 2.4 · Jetpack Compose · 内嵌 yt-dlp · 代理自动优选 · 系统分享直达下载

[![Platform](https://img.shields.io/badge/platform-Android%2013%2B%20(API%2033)-3DDC84)](#)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.10-7F52FF)](#)
[![Compose](https://img.shields.io/badge/Compose-BOM%202025.11-4285F4)](#)
[![Release](https://img.shields.io/github/v/release/Sdhop-let/media-Download?label=release&color=E9573F)](https://github.com/Sdhop-let/media-Download/releases/latest)
[![Android APK](https://github.com/Sdhop-let/media-Download/actions/workflows/android-release.yml/badge.svg)](https://github.com/Sdhop-let/media-Download/actions/workflows/android-release.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

</div>

---

## 📸 应用预览

### 旧版界面预览（历史截图）

以下 `edqiu-restyle-*` 截图来自旧版界面，**不代表当前 COUI/ColorOS 风格改版后的 UI**。新界面截图将在真机/模拟器验收后更新。

| 旧版收件箱 | 旧版素材库 | 旧版设置 |
|:---:|:---:|:---:|
| ![旧版收件箱](docs/edqiu-restyle-inbox.png) | ![旧版素材库](docs/edqiu-restyle-library.png) | ![旧版设置](docs/edqiu-restyle-settings.png) |
| **旧版外观** | **旧版深色主题** | **旧版代理页** |
| ![旧版外观](docs/edqiu-restyle-appearance.png) | ![旧版深色](docs/edqiu-restyle-dark.png) | ![旧版代理](docs/edqiu-restyle-proxy.png) |

> **当前界面风格：COUI / ColorOS 原生应用体验**。当前 Android 界面按浅色蓝色设计（页面底色 `#F0F1F2`、主强调色 `#0080FF`、操作蓝 `#0066CC`），使用不透明实色表面和四项常驻底部导航；不提供深色/强调色切换。设置首页按类别手风琴组织，代理仍从底部「代理」标签进入。以上历史截图仅供查看旧版演进，不是当前视觉验收材料。

---

## ✨ 功能特性

### 平台支持

| 平台 | 单帖下载 | 主页批量 | 免登录 | 备注 |
|---|:-:|:-:|:-:|---|
| **X / Twitter** | ✅ | ⚠️ 实验性 | 单帖可 | 受限内容需 Cookie；主页批量走 syndication 接口 |
| **Instagram** | ⚠️ 实验性 | ⚠️ 实验性 | ❌ 需 Cookie | 移动 API，Cookie 会过期需重抓 |
| **Bluesky** | ✅ | ✅ | ✅ | 公共 API，视频走 getBlob 直下 |

### 核心能力

- **🔗 系统分享直达**：在任意 App 点「分享」选本应用 → 自动捕获链接 → 自动下载，全程零点击（可关闭）
- **📥 收件箱批量队列**：链接先捕获进收件箱（带作者 / 文案 / 预览图）；首页「下载」菜单提供粘贴链接、全部下载和多选下载入口；按规范链接去重，失败可重试，任务页提供取消、重试和删除
- **📚 素材库**：按时间网格 / 作者分组浏览；时间视图支持搜索、来源/媒体类型筛选、下载/发布时间排序，作者视图按素材数量排序；有统计、分页、全屏图片查看与应用内视频播放，下载完成自动刷新
- **🗑 回收站**：删除走软删，可恢复或彻底清除；文件删除失败可重试，另有残留清理兜底
- **⚡ 代理自动优选**：直连 / 手动 / 端口扫描 / Clash 配置导入（文件 · 粘贴 · URL 订阅），测速评分自动选路，周期复测自动切换；主测速源异常自动换备用源重测
- **🛡 Root 代理探测**（可选）：root 设备自动识别本机透明代理与代理内核入站并参与优选；非 root 完全静默
- **🐍 内嵌 yt-dlp 引擎**：内嵌 Python 3.12 + yt-dlp，原生提取失败自动降级重试，Cookie 自动喂入
- **🍪 浏览器容器登录**：内置 WebView 登录 X / Instagram，自动抓取 Cookie（含 HttpOnly），替代手动从开发者工具抄 Cookie
- **🔄 本地导入 / 共享目录**：扫描下载目录重登记；「同步其他目录」以共享引用模式接入任意文件夹——文件留原位、仅登记元数据，文件名 / sidecar 自动识别归并，导入时间按文件真实落盘时刻沉位
- **👁 外部目录自动监控**：登记的共享目录在应用启动与后台周期（15 分钟）自动增量同步，其他 App 新下载的素材自动入库；对方目录里被清掉的文件会在下次同步时自动解除登记，素材库与磁盘始终保持一致
- **🖼 全屏同类媒体查看器**：点击素材直接打开查看页，上下滑动只浏览图片或只浏览视频；视频双击暂停，长按查看详细操作
- **🎨 COUI / ColorOS 外观**：当前界面采用固定浅色与蓝色强调，分类设置、表单和状态控件使用实色卡片；旧版文档中提到的深浅主题切换和强调色预设不属于当前 UI
- **🔔 版本更新检测**：设置 → 关于 → 检查更新，显示 Release 更新说明并提供 APK 下载；推送 `v*` tag 自动构建 APK 并发布 GitHub Release

---

## 📥 下载与安装

- **[下载最新 APK](https://github.com/Sdhop-let/media-Download/releases/latest)**（也可从应用内：设置 → 关于 → 检查更新）
- 要求 **Android 13（API 33）及以上**
- 正式 Release application ID：`com.ed.alldownload`；Debug 预览包 ID：`com.ed.alldownload.preview`
- v1.3.1 正式包 ID 从旧版 `com.ep.donwnloader` 更名；Android 会将其作为新应用安装，不会自动迁移旧应用的数据库、设置或私有下载目录。请先保留旧版并自行备份/转移媒体，再安装新版。
- v1.3.1 使用维护者提供的 keystore 签名；其签名证书与 v1.3.0 不同。由于包名也已变更，本版作为独立新应用安装，不会接管旧版数据；之后同包名且同一 release 签名的版本可覆盖升级。
- 首次启动授予通知权限（用于后台下载进度通知）

---

## 🚀 快速上手

- **分享下载**：在 X / Instagram / Bluesky App 里点「分享」→ 选「媒体下载器」→ 自动进收件箱并开始下载
- **粘贴下载**：复制链接后打开 App（支持前台剪贴板捕获）；也可点首页「下载」→「粘贴链接」打开输入区，粘贴后捕获
- **批量下载**：点首页「下载」→「全部下载」或「多选下载」；「下载任务」状态页查看进行中、排队和历史任务
- **素材管理**：底部「素材库」默认按时间浏览，可展开顶部搜索与来源/类型筛选；切换作者分组可查看作者列表，长按素材可批量删除（回收站可恢复）
- **接入已有目录**：设置 → 素材与存储 → 同步其他目录，选中其他下载器（如 Edqiu）的保存目录即可；此后该目录会按启动/后台周期同步，无需反复手动扫描

---

## 🍪 Cookie 配置（可选，解锁受限内容）

设置 → 账号 → 「X / Twitter Cookie」或「Instagram Cookie」→ 选择**浏览器登录并自动抓取**（内置 WebView 容器，登录成功自动填入），也可手动粘贴 Cookie 文本。

> X 受限内容需要 `auth_token + ct0`；Instagram 需要 `sessionid`。Cookie 过期后重新抓取即可。

---

## ⚡ 代理配置

从底部「代理」标签进入代理页：支持直连 / 手动填入（HTTP 可选认证 / SOCKS5 无认证）/ 端口扫描 / **导入 Clash 配置**（文件、粘贴、HTTPS 公网订阅均支持，base64 订阅自动解码）。可设置自动优选及复测间隔、独立测速并查看事件日志。

> ⚠️ 加密协议节点（ss / vmess / trojan）暂不支持，导入时自动跳过。HTTP 代理的 Basic 凭据在到代理服务器的链路上不加密，只对可信代理（优先本机/局域网）使用认证；不支持带认证的 SOCKS5。

---

## 🔨 从源码构建

```powershell
# 环境要求：JDK 21 + Android SDK（API 36）+ Python 3.12（Chaquopy）；安装设备需 Android 13 / API 33+
cd android-app
$env:ANDROID_KEYSTORE_PROPERTIES = "<local path to keystore.properties>"
.\gradlew.bat :app:assembleRelease
```

- Release 产物位于 `<EP_BUILD_DIR>/outputs/apk/release/app-release.apk`；Debug 预览包位于 `<EP_BUILD_DIR>/outputs/apk/debug/app-debug.apk`。未设置时使用 `EP_BUILD_DIR` 规则选择构建目录（见下文）
- Android SDK 与应用版本配置（`minSdk` / `targetSdk` / `compileSdk`、`versionName` / `versionCode`）位于 `android-app/app/build.gradle.kts`
- 构建目录可用环境变量 `EP_BUILD_DIR` 覆盖
- Chaquopy 构建期 Python 解释器优先通过环境变量 `CHAQUOPY_BUILD_PYTHON` 指定；Windows 自动采用可用的 `D:/Python312/python.exe`，否则尝试 `python`；CI 使用 `actions/setup-python` 提供 Python 3.12
- yt-dlp 源码已随仓库直接打包，无需构建期 `pip` 安装

### 发布新版本

1. **Release 签名**：在维护者可信设备上妥善备份 release keystore；不要提交 keystore 或 `keystore.properties`。本地签名构建把 `ANDROID_KEYSTORE_PROPERTIES` 指向该属性文件。若要用 GitHub Actions 自动构建发布，需将相同密钥配置到仓库 **Settings → Secrets and variables → Actions**：
   - `ANDROID_KEYSTORE_BASE64`：keystore 文件内容的 Base64 编码
   - `ANDROID_KEYSTORE_PASSWORD`：keystore 密码
   - `ANDROID_KEY_ALIAS`：密钥别名
   - `ANDROID_KEY_PASSWORD`：密钥密码
   后续每次发布必须继续使用同一 keystore 和同一组凭据。CI 会把 keystore 解码到 runner 临时目录，通过环境变量供 Gradle release 签名配置读取并构建 `assembleRelease`；密钥缺失、无法读取或生成 APK 的签名与该 keystore 不一致时，工作流会失败，不会上传或发布 debug 签名 APK。
2. 在 `android-app/app/build.gradle.kts` 更新 `versionName`，并且**每次发布都递增 `versionCode`**；可附 `release/RELEASE_NOTES-<tag>.md`（缺省时 Release 说明自动生成）。
3. 配置全部四个 Actions signing secrets 后，推送 `v*` tag 可由 GitHub Actions 自动签名构建并发布。若 keystore 仅保存在维护者本地，不要上传密钥；应本地执行 `assembleRelease`，再把签名 APK 手动附加到对应 GitHub Release。

> **签名迁移提醒**：此前通过 CI 发布的 debug 签名 APK 不能原地转换为新的 release 签名更新；安装正式 release 版前需要卸载旧版，卸载会删除本地应用数据。之后使用同一 keystore 签名的版本可正常覆盖升级。

---

## ⚠️ 已知限制

- 内嵌 yt-dlp 通道仅提取 http 渐进式直链（HLS / DASH 自适应流跳过）
- Instagram 接口为非官方移动 API，属实验性功能，Cookie 过期需重抓
- X 主页批量依赖 syndication 接口，限流时失败；配置 Cookie 后可降级重试
- Cookie 容器登录走系统网络（不受 App 内代理控制），需系统级 VPN / 全局代理配合
- 代理仅支持 HTTP（可选 Basic 认证）/ 无认证 SOCKS5，加密协议节点（ss / vmess / trojan）需完整加密内核；Clash URL 订阅仅允许 HTTPS 公网地址
- 单个媒体文件下载上限为 2 GiB，防止异常响应耗尽设备存储

---

## 🏗 项目结构

```
android-app/   Android 应用（Kotlin + Jetpack Compose，Chaquopy 内嵌 yt-dlp）
.github/       CI：推送 v* tag 自动构建 APK 并发布 Release
release/       各版本发布说明
docs/          开发文档与界面截图
```

> 开发过程记录与设计说明见 [docs/TASKS.md](docs/TASKS.md)、[docs/HANDOFF.md](docs/HANDOFF.md) 与 [docs/UI_DESIGN.md](docs/UI_DESIGN.md)。

---

## 📄 License

[Apache License 2.0](LICENSE)
