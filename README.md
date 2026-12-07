# 项目名称

Android SSH 终端客户端，使用 Kotlin 编写，基于 JSch 实现 SSH 连接并内置轻量终端模拟器。

## 功能特性

- **内置本机终端**：主机列表内置「本机终端」入口，无需服务器即可运行 Android 自带的 `/system/bin/sh`（toybox）。
- **主机管理**：添加、编辑、删除 SSH 主机，支持自定义名称、地址、端口与用户名。
- **两种认证方式**：密码认证，或粘贴 / 从文件导入 OpenSSH / PEM 私钥（支持私钥口令）。
- **安全的凭据存储**：主机信息与密码、私钥通过 `EncryptedSharedPreferences`（AES-256-GCM）加密保存在本机。
- **主机密钥校验**：首次连接提示指纹，密钥变更时给出中间人攻击警告，并以 OpenSSH `known_hosts` 格式持久化。
- **交互式终端**：内置 VT/ANSI 终端模拟器，支持颜色、光标定位与常见转义序列。
- **快捷按键**：两排按键，提供 Esc、Tab、Ctrl / Alt 粘滞修饰键、方向键、Home / End、`|` `~` `/` `-` 常用符号、C-c 组合键与粘贴。
- **本地命令行体验**：本机终端支持本地回显、退格、左右移动、历史命令、Tab 文件名补全、Ctrl+C 终止命令、Ctrl+D 结束输入与内置 `cd` / `pwd` / `export` 等命令。
- **会话菜单**：复制全部输出、粘贴、清屏、调整字号、断开 / 重连。

## 环境要求

- Android Studio（建议最新稳定版）
- JDK 17
- Android SDK：`compileSdk 36`，`minSdk 24`，`targetSdk 36`
- Gradle 8.13（随项目 wrapper 提供，无需单独安装）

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
app/src/main/java/com/sshterm/
├── MainActivity.kt            # 主机列表入口
├── local/
│   └── LocalShellSession.kt   # 本机 Shell（/system/bin/sh + 行编辑）
├── data/
│   ├── Host.kt                # 主机数据模型
│   └── HostStore.kt           # 加密的主机与凭据存储
├── ssh/
│   ├── SshConfig.kt           # SSH 连接参数
│   ├── SshConnection.kt       # 会话建立与数据收发
│   ├── FileHostKeyRepository.kt # known_hosts 实现
│   └── HostKeyInfo.kt         # 主机密钥指纹信息
├── terminal/
│   ├── TerminalActivity.kt    # 终端会话界面
│   ├── TerminalView.kt        # 终端渲染与输入
│   ├── TerminalEmulator.kt    # VT/ANSI 解析与屏幕缓冲
│   ├── Ansi.kt                # ANSI 颜色与属性
│   └── Cell.kt                # 终端字符单元
├── ui/
│   ├── HostAdapter.kt         # 主机列表适配器
│   └── HostEditActivity.kt    # 新增 / 编辑主机
└── util/                      # 工具类（Base64、WindowInsets 等）
```

## 依赖

- `androidx.core:core-ktx`
- `androidx.appcompat:appcompat`
- `androidx.recyclerview:recyclerview`
- `androidx.constraintlayout:constraintlayout`
- `androidx.lifecycle:lifecycle-runtime-ktx`
- `androidx.security:security-crypto`
- `com.google.android.material:material`
- `com.github.mwiede:jsch`（SSH 协议实现）

## 本机终端

主机列表顶部的「本机终端」直接在当前手机上运行命令，不需要 SSH 服务器：

```text
ls -l            # toybox 命令
cat notes.txt
echo hello
getprop ro.product.model
```

- 命令以应用自身 UID 运行，**没有 root 权限**
- 只能访问应用可访问的目录（默认位于应用私有目录 `files/home`）
- 支持 `cd`、`pwd`、`clear`、`history`、`export`、`unset`、`exit` 等内置命令
- Tab 补全文件名，上下方向键翻历史，Ctrl+C 终止正在运行的命令

## 安全说明

- 所有主机凭据仅保存在本机应用私有目录的加密存储中，不会上传到任何服务器。
- 首次连接会显示服务器主机密钥指纹，请与服务器实际指纹核对后再信任。
- 若提示“主机密钥已更改”，可能意味着服务器更换了密钥或存在中间人攻击，请谨慎处理。
- 请勿将私钥、密码或签名文件提交到版本库（`.gitignore` 已排除常见签名文件与本地配置）。

## 许可证

本项目暂未声明开源许可证。
