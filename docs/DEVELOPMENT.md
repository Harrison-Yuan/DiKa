# 开发与工作原理

[返回 README](../README.md)

## 工作原理

```
BYD energydata (BMS SQLite)  →  HistoryImporter    →  Room DB  →  助手查询 / 年度总结 / 悬浮窗
autoservice (系统 Binder)     →  TrackingService     ↗     ↓
Android LocationManager       →  TripTracker (GPS)   ↗   LocalInsightEngine
autoservice (命令写入)         ←  AutomationEngine   ←  Rules (Room DB)
方向盘键 / 唤醒词              →  本地识别 (sherpa-onnx) → 快捷命令 / LLM 智能体 → 车控 / 导航 / TTS
```

| 数据 | 来源 |
|--------|----------|
| 能耗、里程、时长 | BYD energydata（BMS） |
| SOC、车速、温度 | 车辆系统服务（autoservice Binder） |
| 电芯电压、12V、SoH | 车辆系统服务（autoservice Binder） |
| GPS 坐标 | Android LocationManager |
| AI 分析 | 车机本地规则，不联网 |
| 语音识别 / 唤醒词 | 车机本地 sherpa-onnx（Paraformer / SenseVoice / Whisper / KWS） |
| 车辆控制 | 车辆系统服务（命令写入） |

**无需 OBD 适配器**，也**无需第三方 D+**。DiKa 通过 `autoservice` 系统服务（和原车 BYD 系统用的是同一个）直接读取数据、控制车辆，走的是无线 ADB 的 shell 权限。

## 数据与网络

| 功能 | 发往哪里 | 发送了什么 | 什么时候生效 |
|---|---|---|---|
| 语音智能体（LLM） | DeepSeek / Kimi / 通义千问 / 智谱 GLM / 你填的自定义服务器 | 命令文本、车辆状态（SOC、空调等），导航、天气、充电站、地点相关请求还包含 GPS 坐标或地名 | 仅在配置好服务商后 |
| 天气（智能体） | Open-Meteo（api.open-meteo.com、geocoding-api.open-meteo.com） | GPS 坐标或地点名称（地理编码） | 智能体调用了该工具时 |
| 充电站（智能体） | Overpass（overpass.openstreetmap.fr、overpass-api.de） | GPS 坐标 | 智能体调用了该工具时 |
| 「我在哪」（智能体） | Overpass；如果它没有响应，则用 Nominatim（nominatim.openstreetmap.org） | GPS 坐标 | 智能体调用了该工具时 |
| 在线语音合成 | Microsoft Edge 朗读服务（speech.platform.bing.com）；或 MiniMax（api.minimax.cn，选了 MiniMax 时） | 要朗读的回答文本 | 选用 Edge（默认，免密钥）或 MiniMax（需自己的密钥）时；选择「系统语音」或离线音色时不联网 |
| 语音模型 / 语音包下载 | 项目镜像 `img.cosvast.com/models/`、ModelScope、gh-proxy / ghproxy 代理，最后回落到 github.com | 要下载的文件名和大小（HTTP 请求），不含个人信息 | 首次需要识别模型、下载离线中文音色，或升级 SenseVoice 时 |
| 地点地图 | 高德（Amap，webrd01–04.is.autonavi.com）瓦片服务器 | 当前可见地图区域的坐标 | 打开地点编辑器时 |
| 更新检查 | GitHub API（Harrison-Yuan/DiKa 的 releases/latest） | 不发送任何关于你和车辆的内容：只请求发布列表，版本在设备上比较。更新文件只有在点击「下载并安装」按钮后才会从 GitHub 下载 | 打开应用时检查，最多每 10 分钟一次；可以用设置 → 帮助与关于里的「检查更新」开关关闭 |
| 网络连通检查 | 阿里云 DNS 223.5.5.5、腾讯 DNSPod 119.29.29.29、Quad9 9.9.9.9（端口 53） | 不发送任何内容，只尝试建立连接。不用 1.1.1.1 和 8.8.8.8：比亚迪内核的白名单会让这两个地址在关掉移动数据后仍然握手成功，探出假「有网」 | 车辆连上网络时；自动化里「网络可用」触发器需要它 |
| 日志、开机/崩溃报告 | 项目调试站 `debug.cosvast.com` | 日志录制在停止时默认自动上传（可在同一处关闭）；发生崩溃、进程早死或语音启动异常时自动上传开机报告；唤醒链状态快照和车窗方法诊断报告也会上报。内容可能含设备型号、应用版本、六位车辆代码、车型配置头、诊断转储、语音识别文本和 logcat，保存 90 天 | 停止日志录制时（默认开启）；发生崩溃/异常启动或唤醒状态变化时 |
| 遥测 Webhook | 设置 → 数据与服务 → Webhook 里你自己填的地址 | 应用自己拼的一份遥测 JSON：SOC、功率、电压电流、电池/车内/车外温度、空调设定、里程、胎压、充电与驻车状态、电池容量、SoH、本次充电 kWh、车型名；每 1/8/30 秒 POST 一次（行驶/充电/停车）；坐标只有单独开关开启时才发送 | 默认关闭 |

十二种语言的语音识别和唤醒词全部在车机本地完成，麦克风录音不会离开车辆。没有填入任何密钥的情况下，离开车机的只有：更新检查（GitHub）、在线语音（默认 Edge，只要说话就会用到；可切到「系统语音」或离线中文音色避免）、查看地点时的地图瓦片、网络连通检查、停止录制时的日志/异常崩溃报告上传（可关），以及下载模型时的镜像请求。API 密钥只保存在应用本地的数据库里，除了发给对应的服务商本身，不会传到任何地方。支持摘要不含 VIN、坐标和密钥；日志内容可能包含语音识别文本，上传前请在「上传日志」的说明里知情。

## 目标设备

| 参数 | 数值 |
|----------|----------|
| 平台 | DiLink 5.0（Android 12，API 32） |
| 处理器 | Snapdragon 780G |
| 屏幕 | 15.6 英寸横屏，1920x1200 |
| GMS | 无（AOSP，不含 Google Play Services） |
| 已测试车型 | 宋 Pro DM-i（RAGJ76）、Leopard 3（方程豹豹3）、宋 L、元 PLUS（DiLink 3.0） |

## 从源码编译

```bash
# 需要：JDK 17，Android SDK Platform 34
git clone https://github.com/Harrison-Yuan/DiKa.git
cd DiKa
./gradlew assembleDebug
```

APK 输出在 `app/build/outputs/apk/debug/`。首次构建会下载唤醒词（KWS）模型资源到被忽略的 `.kws-cache/`，后续构建使用缓存；也可以把归档放到 `.kws-cache/` 离线构建。

## 技术栈

- **Kotlin** 2.1 + **Jetpack Compose** + Material 3
- **Room**（SQLite） + **Hilt**（依赖注入） + **OkHttp**
- **sherpa-onnx**（离线语音识别、Whisper/Paraformer/SenseVoice、KWS 唤醒词、TTS）
- **osmdroid**（高德瓦片） + **Coroutines/Flow**
- 多模块：`app`、`agent`、`voice-core / voice-models / voice-input / voice-asr / voice-nlu / voice-tts / voice-session`、`car-core`
- Min SDK 29 / Target SDK 34 / Compile SDK 34
