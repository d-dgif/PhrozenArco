#!/usr/bin/env bash
# 首次推送到 GitHub 用这个脚本，执行前先改 REPO 变量
set -e
REPO="你的GitHub用户名/arco3d"

git init -b main
git add .
git commit -m "ARCO 3D v1.0：项目说明与 frp 部署文档"
git remote add origin "git@github.com:${REPO}.git" 2>/dev/null || git remote set-url origin "git@github.com:${REPO}.git"
git push -u origin main
