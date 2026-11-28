# 架构说明

## 模块边界

当前应用规模较小，核心实现集中在 `app/src/main/java/mini/read/MainActivity.kt`，使用原生 Android View 和 Activity 管理页面及交互，界面使用固定版本 MiniUI 组件。

- **MainActivity**：管理目录、设置、阅读、文档操作等页面状态；处理系统文件打开、权限、主题、手势、Generic Motion 表冠事件及编辑保存。
- **MiniReadUi**：将 MiniUI 的深浅主题、页容器、标题、文档行、按钮、滑块和确认框接入手表页面；编辑器和阅读文本仍是 Android 原生控件。分页、文件操作、手势和表冠分发仍由应用拥有。
- **FilePageReader**：独立的随机访问文件读取器，按约 12 KiB UTF-8 窗口读取文本，优先在换行边界切页；打开断点时生成到目标页的页起点索引，后续按显式页起点读取。
- **Markdown 渲染**：在当前窗口内将常见 Markdown 块/行内语法转换为 Android `Spannable`，不对整本文件构造 DOM 或一次性渲染。
- **SwipeFrameLayout / SwipeEditText**：分别提供非编辑页面和编辑器上的横滑识别；Activity 级分发负责空白区域的横滑路由。
- **SharedPreferences**：存储主题、阅读字号、表冠灵敏度、每个文档的字节偏移和页内滚动比例。

## 页面与导航

页面状态为 `DIRECTORY`、`SETTINGS`、`READER`、`ACTIONS`；操作页额外记录入口来源 `DIRECTORY`、`READER`、`EDITOR`，因此目录长按后的返回不会落入旧阅读页。

- 目录 → 点文档 → 阅读。
- 目录右向左 → 设置；设置左向右 → 目录。
- 阅读右向左 → 当前文档操作；操作页左向右 → 阅读。
- 编辑右向左 → 编辑操作（退出编辑、换行）。
- 编辑左向右 → 保存草稿并返回目录。
- 横滑识别优先处理明显水平位移；按钮和 SeekBar 起始触摸交给控件，空白区由 Activity 兜底。

## 大文档与断点续读

`FilePageReader` 使用文件字节偏移分页。阅读页一次保留前后相邻页，向下滚动到窗口底部时追加下一页，向上滚动到窗口顶部时插入上一页并按新增内容高度补偿 `scrollY`，因此接缝不依赖整页替换。打开保存断点时，后台从文件开头推进到目标页并建立页起点列表；UI 线程只接收当前窗口文本；磁盘读取在线程池中完成。页面更新带有页面代次 token，旧异步结果会被丢弃。若修改分页窗口、编码或换行处理，需验证 UTF-8 多字节边界和相邻页拼接不会丢字或重复。

编辑模式当前有 4 MB 文件上限，因为 `EditText` 使用内存中的可编辑文本；大文档仍可阅读但不会被整体载入编辑器。

## 表冠事件

OWW211 的 `pixart_pat9125` 在 Linux 输入层报告 `EV_REL / REL_WHEEL`。Activity 对 `ACTION_SCROLL` 依次读取 `AXIS_VSCROLL`、`AXIS_SCROLL`、`AXIS_HSCROLL`，按设置灵敏度做小数累积，再将像素增量滚动到当前阅读 `ScrollView` 或编辑 `ScrollView`，并消费事件避免进入 OPPO 不兼容 RSB 路径。

`adb shell input roll` 不是设备实体表冠的等价模拟。硬件验收应旋转实体表冠，并同时观察 `adb shell getevent -lt /dev/input/event2` 与应用崩溃日志。

## 存储与权限

- 应用库目录：`/storage/emulated/0/MiniRead/`。
- Android 11 目标版本需要用户授予管理所有文件访问权限才能操作公共目录。
- 外部文件通过 `ACTION_VIEW` / SAF URI 读取；导入时复制到应用库，并在提供方支持的情况下尝试删除源 URI。
- 不要把文档内容、URI 权限或签名秘密写入日志。
