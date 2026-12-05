# 从 EchoRobot 源码构建 APK 与 CAD

[改造攻略](guide.md) · [Mac 桥接](mac-setup.md) · [授权与来源](notices.md)

## 构建安卓安装包

EchoRobot 的手机端使用原生 Java，最低 API 19，目标 API 28，编译平台为 API 35。安装包包含 `armeabi-v7a` 和 `arm64-v8a` 两套 ARM 库，并保留 Android 4.4 使用的 APK v1 签名。设备的传感器和权限会影响可用功能。

在 macOS 上安装 JDK 17、[Android SDK Command-line Tools](https://developer.android.com/tools/sdkmanager)、FFmpeg 和 eSpeak NG。终端在仓库根目录。把 `ANDROID_SDK_ROOT` 换成自己的 Android SDK，或沿用 Android Studio 默认目录。

```sh
brew install ffmpeg espeak-ng
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}"
"$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" \
  "platforms;android-35" "build-tools;35.0.0" "platform-tools"
export MINI_T_ANDROID_JAR="$ANDROID_SDK_ROOT/platforms/android-35/android.jar"
export MINI_T_BUILD_TOOLS="$ANDROID_SDK_ROOT/build-tools/35.0.0"

mkdir -p .deps .build
git clone https://github.com/synesthesiam/zh-cn_pocketsphinx-cmu.git .deps/mandarin
git -C .deps/mandarin checkout f147480996a1aad1643134971a123d0ed9e8bc67
curl --fail --location \
  https://raw.githubusercontent.com/cmusphinx/pocketsphinx-android-demo/8f5ccb88eb24eb5155f52a7366911e5c615e254e/aars/pocketsphinx-android-5prealpha-release.aar \
  --output .deps/pocketsphinx.aar
printf '%s  %s\n' \
  817fad50d1f29c202a3eb790c0005cca04484a39ad041aff9819086de8d9a69b \
  .deps/pocketsphinx.aar | shasum -a 256 -c

export MINI_T_SPHINX_AAR="$PWD/.deps/pocketsphinx.aar"
export MINI_T_ASSETS="$PWD/.build/assets"
python3 android/prepare_assets.py .deps/mandarin "$MINI_T_ASSETS" docs/licenses/pocketsphinx.txt
```

创建只用于你的构建的本地签名材料。以下命令首次运行一次。已有自己的签名文件时，直接设置两个环境变量。

```sh
aike_sign="$HOME/.local/share/aike-mini-t-signing"
(umask 077
 mkdir -p "$aike_sign"
 if [ ! -e "$aike_sign/build.p12" ]; then
   openssl rand -base64 30 > "$aike_sign/password"
   "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$aike_sign/build.p12" \
     -storetype PKCS12 -storepass:file "$aike_sign/password" -alias mini-t \
     -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Aike Mini T Local Build"
 fi)
export MINI_T_KEYSTORE="$aike_sign/build.p12"
export MINI_T_KEY_PASSWORD="$aike_sign/password"
bash android/build.sh
"$MINI_T_BUILD_TOOLS/apksigner" verify --min-sdk-version 19 --verbose Aike-Mini-T-1.15.apk
"$ANDROID_SDK_ROOT/platform-tools/adb" install -r Aike-Mini-T-1.15.apk
```

自己的签名和 GitHub Release 的签名是两套。Android 只允许以相同签名覆盖相同应用 ID，签名冲突时可改用本地测试包名。只在你知道已有设置和唤醒词会消失时再卸载旧包。应用源码在 [android/src](../android/src)，Mac 配对和语音代码在 [mac](../mac)。 [Android APK 签名文档](https://developer.android.com/tools/apksigner)

## 改壳或适配别的手机

直接切片请用 [打印件目录](../print/README.md)。需要修改尺寸时，建议先在 CAD 软件打开 STEP 对照实物。生成器用 Python 3.12、CadQuery 和 trimesh。在一份仓库副本运行生成器，便于与已经发布的文件比较。

```sh
python3.12 -m venv .venv
.venv/bin/pip install cadquery trimesh
.venv/bin/python cad/enclosed/front-camera/front_camera.py
.venv/bin/python cad/enclosed/servo-mount/servo_hood.py --stock-screws
.venv/bin/python cad/enclosed/universal-phone/compact_screw_mount.py .build/open-clamp
```

- 按目标手机量尺寸。全包壳的案例参数从 `cad/enclosed/enclosure.py` 的 `POCKET_LENGTH`、`POCKET_WIDTH`、`POCKET_DEPTH` 起改。前摄、听筒长槽、Home 开孔在 `front_camera.py`，需要实物重新定位。先重导试配环，再检查后壳和前框能否合拢。
- 双槽底座按 Mini T V1.1 的车顶接口建模。新尺寸请在 CAD 中验车顶、舵机、后壳和底座的干涉。
- 开放夹具的底座、活动夹、压板、磁吸环座可从 STEP 看配合。丝杆和方螺母的实际螺纹由 Python 生成 STL。调整范围前先检查按键、滑道限位及装配顺序。
- 导出的几何放进切片器后，确认为毫米、贴床、外观面与载荷方向合理，再重切片。打印实际装配前先验证一件小样。
