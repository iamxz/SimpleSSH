# SimpleSSH

[![CI](https://github.com/iamxz/SimpleSSH/actions/workflows/ci.yml/badge.svg)](https://github.com/iamxz/SimpleSSH/actions/workflows/ci.yml)
[![Release](https://github.com/iamxz/SimpleSSH/actions/workflows/release.yml/badge.svg)](https://github.com/iamxz/SimpleSSH/actions/workflows/release.yml)

Android SSH 终端客户端，使用 Kotlin 编写，基于 JSch 实现 SSH 连接。终端模拟与渲染使用 [ConnectBot Terminal](https://github.com/connectbot/termlib)（`org.connectbot:termlib`，libvterm + Compose，Apache-2.0）。

## 功能特性

- **多语言界面**：跟随系统语言自动切换，中文系统显示中文，其他语言默认显示英文；也可在设置中手动选择「跟随系统 / English / 简体中文」。
- **主机管理**：添加、编辑、删除 SSH 主机，支持自定义名称、地址、端口与用户名。
- **两种认证方式**：密码认证，或粘贴 / 从文件导入 OpenSSH / PEM 私钥（支持私钥口令）。
- **安全的凭据存储**：主机信息与密码、私钥通过 `EncryptedSharedPreferences`（AES-256-GCM）加密保存在本机。
- **主机密钥校验**：首次连接提示指纹，密钥变更时给出中间人攻击警告，并以 OpenSSH `known_hosts` 格式持久化。
- **交互式终端**：基于 libvterm 的终端模拟（ConnectBot termlib），支持 256 色 / 真彩、宽字符与中日韩文字、自动换行、备用屏幕（vim / htop 等全屏程序）、选区与长按复制、双指缩放。
- **快捷按键**：两排按键，提供 Esc、Tab、Ctrl / Alt 粘滞修饰键（对软键盘输入同样生效）、方向键、Home / End、`|` `~` `/` `-` 常用符号、C-c 组合键与粘贴。
- **输入位置跟随**：软键盘弹出/收起、屏幕旋转、分屏等窗口变化后，终端按新尺寸重新排版并把新网格同步给远端 PTY；回车提交时带回到底部。
- **会话后台运行**：在终端界面按返回只会退出界面，SSH 会话继续在后台运行；主机列表会显示「进行中」状态，点击即可回到原来的终端并保留输出。
- **会话菜单**：复制全部输出、粘贴、清屏、调整字号、重新连接 / 断开连接。
- **设置与声明**：设置页可切换应用语言、查看版本信息，并查看开源软件声明（Apache 2.0、BSD-3-Clause、GPLv2 + Classpath Exception 许可全文）。

## 环境要求

- Android Studio（建议最新稳定版）
- JDK 17
- Android SDK：`compileSdk 37`（minor 1，需 Android SDK Platform 37.1），`minSdk 24`，`targetSdk 36`
- Gradle 9.9.3 + AGP 9.1 + Kotlin 2.4（随项目 wrapper 提供，无需单独安装）

## 构建与运行

1. 使用 Android Studio 打开项目根目录。
2. 确认 `local.properties` 中的 `sdk.dir` 指向本机 Android SDK。
3. 同步 Gradle 后直接运行：

```bash
./gradlew assembleDebug        # 构建 Debug APK
./gradlew installDebug         # 安装到已连接的设备
./gradlew test                 # 运行单元测试
./gradlew lint                 # 运行静态检查
```

产物位于 `app/build/outputs/apk/`。

## 项目结构

```
app/src/main/java/com/iamxz/simplessh/
├── MainActivity.kt            # 主机列表入口
├── data/
│   ├── Host.kt                # 主机数据模型
│   └── HostStore.kt           # 加密的主机与凭据存储
├── ssh/
│   ├── SshConfig.kt           # SSH 连接参数
│   ├── SshConnection.kt       # 会话建立与数据收发
│   ├── FileHostKeyRepository.kt # known_hosts 实现
│   └── HostKeyInfo.kt         # 主机密钥指纹信息
├── session/
│   ├── TerminalSession.kt     # 可脱离界面存活的终端会话
│   └── TerminalSessionManager.kt # 进行中会话的进程内注册表
├── terminal/
│   └── TerminalActivity.kt    # 终端会话界面（Compose 终端 + 按键栏）
├── ui/
│   ├── HostAdapter.kt         # 主机与进行中会话列表适配器
│   ├── HostEditActivity.kt    # 新增 / 编辑主机
│   ├── SettingsActivity.kt    # 设置（语言 / 关于 / 开源声明）
│   └── LicensesActivity.kt    # 开源软件许可全文
└── util/                      # 工具类（Base64、WindowInsets、AppLanguage 等）
```

开源软件声明全文放在 `app/src/main/assets/open_source_licenses.html`（英文）与
`open_source_licenses-zh.html`（中文），由设置页进入查看。

## 依赖

- `androidx.core:core-ktx`
- `androidx.appcompat:appcompat`
- `androidx.recyclerview:recyclerview`
- `androidx.constraintlayout:constraintlayout`
- `androidx.lifecycle:lifecycle-runtime-ktx`
- `androidx.security:security-crypto`
- `com.google.android.material:material`
- `com.github.mwiede:jsch`（SSH 协议实现）
- `org.connectbot:termlib`（libvterm 终端模拟 + Compose 渲染，Apache-2.0）
- `androidx.compose:compose-bom`（`ui` / `foundation` / `material3`）

## 安全说明

- 所有主机凭据仅保存在本机应用私有目录的加密存储中，不会上传到任何服务器。
- 首次连接会显示服务器主机密钥指纹，请与服务器实际指纹核对后再信任。
- 若提示“主机密钥已更改”，可能意味着服务器更换了密钥或存在中间人攻击，请谨慎处理。
- 请勿将私钥、密码或签名文件提交到版本库（`.gitignore` 已排除常见签名文件与本地配置）。

## 自动构建与发布

项目使用 GitHub Actions 完成持续集成与发布：

- **CI**（`.github/workflows/ci.yml`）：推送或提交 Pull Request 到 `main` 时，自动运行单元测试、Lint 和 Debug 构建，并上传 APK 产物。
- **Release**（`.github/workflows/release.yml`）：推送 `v*` 标签时自动构建 APK，并创建 GitHub Release（发布页）。未配置签名时发布会回退为 Debug 签名 APK，同样可以直接安装。

发布新版本（先按语义化版本修改 `app/build.gradle.kts` 里的 `versionCode` 与 `versionName` 默认值）：

```bash
git tag v1.0.1
git push origin v1.0.1
```

发布页会自动生成更新说明，并附带与标签同名的 APK（如 `SimpleSSH-v1.0.1.apk`）。也可以在 Actions 页面手动触发 Release 工作流并填写标签名。

如需替换某个有问题的发布：先在仓库 Releases 页面删除对应的 Release，再删除标签并重新打标签，工作流会重新构建并创建发布页。

```bash
git push --delete origin v1.0.1   # 只删标签；Release 需在网页上删除
```

如需发布正式签名的 APK，在仓库 `Settings → Secrets and variables → Actions` 中添加以下 Secret：

| Secret | 说明 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 签名密钥库的 Base64 内容，可用 `base64 -i release.jks \| tr -d '\n'` 生成 |
| `ANDROID_KEYSTORE_PASSWORD` | 密钥库密码 |
| `ANDROID_KEY_ALIAS` | 密钥别名 |
| `ANDROID_KEY_PASSWORD` | 密钥密码 |

## 更新日志

### v1.0.1

- **终端层改用 ConnectBot termlib**（`org.connectbot:termlib`，libvterm + Compose）：支持 256 色 / 真彩、宽字符与中日韩文字、备用屏幕（vim / htop 等）、选区与长按复制、双指缩放；替换原先自研的 VT 解析与渲染实现。
- **会话脱离界面存活**：在终端界面按返回只会退出界面，SSH 会话继续在后台运行；主机列表显示「进行中」，点击即可回到原终端并保留输出。
- **修复**：软键盘弹出 / 收起、旋转与分屏后，终端按新尺寸重排并将新网格同步给远端 PTY（`window-change`）；全屏程序中的点击可按鼠标上报转发。
- **移除**：内置「本机终端」（在应用内运行 `/system/bin/sh`）。
- **构建升级**：Gradle 9.9.3、AGP 9.1、Kotlin 2.4、`compileSdk 37`（minor 1）。

### v1.0.0

- 首个公开版本：主机管理、密码与私钥认证、加密存储、主机密钥校验、交互式终端与快捷按键、多语言界面与开源软件声明。

## 许可证

本项目暂未声明开源许可证。
