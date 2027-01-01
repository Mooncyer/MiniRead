# 维护指南

## 日常修改流程

1. 先确认修改属于页面、书库/书架、EPUB 解析、外部 URI 安全、表冠分发、存储策略还是构建配置。
2. 阅读 [`ARCHITECTURE.md`](ARCHITECTURE.md) 对应章节，保持状态机、分页窗口、转场原语和 `MiniReadExecutors` 线程边界。
3. 修改后运行 `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest`，再通过 `assembleRelease` 检查 R8、签名与单包输出。
4. 如需升级 `MiniUI`，从 `MiniUI` 发布归档获取 Maven 包、校验 SHA-256 后更新 `vendor/miniui/` 并保持 `.gitattributes` 的 `-text` 规则以保留原始校验字节。
5. 验证无 `MANAGE_EXTERNAL_STORAGE` 授权时默认应用专属目录可零权限启动与完整读写，同时验证设置页可选旧目录开关与 `ACTION_OPEN_DOCUMENT_TREE` 导入流程。
6. 验证外部 `ACTION_VIEW` 文档（`SAF` / `MediaStore` / 只读 `FileProvider`）的删除可用性与提示文案。
7. 验证表冠交互时使用 OWW211 实体表冠，不把 `adb input roll` 当作最终验收证据。

## 代码约定

- 使用原生 View 与 `MiniUI 0.2.3-Beta` 全栈原语（`MiniSwipeBackLayout`、`MiniBackDispatcher`、`MiniHomeExit`、`MiniWindowBars`、`MiniDialogHost`、`MiniDialogSwipe`、`MiniScrollState`、`MiniThemeHelper`、`CrownDispatcher`、`MiniTransitions`）。
- 持久化写入（保存、新建、重命名、移动、导入、删除）统一走 `MiniReadExecutors.submitWrite` 并在底层文件写入后调用 `fd.sync()`。
- 新增用户可见文本时同时更新 `app/src/strings/values/strings.xml` 和 `app/src/strings/values-en/strings.xml`（构建期 `packStrings` 打包进 `assets/s.bin` 并生成 `S.kt`；`res/values*/strings.xml` 仅保留 `app_name`）。
- 不要引入 `INTERNET` 权限、网络库或多余第三方运行时依赖；不要重新加回 `android:screenOrientation`（会与透明窗口主题冲突崩溃）。

## 设备回归

1. 在未授予 `MANAGE_EXTERNAL_STORAGE` 的状态下启动主页，确认直接进入默认专属书库（无强制跳转授权页）。
2. 打开设置二级子页：外观（深/浅/跟随系统）、表冠与交互（模式与灵敏度）、语言（跟随系统/中文/英文）、存储与书库（可选旧目录开关与 ADB 提示复制）、关于与更新（检查更新无浏览器兜底）。
3. 从主页左边缘右滑测试预见性返回桌面，并检查最近任务列表确认空任务已移除。
4. 测试书架、`.txt`/`.md` 滑动窗口分页与编辑、`.epub` 章节进度与插图外链。
5. 检查：

   ```powershell
   adb shell dumpsys activity activities | Select-String "ResumedActivity"
   adb shell dumpsys meminfo mini.read
   adb logcat -b crash -t 200
   ```

## 提交前检查

- `git status` 中没有 `build/`、`.gradle/`、APK、截图、keystore 或 `keystore.properties`。
- `aapt2 dump permissions` 确认无 `INTERNET` 权限。
- Release 安装包通过 `apksigner verify --verbose --print-certs` 校验。如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniRead-v0.2.1-Beta.apk`（无分包）或 `MiniRead-v0.2.1-Beta-armeabi-v7a.apk`（如有分包）。
