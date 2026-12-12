# ARCO 3D

> 普罗森 Arco 的原生安卓远程控制 App。用一台便宜的云服务器做 frp 反向隧道，手机在任何地方都能看进度、看摄像头、点动、换料、调 Z 偏移。

**包名** `com.arco.handy` ｜ **版本** 1.2.5（versionCode 50）｜ **体积** ≈1.3 MB ｜ **适配** Android 5.0+（minSdk 21 / targetSdk 33）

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
| 摄像头管理 | 每台机器可增删多路摄像头地址，连不上可一键重启 `crowsnest`，连续失败 3 次自动重启 |

---


## 源码

```
app/
├── AndroidManifest.xml                  # 版本号、权限、Activity 声明
├── build.sh                             # aapt2 → javac → d8 → 打包 → 签名
├── src/com/arco/handy/MainActivity.java # 全部界面与逻辑，约 4000 行单文件
└── res/                                 # 图标、字符串、主题图
dist/ARCO3D-1.2.5.apk                    # 编译好的成品
```

单个 Activity 承载 5 个页面（设备 / 控制 / 调平 / 设置 / 打印详情），UI 全部用代码构建，没有 XML 布局，因此改动界面就是改 `MainActivity.java` 里的 `buildXxxCard()` 之类的方法。

编译方式、依赖和踩坑见 [app/README.md](app/README.md)。**仓库不含 keystore**，自己编译出来的包签名不同，装不到已经装了官方版的手机上。

## 安装

1. 下载 [`dist/ARCO3D-1.2.5.apk`](dist/ARCO3D-1.2.5.apk)，或从 [Releases](https://github.com/d-dgif/PhrozenArco/releases/latest) 直接拿安装包。
2. 手机允许「安装未知来源应用」，装完打开。
3. 首次启动填服务器地址：`http://<你的服务器IP>:8808`（后面不要带斜杠）。
4. 服务器如果加了访问口令（Nginx Basic Auth），同一页把账号、密码也填上；没加就留空。
5. 保存后回到设备页，能看到温度与进度就说明通了。

> APK 是自签名（keystore 固定不变），后续版本可以直接覆盖升级。由于没有上架应用商店，也不会通过 Google Play 更新。

---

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
