#!/bin/bash
# ============================================================
# 普罗森 Arco 本体安装 frpc（SSH 可用的情况）
# 走 TCP 转发：对外 http://云服务器IP:8808 直接就是 Arco 网页
# 特点：装在 $HOME/frp（可写目录）；systemd 失败自动 crontab 兜底
# 用法：改参数 → chmod +x install_frpc_arco.sh && ./install_frpc_arco.sh
# ============================================================

# ---------- 需要你改的地方 ----------
SERVER_ADDR="你的云服务器公网IP"
SERVER_PORT="7000"
TOKEN="和 install_frps.sh 里一致的密码"
REMOTE_PORT="8808"        # 对外暴露的端口，访问 http://云IP:8808
# ------------------------------------

FRP_VER="0.58.1"
WORK_DIR="$HOME/frp"
SERVICE="/etc/systemd/system/frpc.service"

set -e

case "$(uname -m)" in
    aarch64|arm64) PLAT="linux_arm64" ;;
    armv7l|armv6l|arm) PLAT="linux_arm" ;;
    x86_64|amd64) PLAT="linux_amd64" ;;
    *) echo "不支持的架构: $(uname -m)"; exit 1 ;;
esac

# 自动探测 Arco 网页端口（新版固件 8808，老固件 80）
LOCAL_PORT=""
for p in 8808 80 4408; do
    if curl -s -m 2 -o /dev/null "http://127.0.0.1:${p}" 2>/dev/null; then
        LOCAL_PORT="$p"
        break
    fi
done
if [ -z "$LOCAL_PORT" ]; then
    LOCAL_PORT="8808"
    echo "    没探测到网页端口，默认 8808（不对的话手动改脚本里的 LOCAL_PORT）"
fi
echo "==> 架构 $(uname -m) → $PLAT ；Arco 网页端口 $LOCAL_PORT"

echo "==> 1/5 准备 frpc"
mkdir -p "$WORK_DIR"
cd "$WORK_DIR"
if [ ! -x "$WORK_DIR/frpc" ]; then
    LOCAL_TAR=""
    for d in "$HOME" "$(dirname "$0")" "$WORK_DIR"; do
        if [ -f "$d/frp_${FRP_VER}_${PLAT}.tar.gz" ]; then
            LOCAL_TAR="$d/frp_${FRP_VER}_${PLAT}.tar.gz"; break
        fi
    done

    if [ -n "$LOCAL_TAR" ]; then
        echo "    用本地包 $LOCAL_TAR"
        cp "$LOCAL_TAR" ./frp.tar.gz
    else
        echo "    尝试从 GitHub 下载（失败就手动传包上来）"
        curl -fL --retry 2 -o frp.tar.gz \
          "https://github.com/fatedier/frp/releases/download/v${FRP_VER}/frp_${FRP_VER}_${PLAT}.tar.gz" || {
            echo "    下载失败：把 frp_${FRP_VER}_${PLAT}.tar.gz 传到 $HOME 或 $WORK_DIR 后重跑。"
            exit 1
          }
    fi
    tar -xzf frp.tar.gz
    cp "frp_${FRP_VER}_${PLAT}/frpc" "$WORK_DIR/frpc"
    chmod +x "$WORK_DIR/frpc"
    rm -rf "frp_${FRP_VER}_${PLAT}" frp.tar.gz
fi

echo "==> 2/5 写配置"
cat > "$WORK_DIR/frpc.ini" <<EOF
[common]
server_addr = ${SERVER_ADDR}
server_port = ${SERVER_PORT}
auth.method = token
auth.token = ${TOKEN}
login_fail_exit = false

[arco-web]
type = tcp
local_ip = 127.0.0.1
local_port = ${LOCAL_PORT}
remote_port = ${REMOTE_PORT}
EOF

echo "==> 3/5 自启"
SYSTEMD_OK=0
if command -v systemctl >/dev/null 2>&1 && [ "$(id -u)" = "0" ]; then
    cat > "$SERVICE" <<EOF
[Unit]
Description=frpc client for Arco
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=${WORK_DIR}/frpc -c ${WORK_DIR}/frpc.ini
Restart=always
RestartSec=5
User=$(id -un)

[Install]
WantedBy=multi-user.target
EOF
    if systemctl daemon-reload && systemctl enable frpc >/dev/null 2>&1 && systemctl restart frpc; then
        SYSTEMD_OK=1
        echo "    systemd 服务已启用"
    else
        echo "    systemd 不行，改 crontab 兜底"
    fi
fi

CRON_LINE="@reboot $WORK_DIR/frpc -c $WORK_DIR/frpc.ini >/dev/null 2>&1 &"
if ! crontab -l 2>/dev/null | grep -qF "$WORK_DIR/frpc"; then
    ( crontab -l 2>/dev/null; echo "$CRON_LINE" ) | crontab - 2>/dev/null \
        && echo "    已加 crontab @reboot" || echo "    crontab 不可用"
fi

if [ "$SYSTEMD_OK" = "0" ]; then
    nohup "$WORK_DIR/frpc" -c "$WORK_DIR/frpc.ini" >/dev/null 2>&1 &
    echo "    已后台启动"
fi

echo "==> 4/5 检查"
sleep 4
if pgrep -f "$WORK_DIR/frpc" >/dev/null; then
    echo "    frpc 运行中 ✅"
else
    echo "    frpc 没起来，前台跑一下看日志："
    echo "    $WORK_DIR/frpc -c $WORK_DIR/frpc.ini"
fi

echo "==> 5/5 若浏览器访问报 403，在打印机上改 moonraker.conf 加："
echo "      [authorization]"
echo "      cors_domains:"
echo "        *://${SERVER_ADDR}:*"
echo "    然后 sudo systemctl restart moonraker"
echo
echo "访问：http://${SERVER_ADDR}:${REMOTE_PORT}"
echo "Mobileraker 主机地址填：http://${SERVER_ADDR}:${REMOTE_PORT}"
