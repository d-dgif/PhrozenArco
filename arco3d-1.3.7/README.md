# ARCO3D + 内置切片器

一台 Arco（Phrozen，0.4 喷嘴 / 300×300×300 / Klipper）用的安卓控制台：设备管理、摄像头、床网、G-code 推送，外加**纯本地**切片（复用 Orca 的 libslic3r arm64 内核，不联网、不靠电脑）。

仓库地址：**https://github.com/d-dgif/PhrozenArco**（App 内「设置」页最底部也有入口）

当前版本：**1.3.23（versionCode 84）**，包名 `com.arco.handy`，签名沿用原 ARCO3D 的 `arco.keystore`，可直接覆盖升级、配置不丢。

---

## 目录结构

```
38460263718237442/
├── README.md                   本文件：结构 / 构建 / 功能地图
├── CHANGELOG.md                更新日志（1.3.23 / 1.3.22 / 1.3.7 / 1.3.6 / 1.3.5 / 1.3.4 / 1.3.3 / 1.3.2 / 1.3.1 节，更早改动已并入 1.3.1）
├── 推送清单.md                  待推送内容：分支、目录、文件清单与体积
├── .gitignore
├── ARCO3D/                     唯一在维护的工程（48MB）
│   ├── app/
│   │   ├── src/main/java/com/arco/handy/   主程序 6 个 Java（MainActivity 4718 行）
│   │   ├── src/main/java/com/arco/slicer/  切片器 13 个 Kotlin
│   │   ├── src/main/assets/                预设 / 引擎 / 参数 / 耗材 4 类 JSON
│   │   ├── src/main/jniLibs/arm64-v8a/     3 个 Orca 内核 .so（约 46MB，不入源码包）
│   │   ├── src/main/res/                   图标、配色、权限文案
│   │   ├── AndroidManifest.xml
│   │   ├── arco.keystore                   发布签名（storepass/keypass `arco1234`，alias `arco`）
│   │   └── build.gradle.kts                包名 / 版本 / 签名配置
│   ├── tools/                  生成 assets 的 4 个 Python 脚本（参数、耗材、引擎预设）
│   └── build.gradle.kts · settings.gradle.kts · gradle.properties
├── dist/                       当前发布物（57MB，只放最新版 APK）
│   └── ARCO3D-1.3.7.apk                 57MB，versionCode 68
└── archive/                    历史留档（48MB，只有源码，没有任何 APK）
    ├── src/
    │   ├── arco-slice-android/       独立切片工程（0.9.4，已被 ARCO3D 合并版取代）
    │   ├── arco-mobile-slicer/       最早的 Linux + 网页方案（Python + PWA）
    │   └── arco-slicer-config/       从 Orca 抽机器/工艺/耗材配置的脚本与产物
    └── samples/result.json           内核返回样例
```

## 构建

工具链常驻在 `$HOME/tools`（/tmp 会被定期清空，别再放那儿）：

| 组件 | 路径 |
|---|---|
| Gradle | `$HOME/tools/gradle-8.7` |
| Android SDK | `$HOME/tools/sdk`（platform-34、build-tools 34.0.0） |
| JDK 17 | `$HOME/android/sdk/jdk-17.0.21.1+2` |

```bash
cd ARCO3D
export JAVA_HOME=$HOME/android/sdk/jdk-17.0.21.1+2
export ANDROID_HOME=$HOME/tools/sdk
$HOME/tools/gradle-8.7/bin/gradle :app:assembleRelease --no-daemon --console=plain
# 产物：app/build/outputs/apk/release/app-release.apk（约 57MB）
```

改版本号：`ARCO3D/app/build.gradle.kts` 里的 `versionCode` / `versionName`。

---

## 功能地图

**主程序（4 个原生页签）**
- 设备：打印机增删、Moonraker/Klipper 状态、摄像头画面、G-code 上传与预览
- 控制：温度、轴移动、挤出、宏
- 调平：床网可视化、Z 补偿
- 设备页：顶部「切换」下面的「官方服务器」开关（按机器分别保存），把同名的官方云设备接进设备页（状态 / 进度 / 官方实时画面 / 截图 / 暂停继续停止）
- 设置：Phrozen 官方云（试验，登录 + 扫码绑定 + 云端暂停/继续/停止）、主题、通知、后台保活

**切片（内嵌第 5 个页签，位于「调平」右侧，不跳新页面）**
- 导入 STL / OBJ / 3MF（含 Bambu Studio、Orca 保存的多盘工程文件）
- 多盘工程导入时弹窗选盘，自动摆盘、手势旋转缩放、选底面、拆分零件
- 走线预览（按层截断、支撑绿色、满盘不截断）与实体预览（Z 渐变、可切层）
- 519 项 Orca 参数全中文（工艺 / 耗材 / 支撑 / 填充 / 速度 / 温度）
- 12 档耗材预设（PLA / PETG / ABS / TPU 等），切片后出时长、耗材克数
- 打印：复用主程序已配好的打印机地址，切片完直接推 G-code 过去

---

## 版本历史

1.3.1 的改动在 `CHANGELOG.md` 里按模块分组（并入主程序 / 模型导入 / 预览 / G-code 解析 / 参数与耗材 / 内核与体积校验）；1.3.2 加了退料温度自定义与低温挤出开关。仓库里不保留旧 APK。

## 已知限制

- **打印体积校验是绕过的**：内核默认 `printable_height=100` 且改配置键无效，现在靠 `salvageVolumeExceeded()` 在校验报错后回收已生成的 G-code。内核若不产出文件，会回到原报错。
- 只支持 `arm64-v8a`（内核只有 arm64）。
- 切片全程吃 CPU，复杂模型（80 万面以上）在手机上要等几十秒到几分钟；切片期间预览不可用。
