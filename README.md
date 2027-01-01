# MiniRead

[![CI](https://github.com/Mooncyer/MiniRead/actions/workflows/build-apk.yml/badge.svg)](https://github.com/Mooncyer/MiniRead/actions/workflows/build-apk.yml)
[![License: AGPL-3.0-only](https://img.shields.io/badge/License-AGPL--3.0--only-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Mooncyer/MiniRead?display_name=tag)](https://github.com/Mooncyer/MiniRead/releases)

MiniRead（中文名：笔记）是一款专为 Android 智能手表设计的轻量原生阅读器，基于 [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI) 全栈框架构建，支持 `.txt`、`.md` 与轻量原生 `.epub` 文档、书架文件夹、长文分页、断点续读、编辑（`.txt`/`.md`）、表冠滚动及中英文界面。

[English README](README_EN.md) · [架构说明](docs/ARCHITECTURE.md) · [构建与发布](docs/BUILDING.md) · [变更记录](docs/CHANGELOG.md)

## 核心特性

- **零权限默认启动与书架管理**：默认书库位于应用专属外部目录（`getExternalFilesDir(null)` 及 `BookShelf/` 子目录，异常回退 `filesDir`），无需任何存储权限即可完整读写与断电安全落盘；支持 `ACTION_OPEN_DOCUMENT` 单文件与 `ACTION_OPEN_DOCUMENT_TREE` 目录导入迁入旧版文档。
- **可选全盘旧目录直读**：保留 `MANAGE_EXTERNAL_STORAGE` 作为设置页「存储与书库」中的严格可选开关，用于直接访问 `/storage/emulated/0/MiniRead/`；部分手表系统缺少授权页面，届时可按提示通过 ADB 授予。
- **轻量原生 `.epub` 支持**：零第三方运行时依赖解析 EPUB 2/3（防路径穿越、解压限额、DRM 校验）；章节列表独立显示已读百分比与「继续阅读」，每章支持表冠微调进度、上下章切换与内部跳链；插图以超链接经只读 `EpubImageProvider` 交由外部应用查看。
- **大文档分页、编辑与外部打开删除评估**：`.txt`/`.md` 采用约 12 KiB UTF-8 连续窗口分页与滑动窗口页数上限（`6` 页）、350 ms 防抖进度保存及 `fd.sync()` 原子写入；外部 `ACTION_VIEW` 文档保存于临时缓存避免切换中断，并按 `SAF` / `MediaStore` / `file://` / 只读 `FileProvider` 分类决定删除入口可用性。
- **手表全栈框架与预见性返回桌面**：接入 `MiniSwipeBackLayout`、`MiniBackDispatcher`、`MiniHomeExit`（退出时同步移除空任务）、`MiniDialogSwipe`、`MiniWindowBars`、`MiniDialogHost`、`MiniScrollState` 与透明窗口主题（移除固定竖屏锁以兼容 API 26+ 透明预览）；换用新 XML 自适应应用图标。
- **表冠适配与渐进式设置页**：移除旧版 `AXIS_HSCROLL` 回退，统一采用 `MiniUI 0.2.3-Beta` 的 `CrownDispatcher`（`STANDARD` / `VERTICAL_WHEEL` / `ROTARY_ENCODER`）；设置页规范化为二级渐进式结构，整合应用内语言切换与零网络 `ACTION_VIEW` 检查更新（无浏览器弹窗复制链接）。
- **生命周期与内存治理**：持久化写入收口至进程级单线程 `MiniReadExecutors.submitWrite`（防止重建误中断）；补充 `onStop()` 与 `onTrimMemory()` 回收非必要视图与页缓存，保留活动写入任务。

## 下载与安装

请前往 [GitHub Releases](https://github.com/Mooncyer/MiniRead/releases/latest) 下载正式签名安装包与 `SHA256SUMS.txt`（纯 Kotlin 无 `.so` 原生库；如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniRead-v0.2.1-Beta.apk`（无分包）或 `MiniRead-v0.2.1-Beta-armeabi-v7a.apk`（如有分包））：

```bash
sha256sum -c SHA256SUMS.txt
adb install -r MiniRead-v0.2.1-Beta.apk
```

`0.2.1-Beta` 与 `0.1.x` / `0.2.0` 使用同一发布签名，可直接覆盖升级。

若需要在无系统授权页面的手表上开启可选旧目录 `/storage/emulated/0/MiniRead/` 直读，可通过 ADB 授予：

```bash
adb shell appops set mini.read MANAGE_EXTERNAL_STORAGE allow
```

## 权限与隐私

- **零联网**：不申请 `INTERNET` 权限，文档全程本地保存，无广告、无遥测；「检查更新」仅通过系统浏览器打开 Releases 地址。
- **默认零存储权限启动**：应用专属目录无需权限即可阅读、编辑与管理书架。
- `MANAGE_EXTERNAL_STORAGE`（仅可选旧目录直读）、`READ_EXTERNAL_STORAGE`（`maxSdkVersion=32`）、`WRITE_EXTERNAL_STORAGE`（`maxSdkVersion=29`）均不作为核心启动门槛。

## 技术栈与环境要求

| 项目 | 配置 |
| --- | --- |
| Application ID | `mini.read` |
| 版本 | `0.2.1-Beta`（`versionCode=9`） |
| UI 框架 | [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI)（本地 Maven + SHA-256 校验） |
| 最低 / 目标 / 编译 SDK | API 23 / API 30 / API 36 |
| ABI | 纯 Kotlin（无 `.so`，单包发布） |
| 工具链 | Kotlin `2.5.0`、AGP `9.5.3`、Gradle `9.9.4`、JDK 17+ |

## 从源码构建

`vendor/miniui/` 已内置 `MiniUI 0.2.3-Beta` 本地 Maven 仓库并在 Gradle 配置期执行 `.sha256` 校验（`.gitattributes` 对该目录禁用行尾转换以保留原始校验字节）：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Windows PowerShell 可用 `gradlew.bat` 替代 `./gradlew`。Release 构建（含 `validation` 隔离测试包说明）见[构建与发布](docs/BUILDING.md)。

## 目录结构

| 目录 | 用途 |
| --- | --- |
| [`app/src/main/`](app/src/main/) | Kotlin 原生 View 应用源码、Manifest、EPUB/Markdown 解析与 XML 自适应图标 |
| [`app/src/test/`](app/src/test/) | 46 项 JVM 单元测试（文件安全、排序、EPUB 解析、分页、Markdown、进度索引） |
| [`app/src/androidTest/`](app/src/androidTest/) | 4 项 Android 仪器冒烟测试 |
| [`vendor/miniui/`](vendor/miniui/) | 固定版本的 MiniUI 0.2.3-Beta 本地 Maven 仓库与校验文件 |
| [`docs/`](docs/) | 需求、架构、构建、维护与表冠适配说明 |

## 许可证

采用 [GNU Affero 通用公共许可证第 3 版](LICENSE)（`AGPL-3.0-only`）。界面框架采用 [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI)（`AGPL-3.0-only`）。
