# frp 部署：让手机在外网访问 Arco

> 由飞书教程《普罗森 Arco 外网远程访问部署教程（frp 反向隧道）》转换而来，保留原有步骤与命令。

本教程记录一套已经跑通的配置：用一台韩国云服务器做中转，把家里的普罗森 Arco 打印机网页（Fluidd，端口 8808）映射到公网，手机在任何网络下都能看打印进度。全程不涉及域名和备案，不占 80/443 端口。

## 这套方案的结构

链路方向是「打印机主动往外连」，所以家里不需要公网 IP，也不需要路由器做端口映射：

1. Arco 上的 **frpc** 主动连到云服务器的 **7000** 端口，带着 token 做鉴权。
2. 云服务器上的 **frps** 收到后，把自己的 **8808** 端口流量转发回 Arco 的 8808。
3. 手机访问 `http://服务器IP:8808`，实际看到的就是 Arco 上的 Fluidd。

当前这套配置的关键参数如下，后文所有命令都基于它：

| 项目 | 值 |
| --- | --- |
| 云服务器 IP | 你的服务器IP |
| 服务器规格 | 阿里云轻量 韩国（首尔），2 核 2G，Ubuntu 24.04，1 个固定 IPv4 |
| frps 监听端口 | 7000（仅 frpc 连接用，不对人开放） |
| 鉴权 | auth.method = token，auth.token = 改成你自己的强口令 |
| 对外端口 | 8808 / 8809 / 8810 / 8811，一台打印机占一个 |
| frp 版本 | 0.58.1 |

下面命令里的 token 是 `arco`，属于弱口令。这套配置能用，但不要把这个地址和 token 发到公开场合；服务器在公网，7000 端口会被扫描器扫到。

## 云服务器端部署 frps

用 root 登录服务器（阿里云控制台的「远程连接」网页终端就行）：

```bash
ssh root@你的服务器IP
```

### 下载并解压 frp

服务器是 amd64 架构，用下面的命令下载，自带备用源，第一条失败会自动换第二条：

```bash
mkdir -p /opt/frp && cd /opt/frp && (curl -fL --connect-timeout 8 -o frp.tar.gz https://github.com/fatedier/frp/releases/download/v0.58.1/frp_0.58.1_linux_amd64.tar.gz || curl -fL --connect-timeout 8 -o frp.tar.gz https://ghfast.top/https://github.com/fatedier/frp/releases/download/v0.58.1/frp_0.58.1_linux_amd64.tar.gz) && ls -lh frp.tar.gz
```

应该看到 `frp.tar.gz` 大小约 12M。然后解压出 frps 并验证版本：

```bash
cd /opt/frp && tar -xzf frp.tar.gz --strip-components=1 frp_0.58.1_linux_amd64/frps && chmod +x frps && ./frps --version
```

输出 `0.58.1` 就说明解压正确。

### 写配置文件

frps.ini 只有五行。用 printf 逐行写入，避免多行命令在粘贴时被吃掉换行：

```bash
printf -v C '%s\n' '[common]' 'bind_port = 7000' 'allow_ports = 8808,8809,8810,8811' 'auth.method = token' 'auth.token = 改成你自己的强口令' && echo "$C" > /opt/frp/frps.ini && cat /opt/frp/frps.ini
```

回显应该是这五行：

```
[common]bind_port = 7000allow_ports = 8808,8809,8810,8811auth.method = tokenauth.token = 改成你自己的强口令
```

其中 `allow_ports` 决定 frpc 最多能把哪些端口映射出去。四台打印机就写四个，不要图省事写成 `*`。

### 注册为 systemd 服务

这样服务器重启后 frps 会自动起来，不用手动干预：

```bash
printf -v U '%s\n' '[Unit]' 'Description=frps' 'After=network-online.target' 'Wants=network-online.target' '' '[Service]' 'Type=simple' 'ExecStart=/opt/frp/frps -c /opt/frp/frps.ini' 'Restart=always' 'RestartSec=3' 'LimitNOFILE=65536' '' '[Install]' 'WantedBy=multi-user.target' && echo "$U" > /etc/systemd/system/frps.service && systemctl daemon-reload && systemctl enable --now frps && systemctl is-active frps
```

最后一行输出 `active` 就是成功了。再确认端口真的在监听：

```bash
ss -lntp | grep 7000
```

应该看到一行 `LISTEN ... *:7000 ... users:(("frps",pid=...,fd=...))`。

### 在阿里云控制台放行端口

这一步命令行改不了，必须在网页控制台操作。阿里云轻量的端口管理叫「防火墙」，入口在实例详情页。

| 协议 | 端口范围 | 授权对象 |
| --- | --- | --- |
| TCP | 7000/7000 | 0.0.0.0/0 |
| TCP | 8808/8811 | 0.0.0.0/0 |

第二条写成 `8808/8811` 表示 8808 到 8811 整段，一条规则覆盖四台打印机。默认只开 22、80、443，不加这两条，后面 frpc 一定连不上，而且现象是「脚本一切正常但网页打不开」，很容易误判成程序问题。

## 打印机端部署 frpc（单台）

Arco 的 SSH 账号是 `mks`，出厂默认密码 `makerbase`，建议首次登录后执行 `passwd` 改掉。登录命令：

```bash
ssh mks@打印机IP
```

登录成功后先确认架构，在终端输入：

```bash
uname -m
```

Arco 一般输出 `aarch64`，对应 arm64 包。然后下载对应架构的 frp 压缩包，**文件名必须保持原样**，安装脚本是按文件名精确查找的：

```bash
cd ~ && curl -fsSL -o frp_0.58.1_linux_arm64.tar.gz https://aka.doubaocdn.com/s/u9TfnmfAww && ls -lh frp_0.58.1_linux_arm64.tar.gz
```

如果 `uname -m` 显示 `armv7l`，把上面的链接和文件名换成 `https://aka.doubaocdn.com/s/vnkg9CxnIA` 与 `frp_0.58.1_linux_arm.tar.gz`。

### 一条命令完成配置与启动

下面这行给第一台用（对外端口 8808，proxy 名 arco-web-1）：

```bash
P=8808 && N=1 && cd ~ && curl -fsSL https://aka.doubaocdn.com/s/1tCXmcuqdV -o install_frpc_arco.sh && sed -i "s|^SERVER_ADDR=.*|SERVER_ADDR=\"你的服务器IP\"|; s|^SERVER_PORT=.*|SERVER_PORT=\"7000\"|; s|^TOKEN=.*|TOKEN=\"arco\"|; s|^REMOTE_PORT=.*|REMOTE_PORT=\"$P\"|; s|^\[arco-web\]|[arco-web-$N]|" install_frpc_arco.sh && bash install_frpc_arco.sh
```

脚本做四件事：装到 `~/frp`、自动探测本机网页端口（8808 / 80 / 4408 依次试）、尝试注册 systemd、失败时改用 crontab `@reboot` 兜底。所以非 root 用户也能跑。

装完检查配置：

```bash
cat ~/frp/frpc.ini
```

内容应该是这样，其中 `local_port` 是脚本探测的结果，可能是 8808 也可能是 80，两种情况都正常：

```
[common]server_addr = 你的服务器IPserver_port = 7000auth.method = tokenauth.token = 改成你自己的强口令login_fail_exit = false[arco-web-1]type = tcplocal_ip = 127.0.0.1local_port = 8808remote_port = 8808
```

确认进程在跑：

```bash
pgrep -af frpc
```

### 回到服务器确认连接成功

```bash
journalctl -u frps -n 20 --no-pager | tail -12
```

连上时会有这两条：

```
client login info: [arco-web-1] login to server successstart proxy success: [arco-web-1]
```

这时候手机浏览器打开 `http://你的服务器IP:8808`，几秒内出 Fluidd 界面就算通了。

## 多台 Arco 的编号规则

一台服务器可以带多台打印机，每台占一个对外端口，**proxy 名也必须各不相同**。

| 打印机 | remote_port | proxy 名 |
| --- | --- | --- |
| 第 1 台 | 8808 | arco-web-1 |
| 第 2 台 | 8809 | arco-web-2 |
| 第 3 台 | 8810 | arco-web-3 |
| 第 4 台 | 8811 | arco-web-4 |

每台机器都要单独 SSH 进去，只改命令开头两个数字，后面完全不动：

```bash
P=8809 && N=2 && cd ~ && curl -fsSL -o frp_0.58.1_linux_arm64.tar.gz https://aka.doubaocdn.com/s/u9TfnmfAww && curl -fsSL https://aka.doubaocdn.com/s/1tCXmcuqdV -o install_frpc_arco.sh && sed -i "s|^SERVER_ADDR=.*|SERVER_ADDR=\"你的服务器IP\"|; s|^SERVER_PORT=.*|SERVER_PORT=\"7000\"|; s|^TOKEN=.*|TOKEN=\"arco\"|; s|^REMOTE_PORT=.*|REMOTE_PORT=\"$P\"|; s|^\[arco-web\]|[arco-web-$N]|" install_frpc_arco.sh && bash install_frpc_arco.sh
```

第三台把 `P=8809 && N=2` 换成 `P=8810 && N=3`，第四台换成 `P=8811 && N=4`。

为什么 proxy 名必须不同：如果两台都用 `arco-web`，frps 认为它们是同一个隧道，后连上的会把先连上的踢掉，表现为「两台打印机轮流掉线」，很难想到是命名问题。

在服务器上核对四个端口是否都在：

```bash
ss -lntp | grep -E '880[89]|881[01]'
```

## 手机端：直接用 ARCO 3D

隧道建好之后，手机端不需要再装别的客户端，直接用自带的 ARCO 3D：打开 App，填 `http://你的服务器IP:8808`（第二台改 8809，末尾不要带斜杠），保存即可。

浏览器也能看，但网站是按电脑屏幕排的版，手机上按钮小，站着操作打印机容易点错。ARCO 3D 按手指尺寸重排，进度、温度、点动、换料、Z 偏移都在一屏里。

临时只想看一眼进度时，浏览器打开同一个地址依然可用，两者看的是同一台 Fluidd，数据一致。

注意端口填的是网页端口 8808，**不是** 7125。7125 是 Moonraker API 直连的场景（比如用蒲公英 VPN 进内网时），走隧道转发时用不上。

## 常见故障对照

| 现象 | 原因与处理 |
| --- | --- |
| frpc 进程不存在 | 手动前台跑一次看报错：`~/frp/frpc -c ~/frp/frpc.ini` |
| login to server failed: i/o deadline reached | 控制台防火墙没放行 7000，回第 2 节补规则 |
| token in login does not match | 两端 token 不一致，确认都是 `arco` |
| port already used | 对外端口被别的机器占了，换一个编号 |
| 网页一片空白或一直 connecting | 网页出来了但 WebSocket 不通，先确认直连内网是否正常，再查 Arco 的 nginx 是否代理了 WebSocket |
| 能打开但提示 403 | 在 Arco 的 moonraker.conf 的 `[authorization]` 下加 `cors_domains: *://你的服务器IP:*`，然后 `sudo systemctl restart moonraker` |
| 服务器上下载脚本报 Could not resolve host | 国内 CDN 域名在海外机器上解析失败，改用 GitHub 或镜像源，本教程第 2 节已内置备用源 |

## 日常维护

### 换 token

觉得 `arco` 太弱需要换，两端一起改，先改服务器再改打印机：

```bash
sed -i 's|^auth.token = .*|auth.token = 新口令|' /opt/frp/frps.ini && systemctl restart frps
```

```bash
sed -i 's|^auth.token = .*|auth.token = 新口令|' ~/frp/frpc.ini && (systemctl restart frpc 2>/dev/null || (pkill -f "/frp/frpc"; sleep 1; nohup ~/frp/frpc -c ~/frp/frpc.ini >/dev/null 2>&1 &))
```

### 流量与带宽

只看进度、温度、文件列表，单台大约 1Mbps 以内，三台同时看也只有 1 到 3Mbps。200M 峰值带宽完全够用，且不限月流量。加摄像头画面后单台 3 到 5Mbps（480p），四台全开约 15 到 20Mbps，仍在范围内。

### 续费

这台服务器是 68 元首年特惠（1.0 折，折后 5.67 元/月），第二年恢复原价 56 元/月，约 672 元一年。所以下单时没有勾选自动续费，到期前需要决定：换新实例重新买首年特惠，或者直接放弃这台。换实例会换 IP，届时需要改 `~/frp/frpc.ini` 里的 `server_addr`，每台都要改一遍。

## 安全提醒

1. 不要把 `http://你的服务器IP:8808` 和 token 发到群里、论坛或截图里。知道地址的人都能打开你的打印机，甚至发起打印。
2. `allow_ports` 保持只写具体端口，不要写成 `*`。
3. 不需要时可以停掉隧道：服务器上 `systemctl stop frps`，或打印机上停掉 frpc，外面的地址立刻失效。
4. 如果只是临时看一次进度，更简单的做法是继续用蒲公英 VPN 那套，不用长期暴露公网端口。

