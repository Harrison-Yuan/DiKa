<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="120" alt="DiKa 图标">

# DiKa

### BYD DiLink 上的语音 AI 智能体

[![Android](https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack_Compose-Material3-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![License](https://img.shields.io/badge/License-MIT-green?style=flat-square)](LICENSE)
[![GitHub release](https://img.shields.io/github/v/release/Harrison-Yuan/DiKa?style=flat-square)](https://github.com/Harrison-Yuan/DiKa/releases)
[![Website](https://img.shields.io/badge/Website-dika.cosvast.com-4ADE80?style=flat-square)](https://dika.cosvast.com/)

**中文** | [English](README.en.md) | [Русский](README.ru.md)

**一个听得懂人话、能直接控车的语音 AI 智能体，附带真实能耗、行程记录、自动化与本地分析。**

</div>

DiKa 把 DiLink 车机变成一个能直接动手的语音 AI 智能体：按下方向盘语音键，或开启唤醒词后直接喊它，就能查询车辆状态、控制车窗空调座椅、规划导航、播放音乐、运行自动化，或者询问行程、充电和用车数据。

本 fork 面向中国车主：应用只有「语音助手」「自动化」「设置」三个标签页，行程、充电、车况等数据由助手查询和回答。主要在宋 Pro DM-i（RAGJ76）上实测，并在 Leopard 3（方程豹豹3）、宋 L、元 PLUS（DiLink 3.0）等车型上验证过部分功能。适配 DiLink 3.0、4.0、5.0、5.1 及搭载新版 UI7 界面的固件（OTA V1.6）。

---

## 核心亮点

- **语音 AI 智能体**：支持十二种语言，中文、英语及其余十种语言的语音识别全部在车机本地离线完成；30 多个工具，可控车、导航、播放媒体、运行自动化和查询车况。支持方向盘语音键和可选唤醒词。
- **神经网络语音合成**：默认本地离线中文音色（AISHELL-3 编号 1），可选 Microsoft Edge 在线音色（免密钥）、MiniMax、车机系统语音，以及 MultiTTS 外部语音包。
- **真实能耗与行程**：直接读取 BMS（energydata）数据，记录行程距离、平均速度、费用和充电记录，支持分时段电价、混动油耗与 SoH。
- **自动化**：WHEN → THEN 规则，支持车辆状态、时间、地点、方向盘按键等触发器，以及车辆控制、消息、应用、屏幕和系统动作。
- **车机屏幕能力**：仪表盘投射、分屏 1/3 + 2/3、转向灯盲区摄像头、悬浮窗，以及 HUD 通道与检测（导航提示待高德窗口适配）。
- **本地数据与分析**：2026 年度总结、AI 洞察、模块故障诊断、模块固件、胎压传感器配对、配置备份和遥测 Webhook。
- **无 OBD、无 D+**：通过 `autoservice` 系统服务直接读取数据和控制车辆，使用无线 ADB 权限；无需第三方 OBD 适配器或 D+ 桥接应用。
- **安全优先**：不触碰制动、转向、定速巡航、ADAS 和气囊，车速限制和危险动作确认贯穿自动化与语音控制。

---

## 快速开始

1. **安装 DiKa**：从 [Releases](https://github.com/Harrison-Yuan/DiKa/releases) 下载 APK，按[安装与车机系统](docs/INSTALL.md)完成 ADB 激活和首次启动。
2. **使用语音助手**：打开应用即进入「语音助手」标签页，按方向盘语音键即可说话；想不用按键，可在「高级设置」中开启唤醒词（默认关闭）。
3. **按需配置**：填写 LLM 密钥以启用自由问答和路线规划（见下文「接入 DeepSeek」），在「车辆与电价」中填写电池容量和电价，在「外观」中调整主题与文字大小。
4. **遇到问题**：查看[故障排查](docs/TROUBLESHOOTING.md)，或在 [GitHub Issues](https://github.com/Harrison-Yuan/DiKa/issues) 提交日志和车辆代码。

---

## 接入 DeepSeek

不填密钥也能用车窗、空调、座椅等离线指令；接入 DeepSeek 后可启用自由问答、路线规划、充电站检索和天气等智能体能力。DeepSeek 是内置的默认连接，国内可直连。

1. **获取 API Key**：在 [DeepSeek 开放平台](https://platform.deepseek.com/) 注册账号，充值后在「API Keys」中创建一个密钥并复制。密钥只用于你自己的请求，费用从你的 DeepSeek 账户扣除。
2. **打开连接设置**：在车机上打开 DiKa →「语音助手」→「连接方式」→「DeepSeek」。
3. **填写密钥**：
   - 推荐点「还没有密钥？」，车机屏幕会显示二维码；用手机扫码打开车机本地页面，粘贴密钥后点「发送到车机」。
   - 也可以直接在车机上点「粘贴」或手动输入，然后点「验证」。
   - 出现「密钥有效」即已保存并生效；密钥无效或网络不可用时，页面会显示原因。
4. **开始使用**：按下方向盘语音键或直接对助手说话，例如「今天天气怎么样」「导航到最近的充电站」。

说明：

- DeepSeek 连接默认使用 `https://api.deepseek.com/v1` 和 `deepseek-chat` 模型，也可以按需改用 `deepseek-reasoner`。
- 密钥只用于智能体对话；语音识别和默认离线中文音色不需要任何密钥。若 DeepSeek 账户余额不足，密钥验证会失败。
- 如需接入其他 OpenAI 兼容服务，可在「连接方式」中选 Kimi、通义千问、智谱 GLM 预设，或用「自定义连接」填写 URL、密钥和模型。
- 更完整的语音与密钥说明见[语音 AI 助手](docs/VOICE.md)。

---

## 文档导航

| 文档 | 内容 |
|---|---|
| [功能与截图](docs/FEATURES.md) | 完整功能一览与应用界面截图 |
| [安全：不伤害](docs/SAFETY.md) | 安全边界、车速限制、确认窗口与系统改动恢复 |
| [语音 AI 助手](docs/VOICE.md) | 语言、模型、密钥、唤醒词、语音合成、命令目录与隐私 |
| [自动化](docs/AUTOMATION.md) | 规则编辑、触发器、动作、分享导入与试运行 |
| [屏幕、仪表盘与分屏](docs/DISPLAY.md) | 仪表盘投射、HUD、盲区摄像头与分屏 |
| [悬浮窗](docs/WIDGET.md) | 悬浮窗字段、能耗趋势、续航估算与操作 |
| [充电记录与电价](docs/CHARGING.md) | 自动充电记录、手动补录、电价时段、损耗与行程费用 |
| [车辆数据、电池健康与年度总结](docs/VEHICLE_DATA.md) | 车况查询、SoH、2026 年度总结与 AI 洞察 |
| [诊断与模块维护](docs/DIAGNOSTICS.md) | 模块故障码、模块固件与胎压传感器配对 |
| [数据保存与遥测](docs/DATA_SERVICES.md) | 完整备份、设置预设、自动保存与遥测 Webhook |
| [安装、车机系统与车型兼容](docs/INSTALL.md) | ADB 激活、首次启动、后台运行、车机系统设置与车型差异 |
| [开发与工作原理](docs/DEVELOPMENT.md) | 架构、数据与网络、目标设备、源码编译与技术栈 |
| [故障排查](docs/TROUBLESHOOTING.md) | 常见问题、日志录制、车辆代码与支持摘要 |
| [致谢与许可](docs/CREDITS.md) | 项目致谢与许可证 |
| [更新日志](CHANGELOG.zh.md) | 版本变更记录 |
| [语音命令表](docs/VOICE_COMMANDS.md) | 离线快捷命令的完整短语列表 |

---

## 项目链接

- [Releases](https://github.com/Harrison-Yuan/DiKa/releases)
- [更新日志](CHANGELOG.zh.md)
- [项目网站](https://dika.cosvast.com/)
- [GitHub Issues](https://github.com/Harrison-Yuan/DiKa/issues)
- [DiLink 5 ADB 激活指南（中文）](docs/guides/dilink5-adb-activation-zh.md)

---

## 许可证

**MIT License**：可自由用于个人和商业用途，详见 [LICENSE](LICENSE)。

Copyright (c) 2026 [Harrison Yuan](https://github.com/Harrison-Yuan)

DiKa 基于 [BYDMate](https://github.com/AndyShaman/BYDMate) 修改，感谢原作者 AndyShaman 的工作。完整致谢见[致谢与许可](docs/CREDITS.md)。

---

其他语言：[English](README.en.md) · [Русский](README.ru.md)
