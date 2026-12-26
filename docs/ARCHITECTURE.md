# 架构说明

## 模块边界

当前应用使用原生 Android View 和 Activity 管理页面及交互，界面基于固定版本 MiniUI `0.1.1` 组件，核心模块位于 `app/src/main/java/mini/read/`：

- **MainActivity**：管理目录、设置、阅读、文档操作等页面状态；处理系统文件打开、权限、主题、手势、Generic Motion 表冠事件、生命周期草稿保存与异步编辑保存。
- **MiniReadUi**：将 MiniUI `0.1.1` 的深浅主题、页容器、标题（补充矩形屏水平留白与截断）、文档行、按钮、滑块和确认框接入手表页面；重命名弹窗同步对齐圆屏安全留白。
- **DocumentFiles / ReadingPrefKeys / DocumentSorting**：提供文件名清洗（防路径穿越、控制字符与字节超限）、原子唯一文件创建、外部临时文件扩展名保留、4 种文档排序与置顶规则（`Collator` 自然排序），以及阅读进度键与元信息键（置顶/最近打开）的分离清理和重命名迁移。
- **FilePageReader / Utf8CharacterIndex / TextCharacterIndex**：随机访问文件读取器，单次操作复用 `RandomAccessFile` 句柄，按约 12 KiB UTF-8 窗口读取并优先在换行边界切页，避免畸形连续字节退化为 1 字节/页；UTF-8 字符索引在查询前校验文件长度未变化；`TextCharacterIndex` 为 `<= 4 MB` 内存编辑草稿提供带检查点的 Unicode code-point 映射。
- **MarkdownRenderer / MarkdownParser**：预编译正则，行内代码优先分词，`snake_case` 安全斜体，支持 ```` ``` ```` 与 `~~~` 跨页围栏追踪，使用 `SafeUrlSpan` 捕获无浏览器设备的 `ActivityNotFoundException`。
- **SharedPreferences**：存储主题、阅读字号、表冠灵敏度、每个文档的字节偏移和页内滚动比例（滚动期间 350 ms 防抖，抬手/暂停/切页立即落盘）。

## 页面与导航

页面状态为 `DIRECTORY`、`SETTINGS`、`READER`、`ACTIONS`；操作页额外记录入口来源 `DIRECTORY`、`READER`、`EDITOR`，因此目录长按后的返回不会落入旧阅读页。

- 目录 → 点文档 → 阅读。
- 目录右向左 → 设置；设置左向右 → 目录。
- 阅读右向左 → 当前文档操作；操作页左向右 → 阅读。
- 编辑右向左 → 编辑操作（退出编辑、换行；返回时保留 `EditText` 与 Undo 栈）。
- 编辑左向右 → 原子保存草稿并返回目录（编辑态已有文本选中时不抢占横滑）。
- Activity 级 `dispatchTouchEvent` 统一处理空白区与文档行横滑；忽略 `INVISIBLE`/`GONE` 控件，保留按钮和滑块触摸。

## 大文档与断点续读

`FilePageReader` 使用文件字节偏移分页。阅读页一次保留前后相邻页，向下滚动到窗口底部时追加下一页，向上滚动到窗口顶部时插入上一页并在 `OnPreDrawListener` 中按新增内容高度补偿 `scrollY`，因此接缝不依赖整页替换。打开保存断点时，后台单句柄推进到目标页并建立页起点列表；UI 线程只接收当前窗口文本；磁盘读写在 `executor` 线程池中完成。页面切换通过新建/替换 `ScrollView` 与 `readerGeneration` 代次 token 隔离旧异步结果。诊断状态 `readerWindow first/current/last/scroll` 写在 `readerScroll.tag` 中，避免污染 TalkBack 的 `contentDescription`。

编辑模式当前有 4 MB 文件上限，因为 `EditText` 使用内存中的可编辑文本；大文档仍可阅读但不会被整体载入编辑器。Activity 回收时未保存草稿写入私有 `cacheDir/editor_draft.tmp`，规避 Binder `1 MB` 事务上限。

## 表冠事件

OWW211 的 `pixart_pat9125` 在 Linux 输入层报告 `EV_REL / REL_WHEEL`。Activity 对 `ACTION_SCROLL` 依次读取 `AXIS_VSCROLL`、`AXIS_SCROLL`、`AXIS_HSCROLL`，按设置灵敏度做小数累积，再将像素增量滚动到当前阅读 `ScrollView` 或编辑 `ScrollView`，并消费事件避免进入 OPPO 不兼容 RSB 路径。

`adb shell input roll` 不是设备实体表冠的等价模拟。硬件验收应旋转实体表冠，并同时观察 `adb shell getevent -lt /dev/input/event2` 与应用崩溃日志。

## 存储与权限

- 应用库目录：`/storage/emulated/0/MiniRead/`。
- Android 6–10（API 23–29）请求读写存储权限并启用 `requestLegacyExternalStorage="true"`；Android 11+ 目标版本引导用户授予管理所有文件访问权限。
- 外部文件通过 `ACTION_VIEW`（拆分 `text/plain`、`text/markdown`、`text/x-markdown` 与 `pathPattern` 过滤器）读取，临时文件保留 `.md`/`.txt` 后缀并在退出或冷启动时清理；导入时复制到应用库，并在提供方支持的情况下尝试删除源 URI（移动文件语义）。
- 不要把文档内容、URI 权限或签名秘密写入日志。
