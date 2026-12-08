# SimpleSSH

![Android](https://img.shields.io/badge/Android-24%2B-3DDC84?logo=android\&logoColor=white)

![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin\&logoColor=white)

**在手机上连接 Linux 服务器的轻量 SSH 客户端。**

保存常用主机，用密码或私钥登录，进入完整可用的交互式终端——vim、htop、tmux 等全屏程序运行如常。

---

> **设计取舍**：只做「连上去、敲命令」。不含 SFTP、端口转发或云同步，把精力集中在终端体验本身。

## 目录

- [功能](#功能)
- [快速开始](#快速开始)
- [项目结构](#项目结构)
- [技术选型](#技术选型)
- [设计要点](#设计要点)
- [安全模型](#安全模型)
- [持续集成与发布](#持续集成与发布)
- [更新日志](#更新日志)
- [许可证](#许可证)

## 功能

- **主机管理** — 新增、编辑、删除条目，自定义名称、地址、端口与用户名。
- **认证方式** — 密码，或 OpenSSH / PEM 私钥（可粘贴、可从文件导入，支持私钥口令）。
- **凭据保护** — 主机与凭据经 `EncryptedSharedPreferences`（AES-256-SIV / AES-256-GCM）加密后仅存本机；主机密钥以 OpenSSH `known_hosts` 格式持久化。
- **终端体验** — 256 色 / 真彩、宽字符与中日韩文字、自动换行、备用屏幕（vim、htop 等全屏程序）、选中复制、双指缩放。  
  |  |  |  
  | --- | --- |
- **按键栏** — Esc、Tab、方向键、Home / End、`|` `~` `/` `-`、`C-c` 与粘贴；Ctrl / Alt 为粘滞修饰键，同样作用于软键盘输入。
- **后台会话** — 在终端界面返回不会断开连接，主机列表显示「进行中」，点击即可回到原会话并保留输出。
- **会话菜单** — 复制全部、粘贴、清屏、调整字号、重连 / 断开。
- **多语言** — 跟随系统，或手动选择 English / 简体中文；应用内可查看开源许可证全文（中英）。

## 快速开始

### 环境要求

| 项目          | 要求                                                                |
| :---------- | :---------------------------------------------------------------- |
| JDK         | 17                                                                |
| Android SDK | Platform 37.1（`compileSdk 37`，minor 1）、`targetSdk 36`、`minSdk 24` |
| 构建工具        | Gradle 9.9.3 + AGP 9.1 + Kotlin 2.4（随 wrapper 提供）                 |
| IDE         | Android Studio 最新稳定版                                              |

### 构建与运行

```bash
git clone git@github.com:iamxz/SimpleSSH.git
cd SimpleSSH

./gradlew assembleDebug   # 构建 Debug APK
./gradlew installDebug    # 安装到已连接的设备
./gradlew test            # 单元测试（JVM + Robolectric）
./gradlew lint            # 静态检查
```

首次构建前确认 `local.properties` 中的 `sdk.dir` 指向本机 Android SDK（用 Android Studio 打开项目会自动生成）。产物位于 `app/build/outputs/apk/`。

## 项目结构

<details>

<summary>展开查看目录树</summary>

```text
app/src/main/java/com/iamxz/simplessh/
├── MainActivity.kt          # 主机列表入口
├── data/                    # Host 模型与加密存储 HostStore
├── ssh/                     # 连接、主机密钥校验、指纹信息
├── session/                 # 与界面解耦的终端会话及其进程内注册表
├── terminal/                # 终端界面、鼠标上报
├── ui/                      # 主机编辑、设置、开源许可证
└── util/                    # 语言切换、Base64、WindowInsets
```

单元测试位于 `app/src/test/`，覆盖会话生命周期、SSH 接线、布局与字符串资源。

</details>

## 技术选型

| 能力      | 实现                                                                                    | 许可           |
| :------ | :------------------------------------------------------------------------------------ | :----------- |
| SSH 传输  | [`com.github.mwiede:jsch`](https://github.com/mwiede/jsch)                            | BSD-3-Clause |
| 终端模拟与渲染 | [`org.connectbot:termlib`](https://github.com/connectbot/termlib)（libvterm + Compose） | Apache-2.0   |
| 加密存储    | `androidx.security:security-crypto`                                                   | Apache-2.0   |
| 界面      | Jetpack Compose、Material Components、AppCompat                                         | Apache-2.0   |

项目遵循「优先复用成熟开源实现」的原则：不自行实现 VT 解析、文本选区、缩放或输入法桥接，终端行为一律以上游库为准。开发约定见 [`AGENTS.md`](AGENTS.md)。

## 设计要点

- **会话与界面解耦** — 终端状态归 `TerminalSession`，界面只 attach 同一个 emulator，`Activity` 不持有第二份状态，因此会话可脱离界面存活。
- **网格一致** — PTY 行列数与可视网格严格同步：Compose 上报的网格同时写入 emulator 并用于远端 `window-change`。
- **线程模型** — 主线程只处理 UI；远端数据由 reader 线程写入 emulator，socket 写操作走单线程队列。

## 安全模型

- 凭据仅保存在本机应用私有目录的加密存储中，不上传任何服务器。
- 首次连接展示服务器主机密钥指纹，需与服务器实际指纹核对后再信任；密钥变更时中止连接并提示可能的中间人攻击。
- 仓库不包含私钥、密码或签名文件，`.gitignore` 已排除常见签名文件与本地配置；发布签名由 CI Secret 注入。

## 持续集成与发布

- **CI**（`.github/workflows/ci.yml`）：向 `main` 推送或提交 Pull Request 时执行 `testDebugUnitTest`、`lintDebug`、`assembleDebug`，并上传 APK 与失败报告。
- **Release**（`.github/workflows/release.yml`）：推送 `v*` 标签或手动触发工作流，构建 APK 并创建 GitHub Release。

```bash
git tag v1.0.4 && git push origin v1.0.4
```

版本名取自标签（`APP_VERSION_NAME`），`versionCode` 需在 `app/build.gradle.kts` 中手动递增。

<details>

<summary>展开查看签名 Secret 配置</summary>

正式签名需在仓库 `Settings → Secrets and variables → Actions` 中配置：

| Secret                      | 说明                                        |
| :-------------------------- | :---------------------------------------- |
| `ANDROID_KEYSTORE_BASE64`   | 密钥库文件的 Base64，`base64 -w0 release.jks` 生成 |
| `ANDROID_KEYSTORE_PASSWORD` | 密钥库密码                                     |
| `ANDROID_KEY_ALIAS`         | 密钥别名                                      |
| `ANDROID_KEY_PASSWORD`      | 密钥密码                                      |

未配置签名时，CI 会用 debug 证书签名经过 R8 收缩的 release 包，同样可直接安装。
发布 APK 仅包含 `arm64-v8a`，体积约 7.3MB；debug 构建仍保留全部 ABI 以便在模拟器上调试。

</details>

## 更新日志

见 [`CHANGELOG.md`](CHANGELOG.md)。

## 许可证

本项目尚未声明开源许可证。第三方组件及其许可全文见应用内「设置 → 开源软件许可证」，或 `app/src/main/assets/open_source_licenses*.html`。
