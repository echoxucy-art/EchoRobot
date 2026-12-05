# 爱可 Mini T｜把旧 Galaxy S4 改成能看、能聊的履带桌搭

把闲置的 Galaxy S4 横着嵌进拓竹 CyberBrick Mini T。停车时，它是一只会眨眼、听名字、看镜头、显示 Codex 进度的小狐狸。拿起原配遥控器，照原来的方式开车和抬升，手机会跟着座舱一起仰起。手机保留原来的 Android 4.4.2，装一个 APK 就能先玩离线功能。

**从零制作 →** [完整图文攻略](docs/guide.md) · [打印与装配](print/README.md) · [Mac 桥接配置](docs/mac-setup.md) · [从源码构建](docs/build.md) · [APK 和打印附件](../../releases/latest)

![爱可 Mini T 完整系统架构](docs/architecture.png)

[查看可放大的 SVG 架构图](docs/architecture.svg)

## 改造后能玩什么

| 想做什么 | 怎么用 |
| --- | --- |
| 让小狐狸当屏幕表情 | 打开 App 默认进全屏常亮桌搭。轻点小狐狸打招呼，靠近再移开可以触发红外动作，触发效果取决于装壳后的传感器读数。 |
| 按原样开车和抬头 | 用原配遥控器。舵机带动座舱，手机跟着抬起。小眼睛模式可用手机姿态做抬眼表情。 |
| 喊名字和它说话 | 录好「爱可爱可」后唤醒，先听到本机确认音，接通后用 Codex 原声连续聊。文字显示听到声音、正在识别、思考和回答。 |
| 手机跟着 Mac 上的任务走 | 在 Mac 开 HachimoDock，手机选择 Codex 会话。新进展弹出气泡，可以读历史、打字回复，或在手机新建会话。 |
| 边说边看 | 通话中打开实时前摄或后摄，手机约每秒送一帧。能安静更新画面说明，也可以问「我手里是什么」「现在呢？」 |
| 断网时继续玩 | 切到小眼睛，使用本机语音口令、回声模仿、相机、姿态和反应小游戏。 |

## 原车从哪里下

这次的机械转接以 **DDWMAKER 的 CyberBrick Mini T V1.1** 的车顶双槽为基准。从原页面下载车身、遥控器配置和装配说明，改造文件只提供手机座舱与可选开放式夹具。 [MakerWorld 中国站 V1.1](https://makerworld.com.cn/zh/models/1523135-cyberbrick-mini-t-yao-kong-mi-ni-tan-ke#profileId-1664795) · [MakerWorld 国际站](https://makerworld.com/en/models/1734120-cyberbrick-mini-t-remote-controlled-mini-tank) · [Bambu Lab 的原型演示](https://www.youtube.com/watch?v=szuWZm312Fo)

## 仓库内容

| 目录 | 内容 |
| --- | --- |
| `android/` | Android 原生 Java 源码、全屏表情和桌搭、相机、双向语音、唤醒、构建脚本。 |
| `mac/` | Python 局域网桥接、哈基米 Agent Bus 转发、Codex App Server、实时语音和镜头处理。 |
| `print/` | 主线座舱 3 个改造件及试配环，含可编辑 STEP、STL 和 X2D 3MF。可选六件式夹具独立放在子目录。 |
| `cad/` | 可改尺寸的 CadQuery 生成源码。 |
| `docs/` | 完整改造攻略、Mac 安装、源码构建、架构图及第三方来源。 |

公开安装包按 1.14 重建，使用独立应用 ID 和签名，内置提示语为通用合成音。连上 Codex 后，对话仍用 Codex 原声。已有私人版本时，请把公开版当成新 App 安装、重新配对和录唤醒词。 [第三方来源与发布说明](docs/notices.md)

## 验证范围

现有 S4 原型已跑过原遥控器行驶、舵机抬升、座舱外观和装壳前后的传感器诊断。1.14 的连续镜头在 Android 11 模拟器接真 Mac 桥接测试，常驻服务用红、蓝测试画面验证了后台自动更新、按当前画面回答和 Codex 原声回传。公开 APK 已在安卓模拟器独立安装，验证默认桌搭、两种界面切换、配对、接通 Codex 语音、显示自动画面说明和关闭镜头。S4 真机在不同光线、盖板与 Wi-Fi 环境下的表现，以文末验收表实测为准。 [完整验收表](docs/guide.md#7-验收清单)
