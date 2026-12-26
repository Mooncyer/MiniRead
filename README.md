# MiniRead

MiniRead（中文名：笔记）是一款面向 Android 手表的小屏原生阅读器，使用 Kotlin 编写。应用以沉浸式阅读为核心，支持 `.txt` 和 `.md` 文档、长文分页、断点续读、编辑、OPPO Watch 表冠滚动以及中英文界面。

当前版本为 `0.1.2`，使用 MiniUI `0.1.1` 界面，支持文档排序与置顶、设置页检查更新跳转以及阅读/编辑双模式长文字符进度与表冠跳转。正式安装包见 [GitHub Releases](https://github.com/Mooncyer/MiniRead/releases)。

## 功能

- 管理公共存储中的 `/storage/emulated/0/MiniRead/` 文档目录（支持 Android 10 旧版外部存储及 Android 11+ 所有文件访问权限）。
- 从 Android 系统文件选择器导入 `.txt`、`.md` 文档（防路径穿越与重名冲突），也可作为文本/Markdown 文件的打开方式（支持不带扩展名的 `content://` URI，保留 `.md` 渲染并清理临时缓存）。
- 阅读页采用连续窗口：同时保留相邻文本页，向下追加下一页，向上插入上一页并按新布局补偿滚动偏移；接缝不会通过整页替换处理。
- 滚动进度按 350 ms 防抖保存（抬手/暂停/切页立即落盘）；页面变更使用异步代次 token 隔离旧结果，并在新布局后恢复定位。
- 支持全屏阅读、文本选择、编辑、换行（保留 Undo 栈与滚动位置）、重命名、删除确认；外部文档“导入到笔记”按移动语义复制到应用库并在提供方支持时尝试删除源 URI。
- 文档重命名在后台执行，切换到新的 reader，并迁移全部阅读进度键。
- 编辑读取失败时不会进入空编辑器；保存采用后台原子写入，失败时保留草稿；未保存草稿在后台回收时写入私有缓存以规避 Binder 大小限制。
- 在 OPPO Watch 上消费 Generic Motion `ACTION_SCROLL` 表冠事件，并提供可调灵敏度。
- 超过 10,000 个 Unicode 字符的文档，从阅读页或编辑页左滑均可查看百分比和已读／总字符数（编辑页基于实时草稿统计）。转动表冠预览目标位置，返回时跳转（编辑页保留撤销栈）。
- 支持文档排序（按名称 / 最近阅读 / 最近修改 / 文件大小，中文拼音与英文忽略大小写自然排序）与文档置顶 / 取消置顶，重命名自动迁移置顶与最近阅读记录，编辑保存不丢失置顶状态。
- 设置页底部提供当前版本提示与「检查更新」按钮，点击跳转系统浏览器打开 Releases 页面（不申请网络权限）。
- 深色/浅色主题；中文、英文界面（含新建文档默认名称）。
- 左向右滑动返回，右向左滑动进入页面操作；目录文档行也支持横滑，横滑导航会取消子控件点击但保留按钮和滑块触摸；编辑页左向右保存并返回目录，右向左显示编辑操作（文本已选中时避免误触发）。
- 操作页记录来源 `DIRECTORY`、`READER`、`EDITOR`：目录长按返回目录，阅读操作页未调节时返回原进度，调节后跳转至选定位置；编辑操作页返回草稿编辑。
- 目录页点左上标题退出；页面切换保留淡入和轻微横向转场，同时在页面挂载时重置旧视图状态。

## 技术信息

| 项目 | 配置 |
| --- | --- |
| Application ID | `mini.read` |
| 版本 | `0.1.2`（`versionCode 5`） |
| 语言 | Kotlin |
| 最低 Android | API 23（Android 6.0） |
| Target SDK | API 30（Android 11） |
| ABI | `armeabi-v7a`、`arm64-v8a` |
| UI | Android 原生 View，MiniUI 0.1.1 |

## 构建

需要 JDK 17、Android SDK Platform 35 和 Android Build Tools。仓库包含 Gradle Wrapper（已配置可执行权限与 SHA-256 校验）：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Windows PowerShell：

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Release 构建需要本地签名配置或 GitHub Actions 加密 Secrets；公开克隆无需 keystore 即可构建 debug 包。签名模板和发布流程见[构建与发布](docs/BUILDING.md)。不要把 keystore 或真实口令提交到 GitHub。

## 安装与运行

安装 debug 包：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n mini.read/.MainActivity
```

`0.1.2` 与 `0.1.0` / `0.1.1` 使用同一套发布签名，可直接覆盖升级；从 `0.0.2` 升级仍需先备份文档并卸载旧版（卸载会清除旧版应用设置和阅读进度）。

首次使用需允许应用管理外部存储。文档目录为 `/storage/emulated/0/MiniRead/`。Android 11+ 上应用会引导用户授予“管理所有文件”访问权限；系统文件选择器打开文档使用 SAF 授权。

## 测试

仓库已配置 GitHub Actions（[`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)），在推送与 PR 时自动运行单元测试、Lint、Debug 构建、AndroidTest 编译以及（在配置 Secrets 时）签名 Release APK 构建校验。公开样例输入位于 [`test/fixtures/`](test/fixtures/)，并已接入自动化单元测试 `FixturesTest`。大体积或私人测试文档放在被 Git 忽略的 `test/local/`；不要在未确认再分发许可前上传整本文档。建议真机回归至少覆盖：

- 目录、设置、深浅主题、文件导入，以及点左上标题退出。
- `.md` 语法渲染（含跨页代码块、行内代码、链接无浏览器兜底）与 `.txt` 长文分页；多字节 UTF-8、畸形连续字节、任意断点反向翻页和断点续读。
- 快速连续翻页、页面变更期间旧异步结果隔离、新布局后的滚动定位。
- 目录文档行横滑、阅读/编辑/操作页的来源返回语义，以及横滑取消子控件点击但不破坏按钮、滑块和文本选择。
- 编辑读取失败、原子写保存失败保留草稿、后台回收草稿恢复、保存完成重建 reader，以及重命名后 reader 和阅读进度迁移。
- 外部 `ACTION_VIEW` 打开 `content://` 无扩展名 `.md`/`.txt` 文档与移动导入。
- 表冠滚动、灵敏度范围以及连续快速旋转。
- `adb logcat -b crash` 中无应用崩溃。

具体回归顺序见[维护指南](docs/MAINTAINING.md)，版本变化见[变更记录](docs/CHANGELOG.md)。OPPO Watch 表冠输入细节及验证方法见[表冠适配说明](docs/OPPO_WATCH_CROWN.md)。`adb shell input roll` 不能替代实体表冠的 `REL_WHEEL` 验收。

## 项目结构

```text
.github/workflows/  GitHub Actions CI 与签名 Release 构建
app/src/main/       Android 应用源码、Manifest 和资源
app/src/test/       JVM 单元测试（含 test/fixtures 回归）
app/src/androidTest/ Android 仪器冒烟测试
assets/             项目静态设计素材
build.gradle        根 Gradle 插件配置
settings.gradle     Gradle 工程设置
gradle.properties   JVM 与 AndroidX 配置
docs/               需求、架构、构建和设备适配文档
gradle/wrapper/     Gradle Wrapper（含 SHA-256 校验）
test/fixtures/      可公开的小型回归样例
vendor/miniui/      固定版本的 MiniUI 0.1.1 Maven 分发（含源码包、校验和与许可证）
test/local/         本地大文档样例（Git 忽略）
CONTRIBUTING.md     贡献与提交指南
```

维护者入口见[架构说明](docs/ARCHITECTURE.md)和[维护指南](docs/MAINTAINING.md)。当前版本需求见[需求基线](docs/REQUIREMENTS.md)。

## 安全与隐私

- `keystore.properties`、keystore、APK、Gradle/IDE 构建目录和本地测试截图均不应提交。
- `keystore.properties.example` 仅说明字段，不含密钥或口令。
- 默认文档保存在设备公共存储的 MiniRead 文件夹；应用不会把文档同步到网络。

## License

本仓库许可证见 [LICENSE](LICENSE)。
