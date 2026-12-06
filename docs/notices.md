# EchoRobot 项目来源与发布说明

- **原车**由 DDWMAKER 设计。仓库提供自行设计的手机座舱、背罩和开放夹具。原始车身与遥控器文件请回原作者页面获取，按其许可使用。 [MakerWorld 中国站 V1.1](https://makerworld.com.cn/zh/models/1523135-cyberbrick-mini-t-yao-kong-mi-ni-tan-ke#profileId-1664795) · [MakerWorld 国际站](https://makerworld.com/en/models/1734120-cyberbrick-mini-t-remote-controlled-mini-tank)
- **哈基米接入**通过 Mac 上 HachimoDock 的本机 Agent Bus。哈基米客户端独立下载。 [HachimoDock](https://github.com/ai-maker-lab/HachimoDock)
- **小狐狸**使用本项目的自定义 Codex 宠物图集。Android 动画按固定 192 × 208 网格分帧。允许另行制作自己的图集并本地构建。 [Codex 宠物格式](https://github.com/openai/skills/blob/main/skills/.curated/hatch-pet/references/codex-pet-contract.md)
- **语音与视觉**依赖用户自己的 Codex 登录，桌搭的实时回复由 Codex 生成。APK 内置的唤醒与试听片段用 eSpeak NG 普通话重新合成。eSpeak NG 程序本身只在构建机使用。 [eSpeak NG](https://github.com/espeak-ng/espeak-ng) · [Codex 实时协议](https://github.com/openai/codex/blob/main/codex-rs/app-server-protocol/src/protocol/v2/realtime.rs)
- **离线口令**含 PocketSphinx Android JNI 与普通话声学模型。上游声明随 APK 打包，同时可从这里查看。 [PocketSphinx 许可](licenses/pocketsphinx.txt) · [普通话模型许可](licenses/mandarin.txt) · [普通话模型原始来源](licenses/mandarin-source.txt)
- **Mac 依赖**从上游安装。桥接通过 aiortc 和 PyAV 处理实时媒体，在另一条单句问答路径使用 Whisper.cpp、Qwen 与 llama.cpp。 [aiortc](https://github.com/aiortc/aiortc) · [PyAV](https://github.com/PyAV-Org/PyAV) · [Whisper.cpp](https://github.com/ggml-org/whisper.cpp) · [Qwen 模型](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF)
- **公开版 1.17** 的项目名为 EchoRobot，机器人在 App 中叫爱可。APK 文件保留 `Aike-Mini-T-1.17.apk`，应用使用包名 `com.aikeminit.robot` 和公开发行专用签名。启动时在你的 Mac 随机生成配对串。仓库内容为代码、建模文件、示意图和教程。APK、打印压缩包、源码压缩包和校验值放 Release。
