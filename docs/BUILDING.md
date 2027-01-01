# 构建与发布

## 环境要求

- JDK 17（AGP 9.5.3 / Kotlin 2.5.0 最低运行要求）
- Android SDK Platform 36
- Android Build Tools 36.0.0 或兼容版本
- Gradle 使用仓库内 Wrapper（Gradle `9.9.4`，已配置 `distributionSha256Sum` 校验）

本项目使用 AGP `9.5.3`（内置 Kotlin）与 Kotlin `2.5.0`，与 MiniUI `0.2.2-Beta` 保持一致。

MiniUI `0.2.2-Beta` 来自 [MiniUI](https://github.com/Mooncyer/MiniUI) 的 `miniui-0.2.2-Beta-maven.zip`（SHA-256 `fb2c040cfdb26fe1a62740c243f9a7aec44857941e2d4e61111c9c731543461c`），采用 `AGPL-3.0-only` 许可证。固定版本的 AAR、JAR、源码包、校验和、POM、模块元数据、`schemaVersion: 2` Token JSON 与 `LICENSE` 均位于 [`vendor/miniui/`](../vendor/miniui/)，根目录 `build.gradle` 在配置期执行 `.sha256` 校验，`.gitattributes` 对 `vendor/miniui/maven/**` 声明 `-text` 以保留原始字节。

## 常用任务

Debug 构建、Lint 与测试不依赖签名文件：

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Windows PowerShell 用 `gradlew.bat` 替代 `./gradlew`。

Release 构建在配置本地 `keystore.properties` 或 `MINIREAD_SIGNING_*` 环境变量后产出三个 ABI 拆分包（纯 Kotlin 无 `.so`，共用 `versionCode 9`）：

- `app/build/outputs/apk/release/app-armeabi-v7a-release.apk`
- `app/build/outputs/apk/release/app-arm64-v8a-release.apk`
- `app/build/outputs/apk/release/app-universal-release.apk`

## Release 签名

1. 将 PKCS#12 发布 keystore 置于仓库目录之外。
2. 参考 `keystore.properties.example` 创建本地 `keystore.properties`，或注入 `MINIREAD_SIGNING_STORE_FILE`、`MINIREAD_SIGNING_STORE_PASSWORD`、`MINIREAD_SIGNING_KEY_ALIAS`（及可选 `MINIREAD_SIGNING_KEY_PASSWORD`）。
3. 严禁将密钥库路径、文件名、口令或私钥别名写入源码、Gradle 配置、Git 提交记录或文档。
4. 构建并校验签名：

```bash
./gradlew assembleRelease
for apk in app/build/outputs/apk/release/app-{armeabi-v7a,arm64-v8a,universal}-release.apk; do
  apksigner verify --verbose --print-certs "$apk"
done
```

## 安装与隔离验证包

```bash
adb install -r app/build/outputs/apk/release/app-universal-release.apk
adb shell am start -n mini.read/.MainActivity
```

隔离验证包（`mini.read.validation`，避免影响正式安装）：

```bash
./gradlew assembleValidation
adb install -r app/build/outputs/apk/validation/app-universal-validation.apk
adb shell am start -n mini.read.validation/mini.read.MainActivity
```
