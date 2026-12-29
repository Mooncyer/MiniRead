# MiniRead

MiniRead（中文名：笔记）是一款面向 Android 手表的小屏原生阅读器，使用 Kotlin 编写。应用以沉浸式阅读为核心，支持 `.txt`、`.md` 与轻量原生 `.epub` 文档、书架文件夹、长文分页、断点续读、编辑（`.txt`/`.md`）、OPPO Watch 表冠滚动以及中英文界面。

当前版本为 `0.2.0-Beta`，已对齐 MiniUI `0.2.0-Beta`（无描边卡片弹窗、修正退场曲线的 `MiniTransitions` 动效系统与 `MiniDragFrame` 跟手返回），提供 `armeabi-v7a`、`arm64-v8a` 与 `universal` 三个拆分安装包。正式安装包见 [GitHub Releases](https://github.com/Mooncyer/MiniRead/releases)。

## 功能

- **目录与书架**：管理公共存储中的 `/storage/emulated/0/MiniRead/` 与 `/storage/emulated/0/MiniRead/BookShelf/`（支持 Android 10 旧版外部存储及 Android 11+ 所有文件访问权限）。主页新增「书架」文件夹（可扩展二级文件夹界面），遵守「最近阅读」排序，其余排序下置底且可置顶/取消置顶；操作页支持「放入书架 / 移出书架」并自动迁移阅读进度与元信息。
- **多格式导入与打开**：从 Android 系统文件选择器导入 `.txt`、`.md`、`.epub` 文档（防路径穿越与重名冲突），也可作为对应格式的系统打开方式（含无扩展名 `content://` URI 与多点文件名 `.epub`）。
- **轻量原生 `.epub` 支持**：零新增第三方依赖实现 EPUB 2/3 解析；目录样式与其他文档一致，点按进入章节二级界面（支持「继续阅读」与已读百分比）；每章阅读进度独立且操作页**始终**显示并支持表冠调进度；支持上下章切换与内部章节跳链；不内联渲染插图，插图作为超链接经只读 `EpubImageProvider` 交由外部应用打开并预先保存进度；`.epub` 为只读（不可编辑）。
- **大文档分页与编辑**：`.txt`/`.md` 采用连续窗口分页与 350 ms 防抖进度保存；支持全屏阅读、文本选择、编辑、换行（保留 Undo 栈与滚动位置）、重命名、删除确认；外部文档「导入到笔记」按移动语义复制到应用库并在提供方支持时尝试删除源 URI。
- **表冠与进度**：消费 OPPO Watch Generic Motion `ACTION_SCROLL` 表冠事件，灵敏度可调。`.txt`/`.md`（超过 10,000 字）与编辑草稿以及全部 `.epub` 章节均可在操作页查看百分比与字数并用表冠微调跳转。
- **MiniUI `0.2.0-Beta` 交互与外观**：设置页主题使用 `radioGroup` 单选组（深色 / 浅色 / 跟随系统，完整声明 `values-night`、`forceDarkAllowed="false"`、`uiMode` 与 `force_dark_google`）；新建文档支持弹窗选择 `.txt` 或 `.md`；中英文界面；无描边 `CARD` 重命名弹窗与确认框、`MiniTransitions` 推进/滑出/淡入转场、`MiniDragFrame` 水平跟手返回及 API 33+ 预测性返回；`READER`/`EDITOR` 包裹 `MiniPage` 提供圆屏安全边距；左向右滑或系统返回退回上级，右向左滑进入设置/操作页；主页点击标题退出。

## 技术信息

| 项目 | 配置 |
| --- | --- |
| Application ID | `mini.read` |
| 版本 | `0.2.0-Beta`（`versionCode 7`） |
| 语言 | Kotlin `2.5.0`（AGP `9.5.3` / Gradle `9.9.4`） |
| 最低 Android | API 23（Android 6.0） |
| Target / Compile SDK | API 30 / API 36 |
| ABI 拆分 | `armeabi-v7a`、`arm64-v8a`、`universal`（纯 Kotlin，无原生 `.so`） |
| UI | Android 原生 View，MiniUI `0.2.0-Beta` |

## 构建

需要 JDK 17、Android SDK Platform 36 和 Android Build Tools 36.0.0。仓库包含 Gradle Wrapper（Gradle `9.9.4`，已配置可执行权限与 SHA-256 校验）：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Windows PowerShell：

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Release 构建需要本地签名配置或 GitHub Actions 加密 Secrets，产出 `armeabi-v7a`、`arm64-v8a` 与 `universal` 三个 APK；公开克隆无需 keystore 即可构建 debug 包。签名模板和发布流程见[构建与发布](docs/BUILDING.md)。不要把 keystore 或真实口令提交到 GitHub。

## 安装与运行

按设备 ABI 选择对应安装包（不确定时选 `universal`）：

```bash
adb install -r app/build/outputs/apk/release/app-arm64-v8a-release.apk
adb shell am start -n mini.read/.MainActivity
```

`0.2.0-Beta` 与 `0.1.0` / `0.1.1` / `0.1.2` 使用同一套发布签名，可直接覆盖升级。

首次使用需允许应用管理外部存储。文档目录为 `/storage/emulated/0/MiniRead/`，书架目录为 `/storage/emulated/0/MiniRead/BookShelf/`。

## 测试

仓库已配置 GitHub Actions（[`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)），在推送与 PR 时自动运行单元测试、Lint、Debug 构建、AndroidTest 编译以及（在配置 Secrets 时）3 个 ABI 拆分签名 Release APK 构建与验签。公开样例输入位于 [`test/fixtures/`](test/fixtures/)，并接入自动化单元测试 `FixturesTest` 与 `EpubParserTest`。

具体回归顺序见[维护指南](docs/MAINTAINING.md)，版本变化见[变更记录](docs/CHANGELOG.md)。OPPO Watch 表冠输入细节及验证方法见[表冠适配说明](docs/OPPO_WATCH_CROWN.md)。`adb shell input roll` 不能替代实体表冠的 `REL_WHEEL` 验收。

## 项目结构

```text
.github/workflows/  GitHub Actions CI 与签名 Release 拆分包构建
app/src/main/       Android 应用源码、Manifest 和资源（含 BookShelf 与 EPUB）
app/src/test/       JVM 单元测试（含 FixturesTest 与 EpubParserTest）
app/src/androidTest/ Android 仪器冒烟测试
assets/             项目静态设计素材
build.gradle        根 Gradle 插件配置（AGP 9.5.3 / Kotlin 2.5.0）
settings.gradle     Gradle 工程设置
gradle.properties   JVM 与 AndroidX 配置
docs/               需求、架构、构建和设备适配文档
gradle/wrapper/     Gradle Wrapper（9.9.4，含 SHA-256 校验）
test/fixtures/      可公开的小型回归样例
vendor/miniui/      固定版本的 MiniUI 0.2.0-Beta Maven 分发（含源码包、校验和与许可证）
test/local/         本地大文档样例（Git 忽略）
CONTRIBUTING.md     贡献与提交指南
```

维护者入口见[架构说明](docs/ARCHITECTURE.md)和[维护指南](docs/MAINTAINING.md)。当前版本需求见[需求基线](docs/REQUIREMENTS.md)。

## 安全与隐私

- `keystore.properties`、keystore、APK、Gradle/IDE 构建目录和本地测试截图均不应提交。
- `keystore.properties.example` 仅说明字段，不含密钥或口令。
- 默认文档保存在设备公共存储的 `MiniRead`（及 `BookShelf`）文件夹；应用不会把文档同步到网络，也不申请网络权限。

## License

本仓库许可证见 [LICENSE](LICENSE)。
