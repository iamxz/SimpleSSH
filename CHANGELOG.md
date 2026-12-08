# 更新日志

本文件记录用户可见的变更。格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循[语义化版本](https://semver.org/lang/zh-CN/)。

## [1.0.4]

### 变更

- 发布 APK 改用正式签名证书（此前为 debug 证书），已安装 1.0.1–1.0.3 的用户需卸载后重装一次，此后可正常覆盖升级。

## [1.0.3]

### 变更

- 发布 APK 仅保留 `arm64-v8a`，包体积从约 31MB 降至约 7.3MB。
- 未配置签名 Secret 时，CI 改为用 debug 证书签名经过 R8 收缩的 release 包，不再回退发布未压缩的 debug 包。

## [1.0.2]

### 新增

- 会话保活前台服务：SSH 会话在应用退到后台或息屏后保持在线，常驻通知显示活动会话数，并提供「全部断开」操作。
- SSH 心跳探测：空闲连接每 20 秒发送一次 keep-alive，连续 3 次无响应判定断线。

### 修复

- JSch 的 `ServerAliveInterval` / `ConnectTimeout` 原先通过 `setConfig` 设置，库在构造 `Session` 时已读取完毕而实际未生效，改为调用对应 setter。

## [1.0.1]

### 变更

- 终端层改用 ConnectBot termlib（`org.connectbot:termlib`，libvterm + Compose），替换原先自研的 VT 解析与渲染实现，新增 256 色 / 真彩、宽字符与中日韩文字、备用屏幕（vim、htop 等）、选中复制与双指缩放。
- 会话可脱离界面存活：在终端界面按返回只退出界面，SSH 会话继续后台运行；主机列表显示「进行中」，点击可回到原终端并保留输出。
- 构建升级：Gradle 9.9.3、AGP 9.1、Kotlin 2.4、`compileSdk 37`（minor 1）。

### 修复

- 软键盘弹出 / 收起、屏幕旋转与分屏后，终端按新尺寸重排，并将新网格同步给远端 PTY（`window-change`）。
- 全屏程序中的点击可按鼠标上报转发至远端。

### 移除

- 内置「本机终端」（在应用内运行 `/system/bin/sh`）。

## [1.0.0]

### 新增

- 首个公开版本：主机管理、密码与私钥认证、加密存储、主机密钥校验、交互式终端与快捷按键、多语言界面与开源软件声明。
