# 1.8.2 静态前端的本地验证替换

## 范围

2026-12-04 为验证 Live 会话的后台子代理状态展示，把工作区
`apps/dashboard/frontend/dist/` 的构建产物覆盖复制到了：

`/home/tsien/pi-stack/pitsien/releases/1.8.2/frontend/dist/`

后端 `dashboard/server.mjs` 的 `DIST_DIR` 是 `<release>/frontend/dist`，所以只构建工作区
不会改变 app 实际提供的页面。此次只替换静态 SPA 产物，未修改后端 bundle、已安装扩展或
其他 release 文件。Workbench 扩展本身通过 `~/.config/pitsien/config.json` 从工作区加载。

## 已知偏离

这使 1.8.2 安装目录不再与 `install.json` 的 `buildTreeSha256` / manifest 完全一致。
这是有意的本地验证偏离，不是正式发版。验证满意后应通过一次正式 release 消除偏离。

## 备份与回滚

替换前的完整目录保存在：

`/home/tsien/pi-stack/pitsien/backup/frontend-dist-1.8.2-20261204-161500/`

实际备份命令使用了当时时间戳；如目录名不同，以 `ls -dt
/home/tsien/pi-stack/pitsien/backup/frontend-dist-1.8.2-* | head -1` 找最新一份。

回滚：

```bash
release=/home/tsien/pi-stack/pitsien/releases/1.8.2
backup=$(ls -dt /home/tsien/pi-stack/pitsien/backup/frontend-dist-1.8.2-* | head -1)
rm -rf "$release/frontend/dist"
cp -a "$backup" "$release/frontend/dist"
```

## 验证证据

新 bundle `assets/index-D0EyGuWY.js` 包含 `子任务已完成` 和 `已受理 / 排队中`；
`http://127.0.0.1:7777/` 已引用该 bundle。