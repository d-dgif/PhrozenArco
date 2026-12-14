# ARCO3D 1.3.1 · 内置切片器（Gradle 工程）

这个目录是 **1.2.12 加了「切片」页签** 的完整 Android 工程，独立于仓库根目录那套 `app/build.sh` 手工打包流程，用 Gradle 构建。

- 主程序：`app/src/main/java/com/arco/handy/`（1.2.12 原样，只加了页签与内嵌容器）
- 切片器：`app/src/main/java/com/arco/slicer/`（Compose + GLES3）
- 版本：`versionCode 59` / `versionName 1.3.1`，包名 `com.arco.handy`

## 和 1.2.12 的差异

| 文件 | 差异 |
|---|---|
| `MainActivity.java` | +46 行：`TAB_SLICE`、`navP`（「调平」右边）、`sliceHost` 内嵌容器、`ensureSlice()`，`Activity` 改 `ComponentActivity` |
| 其余 5 个 Java | 与 1.2.12 完全一致 |
| `res/`·`AndroidManifest.xml` | 与 1.2.12 完全一致 |
| 新增 | `com/arco/slicer/*.kt`（13 个）、`assets/*.json`、`jniLibs/*.so` |

设置页底部原有的「GitHub 仓库」卡片保留不动。

## 构建

需要 JDK 17、Android SDK 34、Gradle 8.7：

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk     # platform-34 + build-tools 34.0.0
gradle :app:assembleRelease
# 产物 app/build/outputs/apk/release/app-release.apk
```

签名不在仓库里：把 1.2.12 用的 `arco.keystore` 放到 `app/arco.keystore`，`app/build.gradle.kts` 里 `signingConfigs.arco` 已经指向它（storepass/keypass 与 alias 按你本地那把填）。不配也能出 unsigned 包。

## 内核

`app/src/main/jniLibs/arm64-v8a/` 三个 `.so`（46MB）已随分支提供，来自 MobileSlicer（AGPL-3.0），其内核为 OrcaSlicer 的 libslic3r，仅 arm64-v8a：

- `liborca_engine.so`
- `liborca_core_android.so`
- `liborca_android_libslic3r_config_impl_subset.so`

JNI 声明在 `com/mobileslicer/nativebridge/NativeEngineBridge.java`，签名必须与 `.so` 完全对应，换内核时要一起换。

## 已知限制

- 打印体积校验是绕过：内核默认 `printable_height=100` 改配置无效，靠回收校验报错时已生成的 `failedGcode` 文件。
- 切片全 CPU 计算，80 万面以上模型几十秒到几分钟。
