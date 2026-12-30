# 构建与发布

## 环境要求

- JDK 17（AGP 9.5.3 / Kotlin 2.5.0 最低运行要求）
- Android SDK Platform 36
- Android Build Tools 36.0.0 或兼容版本
- Gradle 使用仓库内 Wrapper（Gradle `9.9.4`，已配置 `distributionSha256Sum` 校验与可执行权限）

本项目使用 Android Gradle Plugin `9.5.3`（内置 Kotlin，不再应用 `kotlin-android` 插件）与 Kotlin `2.5.0`，与 MiniUI `0.2.0-Beta` 保持一致。插件版本在根目录 `build.gradle` 中声明，仓库配置位于 `settings.gradle`，应用、ABI 拆分与测试依赖位于 `app/build.gradle`。

MiniUI `0.2.0-Beta` 来自 [MiniUI 0.2.0-Beta CI #52570063433](https://github.com/Mooncyer/MiniUI/actions/runs/52570063433)（分支 `0.2.0-Beta`，commit `89e420e`）的 `miniui-0.2.0-Beta-maven.zip`（SHA-256 `857b8f1199265dcbe87083f09b31bfb967a38614ff8f52101889162591b590c0`），采用 `AGPL-3.0-only` 许可证。固定版本的 AAR、JAR、源码包（`-sources.jar`）、校验和、POM、模块元数据、`schemaVersion: 2` Token JSON 与 `LICENSE` 均位于 [`vendor/miniui/`](../vendor/miniui/)，仅从该本地仓库解析 `mini.ui`。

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

## 编译拆分与产物路径

自 `0.1.3` 开发规范起（本次 `0.2.0` 首次落地），Release 与 Debug 均通过 `splits.abi` 产出三个安装包：

- `armeabi-v7a`：`app/build/outputs/apk/release/app-armeabi-v7a-release.apk`
- `arm64-v8a`：`app/build/outputs/apk/release/app-arm64-v8a-release.apk`
- `universal`：`app/build/outputs/apk/release/app-universal-release.apk`

（Debug 对应输出位于 `app/build/outputs/apk/debug/`；发布至 GitHub Release 时重命名为 `MiniRead-<version>-{armeabi-v7a,arm64-v8a,universal}.apk` 并附带 `SHA256SUMS.txt`。）

> 说明：当前 `MiniRead` 与 `MiniUI 0.2.0-Beta` 均为纯 Kotlin / 原生 View，不包含 `.so` 原生库；因此三个拆分包内容字节码一致并共用同一 `versionCode`（`0.2.0` 正式版为 `8`），便于用户从 `0.1.2`（`versionCode 5`）或 `0.2.0-Beta` 审查包（`versionCode 6` / `7`）直接覆盖升级，或在单架构包与 `universal` 包间自由切换。

所有构建产物均由 `.gitignore` 排除，不要提交到源码仓库。

## Release 签名

1. 将发布 keystore 放在安全的本地位置，不要放入 Git 仓库。
2. 从模板创建本地配置：

   ```powershell
   Copy-Item keystore.properties.example keystore.properties
   ```

3. 将 `storeFile` 指向本地 `personal-android.p12`，填写 `storePassword` 和 `keyAlias`。如果私钥密码与密钥库密码相同，可以省略 `keyPassword`。也可以由本机或 CI 注入 `MINIREAD_SIGNING_STORE_FILE`、`MINIREAD_SIGNING_STORE_PASSWORD`、`MINIREAD_SIGNING_KEY_ALIAS` 和可选的 `MINIREAD_SIGNING_KEY_PASSWORD`；设置环境变量路径后，不会混用旧的本地配置。
4. GitHub Actions（[`.github/workflows/build-apk.yml`](../.github/workflows/build-apk.yml)）使用以下加密 Secrets：`MINIREAD_SIGNING_STORE_BASE64`（`.p12` 的 Base64 内容）、`MINIREAD_SIGNING_STORE_PASSWORD`、`MINIREAD_SIGNING_KEY_ALIAS`、`MINIREAD_SIGNING_KEY_PASSWORD`。运行期间解码到 `$RUNNER_TEMP`，任务结束时无论成败均会删除。在 `*-Beta`、`*-beta`、标签及 `workflow_dispatch` 上若缺失必需 Secrets，工作流将直接失败以防止静默跳过签名构建。
5. 构建并逐包校验：

   ```bash
   ./gradlew assembleRelease
   for apk in app/build/outputs/apk/release/app-{armeabi-v7a,arm64-v8a,universal}-release.apk; do
     apksigner verify --verbose --print-certs "$apk"
   done
   ```

`keystore.properties` 和 keystore 已列入忽略规则。不要在 README、Issue、日志或提交中粘贴真实口令、私钥或签名文件。

## 安装到手表

按设备 ABI 选择对应安装包（不确定时选 `universal`）：

```bash
adb devices -l
adb install -r app/build/outputs/apk/release/app-arm64-v8a-release.apk
adb shell am start -n mini.read/.MainActivity
```

手表已安装正式版时，可构建隔离的验证包（使用 `mini.read.validation` 和 `/storage/emulated/0/MiniRead-validation/`，不会覆盖正式版、修改其偏好或触碰 `EpubImageProvider` authority，因 Provider 使用 `${applicationId}.epubimages`）：

```bash
./gradlew assembleValidation
adb install -r app/build/outputs/apk/validation/app-universal-validation.apk
adb shell am start -n mini.read.validation/mini.read.MainActivity
```

`0.2.0` 与 `0.1.0` / `0.1.1` / `0.1.2` 及 `0.2.0-Beta` 使用相同发布签名，可直接覆盖安装。跨不同签名安装前需先备份文档，避免误卸载丢失阅读进度与设置。

## Release 检查清单

- GitHub Actions / 本地 `testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` 与 `assembleRelease` 均通过。
- 三个拆分包（`armeabi-v7a`、`arm64-v8a`、`universal`）均存在，`apksigner verify --verbose --print-certs` 显示签名有效且证书指纹与 `0.1.2` 一致，`SHA256SUMS.txt` 完整。
- 安装后检查启动、存储权限、MiniUI `0.2.0-Beta` 转场动画/跟手返回/无描边弹窗/`radioGroup` 主题切换、`EPUB`/`TXT`/`MD` 操作页返回缓存与圆屏边距、书架创建/排序/置顶/移动迁移、`.epub` 导入/外部打开/章节进度/插图外链、重命名进度迁移、表冠和预测性返回。
- 检查 APK 大小及 OWW211 上的 PSS：

  ```bash
  adb shell dumpsys meminfo mini.read
  adb logcat -b crash -t 200
  ```
