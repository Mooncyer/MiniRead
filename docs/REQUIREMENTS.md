# 需求基线

本文用于记录当前项目目标与约束；实现细节以架构文档和当前源码为准。

## 产品

- 中文名：笔记
- English name：MiniRead
- Application ID：`mini.read`
- 当前版本：`0.2.1-Beta`（`versionCode 9`）
- 目标设备：Android 手表，主要测试 OPPO Watch 3 Pro（OWW211）

## 核心范围

- **零权限默认书库**：默认位于应用专属外部目录 `getExternalFilesDir(null)`（含 `BookShelf/` 子目录，异常回退 `filesDir`）；支持 `ACTION_OPEN_DOCUMENT` 单文件导入与 `ACTION_OPEN_DOCUMENT_TREE` 目录导入迁入旧版文档。
- **可选旧版公共目录直读**：保留 `MANAGE_EXTERNAL_STORAGE` 作为设置页「存储与书库」中的严格可选开关，用于直接访问 `/storage/emulated/0/MiniRead/`，并提供缺少系统授权页时的 ADB 授权提示与复制入口。
- 支持 `.txt`、`.md` 和 `.epub`（轻量原生零第三方依赖解析、每章独立进度、插图外链查看、不可编辑）。
- 支持系统 `ACTION_VIEW` 打开方式，按 `SAF` / `MediaStore` / `file://` / 只读 `FileProvider` 分类评估删除能力（禁止删除的提供方禁用入口并明确提示原因）。
- 支持大文本滑动窗口分页（上限 `6` 页）、断点续读、编辑（`.txt`/`.md`）、重命名、删除与新建（弹窗可选 `.txt` 或 `.md`）。
- 默认深色主题，提供浅色与「跟随系统」选项（`MiniUiWindowTranslucent`/`Light` 透明主题 + `forceDarkAllowed="false"` + 应用内中英文语言切换）。
- 接入 `MiniSwipeBackLayout`、`MiniBackDispatcher`、`MiniHomeExit`（`removeTask = true`）、`MiniDialogSwipe` 与 `MiniUI 0.2.3-Beta` `CrownDispatcher`（`STANDARD` / `VERTICAL_WHEEL` / `ROTARY_ENCODER`）。

## 平台与发布约束

- 原生 Kotlin Android，保持零多余第三方运行时依赖与零网络权限。
- `minSdk 23`，`targetSdk 30`，`compileSdk 36`。
- 移除 `android:screenOrientation="portrait"` 以兼容 API 26+ 透明窗口主题（预见性返回桌面实时预览）。
- 如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniRead-v0.2.1-Beta.apk`（无分包）或 `MiniRead-v0.2.1-Beta-armeabi-v7a.apk`（如有分包）。
- 关注手表小屏、低内存、后台空闲回收与持久化写入安全性。

## 已确定的交互规则

- 阅读页和编辑页优先使用整屏内容；普通页面空白区域均支持横滑。
- 主页左向右滑或点击标题直接退出并移除空任务栈；子页面左向右滑或系统返回退回上级，右向左滑进入设置/操作页。
- 书架 / EPUB 章节页长按及返回层级保持一致；删除需要二次确认。
- 设置页采用渐进式披露二级结构，并包含零网络 `ACTION_VIEW`「检查更新」（无浏览器弹窗提供复制链接）。

## 非目标

- 不支持 PDF、DRM 加密 EPUB 或内联图片书籍渲染。
- 不把整个大文档一次性渲染到内存。
- 不申请 `INTERNET` 权限或引入网络库。
- 不把 `adb input roll` 视作真实表冠验收方法。
