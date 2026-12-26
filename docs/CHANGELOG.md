# 变更记录

## 0.1.2

- **检查更新入口**：设置页底部新增版本号提示与「检查更新」按钮，调用系统浏览器打开 GitHub Releases（不申请网络权限，无浏览器安全兜底）。
- **文档排序与置顶**：新增 `DocumentSorting.kt`（按名称 / 最近阅读 / 最近修改 / 文件大小，按名称使用 `Collator` 支持中文拼音与英文忽略大小写），设置页点击「排序：…」直接循环切换；文档操作页新增「置顶 / 取消置顶」，多篇置顶按最新置顶时间倒序，目录显示置顶标记。`ReadingPrefKeys` 扩展 `pinned-at:` / `last-opened:` 元信息键，重命名迁移全部键、删除清除全部键、编辑保存仅重置阅读进度键。
- **编辑界面阅读进度**：新增 `TextCharacterIndex`（按 Unicode code point 计数，与 `Utf8CharacterIndex` 语义一致），编辑操作页对超过 10,000 字的实时草稿显示阅读进度并支持表冠微调预览，返回编辑页时精准跳转并保留原有 `EditText` 与 Undo 栈；同步优化阅读/编辑操作页「阅读进度」文字在矩形屏上的左右留白，与标题对齐。
- **测试**：新增 `DocumentSortingTest`，扩展 `DocumentFilesTest`（元信息键迁移与隔离）与 `ReadingProgressTest`（`TextCharacterIndex` 代理对与跨检查点映射）。

## 0.1.1

- 升级内置依赖至 MiniUI `0.1.1`（附 `-sources.jar`、校验和、`LICENSE` 与 `miniui-tokens.json`）；对齐矩形屏满宽标题留白、`75%` 图标按钮及重命名弹窗圆屏安全边距。
- **安全与数据完整性**：新增 `DocumentFiles.kt` 清洗 `_display_name`（防路径穿越、控制字符与 UTF-8 文件名超长），使用 `createNewFile()` 原子创建唯一文件；新增 `ReadingPrefKeys.migrate()` 修复重命名未迁移全部 4 个阅读进度键的问题。保留外部“导入到笔记”的移动文件（尝试删除源 URI）语义。
- **Android 兼容性与外部打开**：补齐 Android 10（API 29）外部存储权限与 `requestLegacyExternalStorage`；拆分 `ACTION_VIEW` intent-filter 支持无扩展名 `content://` `text/plain` / `text/markdown`；外部临时文件保留 `.md`/`.txt` 后缀并在冷启动和退出时自动清理；移除导入器多余的 `FLAG_GRANT_WRITE_URI_PERMISSION`。
- **阅读器、编辑与性能**：`FilePageReader` 复用单次 `RandomAccessFile` 句柄、防止畸形连续 UTF-8 字节退化为 1 字节/页并防护文件缩短；`Utf8CharacterIndex` 校验文件长度变化；抽出 `MarkdownRenderer.kt`（预编译正则、行内代码优先、`snake_case` 安全斜体、表格修复、跨页围栏追踪、`SafeUrlSpan` 无浏览器兜底）；滚动进度 350 ms 防抖；目录扫描/重命名/删除/新建均移至后台线程；保存回目录同步清旧进度；优化编辑 `TextWatcher`、保留 Undo 与滚动位置、补齐 `onSaveInstanceState`（大草稿写私有缓存）及弹窗/异步回调生命周期守卫。
- **无障碍、测试与工程卫生**：将 `readerScroll` 调试串从 `contentDescription` 迁至 `tag`；本地化新建文档默认名称；清理死代码与 5 个未使用字符串资源；接入 `test/fixtures/` 单元测试（`FixturesTest`）与 `AndroidJUnitRunner` 冒烟测试；收紧 `proguard-rules.pro` 与 `META-INF` 排除规则；补齐 `gradlew` 执行权限、SHA-256 校验、`.gitattributes`、`gradle.properties`、`.github/workflows/build-apk.yml`（含 `lintDebug`、`assembleDebugAndroidTest` 与签名 Release 构建）。
- **文档与隐私**：修正 README 编辑页手势描述及版本/架构/构建文档，并脱敏历史表冠记录中的设备 serial。

验证：`0.1.1-Beta` 签名 Release APK（与 `0.1.0` 同签名，可直接覆盖升级）已通过人工审查。

## 0.1.0

- 超过 10,000 个 Unicode 字符的 UTF-8 文档，从阅读页左滑可查看百分比以及已读／总字符数。
- 在操作页转动表冠会按设置中的灵敏度实时更新目标进度，返回阅读页时跳转；未调节时保持原位置。进度微调不影响阅读页的普通滚动。
- 更换发布签名并使用 PKCS#12 文件进行正式构建。0.0.2 无法直接覆盖安装；卸载旧版会清除应用设置和阅读进度。
- 接入项目内的 MiniUI 0.1.0 Maven 分发。目录、设置、文档操作和弹窗使用 MiniUI 组件；沉浸式阅读及原生编辑采用同一套深浅主题。
- 保持单列布局、系统文件选择器、滑动导航、表冠分发和现有分页、续读、编辑保存流程。设置和操作区可纵向滚动。
- 增加独立的 `assembleValidation` 构建，用于与旧版共存的真机回归；正式版应用 ID 和文档目录不变。

验证：16 项单元测试通过，正式 APK 已校验签名并在 OWW211 上安装启动。隔离包以注入的表冠事件验证了长文进度、两档灵敏度、首尾跳转及 10,000 字边界；未验证实体表冠。

## 0.0.2

状态：已通过 OWW211 验收。以下内容记录本版本的实现范围和验证结果。

- 目录页点左上标题可退出。
- 阅读页重写为连续窗口：向下追加下一页，向上插入上一页并补偿滚动偏移；新增 `readerWindow first/current/last/scroll` 状态用于设备验收。
- 页面变更使用异步 token 隔离，停止旧 fling，并在新布局完成后恢复滚动定位；翻到上一页定位页底，翻到下一页定位页顶。
- 操作页记录来源 `DIRECTORY`、`READER`、`EDITOR`：目录长按返回目录，阅读操作页返回原进度，编辑操作页返回草稿编辑。
- 目录文档行支持横滑；手势导航会取消子控件点击，同时保留按钮和滑块的触摸行为。
- 重命名后切换 reader 并迁移阅读进度。
- 编辑读取失败不进入空编辑器；保存采用原子写入，失败时保留草稿；保存完成后重建 reader。
- 页面挂载恢复淡入和轻微横向转场；挂载前重置旧视图状态，避免动画残留污染新页面。

后续修复和验收以当前源码、[维护回归清单](MAINTAINING.md)和设备测试记录为准。
