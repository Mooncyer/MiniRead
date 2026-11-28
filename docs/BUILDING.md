# 构建与发布

## 环境要求

- JDK 17
- Android SDK Platform 35
- Android Build Tools 34 或兼容版本
- Gradle 使用仓库内 Wrapper（Gradle 8.13）

本项目使用 Android Gradle Plugin 8.1.0、Kotlin Gradle Plugin 1.9.20。项目依赖在 `build.gradle` 中声明；如果使用离线环境，请先在联网环境完成依赖预取。

MiniUI 0.1.0 来自项目作者提供的 Maven 分发包，对应 [MiniUI v0.1.0 源码](https://github.com/Mooncyer/MiniUI/tree/2d79bcd580399c71f4811c556660709e1014c091)，采用 AGPL-3.0 许可证。固定版本的 AAR、JAR、POM 和模块元数据位于 [`vendor/miniui/maven`](../vendor/miniui/maven)，仅从该仓库解析 `mini.ui`，无需在开发机上配置另一个本地仓库。

## 常用任务

Debug 构建不依赖私有签名文件，适合 GitHub 克隆后的快速检查：

```powershell
.\gradlew.bat tasks
.\gradlew.bat assembleDebug
```

Release 构建只有在本地配置 PKCS#12 文件及其凭据后才会继续：

```powershell
.\gradlew.bat assembleRelease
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

3. 将 `storeFile` 指向本地 `personal-android.p12`，填写 `storePassword` 和 `keyAlias`。如果私钥密码与密钥库密码相同，可以省略 `keyPassword`。也可以由本机的秘密管理工具注入 `MINIREAD_SIGNING_STORE_FILE`、`MINIREAD_SIGNING_STORE_PASSWORD`、`MINIREAD_SIGNING_KEY_ALIAS` 和可选的 `MINIREAD_SIGNING_KEY_PASSWORD`；设置环境变量路径后，不会混用旧的本地配置。
4. 构建并校验：

   ```powershell
   .\gradlew.bat assembleRelease
   $apk = ".\app\build\outputs\apk\release\app-release.apk"
   apksigner verify --verbose --print-certs $apk
   ```

`keystore.properties` 和 keystore 已列入忽略规则。不要在 README、Issue、日志或提交中粘贴真实口令、私钥或签名文件。

## 安装到手表

```powershell
adb devices -l
adb install -r .\app\build\outputs\apk\debug\app-debug.apk
adb shell am start -n mini.read/.MainActivity
```

手表已安装正式版时，可构建隔离的验证包。它使用 `mini.read.validation` 和 `/storage/emulated/0/MiniRead-validation/`，不会覆盖正式版、修改其偏好或使用原文档目录。只向验证目录放入公开或合成样例：

```powershell
.\gradlew.bat assembleValidation
adb install -r .\app\build\outputs\apk\validation\app-validation.apk
adb shell am start -n mini.read.validation/mini.read.MainActivity
```

安装前比较新旧 APK 的签名证书。签名不同的 APK 通常不能直接覆盖安装；不要为验证新包而卸载已有版本。卸载会清除应用私有数据，包括阅读进度。

## Release 检查清单

- `assembleRelease` 成功且 lint vital 检查通过。
- `apksigner verify --verbose --print-certs` 显示签名有效，证书指纹符合预期。
- 安装后检查启动、文件权限、文档打开、表冠和滑动返回。
- 检查 APK 大小及 OWW211 上的 PSS：

  ```powershell
  adb shell dumpsys meminfo mini.read
  adb logcat -b crash -t 200
  ```
