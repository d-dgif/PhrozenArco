# 编译说明

工程是**手工工具链**构建的，不走 Gradle，也不依赖 Android Studio。原因是这台机器上没有可用的 Gradle，加上 APK 只有单个 Activity，手写流程反而更可控。

## 目录

```
app/
├── AndroidManifest.xml
├── build.sh                  # 编译脚本
├── src/com/arco/handy/MainActivity.java   # 界面与逻辑
├── src/com/arco/handy/PrintService.java   # 通知栏进度 / 完成提醒前台服务
├── src/com/arco/handy/ArcoAckReceiver.java # 通知「知道了」按钮的广播接收器
├── res/                      # 图标、字符串、主题图
└── res/raw/                  # beep.cfg / addon.cfg / printer_gcode_macro.cfg，aapt2 接受 raw 下的自定义扩展名
dist/ARCO3D-1.2.12.apk        # 已编译好的成品
```

## 依赖

| 组件 | 说明 |
| --- | --- |
| JDK 17 | Temurin 17.0.21（`javac` 必须能跑） |
| Android SDK | `platform-33/android.jar` + `build-tools`（aapt2、d8、zipalign、apksigner） |
| 签名 | 需要自己的 keystore；仓库不提供 |

`build.sh` 里用的是绝对路径，换机器必须改这一行：

```bash
SDK=/home/user/android/sdk
```

签名密码不写在脚本里，构建前 `export KS_PASS=你的密码` 即可。

## 构建

```bash
cd app
# 签名密码从环境变量读，脚本里不硬编码
export KS_PASS=你的密码

# 首次编译前先生成 keystore（也可以用你自己的；仓库不提供 keystore）
keytool -genkeypair -keystore arco.keystore -alias arco \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=ARCO 3D"

bash build.sh
```

流程是 `aapt2 编译资源 → 生成 R.java → javac → d8 转 dex → 打包 → zipalign → apksigner 签名`，产物输出到工程根目录。

## 覆盖升级的两个硬约束

- **keystore 不能换**：签名不同，系统会拒绝覆盖安装，必须卸载重装。
- **versionCode 必须递增**：`AndroidManifest.xml` 里的 `versionCode` 和 `build.sh` 里的参数要同时改，只改一处会导致装不上或版本号对不上。

当前是 `versionCode 57 / versionName 1.2.12`。

## 常见编译错误

| 现象 | 原因 |
| --- | --- |
| `package android.os does not exist` | `android.jar` 路径错，或 `-source 8` 与 JDK 版本不匹配 |
| `R.java` 里的 id 找不到 | 资源没先跑 `aapt2 compile`，或 `-R` 指向了旧目录 |
| 安装报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名和旧版不一致，或 versionCode 没加 |
| 安装报 `INSTALL_PARSE_FAILED_NO_CERTIFICATES` | 忘了 `apksigner sign`，或签名后又被 zipalign 改过 |

签名必须在 zipalign **之后**，顺序反了会导致校验失败。
</