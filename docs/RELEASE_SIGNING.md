# 发布签名配置指南

本文汇总 SimpleSSH 在 GitHub Actions 中为发布 APK 配置正式签名所需的全部步骤与资料。

## 背景

- 发布工作流 [`.github/workflows/release.yml`](../.github/workflows/release.yml) 在检测到
  `ANDROID_KEYSTORE_BASE64` 时，读取 keystore 环境变量并执行 `assembleRelease`，产出正式签名 APK。
- 未配置签名 Secret 时，构建仍执行 `assembleRelease`（R8 收缩生效），但回退使用 debug 证书签名，
  仅供测试安装，不应作为正式发布。
- 构建配置见 [`app/build.gradle.kts`](../app/build.gradle.kts) 中的 `signingConfigs`。

## 1. 生成 keystore

已有正式 keystore 可跳过本步，直接进入第 2 步。

```bash
keytool -genkeypair -v \
  -keystore ~/simplessh-release.jks \
  -alias simplessh \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storetype PKCS12 \
  -dname "CN=SimpleSSH, O=iamxz, C=CN"
```

执行后会提示设置两次密码，store 密码与 key 密码保持一致即可。

参数说明：

| 参数 | 含义 |
| --- | --- |
| `-keystore` | keystore 文件路径，务必放在仓库目录之外 |
| `-alias` | 密钥别名，需与 Secret `ANDROID_KEY_ALIAS` 一致 |
| `-keyalg RSA -keysize 4096` | 密钥算法与长度 |
| `-validity 10000` | 有效期（天），约 27 年 |
| `-storetype PKCS12` | keystore 格式，JDK 17 默认且推荐 |

## 2. 备份 keystore 与密码

- 将 keystore 文件与密码存入密码管理器，并异地备份。
- **keystore 一旦丢失，已发布应用将无法继续覆盖升级**，只能更换包名或让用户卸载重装。
- 仓库的 [`.gitignore`](../.gitignore) 已排除 `*.jks` 与 `*.keystore`，请勿手动提交。

## 3. 转换为 Base64

```bash
# macOS
base64 -i ~/simplessh-release.jks | tr -d '\n' | pbcopy

# Linux
base64 -w0 ~/simplessh-release.jks
```

输出内容即 `ANDROID_KEYSTORE_BASE64` 的值（可直接粘贴）。

## 4. 配置 GitHub Secrets

仓库页面 → `Settings → Secrets and variables → Actions → New repository secret`，逐个添加：

| Secret 名称 | 值 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 第 3 步生成的 Base64 |
| `ANDROID_KEYSTORE_PASSWORD` | keystore 密码 |
| `ANDROID_KEY_ALIAS` | `simplessh` |
| `ANDROID_KEY_PASSWORD` | key 密码（通常与 keystore 密码相同） |

注意：Secret 保存后无法回读，配置前请确认内容无误并已在本地留存。

## 5. 本地验证（可选）

构建配置从环境变量读取签名信息，可在本地模拟 CI 的正式签名构建：

```bash
ANDROID_KEYSTORE_PATH=~/simplessh-release.jks \
ANDROID_KEYSTORE_PASSWORD='<YOUR_PASSWORD>' \
ANDROID_KEY_ALIAS=simplessh \
ANDROID_KEY_PASSWORD='<YOUR_PASSWORD>' \
./gradlew assembleRelease
```

产物路径：`app/build/outputs/apk/release/app-release.apk`。

## 6. 发布并验证签名

推送新版本标签触发发布工作流：

```bash
git tag v1.0.4 && git push origin v1.0.4
```

下载发布产物后校验证书：

```bash
apksigner verify --print-certs SimpleSSH-v1.0.4.apk
```

- 正式签名：证书显示 `CN=SimpleSSH`
- 回退签名：证书显示 `CN=Android Debug`，说明 Secret 未生效，需检查第 4 步

## 注意事项

- 已安装 v1.0.1–v1.0.3（debug 证书签名）的用户，需卸载后重装一次正式签名包；此后同一 keystore
  签名的版本可正常覆盖升级。
- CI 每次运行生成的 debug 证书不同，未配置正式签名时跨版本升级也可能需要先卸载。
- 更换 keystore 等同于更换应用签名，升级链路会中断，切勿在版本迭代中随意更换。
