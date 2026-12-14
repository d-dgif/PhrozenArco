# 一键上传配置

控制页「点动」和「校准」之间有一张 **上传配置** 卡片。它的作用是：给一台刚到手的新机器、或者刚刷回原厂固件的机器，一次把三份 Klipper 配置补齐并让它们立刻生效，不用再开电脑、开 WinSCP、手改 `printer.cfg`。

## 三个文件是干什么的

| 文件 | 大小 | 作用 |
| --- | --- | --- |
| `beep.cfg` | 1.5 KB | 驱动主板蜂鸣器唱歌。`START_PRINT` / `END_PRINT` 里各调用一次 `STAR`，打印开始和结束各放一段《小星星》 |
| `addon.cfg` | 5 KB | 左右 Z 双电机校准相关宏。**缺了它，机器上的自动左右 Z 校准用不了**；它还会在校准网床前先执行回零，避免探针没归位就往下压把床刮了 |
| `printer_gcode_macro.cfg` | 74 KB | 原厂 `START_PRINT` / `END_PRINT` / 各段调平流程的宏定义。**原厂自动调平失效**（表现为点调平没反应、或者跑到一半报错）主要靠它修复 |

三份文件都随 APK 内置在 `res/raw/` 里，不需要用户自己找文件、也不需要把文件先拷到手机存储。

## 机器上的预期结构

原厂 `printer.cfg` 头部是四行结构，`beep` / `addon` 的 include 应该落在第 5、6 行：

```
1  #printer.cfg_version:V25271
2
3  [include printer_MCU.cfg]
4  [include printer_gcode_macro.cfg]
5  [include beep.cfg]          ← 上传配置补这一行
6  [include addon.cfg]         ← 上传配置补这一行
7
```

App 只做「补缺」，不做「重排」：已有的 include 一行都不动，缺失的插在**最后一行 `[include …]` 之后**。如果三行都在，`printer.cfg` 完全不会被改写。

## App 里的五步

点一下卡片上的「上传并重启 Klipper」，日志会逐条打印：

```
1/5 检查现状
2/5 备份（服务端直接复制，不下载）
3/5 上传 beep.cfg、addon.cfg
4/5 上传 printer_gcode_macro.cfg
5/5 检查 printer.cfg 的 include
重启 Klipper
完成：配置已生效，Klipper 已重启
```

每步之后还有一行「待办：…」，会直接告诉你这次实际要做什么，例如 `待办：printer.cfg两行` 表示三个文件都在了，只差补 include。

### 第 1 步：检查现状

拉一次 `printer.cfg` 和 `config` 目录清单，逐个判断：

- `beep.cfg` / `addon.cfg` / `printer_gcode_macro.cfg` 是否已存在且**字节数一致**（一致即视为已就位）
- `printer.cfg` 是否缺 `[include beep.cfg]` / `[include addon.cfg]`

三项都齐的话，只会走到「重启 Klipper」，不会重传 75 KB 的宏文件。

### 第 2 步：备份

命名沿用机器上已有的备份习惯，和 Fluidd 里手动备份出来的名字同一种格式：

```
printer-20261213_151501.cfg.bak
beep-20261213_151501.cfg.bak
printer_gcode_macro-20261213_151501.cfg.bak
```

备份方式优先用 Moonraker 的 `POST /server/files/copy`（服务端内部复制，不产生下载+上传的流量），失败时才退回「下载再上传」。文件不存在时跳过该文件的备份。

### 第 3、4 步：上传三个文件

`POST /server/files/upload`，multipart，`root=config`，文件名保持原样。宏文件 74 KB，在慢速 frp 隧道上大约需要 5–10 秒。

### 第 5 步：补 include 并重启

补完 include 立即 `POST /printer/firmware_restart`，Klipper 重读配置。这一步之后蜂鸣器、左右 Z 校准、自动调平才会真正生效。

## 为什么顺序是「先文件、后配置」

因为 `printer.cfg` 一旦 include 了某个文件，而该文件不存在，Klipper 就会直接报 `Unable to open config file` 起不来。

所以 App 刻意把改 `printer.cfg` 放到最后一步：中途 App 崩了、手机断网了、机器重启了，机器都还处在能正常启动的状态，不会因为一次上传失败把打印机搞成需要连 SSH 才能救回来的样子。

## 断点续传

每次点击都会重新判断现状并跳过已完成的步骤，所以**中断后再点一次就是继续做**，而不是从头再来：

| 上次断在 | 再点一次会发生什么 |
| --- | --- |
| 3/5 上传 beep、addon 中途 | 已传好的不再重传，从剩下的继续 |
| 4/5 宏文件中途 | 先补宏文件，再补 include，再重启 |
| 5/5 补 include 之后 | 直接重启 Klipper |

## 关于「假失败」

宏文件 74 KB，在 frp 隧道偏慢时会出现一种情况：**文件其实完整写进去了，但响应在回程被网关判成 `502 Bad Gateway`**。App 会因此以为失败。

现在的处理是：上传抛出异常后，去 `files/list` 核对同名文件的大小，和要传的字节数一致就当作成功继续往下走。日志里会显示：

```
printer_gcode_macro.cfg 回包异常，但文件已落盘（75877 字节），继续
```

同时上传期间会暂停每秒一次的状态轮询、保持屏幕常亮、失败自动重试两次，尽量不让上传和轮询去抢同一条隧道。

## 回滚

想把机器退回上传之前的状态，在 Fluidd 的 Configuration 页面里：

1. 把 `printer.cfg` 里的 `[include beep.cfg]`、`[include addon.cfg]` 两行删掉
2. 删掉 `beep.cfg`、`addon.cfg`
3. `printer_gcode_macro.cfg` 用备份文件覆盖回去（例如 `printer_gcode_macro-20261208_160138.cfg.bak`，那是原厂版本）
4. 点 RESTART

只想退宏文件、保留蜂鸣器和 Z 校准：只做第 3 步。

## 常见问题

**点了没反应、日志停在 `1/5 检查现状`**
地址或访问口令不对，或者机器离线。先回设备页确认状态能刷新。

**卡在 `3/5` 或 `4/5`，最后报超时**
多半是隧道带宽不足。等网络好一点再点一次，已传好的文件会被跳过。

**日志显示「完成」但蜂鸣器还是不叫**
配置已写入但 Klipper 未必真的重启了。判断方法：在 Fluidd 控制台输入 `BEEP`，如果有反应说明宏已加载；没有的话手动点一下 RESTART。

**补了 include 之后机器起不来**
说明某个 cfg 文件缺失或内容为空。用备份的 `printer.cfg` 覆盖回去，或者手动删掉那两行 include，再 RESTART。
