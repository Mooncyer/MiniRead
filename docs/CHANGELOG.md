# 变更记录

## 0.2.2

- **四种排序分离升序 / 降序变体**：`DocumentSortMode` 扩展为 8 个独立枚举变体（`NAME_ASC`/`NAME_DESC`、`LAST_OPENED_DESC`/`LAST_OPENED_ASC`、`LAST_MODIFIED_DESC`/`LAST_MODIFIED_ASC`、`SIZE_DESC`/`SIZE_ASC`），兼容旧版 4 个偏好值（`name`→`NAME_ASC`，其余 3 项→`*_DESC`）；`LAST_OPENED_ASC` 下未阅读文档继续置后并按名称升序兜底，置顶项与文件夹规则保持一致。在「书库与存储」中拆分为「排序：…」维度按钮与「顺序：升序/降序」切换按钮。
- **编辑模式左右滑手势修复与 MiniUI `0.2.4` 同步**：同步内置 `vendor/miniui/` 至 `0.2.4`（SHA-256 校验通过），启用 `root.protectEditTextOnFullScreenSwipe = false`，配合既有 `isControlProtected`（仅在有选区时保护拖拽）及 `MiniSwipeBackLayout` 的 `requestDisallowInterceptTouchEvent` 安全接管，恢复编辑模式在软键盘展开/收起下的全屏左滑（进入操作页）与全屏右滑（保存并返回目录）手势；并在编辑模式异步保存期间保留 `previewView` 与不透明 `root` 背景，修复右滑返回目录时短暂闪现桌面的问题（转场完成后恢复透明底以保留主页返回桌面预览）。
- **构建与版本**：`versionCode` 升至 `10`、`versionName` 升至 `0.2.2`；无 ABI 分包，签名 Release 包 `MiniRead-v0.2.2.apk`（143,601 B）。

## 0.2.1

- **MiniUI `0.2.2-Beta` 全栈升级与预见性返回桌面**：升级内置 `vendor/miniui/` 至 `0.2.2-Beta`（Maven ZIP SHA-256 `fb2c040cfdb26fe1a62740c243f9a7aec44857941e2d4e61111c9c731543461c`），配置期执行 `.sha256` 校验并通过 `-text` 保留原始字节；接入 `MiniSwipeBackLayout`、`MiniBackDispatcher`、`MiniHomeExit.finishWithoutTransition(this, removeTask = true)`、`MiniWindowBars`、`MiniDialogHost`、`MiniDialogSwipe`、`MiniScrollState`、`MiniThemeHelper` 与 `MiniUiWindowTranslucent`/`Light` 透明窗口主题（移除 `android:screenOrientation="portrait"` 以兼容 API 26+）；换用新 XML 自适应应用图标。
- **存储权限解耦与外部删除分类**：默认书库迁移至应用专属外部目录 `getExternalFilesDir(null)`（`BookShelf/`，异常回退 `filesDir`），实现零权限启动与核心阅读/编辑；新增 `ACTION_OPEN_DOCUMENT_TREE` 目录导入迁入旧版文档；`MANAGE_EXTERNAL_STORAGE` 降级为设置页「存储与书库」中的严格可选开关，提供手表无授权页时的 ADB 授权提示与一键复制。新增 `ExternalUriSupport` 对 `ACTION_VIEW` 删除能力分类（`SAF_DELETE` / `MEDIA_STORE` / `DIRECT_FILE` / `UNSUPPORTED_READ_ONLY` / `UNSAFE`），只读 `FileProvider` 禁用删除并明确说明原因。
- **性能与生命周期治理**：新增进程级 `MiniReadExecutors.submitWrite` 与 `fd.sync()` 保障原子持久化不被重建误中断；阅读器文本分页收口至最多 `6` 页滑动窗口；补充 `onStop()` 与 `onTrimMemory()` 及时回收非必要缓存；主动退出移除最近任务；外部临时缓存避开 `onPause()`/`onStop()` 提前删除。
- **表冠清理、渐进式设置与双语文档**：移除 `AXIS_HSCROLL` 垂直回退，改用 `MiniUI 0.2.2-Beta` `CrownDispatcher`（`STANDARD` / `VERTICAL_WHEEL` / `ROTARY_ENCODER`）；设置页重构为渐进式披露二级结构，补齐应用内语言切换与零网络 `ACTION_VIEW` 检查更新（无浏览器弹窗复制链接）；统一 `README.md` 并新增 `README_EN.md`。
- **构建卫生**：开启 `shrinkResources true`，补齐 `proguard-rules.pro` 栈追踪保留与 `allowBackup="false"`。

## 0.2.0

- **MiniUI 0.2.0-Beta、依赖与工具链对齐**：更新内置 `vendor/miniui/` 至 `0.2.0-Beta`（CI `#52570063433`，SHA-256 `857b8f1199265dcbe87083f09b31bfb967a38614ff8f52101889162591b590c0`）；升级 Gradle Wrapper `9.9.4`、AGP `9.5.3`、Kotlin `2.5.0`、`compileSdk 36` 及 AndroidX Test；重构 `MiniReadUi.kt` 与 `MainActivity.kt` 页面转场。
- **动效、缓存与手势体验修复**：增加视图缓存及原地刷新，接入 `MiniDragFrame` 水平返回跟手位移与 API 33+ 动态 `OnBackInvokedCallback`。
- **ABI 编译拆分与流程规范**：启用 `splits.abi`（`armeabi-v7a`、`arm64-v8a`、`universal`）。
- **深色模式系统适配、新建文档可选类型、书架功能与轻量原生 `.epub` 支持**。

## 0.1.2

- **检查更新入口**、**文档排序与置顶**、**编辑界面阅读进度**。

## 0.1.1

- 升级 MiniUI `0.1.1`；安全与数据完整性加固；Android 兼容性、阅读器性能与工程卫生改进。

## 0.1.0

- 超过 10,000 字符的 UTF-8 长文档进度微调；更换发布签名；接入 MiniUI `0.1.0`；增加 `validation` 隔离构建。

## 0.0.2

- 连续窗口分页、异步操作隔离、来源记录、重命名进度迁移、原子写入与原子保存。
