# 架构说明

## 模块边界

当前应用使用原生 Android View 和 Activity 管理页面及交互，界面基于固定版本 MiniUI `0.2.0-Beta` 组件（`vendor/miniui/`），核心模块位于 `app/src/main/java/mini/read/`：

- **MainActivity**：管理目录/文件夹、设置、EPUB 章节列表、阅读与操作页状态机；维护 `DIRECTORY`、`EPUB_CHAPTERS`、EPUB/TXT 阅读器与编辑器的轻量视图缓存及原地刷新，避免返回空白闪切；处理系统文件打开、存储权限、深色/浅色/跟随系统主题（`uiMode` 实时监听）、新建 `.txt`/`.md` 选择框、`MiniDragFrame` 水平返回跟手拖拽、API 33+ 动态 `OnBackInvokedCallback`、Generic Motion 表冠事件、生命周期草稿保存、异步编辑保存与 `MiniTransitions` 页面转场。
- **MiniReadUi**：对接 MiniUI `0.2.0-Beta` 的 `column()`、`scroll()`、`header()`（原生截断与 `onTitleClick` 水波纹）、`readerPage()`（`MiniPage` 圆屏安全边距容器）、`itemRow()`（书架图标行）、`textField()`、`radioGroup()`（主题单选组）与无描边 `CARD` `dialog()`（重命名弹窗、新建文档类型选择框与系统合成器窗口动画），并在矩形屏上维持标题 `spaceMd` 左右留白对齐；按当前主题显式包裹 `AppTheme.DarkWidgets` / `AppTheme.LightWidgets` 以兼容系统 `uiMode` 与应用内手动主题分离。
- **DocumentFiles / ReadingPrefKeys / DocumentSorting**：提供 `.txt`/`.md`/`.epub` 文件名清洗、原子唯一文件创建、目录间安全移动（`moveFileToDirectory`）、文件夹与文档统一排序（`LAST_OPENED` 下文件夹参与排序，其余模式未置顶文件夹置底，置顶优先），以及普通文档键与动态 EPUB 章节键（`\u0000` 分隔）的批量迁移与删除清理。
- **EpubBook / EpubParser / EpubChapterParser / EpubZip**：零第三方依赖的纯 Kotlin EPUB 2/3 解析器与流式 XHTML 词法分析器。无外部 DTD/XXE 风险，容忍未闭合 HTML 标签并解码常用命名与数字实体；校验 ZIP 路径防穿越与解压体积上限；识别 DRM（同时允许无害的字体混淆）；将章节正文按约 12 KiB 段落边界分块并统计精确 Unicode code-point 总数；插图（`<img>` 及 SVG `<image>`）转换为可点击占位超链接，避免在手表内存内解码位图。
- **EpubRenderer / EpubImageProvider**：将解析后的 `EpubChunk` 渲染为带样式与 `CallbackSpan` / `SafeUrlSpan` 的 `SpannableStringBuilder`；通过约 60 行只读 `ContentProvider`（authority 为 `${applicationId}.epubimages`）安全导出单张缓存插图给外部应用查看，零新增 `androidx.core` 依赖。
- **FilePageReader / Utf8CharacterIndex / TextCharacterIndex**：针对 `.txt`/`.md` 的随机访问分页读取器（约 12 KiB UTF-8 窗口、跨页围栏追踪、单句柄复用）与 Unicode code-point 进度索引。
- **MarkdownRenderer / MarkdownParser**：预编译正则，行内代码优先分词，`snake_case` 安全斜体，跨页围栏追踪，`SafeUrlSpan` 无浏览器兜底。
- **SharedPreferences**：存储主题、阅读字号、表冠灵敏度、文档/文件夹置顶与最近打开时间、普通文档偏移/比例，以及 EPUB 上次阅读章节与各章独立字数/字符偏移。

## 页面与导航

页面状态为 `DIRECTORY`、`SETTINGS`、`EPUB_CHAPTERS`、`READER`、`ACTIONS`；操作页记录入口来源 `DIRECTORY`、`EPUB_CHAPTERS`、`READER`、`EDITOR`，并以 `actionTargetFolder` 区分文件夹长按操作（仅允许置顶/取消置顶）。

- 主页 `DIRECTORY`（`/MiniRead`）→ 点按「书架」→ 二级文件夹 `DIRECTORY`（`/MiniRead/BookShelf`）；左向右滑/返回/点标题回主页。
- 主页 / 书架 → 点按 `.txt`/`.md` → `READER`；点按 `.epub` → `EPUB_CHAPTERS` → 点按章节 → `READER`。
- 主页右向左 → `SETTINGS`；`SETTINGS` 左向右 → 主页。
- `EPUB_CHAPTERS` 右向左 → 图书操作页（置顶、放入/移出书架、重命名、删除；无编辑；外部 `.epub` 仅「导入到笔记」）。
- `READER`（`.txt`/`.md`）右向左 → 文档操作页；编辑右向左 → 编辑操作页；编辑左向右 → 原子保存草稿并返回当前目录。
- `READER`（EPUB 章节）右向左 → 章节操作页（始终显示阅读进度并支持表冠调进度、上下章切换、置顶、放入/移出书架、重命名、删除；无编辑）。
- 页面转场统一由 `mountPage()` 委托给 MiniUI `0.2.0-Beta` `MiniTransitions.pushHorizontal()`、`popHorizontal()`、`swapContent()` 与 `enterFadeSlide()`（自动尊重系统动画开关、清理重叠过渡残留并修正 Z 序；冷启动/授权/恢复/主题切换走 `NONE`）；沉浸式状态栏与软键盘弹出延迟至转场 `onEnd` 执行；`activeScrollView` 直接指向当前页面滚动视图，防止转场期间表冠误滚旧页面。

## 断点续读与进度

- `.txt`/`.md`：沿用 `FilePageReader` 连续窗口分页与 10,000 字以上操作页进度微调。
- `.epub`：以 `(epubPath, chapterHref)` 独立保存字符偏移 `epub-ch-char` 与章节总字数 `epub-ch-total`（使章节列表 O(1) 展示各章进度百分比而无需解压整书）；任何 `totalCharacters > 0` 的章节在操作页**始终**展示并支持表冠调节进度；跳转外部插图查看器前强制同步 `flushProgressSave()`。

## 存储与权限

- 应用库目录：`/storage/emulated/0/MiniRead/`，书架目录：`/storage/emulated/0/MiniRead/BookShelf/`（验证包位于 `MiniRead-validation/`）。
- Android 6–10（API 23–29）请求读写存储权限并启用 `requestLegacyExternalStorage="true"`；Android 11+ 引导授予管理所有文件访问权限。
- `ACTION_VIEW` 注册 `.txt`、`.md` 与 `.epub`（`application/epub+zip` 及含多点文件名的 `*/*` + `pathPattern` 过滤器）；「导入文档」包含 `application/epub+zip` 与 `application/octet-stream`（导入阶段严格校验扩展名）。
- 外部临时文件（`opened_*.{txt,md,epub}`）与插图缓存（`cacheDir/epub_images/`）仅在 `isFinishing` 或冷启动清理，避免跳转到外部图片查看器时缓存被提前删除。
