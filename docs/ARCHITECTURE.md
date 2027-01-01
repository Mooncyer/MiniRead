# 架构说明

## 模块边界

应用使用原生 Android View 和单 Activity 管理页面及交互，界面基于固定版本 MiniUI `0.2.2-Beta` 全栈框架（`vendor/miniui/`），核心模块位于 `app/src/main/java/mini/read/`：

- **MainActivity**：管理目录/书架、设置二级子页、EPUB 章节列表、阅读与操作页状态机；接入 `MiniSwipeBackLayout`、`MiniBackDispatcher`、`MiniHomeExit.finishWithoutTransition(this, removeTask = true)`、`MiniWindowBars`、`MiniDialogHost`、`MiniDialogSwipe`、`MiniScrollState`、`MiniThemeHelper`（`wrapLocaleContext` / `wrapWidgetContext`）与 `CrownDispatcher`；控制 `READER` 文本分页滑动窗口上限（`maxLoadedTextPages = 6`），并在 `onStop()` / `onTrimMemory()` 及时回收非必要视图与缓存。
- **MiniReadExecutors**：进程级单线程 `fileIo` 执行器与 `activeWrites` 计数器，统一承载保存、新建、重命名、移动、导入、删除等持久化写入，避免 Activity 重建或销毁误中断原子操作。
- **ExternalUriSupport**：校验传入 `ACTION_VIEW` / `ACTION_OPEN_DOCUMENT` URI 安全性（拦截带 authority 或指向私有目录的 `file://`），并将删除能力分类为 `SAF_DELETE`、`MEDIA_STORE`、`DIRECT_FILE`、`UNSUPPORTED_READ_ONLY` 与 `UNSAFE`，支持 `DocumentsContract.deleteDocument()`。
- **MiniReadUi**：对接 MiniUI `0.2.2-Beta` 的 `column()`、`scroll()`、`header()`、`readerPage()`、`itemRow()`、`settingsEntryRow()`、`textField()`、`radioGroup()` 与无描边 `CARD` `dialog()`，统一通过 `attachSwipe()` 接入弹窗右滑关闭。
- **DocumentFiles / ReadingPrefKeys / DocumentSorting**：文件名清洗、原子唯一文件创建（`fd.sync()`）、安全移动、统一排序及普通/EPUB 章节偏好键迁移与清理。
- **EpubBook / EpubParser / EpubChapterParser / EpubZip / EpubRenderer / EpubImageProvider**：零第三方依赖 EPUB 2/3 解析、流式 XHTML 分块与只读插图导出 `ContentProvider`（`${applicationId}.epubimages`）。
- **FilePageReader / Utf8CharacterIndex / TextCharacterIndex / MarkdownRenderer**：约 12 KiB UTF-8 随机访问分页、Unicode code-point 进度索引及跨页围栏 Markdown 渲染。

## 页面与导航

页面状态包含 `DIRECTORY`、`SETTINGS`（及渐进式二级子页）、`EPUB_CHAPTERS`、`READER`、`ACTIONS`：

- 主页 `DIRECTORY` 左向右滑（预见性返回桌面透明预览）或点标题退出并调用 `removeTask = true`；子页左向右滑或系统返回退回上级。
- 设置页拆分为二级分组（外观、表冠与交互、语言、存储与书库、关于与更新），「检查更新」走零网络 `ACTION_VIEW` + `CATEGORY_BROWSABLE` 并在无浏览器时弹窗提供复制链接。
- `MiniTransitions` 驱动页面推进/退出/淡入；沉浸式状态栏与软键盘弹出延迟至转场 `onEnd`。

## 存储与权限

- **默认书库**：`getExternalFilesDir(null)`（内建 `BookShelf/`，不可用时回退 `filesDir`），在 Android 6–16 上零权限即可完整读写。
- **目录与文件导入**：支持 `ACTION_OPEN_DOCUMENT` 单文件导入与 `ACTION_OPEN_DOCUMENT_TREE` 目录导入迁入旧版文档。
- **可选旧目录直读**：保留 `MANAGE_EXTERNAL_STORAGE` 作为设置页可选开关，启用且已授权时可直读 `/storage/emulated/0/MiniRead/`；无系统授权页的手表支持复制 `adb shell appops set mini.read MANAGE_EXTERNAL_STORAGE allow` 授权命令。
- 外部临时文件与插图缓存仅在安全时机（非 `onPause()`/`onStop()` 跳转外链期间）清理。
