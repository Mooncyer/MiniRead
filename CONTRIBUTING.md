# 贡献指南

感谢帮助改进 MiniRead。提交变更前，请阅读 [`README.md`](README.md) 和 [`docs/MAINTAINING.md`](docs/MAINTAINING.md)。

## 提交变更

- 一个变更集中解决一个问题，并说明设备、Android 版本和复现步骤。
- 用户可见文本同步维护中文和英文资源。
- 禁止在本仓库的 PR 中修改外部 `MiniUI` 仓库；升级组件库请通过 Release 分发包更新 `vendor/miniui/`。
- 影响文件读取、书架、EPUB、滚动、权限或返回手势时，说明大文档和手表小屏的回归结果。
- 不提交 `build/`、Gradle 缓存、APK、设备截图、个人测试文档、keystore 或真实签名配置。

## 本地验证

Linux / macOS（JDK 17、Android SDK 36）：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Windows PowerShell：

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

如已配置私有签名 keystore，可额外运行（生成单个 `app-release.apk`；如无必要，不再提供 ABI 分包；APK 文件命名应形如 `MiniRead-v0.2.1-Beta.apk`（无分包）或 `MiniRead-v0.2.1-Beta-armeabi-v7a.apk`（如有分包））：

```bash
./gradlew assembleRelease
```

推送与 PR 会自动触发 [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)。Debug 构建不需要 keystore。Release 构建与签名配置见 [`docs/BUILDING.md`](docs/BUILDING.md)。

## Issue 报告

请提供：

- 设备型号、Android 版本和应用版本。
- 页面状态及触发步骤。
- 预期结果与实际结果。
- 相关 `logcat` 输出；提交前请删除个人路径、文档内容、URI、令牌和其他隐私数据。

表冠问题请注明是否用实体表冠复现。`adb input roll` 不能替代 OWW211 的真实 `REL_WHEEL` 输入。
