# 构建与发布

## 环境要求

- JDK 17
- Android SDK Platform 35
- Android Build Tools 35.0.0 或兼容版本
- Gradle 使用仓库内 Wrapper（Gradle 8.13，已配置 `distributionSha256Sum` 校验与可执行权限）

本项目使用 Android Gradle Plugin `8.1.0`、Kotlin Gradle Plugin `1.9.20`，与 MiniUI `0.1.1` 的消费者矩阵保持一致；`gradle.properties` 中设置 `android.suppressUnsupportedCompileSdk=35` 以避免 AGP 8.1 对 `compileSdk 35` 的提示刷屏。插件类路径在根目录 `build.gradle` 中声明，仓库配置位于 `settings.gradle`，应用与测试依赖位于 `app/build.gradle`。

MiniUI `0.1.1` 来自项目作者提供的 Maven 分发包，对应 [MiniUI v0.1.1 源码](https://github.com/Mooncyer/MiniUI/tree/v0.1.1)（commit `4cdf7d06b29375a5ef138d420dceae04b43985a2`），采用 `AGPL-3.0-only` 许可证。固定版本的 AAR、JAR、源码包（`-sources.jar`）、校验和、POM、模块元数据、Token JSON 与 `LICENSE` 均位于 [`vendor/miniui/`](../vendor/miniui/)，仅从该本地仓库解析 `mini.ui`。

## 常用任务

Debug 构建、Lint 与测试不依赖私有签名文件，适合克隆后快速检查：

Linux / macOS：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Windows PowerShell：

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Release 构建只有在本地配置 PKCS#12 文件及其凭据（或在 GitHub Actions 中配置 Secrets）后才会继续：

```bash
./gradlew assembleRelease
```

APK 输出位置：

- Debug：`app/build/outputs/apk/debug/app-debug.apk`
- Release：`app/build/outputs/apk/release/app-release.apk`

这些构建产物均由 `.gitignore` 排除，不要提交到源码仓库。

## Release 签名

1. 将发布 keystore 放在安全的本地位置，不要放入 Git 仓库。
2. 从模板创建本地配置：

   ```powershell
   Copy-Item keystore.properties.example keystore.properties
   ```

3. 将 `storeFile` 指向本地 `personal-android.p12`，填写 `storePassword` 和 `keyAlias`。如果私钥密码与密钥库密码相同，可以省略 `keyPassword`。也可以由本机或 CI 注入 `MINIREAD_SIGNING_STORE_FILE`、`MINIREAD_SIGNING_STORE_PASSWORD`、`MINIREAD_SIGNING_KEY_ALIAS` 和可选的 `MINIREAD_SIGNING_KEY_PASSWORD`；设置环境变量路径后，不会混用旧的本地配置。
4. GitHub Actions（[`.github/workflows/build-apk.yml`](../.github/workflows/build-apk.yml)）使用以下加密 Secrets：`MINIREAD_SIGNING_STORE_BASE64`（`.p12` 的 Base64 内容）、`MINIREAD_SIGNING_STORE_PASSWORD`、`MINIREAD_SIGNING_KEY_ALIAS`、`MINIREAD_SIGNING_KEY_PASSWORD`。运行期间解码到 `$RUNNER_TEMP`，任务结束时无论成败均会删除。
5. 构建并校验：

   ```powershell
   .\gradlew.bat assembleRelease
   $apk = ".\app\build\outputs\apk\release\app-release.apk"
   apksigner verify --verbose --print-certs $apk
   ```

`keystore.properties` 和 keystore 已列入忽略规则。不要在 README、Issue、日志或提交中粘贴真实口令、私钥或签名文件。

## 安装到手表

```bash
adb devices -l
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n mini.read/.MainActivity
```

手表已安装正式版时，可构建隔离的验证包。它使用 `mini.read.validation` 和 `/storage/emulated/0/MiniRead-validation/`，不会覆盖正式版、修改其偏好或使用原文档目录。只向验证目录放入公开或合成样例：

```bash
./gradlew assembleValidation
adb install -r app/build/outputs/apk/validation/app-validation.apk
adb shell am start -n mini.read.validation/mini.read.MainActivity
```

`0.1.1` 与 `0.1.0` 使用相同发布签名，可直接覆盖安装。跨不同签名安装前需先备份文档，避免误卸载丢失阅读进度与设置。

## Release 检查清单

- GitHub Actions / 本地 `testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` 与 `assembleRelease` 均通过。
- `apksigner verify --verbose --print-certs` 显示签名有效，证书指纹符合预期。
- 安装后检查启动、文件权限、文档打开、外部 `ACTION_VIEW`、重命名进度迁移、表冠和滑动返回。
- 检查 APK 大小及 OWW211 上的 PSS：

  ```bash
  adb shell dumpsys meminfo mini.read
  adb logcat -b crash -t 200
  ```
