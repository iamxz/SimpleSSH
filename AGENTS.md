# AGENTS.md

给在本仓库工作的 AI / 协作者的约定。与 `README.md` 冲突时以本文件为准。

## 第一原则：优先用开源，避免自研

**能力范围内的实现，先找现成的开源项目，不要自己从零写。**

在引入或新写任何模块之前，按顺序判断：

1. **先搜索成熟开源库**：是否能通过 Gradle 依赖（Maven Central / JitPack）直接引入？
   - 引入前确认：许可证可接受（优先 Apache-2.0 / MIT / BSD）、仍在维护或有稳定版本、
     体积与 minSdk 兼容、不引入不需要的传递依赖。
2. **能配置就不要写代码**：库本身带的能力优先复用（例如终端模拟器自带的输入、选区、
   缩放、粘贴），不要在外层再包一层定制实现。
3. **确实需要自研时**，必须同时满足并写清理由：
   - 没有可用的开源方案，或现有方案的许可证与本项目不兼容；
   - 或现有方案在关键指标（体积、内存、性能、Android 版本兼容）上明显不可接受；
   - 在代码里用注释写明「为什么不用现成库」，并在 PR/提交说明中给出对比结论。

反例（不要这样做）：为了几十行逻辑自己写一套 ANSI 解析、自己做文本选区、自己实现
输入法桥接、自己实现文件选择器。

正例：SSH 用 `mwiede/jsch`；加密存储用 `androidx.security`；UI 用 Material Components；
表格/PDF/图片解码等一律优先现有库。

### 当前的「自研区」与技术债

终端层已完成迁移，**不要再自己写 VT 解析、渲染、选区或输入法桥接**：

| 能力 | 现用实现 | 说明 |
| --- | --- | --- |
| VT/ANSI 解析、屏幕缓冲、滚动、选区、缩放、软键盘输入 | `org.connectbot:termlib`（Apache-2.0，libvterm + Compose） | 编译期依赖，禁止 fork 或改造；缺能力时优先查上游是否已有开关 |
| SSH 传输 | `com.github.mwiede:jsch` | |
| 加密存储 | `androidx.security` | |

- 终端会话状态（`TerminalSession.emulator`）与 UI 解耦：屏幕只是 attach 到同一个
  emulator，禁止在 Activity 里持有第二份终端状态。
- 键盘输出统一走 `onKeyboardInput` → `TerminalSession.writeToRemote`；按键栏用
  `emulator.dispatchKey/modifier` 让 libvterm 决定编码（应用光标模式等）。
- 若某个 TUI 行为不对（Tab、鼠标、备用屏幕等），先确认远端 `TERM` 与程序自身绑定，
  再看库是否已支持；**不要回退到自研实现**。
- 鼠标上报是 termlib 的空白：`TerminalActivity` 用 `pointerInput` 旁听短按并把单元格
  坐标交给 `TerminalSession.sendMouseClick`，`terminal/MouseReporting.kt` 只记住
  DECSET/DECRST 的鼠标模式（9/1000/1002/1003/1006）并编码 SGR 或 X10 点击。
  它**不是** VT 解析器，别往里加别的转义序列处理；需要滚轮/拖拽上报时优先找上游 API。

判断标准：**如果某个 bug 是因为自研实现的边界情况没覆盖（例如终端行为、协议兼容），
优先评估「换成开源实现」而不是「再补一个特例分支」。**

## 构建与验证

```bash
./gradlew assembleDebug     # 构建 Debug APK
./gradlew test              # JVM + Robolectric 单元测试
./gradlew lint              # 静态检查
```

- JDK 17，`compileSdk 37`（minor 1，需 Android SDK Platform 37.1），`minSdk 24`。
- Gradle 9.9.3 + AGP 9.1 + Kotlin 2.4（AGP 9 内置 Kotlin 需关闭：`android.builtInKotlin=false`）。
- 改动终端会话、SSH 接线或按键映射后必须跑 `./gradlew testDebugUnitTest`；
  `TerminalFlowTest` 覆盖会话生命周期，`UiSmokeTest` 覆盖布局与字符串资源。

## 代码约定

- Kotlin，无 Java 源码；字符串一律走 `strings.xml`（`values` 英文默认 + `values-zh` 中文），
  不要在代码里硬编码用户可见文案。
- 终端状态（termlib `TerminalEmulator`）不依赖 UI 框架，可脱离 Activity 存活。
- 主线程只做 UI；终端数据由 reader 线程 `writeInput` 喂入，socket 写走单线程队列（见 `TerminalSession`）。
- 注释解释「为什么」，不复述「做了什么」。

## 终端行为约定

- PTY 的行列数必须与可视网格严格一致：Compose `Terminal` 上报的网格经 `applyGrid`
  写入 `TerminalEmulator`，也原样作为远端 `window-change` 的值。
- 遵循 DECAWM（`CSI ? 7 h/l`）：默认开启自动换行，关闭时才允许行向右溢出。
- 新增/修改转义序列支持时，先对照 xterm 的 `ctlseqs` 文档，不要凭印象实现。
