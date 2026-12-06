# 在 Mac 上配置 EchoRobot 桥接

[返回完整攻略](guide.md) · [构建 APK](build.md)

EchoRobot 的 Mac 桥接负责手机配对与传输。HachimoDock 给桥接提供 Codex 的会话和工作状态。ChatGPT 桌面版内置的 Codex App Server 负责实时语音与镜头识别。正式使用请让三者运行在同一个 macOS 用户下。

## 1. 准备软件与模型

1. 安装并打开 [ChatGPT macOS 版](https://openai.com/chatgpt/desktop/)，在 Codex 里先走通一次文字会话，并确认当前账号能够使用 Codex 原生语音。语音桥调用桌面版附带支持 WebRTC v3 的 Codex 二进制。该接口仍属实验性，能否连接受客户端版本、账户权限和服务限制影响。
2. 下载 [HachimoDock 桌面客户端](https://github.com/ai-maker-lab/HachimoDock/releases)，打开它，让它能看到电脑的 Codex 会话。需要同步列表、历史和状态时，实际安装的版本须提供本机 Agent Bus 描述文件。
3. Mac 有 [Homebrew](https://brew.sh/) 时，安装 Python、Whisper 和预备用的本地文本服务。以下步骤在从 GitHub 下载并解压的仓库根目录运行。

```sh
brew install python@3.12 whisper-cpp llama.cpp opus
data="$HOME/.local/share/mini-t-aike"
mkdir -p "$data/models" "$data/runtime"
"$(brew --prefix python@3.12)/bin/python3.12" -m venv "$data/realtime-venv"
"$data/realtime-venv/bin/pip" install -r mac/requirements.txt

curl --fail --location --retry 3 \
  https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin \
  --output "$data/models/ggml-small-q5_1.bin"
curl --fail --location --retry 3 \
  https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf \
  --output "$data/models/qwen2.5-1.5b-instruct-q4_k_m.gguf"

command -v whisper-cli
command -v llama-server
say -v '?' | grep Tingting
```

需要 Whisper 模型文件存在，桥接才会启动。原生语音依赖 `mac/requirements.txt` 固定的 aiortc 版本。Opus 解码优先加载 PyAV 附带的 libopus，Homebrew 的 Opus 可作为备用。Qwen 与 Whisper 用于小眼睛模式的单句问答。桌搭的原生语音走 Codex 的实时连接。系统缺 Tingting 时可在 macOS 辅助功能的语音设置里安装。 [Whisper 模型来源](https://github.com/ggml-org/whisper.cpp/tree/master/models) · [Qwen 官方模型](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF) · [llama.cpp](https://github.com/ggml-org/llama.cpp)

## 2. 第一次启动

从 [EchoRobot 最新 Release](https://github.com/echoxucy-art/EchoRobot/releases/latest) 下载 `Aike-Mini-T-1.17.apk`，放到仓库的 `mac/` 目录，桥接安装页会提供这个文件。Mac 接有线、手机接同一个路由器的 Wi-Fi 也可以。用「系统设置 → 网络 → 当前连接 → 详细信息」查看 Mac 的局域网 IPv4 地址，或运行下面的第一条命令。

```sh
ipconfig getifaddr en0 || ipconfig getifaddr en1

# 示例地址，换成你的 Mac IP
AIKE_BIND_IP=192.168.1.23 bash mac/start-aike.sh
```

脚本从 Homebrew 的 PATH 或原来本机的运行库目录找 `llama-server`。默认把文本模型开放在 Mac 自身的 `127.0.0.1:17660`，把手机桥开放在你填的私有地址和端口 18766。终端出现 `Aike installation and pairing page` 后，把它给出的完整地址复制到安卓手机浏览器。

### 已有安装时升级到 1.17

1. 结束正在进行的手机语音会话。从 [1.17 Release](https://github.com/echoxucy-art/EchoRobot/releases/tag/v1.17) 获取新版源码。用 Git 安装的读者可在原项目目录执行 `git pull --ff-only`。用压缩包安装的读者，在原目录替换 `mac/` 里的项目文件，让启动脚本的路径继续有效。
2. 在项目根目录执行 `"$HOME/.local/share/mini-t-aike/realtime-venv/bin/pip" install -r mac/requirements.txt`。安装好 Opus 后，把新版 APK 放到 `mac/`。
3. 用原来的地址和启动方式重启桥接。用 LaunchAgent 时运行本页后面的 `launchctl kickstart` 命令。原来的配对串和已下载的模型在 `~/.local/share/mini-t-aike/`，升级时保留这个目录。
4. 在手机上覆盖安装公开版 1.17，然后从原来的桌搭入口开一条新语音会话。新版 Mac 桥接负责协商 Opus 重传和补偿，手机负责在短等待后开播，并在播放断供时重新缓冲。

## 3. 配对手机

1. 用电脑或手机打开安装页。需要安装时选择 APK。装好后回同一页点「配对爱可 AI」。
2. 在爱可 App 中点「保存并启用」。若旧浏览器不能处理打开 App 的链接，可从小眼睛里的「更多 → 设置 AI 桥接」手填页上提供的地址和配对串。
3. 返回桌搭，点「跟爱可说话」。等到「可以说话 · 爱可在听」，先问一句普通问题，再测试镜头。
4. 在 Mac 打开 HachimoDock 和 Codex，手机点「选择会话」。从活动会话开始测试气泡。桌面端仍占用写入权时，可以切到新会话继续。

首次启动会在 `~/.local/share/mini-t-aike/pair.key` 生成随机配对串。同一目录继续启动时会复用。IP 变了需要改手机里的桥接地址，配对串仍可用。在路由器给 Mac 保留固定地址，可以减少重配的次数。

## 4. 让它登录后自动打开

前台测试通过后，用下列命令生成当前登录用户的 LaunchAgent。项目放在一个长期保留的目录，终端当前目录仍是项目根目录。把第二行示例 IP 换成实际地址。

```sh
data="$HOME/.local/share/mini-t-aike"
export AIKE_BIND_IP=192.168.1.23
export AIKE_LAUNCH_PATH="$PATH"
mkdir -p "$HOME/Library/LaunchAgents"
"$data/realtime-venv/bin/python" - <<'PY'
from pathlib import Path
import os
import plistlib

home = Path.home()
data = home / ".local/share/mini-t-aike"
label = "local.aikeminit.bridge"
path = home / "Library/LaunchAgents" / (label + ".plist")
config = {
    "Label": label,
    "ProgramArguments": ["/bin/bash", str(Path("mac/start-aike.sh").resolve())],
    "RunAtLoad": True,
    "KeepAlive": True,
    "EnvironmentVariables": {
        "AIKE_BIND_IP": os.environ["AIKE_BIND_IP"],
        "PATH": os.environ["AIKE_LAUNCH_PATH"],
    },
    "StandardOutPath": str(data / "bridge.log"),
    "StandardErrorPath": str(data / "bridge-error.log"),
}
with path.open("wb") as target:
    plistlib.dump(config, target)
PY
```

先 Ctrl+C 停止前台桥接，保持 HachimoDock 与 Codex 仍在运行，然后加载服务。以后启动时会用同一个配对地址。

```sh
launchctl bootstrap "gui/$(id -u)" "$HOME/Library/LaunchAgents/local.aikeminit.bridge.plist"
launchctl print "gui/$(id -u)/local.aikeminit.bridge"
```

改设置后可用 `launchctl kickstart -k "gui/$(id -u)/local.aikeminit.bridge"` 重启。改过 plist 文件的环境变量时，先用 `launchctl bootout "gui/$(id -u)/local.aikeminit.bridge"` 停掉，再用上面的 `bootstrap` 重新加载。项目或本机旧版本占用同一端口时，两套服务应改用不同的 `AIKE_BRIDGE_PORT`。

## 5. 常见问题

| 现象 | 先这样检查 |
| --- | --- |
| AI 桥接未响应 | 在手机浏览器打开刚打印出的完整安装地址。查 Mac IP、手机是否在访客网、路由器隔离、Mac 防火墙和端口 18766。可在 Mac 用 `lsof -nP -iTCP:18766 -sTCP:LISTEN` 查看监听。 |
| 页面能开，桌搭没会话 | 先确认电脑的 HachimoDock 能看到原会话，且它与桥接使用同一个系统账号。查看 `~/.claw-pet/bridge-runtime/client.json` 是否由哈基米生成。它和父目录仅应允许当前用户读写，内容包含本地令牌。 |
| 这个会话无法继续 | 在手机新开一条，确认登录可用。桌面端仍打开旧会话时，写入可能冲突。桌面消息仍可从状态和历史里查看。 |
| 麦克风能复述，Codex 不回复 | 回声验证了录音和手机播放。进入桌搭点「跟爱可说话」，等待接通，核对当前账号语音可用及内置 CLI 存在。不要把唤醒提示音当成接通提示。 |
| 镜头开了只有预览 | 画面只有在语音已接通时才送图。「前摄 · 实时」出现后问一个明显的视觉问题。持续取景无需每次唤醒。 |
| 时断时续或卡音 | 先确认 Mac 桥接与手机 APK 都已更新。关闭镜头，等接通后让爱可数到 20，再开第二条会话对比。若仍卡顿，可用 `adb logcat -d -s AikeVoice` 查看手机端收包间隔和重新缓冲记录。 |
| 模型装好了仍报找不到 | 检查文件名与路径是否和步骤 1 一致。后台启动时 PATH 需要含 `whisper-cli`、`llama-server`。 |

镜头会把选中的帧交给 Codex，麦克风会在通话时将音频交给 Codex。局域网使用 HTTP，限定在可信网络内使用。安装页、配对串、包含会话内容的日志、个人唤醒配置均留在自己的设备。 [Codex App Server 源码](https://github.com/openai/codex/tree/main/codex-rs/app-server) · [HachimoDock 源码](https://github.com/ai-maker-lab/HachimoDock)
