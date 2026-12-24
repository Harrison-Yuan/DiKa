# 致谢与许可

[返回 README](../README.md)

## 致谢

- **[BYD Trip Info](https://www.byd-seal-forum.de/forum/thread/1811-byd-trip-info-app/)**（`org.jayb.bydapp`）by jayb，DiLink 上最早的一款应用，DiKa 的灵感来源
- **[DiPlus](https://www.dilink.cn/)**（迪加）by Van Design，一个连接车辆数据的桥接应用，DiKa 早期版本用过它（现在不再需要）
- 天气数据来自 [Open-Meteo.com](https://open-meteo.com/)
- **[@klimuts](https://github.com/klimuts)**，提示了把导航投射到仪表盘用的 auto_container 机制
- **@RBGboost**，逆向了原车 HUD 的 SOME/IP 协议，并给出了 YandexHUD 的最初实现。DiKa 的 HUD 用的就是他逆出的那条原车通道，功劳是他的。当年在境外导航上跑通的转向提示读取也出自他的实现，那份读取已随境外导航一起删除。
- **[byd-turnsignal-cameraview](https://github.com/sunlixWhyNotAvailable/byd-turnsignal-cameraview)** by sunlixWhyNotAvailable，一份关于 DiLink 摄像头和车窗接口的公开研究，转向灯盲区摄像头功能就是在这份研究的基础上做的。DiKa 里的实现是从零写的，但他的分析帮我们省下了几周的逆向工作，谢谢！
- **[denza-lab](https://github.com/xor777/denza-lab)** by xor777（MIT 许可证），读取车辆模块故障码并解析其应答的方法。「诊断」卡片里的手动扫描就是基于他的研究和代码做的。
- **[danijar2000](https://github.com/danijar2000)**，修复了 2GIS 投射到仪表盘的问题（之前 2GIS 转到仪表盘显示时会直接退出）

## 许可证

**MIT License**：可自由用于个人和商业用途。
详见 [LICENSE](../LICENSE)。

Copyright (c) 2026 [Harrison Yuan](https://github.com/Harrison-Yuan)

DiKa 基于 [BYDMate](https://github.com/AndyShaman/BYDMate) 修改，感谢原作者 AndyShaman 的工作。

---

其他语言：[English](../README.en.md) · [Русский](../README.ru.md)
