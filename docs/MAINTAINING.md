# 维护指南

## 日常修改流程

1. 先确认修改属于页面、文件夹/书架、EPUB 解析、普通文件读取、输入事件、存储权限还是构建配置。
2. 阅读 [`ARCHITECTURE.md`](ARCHITECTURE.md) 对应章节，保持现有状态机、分页组件、转场原语和线程边界。
3. 修改后先运行 `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest`，再通过 `assembleRelease` 检查 R8、签名与 3 个 ABI 拆分包（`armeabi-v7a`、`arm64-v8a`、`universal`）。
4. 禁止为 `MiniRead` 修改 `MiniUI` 仓库；如需更新组件库，从 `MiniUI` Release 下载 Maven 包并校验 SHA-256 后更新 `vendor/miniui/`。
5. 在低内容页面测试空白区域横滑；在按钮/滑块/文本选择区域测试控件优先级；验证关闭系统动画时 `MiniTransitions` 立即落位。
6. 在编辑模式测试文本输入、换行（保留 Undo 栈与滚动位置）、右向左进入操作、左向右保存回目录；验证读取失败不会进入空编辑器，保存失败会保留草稿，后台回收后草稿可恢复。
7. 验证书架与文件夹层级：主页「书架」在「最近阅读」下按打开时间排序，在其余排序下置底，且可置顶/取消置顶；从书架打开/长按文档返回书架而非主页；在书架内重命名不逃回根目录；放入/移出书架迁移全部阅读进度与元信息键。
8. 验证 `.epub` 流程：从设置「导入文档」选择 `.epub` 与外部 `ACTION_VIEW` 打开 `.epub`（含多点文件名及 `application/epub+zip`）；进入章节列表并核对独立章节进度与断点续读；确认短章节同样始终显示并可用表冠调整阅读进度；点击插图超链接跳转外部应用后返回不丢失进度；确认无编辑入口；确认重命名/移动/删除同步迁移或清理全部章节键。
9. 需要触碰输入事件时，使用 OWW211 实体表冠验证，不把 `adb input roll` 当作最终证据。

## 代码约定

- 使用现有原生 View、MiniUI `0.2.0-Beta` 原语（`column`、`scroll`、`scrollPage`、`page`、`itemRow`、`textField`、`radioGroup`、`dialog`、`MiniTransitions`、`MiniDragFrame`）和 `MainActivity` 状态流，避免引入重量级第三方依赖。
- 任何磁盘读写与 ZIP/EPUB 解压放到 `executor`，通过 `mainHandler`（带 `isDestroyed`/`isFinishing` 与代次 `readerGeneration` 守卫）更新 UI。
- 不在 UI 线程读取大文档或解压 EPUB；不要把整本小说放入一个 `TextView` 或 `EditText`；滚动进度保存需防抖（打开外部插图前必须同步 `flushProgressSave()`）。
- 新增用户可见文本时，同时更新 `res/values/strings.xml` 和 `res/values-en/strings.xml`，并及时清理废弃键。
- 新增设置时使用 `SharedPreferences`，并给出合理默认值和范围。
- 高速表冠事件不要打印逐事件日志；临时调试完成后删除日志；不要把调试状态写入 `contentDescription`（改用 `tag`）。
- 代码注释只解释输入兼容、分页边界、EPUB/ZIP 安全边界等不明显原因。

## 设备回归

推荐顺序：

1. 启动主页，确认 `/storage/emulated/0/MiniRead/` 与 `/storage/emulated/0/MiniRead/BookShelf/` 自动创建及权限正常。
2. 切换深色/浅色，检查页面空白背景、无描边 `CARD` 重命名弹窗与删除确认框、水平推入/返回转场动画。
3. 测试「书架」文件夹置顶/取消置顶、4 种排序下的位置、放入/移出书架、书架内重命名与删除。
4. 导入并打开 `.epub`，测试章节列表「继续阅读」、短章/长章表冠调进度、上下章切换、内部跳链、插图外部打开与返回进度保持。
5. 从目录空白、设置空白、书架空白、章节列表空白、操作页空白测试左右滑动返回。
6. 打开小文本、Markdown 和大文本，验证文本选择、格式、分页、断点续读、编辑与内存。
7. 调整字号、表冠灵敏度，旋转实体表冠滚动阅读和编辑文本。
8. 检查：

   ```powershell
   adb shell dumpsys activity activities | Select-String "ResumedActivity"
   adb shell dumpsys meminfo mini.read
   adb logcat -b crash -t 200
   ```

## 提交前检查

- `git status` 中没有 `build/`、`.gradle/`、APK、截图、keystore 或 `keystore.properties`。
- README 与 `docs/` 中的命令、版本号和 3-APK 路径仍然有效。
- 不提交设备 serial、真实签名口令或个人路径。
- 三个 Release 拆分包均使用预期证书：

  ```bash
  for apk in app/build/outputs/apk/release/app-{armeabi-v7a,arm64-v8a,universal}-release.apk; do
    apksigner verify --verbose --print-certs "$apk"
  done
  ```
