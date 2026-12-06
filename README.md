# EchoRobot｜用手边的手机做一台会聊天的履带桌搭

找一台手边的手机，把它横着装到拓竹 CyberBrick Mini T 上。手机的屏幕是表情，摄像头是眼睛，麦克风和扬声器用来和车上的小狐狸「爱可」聊天。原来的遥控器继续负责行驶和抬升，手机跟着座舱一起抬头。

<table>
  <tr>
    <th scope="col">小狐狸桌搭 · 实拍</th>
    <th scope="col">小眼睛模式 · 实拍</th>
  </tr>
  <tr>
    <td><img src="docs/photos/fox-mode.jpg" width="360" alt="EchoRobot 实物正在显示爱可小狐狸桌搭，前方是黄色遥控器"></td>
    <td><img src="docs/photos/eyes-mode.jpg" width="360" alt="EchoRobot 实物切换到小眼睛模式，黑色屏幕上显示两只黄色眼睛"></td>
  </tr>
</table>

**先试手机，再打印。** 座舱和夹具可以按手边手机的尺寸改，品牌和型号随你选。想直接使用本项目的表情、语音和镜头功能，先用支持 ARM 32 位或 64 位、Android 4.4（API 19）及以上的手机试装 APK。所需功能在桌面上跑通后，再按手机的尺寸、开孔和重量选择支架。 [手机怎么选](docs/guide.md#1-先选手机) · [Android 版本要求](https://developer.android.com/guide/topics/manifest/uses-sdk-element) · [ARM ABI](https://developer.android.com/ndk/guides/abis)

[完整制作攻略](docs/guide.md) · [夹具和打印件](print/README.md) · [系统架构](#系统架构) · [Mac 桥接配置](docs/mac-setup.md) · [从源码构建](docs/build.md) · [直接下载 1.17 APK](https://github.com/echoxucy-art/EchoRobot/releases/download/v1.17/Aike-Mini-T-1.17.apk) · [最新版与打印包](https://github.com/echoxucy-art/EchoRobot/releases/latest)

## EchoRobot 能做什么

| 想做什么 | 怎么用 |
| --- | --- |
| 让车有一张脸 | App 默认进入全屏小狐狸桌搭。轻点屏幕打开控件，点狐狸打招呼。在「助手」里可以切换到机器人眼睛。 |
| 用名字唤醒 | 录好「爱可爱可」，喊醒后等到接通提示，就能用 Codex 原声连续聊天。屏幕会区分收到了声音、正在转写和正在回答。 |
| 跟看电脑上的 Codex | Mac 运行 HachimoDock 后，手机可选会话、看进展和历史，在小气泡里查看新消息，也能打字或新建会话。 |
| 边说边看 | 通话中开前摄或后摄，手机约每秒送一帧。画面明显变化时更新说明，也可以直接问「我手里是什么？」 |
| 继续用原车遥控 | 原遥控器负责驾驶和舵机抬升。手机通过支架随座舱一起动。有接近传感器的手机还可以试靠近挥手，具体效果取决于装配和设备。 |
| 离线先玩起来 | 可以先玩表情、个人口令、回声、拍照和反应小游戏。配置 Mac 后再用 Codex 和任务同步。 |

## 原车与实装案例

车身使用 DDWMAKER 的 **CyberBrick Mini T V1.1**。手机底座按该版本的双槽接口设计。先从原作者页面获取车体、遥控配置与装配说明，再按自己的手机选开放夹具或做全包座舱。 [MakerWorld 中国站 V1.1](https://makerworld.com.cn/zh/models/1523135-cyberbrick-mini-t-yao-kong-mi-ni-tan-ke#profileId-1664795) · [MakerWorld 国际站](https://makerworld.com/en/models/1734120-cyberbrick-mini-t-remote-controlled-mini-tank)

仓库的[实装案例](docs/guide.md#8-实装案例用旧-galaxy-s4-做全包座舱)用的是一台旧 **Galaxy S4（GT-I9500）**，保留 Android 4.4.2，并为它做了带前后摄开孔的全包座舱。其他手机可以从[开放式夹具](print/README.md#开放式夹具)开始，遇到尺寸和开孔差异再改 CAD。

### 小眼睛款式设计图

![小眼睛模式的全包座舱设计图，展示正面开孔与背面舵机罩](docs/photos/eyes-design.jpg)

## 系统架构

![EchoRobot 系统架构图](docs/architecture.png)

[查看可放大的 SVG](docs/architecture.svg)

## 文件在哪里

| 目录 | 内容 |
| --- | --- |
| `android/` | 原生 Android App，包括小狐狸表情、相机、唤醒、语音和构建脚本。 |
| `mac/` | Python 配对桥接、HachimoDock 会话同步、Codex 语音与镜头处理。 |
| `print/` | 开放夹具、双槽底座、案例座舱和试配环，提供 STL、STEP 和 X2D 3MF。 |
| `cad/` | 可调整手机尺寸和安装位置的 CadQuery 源码。 |
| `docs/` | 制作与配置攻略、架构图、构建步骤和第三方来源。 |

EchoRobot 是项目名，爱可是机器人名。公开版 APK 1.17 安装后显示「爱可 Mini T」，首次使用需配对和录制唤醒词。1.17 的手机端正常开播约预缓冲 180 毫秒，播放断供后会自动重新缓冲。Mac 桥接会请求重传丢失的 WebRTC 音频包，对剩余短缺口做 Opus 解码补偿。旧版升级时请同时更新手机 APK 和 Mac 桥接。 [发布说明](docs/notices.md)

## 已经验证到哪一步

旧手机原型已用原遥控器验证行驶和抬升，并检查过装壳前后的传感器读数。公开 APK 在 Android 11 模拟器验证了配对、Codex 通话、自动画面说明和关闭镜头。Mac 桥接实际用红、蓝画面验证了视觉更新和语音回答。1.17 的 Galaxy S4 实装案例在三次实际 Codex 回复测试中，手机端预缓冲耗时约 160–216 毫秒，播放期间未重新缓冲。人为断流测试也确认了自动恢复。开放式夹具已经切片和提交过打印，换机后的实物夹持及语音、镜头与传感器表现请在装车后逐项检查。 [验收清单](docs/guide.md#7-验收清单)
