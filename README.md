# ARCO 3D

> 普罗森 Arco 的原生安卓远程控制 App。用一台便宜的云服务器做 frp 反向隧道，手机在任何地方都能看进度、看摄像头、点动、换料、调 Z 偏移。

**包名** `com.arco.handy` ｜ **版本** 1.2.12（versionCode 57）｜ **体积** ≈1.3 MB ｜ **适配** Android 5.0+（minSdk 21 / targetSdk 33）

**切片版 1.3.7**（versionCode 68，内置本地切片器 + 退料温度自定义 + 低温挤出 + 内外网双地址）在分支 [`slicer-1.3.7`](https://github.com/d-dgif/PhrozenArco/tree/slicer-1.3.7/arco3d-1.3.7) 上，成品见 [Releases v1.3.7](https://github.com/d-dgif/PhrozenArco/releases/tag/v1.3.7)。用户实际在用的是这一版；1.3.6、1.3.5、1.3.4、1.3.2、1.3.1 依次留在 `slicer-1.3.6`、`slicer-1.3.5`、`slicer-1.3.4`、[`slicer-1.3.2`](https://github.com/d-dgif/PhrozenArco/tree/slicer-1.3.2/arco3d-1.3.2)、[`slicer-1.3.1`](https://github.com/d-dgif/PhrozenArco/tree/slicer-1.3.1/arco3d-1.3.1) 分支，根目录这套 1.2.12 源码仍在维护。

不是 WebView 套壳，也不是把 Fluidd 塞进网页壳里：界面、状态环、床网热力图、进退料流程全部是原生实现，直接走 Moonraker 的 HTTP API。

---

## 为什么需要它

Arco 自带 Fluidd 网页，但它只认同一局域网。人在外面时，要么连不上，要么得先想办法把 8808 端口暴露到公网。

这个项目由两半组成：

1. **frp 反向隧道**：云服务器跑 `frps`，打印机内跑 `frpc`，把 8808 打洞到公网，不需要公网 IP，也不需要在路由器上做端口映射。
2. **ARCO 3D**：为这件事专门写的手机 App。填一次服务器地址，之后打开就能用。

<table>
<tr><td><img src="assets/screenshots/s1.png" width="220"></td><td><img src="assets/screenshots/s2.png" width="220"></td><td><img src="assets/screenshots/s3.png" width="220"></td></tr>
</table>

介绍视频：[ARCO3D-介绍.mp4](assets/ARCO3D-介绍.mp4)

飞书版说明（适合直接发给别人看）：[ARCO 3D · 手机远程控制 App](https://my.feishu.cn/docx/K4tydRdCJosNqhxAT6yc7YDunL1)

---

## 功能

| 模块 | 具体能力 |
| --- | --- |
| 状态监控 | 环形进度（M73 优先 → 时间比 → 字节比三级回退）、剩余时间、已打印长度、挤出量、喷嘴/热床实时温度 |
| 摄像头 | 默认 1.5 秒抓快照省流量；可切实时 MJPG，带 `/webcam/?action=stream` 的斜杠兼容 |
| 移动控制 | X/Y/Z 点动 0.1–100 mm，步距可调，G28 回原点，M84 解锁电机 |
| 进退料 | 一键全自动：进料 150 mm @250 °C、退料 50 mm @220 °C、F400；冷却 30 秒可连点倒计时 |
| 打印控制 | 暂停 / 继续 / 取消，取消与暂停带二次放大确认，防误触 |
| 调速 | M220 20–300%，打印前自动 `M220 S100`，结束后复位 |
| 体积流量 | 读当前速度换算成 mm³/s 并做平滑；默认**不设上限**（只显示不告警），需要保护时点材料牌或 ±0.5 设一个参考上限（1–200），仅告警、不自动限速 |
| 材料预设 | PLA 15 / PETG 10 / ABS 12 / TPU 6（印在材料牌上，点了才生效，默认不限制） |
| 床网调平 | 6×6 网格热力图，蓝低绿平红高，可看 mesh 极值与平整度 |
| Z 偏移 | `SET_GCODE_OFFSET Z_ADJUST`，0.005 / 0.01 / 0.025 / 0.05 四档，首层实时微调 |
| 文件 | 列表带切片缩略图，直接点开始打印 |
| 使用统计 | 累计打印时长、耗材总长、任务数、最长单次 |
| 多机切换 | 保存多台打印机的地址，一键切换；每台独立进度通知，点通知直达对应机器 |
| 床网坐标 | 热力图带 mm 刻度与前后左右方位标，方向不再反 |
| G-code 预览 | 整份 gcode 按 Z 分层渲染，等轴视图可拖动旋转，可跟随打印进度高亮当前层 |
| 通知进度 | 通知栏常驻进度条（百分比 / 剩余时间），后台靠前台服务 + 唤醒锁 + 闹钟 + JobScheduler 保活 |
| 完成提醒 | 打印完成 / 取消 / 出错时单独用高优先级通知提醒（提示音 + 震动）；通知自带「知道了」按钮，设备页也有同名按钮，点过后同一次任务不再重复提醒，下一次任务照常提醒 |
| 机型适配 | 设置页按本机品牌跳转对应「自启动 / 后台运行」页（小米、华为、荣耀、OPPO、一加、realme、vivo、iQOO、魅族、三星、华硕、联想、摩托罗拉），匹配不到自动退到应用信息页 |
| 灯光 | 一键开关机箱灯，自动识别 `TOGGLE_LIGHT` 宏或 `output_pin` / `neopixel` |
| 上传配置 | 控制页一键把 `beep.cfg`、`addon.cfg`、`printer_gcode_macro.cfg` 传进机器 `printer_data/config`：先按 `<名>-YYYYMMDD_HHMMSS.cfg.bak` 备份原文件，只补 `printer.cfg` 缺的 `[include beep.cfg]` / `[include addon.cfg]`（已有就跳过），最后重启 Klipper；断点续传，中断后再点一次会跳过已完成的部分 |
| 摄像头管理 | 每台机器可增删多路摄像头地址，连不上可一键重启 `crowsnest`，连续失败 3 次自动重启 |

---


## 切片（1.3.1 / 1.3.2）

1.3.1 在 1.2.12 上加了第 5 个页签「切片」（位于「调平」右边），**切片全程在手机上算**，不联网、不依赖电脑：复用 Orca 的 `libslic3r` arm64 内核，直接输出 G-code 并推到打印机。

| 能力 | 说明 |
| --- | --- |
| 导入 | STL / OBJ / 3MF；支持 Bambu Studio 2.x、Orca 保存的工程包（zip 中央目录读法，旧版会报「没找到模型数据」） |
| 多盘工程 | 读 `Metadata/model_settings.config` 的盘号，导入时选「第 N 盘 / 全部」，选完自动摆盘 |
| 摆盘 | 货架式自动排布、手指拖动挪件、双指缩放旋转平移、六面选底、按连通块拆分零件 |
| 预览 | 走线按可用堆动态预算（300 万–1200 万段）**满盘不截断**，外墙/内墙/顶底/支撑 100% 保留；实体预览按 Z 渐变、可切层、支撑单独成绿色带 |
| 参数 | 519 项 Orca 参数全中文，按 Orca 页序分八大批签，支持搜索与单项恢复 |
| 耗材 | 12 档（PLA / 丝绸 PLA / PETG / ABS / ASA / TPU / PA / PC / 碳纤 PLA / 碳纤 PETG / PVA / 原厂 PLA） |
| 推送 | 复用主程序已配好的打印机地址，切片完直接 `POST /server/files/upload` + `print/start` |

体积校验：内核里 `printable_height` 默认写死 100mm 且改配置键无效，1.3.1 的做法是校验报错时回收它已经写好的 `failedGcode` 文件——属于绕过而非根治，内核某次不产出文件就会回到原报错。

### 1.3.4 的内外网双地址

一台机器可以同时存两个地址，默认先走内网，连不上自动退回外网。

| 能力 | 说明 |
| --- | --- |
| 双地址 | 「设置 → 编辑打印机」拆成「外网地址」「内网地址（可选）」两个字段，首次配置页同样有两个框；地址提示里不带示例 IP |
| 自动切换 | 后台每 3 秒探一次内网的 `/server/info`（连接 1.2 秒、读取 2.5 秒超时），通了走内网，断了立刻退回外网，恢复后自动切回 |
| 失败兜底 | 请求打到内网却连不上时，`http` / `httpPost` 捕获 IO 异常后换成外网同一路径重发一次，并把内网标记为不可用，下一次直接走外网 |
| 状态可见 | 设备页标题下有线路标签「内网」/「外网（内网不通）」；「设置 → 线路」有整行开关「优先内网」，默认开启 |
| 摄像头 | 默认摄像头为自动模式，不存具体地址：按当前线路现算（在家走内网、出门走外网），重连每轮重新取地址，线路变化立刻重连（1.3.7 修正了以前把内网地址写死、出门一直黑屏的问题） |
| 切片页 | 切片页同样有「外网地址」「内网地址」两个框（1.3.6 修正了两框填反的问题），未手填时自动带出主程序这台机器的两条地址；推送先走内网，失败自动换外网重发一次 |

### 1.3.2 的两处新增

| 能力 | 说明 |
| --- | --- |
| 退料温度自定义 | 「控制 → 手动挤出」可填 120–300°C（默认 160，超界自动夹），「冲刷/进退料」卡片同步显示；退料不再写死 220°C。温度等待改双向：高于目标降温、低于目标升温，偏差 6°C 内才动挤出机 |
| 低温挤出开关 | 整行开关「低温挤出：已开启 / 已关闭」。Klipper 没有实现 Marlin 的 `M302`，低于 `min_extrude_temp`（默认 170°C）时 `G1 E` 会被固件拒绝，所以开关打开后先按常规推送，被拒时回退 `FORCE_MOVE STEPPER=extruder`，两条都失败才提示改 `printer.cfg` |

想让低温推送走普通指令，也可以在 `printer.cfg` 的 `[extruder]` 里把 `min_extrude_temp` 调到 120，比 `FORCE_MOVE` 更稳。

切片版是独立的 Gradle 工程（`arco3d-1.3.7/`，需要 JDK 17 + Android SDK 34 + Gradle 8.7，`minSdk 26 / targetSdk 34`），编译步骤和内核说明见 [arco3d-1.3.7/README.md](https://github.com/d-dgif/PhrozenArco/blob/slicer-1.3.7/arco3d-1.3.7/README.md)。

## 源码

```
app/
├── AndroidManifest.xml                  # 版本号、权限、Activity 声明
├── build.sh                             # aapt2 → javac → d8 → 打包 → 签名
├── src/com/arco/handy/MainActivity.java # 全部界面与逻辑，约 4000 行单文件
└── res/                                 # 图标、字符串、主题图
dist/ARCO3D-1.2.12.apk                   # 编译好的成品
```

单个 Activity 承载 5 个页面（设备 / 控制 / 调平 / 设置 / 打印详情），UI 全部用代码构建，没有 XML 布局，因此改动界面就是改 `MainActivity.java` 里的 `buildXxxCard()` 之类的方法。

编译方式、依赖和踩坑见 [app/README.md](app/README.md)。**仓库不含 keystore**，自己编译出来的包签名不同，装不到已经装了官方版的手机上。

带切片器的版本另起一套 Gradle 工程：1.3.1 / 1.3.2 / 1.3.4 / 1.3.5 / 1.3.6 / 1.3.7 分别在分支 `slicer-1.3.1`、`slicer-1.3.2`、`slicer-1.3.4`、`slicer-1.3.5`、`slicer-1.3.6`、`slicer-1.3.7` 的 `arco3d-1.3.1/`、`arco3d-1.3.2/`、`arco3d-1.3.4/`、`arco3d-1.3.5/`、`arco3d-1.3.6/`、`arco3d-1.3.7/` 目录下，都不覆盖根目录这套脚本，几条线互不影响。

## 安装

1. 下载 [`dist/ARCO3D-1.2.12.apk`](dist/ARCO3D-1.2.12.apk)，或从 [Releases](https://github.com/d-dgif/PhrozenArco/releases/latest) 直接拿安装包。要带切片功能的，下 [v1.3.7 的 APK](https://github.com/d-dgif/PhrozenArco/releases/download/v1.3.7/ARCO3D-1.3.7.apk)，签名相同可覆盖升级、配置不丢。
2. 手机允许「安装未知来源应用」，装完打开。
3. 首次启动填服务器地址：`http://<你的服务器IP>:8808`（后面不要带斜杠）。
4. 服务器如果加了访问口令（Nginx Basic Auth），同一页把账号、密码也填上；没加就留空。
5. 保存后回到设备页，能看到温度与进度就说明通了。

> APK 是自签名（keystore 固定不变），后续版本可以直接覆盖升级。由于没有上架应用商店，也不会通过 Google Play 更新。

---

## 一键上传配置

控制页「点动」和「校准」之间有一张 **上传配置** 卡片，用来给一台新机器（或刷回原厂固件后）一次补齐三份配置：

| 文件 | 用途 |
| --- | --- |
| `beep.cfg` | 驱动主板蜂鸣器唱歌，打印结束放《小星星》 |
| `addon.cfg` | 左右 Z 双电机校准；缺了它机器上的自动左右 Z 校准用不了。校准网床前会先回零，防刮板 |
| `printer_gcode_macro.cfg` | 修复原厂自动调平失效的问题 |

点一次按钮，App 会按下面的顺序做完这五步，并在卡片上逐步打印进度：

1. **检查现状**：拉一遍 `printer.cfg` 和 `config` 目录清单，判断哪些文件已经就位（大小一致即视为已就位）
2. **备份**：`printer.cfg` 以及将被覆盖的文件都复制一份成 `<名>-YYYYMMDD_HHMMSS.cfg.bak`（服务端直接复制，不下载再上传）
3. **上传** `beep.cfg`、`addon.cfg`
4. **上传** `printer_gcode_macro.cfg`
5. **补 include 并重启**：只在缺少时插入，位置紧跟在最后一行 `[include …]` 之后——原厂 `printer.cfg` 上结果正好是第 5 行 `[include beep.cfg]`、第 6 行 `[include addon.cfg]`；最后 `POST /printer/firmware_restart`

几个刻意的设计：

- **顺序是「先落文件、后改配置」**。中途任何一步断掉，机器都还处在能正常启动的状态，不会出现「`printer.cfg` 引用了不存在的文件」这种起不来机器的情况
- **断点续传**：每次点击都先核对机器现状，已经完成的步骤直接跳过。所以上传到一半 App 崩了、或者网断了，重新打开再点一次就能接着做完
- **回包异常但文件已落盘也算成功**：部分 frp 隧道在传 75 KB 的宏文件时会先写完再返回 502，App 会去 `files/list` 核对文件大小，对得上就继续下一步，不再中途放弃
- 上传期间暂停每秒的状态轮询、屏幕保持常亮，避免和上传抢同一条隧道

详细步骤、备份回滚方式和常见问题见 [docs/upload-config.md](docs/upload-config.md)。

## 远程访问（frp 隧道）

完整步骤见 [docs/frp-deploy.md](docs/frp-deploy.md)，核心就三步：

```ini
# 云服务器 /opt/frp/frps.ini
[common]
bind_port = 7000
allow_ports = 8808,8809,8810,8811
auth.token = 改成你自己的强口令
```

```ini
# 打印机上的 frpc.ini
[common]
server_addr = 你的服务器IP
server_port = 7000
auth.token = 同上

[arco-web]
type = tcp
local_ip = 127.0.0.1
local_port = 8808
remote_port = 8808
```

`systemctl enable --now frps` 之后，外网访问 `http://服务器IP:8808` 就是 Fluidd，App 填同一个地址即可。

端口裸奔毕竟不安全：想看怎么用域名 + Nginx 口令把它收起来（对外只留 80，8808 关掉），见 [docs/frp-deploy.md 的「给远程访问加密码」一节](docs/frp-deploy.md#给远程访问加密码宝塔-nginx-前置)。

---

## 常见问题

**进度和 Fluidd 对不上？**
Klipper 同时提供三种进度：`virtual_sdcard.progress`（字节）、`display_status.progress`（M73）、`print_duration/estimated_time`（时间）。App 按 M73 → 时间 → 字节的顺序取值，Fluidd 默认显示字节进度，两者本就会差一截。

**体积流量后面写着「不限」？**
正常，这是默认状态：只显示实时体积流量，不告警、不降速。想让它盯着上限，点材料牌（PLA 15 / PETG 10 / ABS 12 / TPU 6）或用 ±0.5 自己设，再点「不限」就能取消。

**超限自动降速会自己开吗？**
默认关，而且没有上限时开了也不会触发。只有在设了参考上限、并手动打开开关后，超过上限 5% 才会按 M220 降速。

**打印完成一直叮叮响？**
点通知上的「知道了」，或设备页进度圈下面的绿色「知道了」，同一次任务就不再提醒；下一卷开始打印后恢复。

**摄像头黑的？**
先看设备页摄像头卡片底部的「重启摄像头服务」，点一下会自动重启那台机器的 `crowsnest`；连续 3 次连不上 App 也会自己重启一次。地址记得带斜杠：`/webcam/?action=stream`，不带斜杠会 301 到 HTTPS，Android 侧直接失败。

---

## 说明

- 这是个人自用项目，非普罗森官方产品，也未获得官方授权。
- 打印机侧需要 Klipper + Moonraker（本项目在 Moonraker v0.8.0-23 上验证）。
- frp 的 `auth.token` 请务必改成强口令，文档里的所有示例都写作「你的强口令」占位，照抄不改等于把隧道公开。
- 公网暴露打印机的风险自担：至少改掉默认 SSH 密码，`allow_ports` 只放你真正要用的端口。

如果这个 App 帮你省了点事，结尾的赞赏码在 App 的「设置」页里。

## License

个人使用许可，见 [LICENSE](LICENSE)。转发、二次分发请保留出处。
