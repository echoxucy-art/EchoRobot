# EchoRobot 打印件与装配对照

[完整制作攻略](../docs/guide.md) · [原车 V1.1](https://makerworld.com.cn/zh/models/1523135-cyberbrick-mini-t-yao-kong-mi-ni-tan-ke#profileId-1664795)

先做车顶转接，再按手上的手机选开放夹具或定制座舱。量手机装车时的实际宽度、厚度和摄像头凸起。打算带壳使用，就连壳一起量。所有尺寸以毫米为单位。

## 车顶双槽底座

| 零件 | 数量 | 下载 |
| --- | --- | --- |
| 双槽舵机背罩底座 | 1 | [STL](galaxy-s4/MiniT_S4_Stock_Screw_Base.stl) · [STEP](galaxy-s4/MiniT_S4_Stock_Screw_Base.step) |

开放夹具和案例座舱共用这件底座。文件里带有 S4 字样，是因为底座最早随实装案例设计。它装在 Mini T V1.1 原随动平台的宽槽和窄槽上。让与手机夹具相接的一面贴板，原卡臂沿层面方向工作。检查卡臂下方、舵机空腔和线束旁的支撑都能取出。移除支撑后先空装，确认车顶、舵机和底座的全行程不干涉。

## 开放式夹具

夹具名义夹持宽度 **63–83 mm**。手机是否能装牢，还取决于厚度、按钮位置和边缘形状。夹具与底座装在一起，用夹爪固定手机。超出尺寸或夹爪压键时，可以调整 [CAD 源码](../docs/build.md#改壳或适配别的手机)。

![开放夹具部件预览](../docs/open-clamp.png)

[完整六件盘 X2D 3MF](open-clamp/MiniT_Open_Clamp_X2D.3mf) · [装配 STEP](open-clamp/MiniT_Compact_Open_Clamp.step)

| 部件 | STL |
| --- | --- |
| 固定座 | [01 Fixed Base](open-clamp/01_Fixed_Base.stl) |
| 上活动夹 | [02 Upper Clamp](open-clamp/02_Upper_Clamp.stl) |
| 导向压板 | [03 Open Keeper](open-clamp/03_Open_Keeper.stl) |
| 磁吸环座 | [04 Magnetic Ring Seat](open-clamp/04_Magnetic_Ring_Seat.stl) |
| 手轮与丝杆 | [05 Dial and Lead Screw](open-clamp/05_Dial_and_Lead_Screw.stl) |
| 方螺母 | [06 Square Nut](open-clamp/06_Square_Nut.stl) |

1. 固定座试上背罩底座，四颗原规格螺丝从圆形安装面固定。确认下夹爪方向和按键位置。
2. 在车外把方螺母沿丝杆旋几圈，修掉毛丝。把方螺母放进活动夹的方形槽，丝杆穿过固定座与活动夹。
3. 导向压板的两只脚插进限位槽，将压板锁在固定座。磁吸环座装到自己的两个螺孔。附件四孔使用与孔深匹配的 M2.5 紧固件，螺丝尾端避开滑道、夹持面和手机。
4. 可加独立磁片辅助定位。凹位名义外径 57 mm、深 0.40 mm。实际运动前，用夹爪夹住等重假机，再确认固持和按键余量。
5. 手轮端贴板、丝杆竖放，其余按盘内姿态重新切片。X2D 上这版六件盘曾估算 1 小时 24 分钟，17.91 g PETG，支撑 0 g。该估算对应那一次摆盘。螺纹的正式几何在 STL 与 3MF，装配 STEP 中丝杆与方螺母用于查看空间。

### 定制其他座舱

开放夹具不合适时，可以按手机改全包壳。带壳使用就照带壳尺寸做内腔。先打印内轮廓试配件，再按手上机型调整镜头、听筒、传感器、按键和 USB。前框与后壳的装配孔位也要跟着检查。下载的成品外壳对应该案例机型，换机前请先量实物。 [全包壳 CAD 源码与重导方法](../docs/build.md#改壳或适配别的手机)

## 实装案例：Galaxy S4 全包座舱

在车顶双槽底座之外，案例还需要一个前框和一个后壳。试配环用于正式打印之前确认外形。

| 零件 | 数量 | 下载 | 摆放和用途 |
| --- | --- | --- | --- |
| 试配环 | 1，可选 | [STL](galaxy-s4/S4_closed_fit_ring.stl) · [X2D 3MF](galaxy-s4/S4_Fit_Ring_X2D.3mf) | 薄环平放，验证内轮廓与圆角。 |
| 长槽前框 | 1 | [STL](galaxy-s4/S4_closed_bezel_front_camera.stl) · [STEP](galaxy-s4/S4_closed_bezel_front_camera.step) | 正面贴板。2.2 mm 框厚，长槽名义 30.5 × 4.6 mm，前摄另有喇叭口。 |
| 原装圆头螺丝版后壳 | 1 | [STL](galaxy-s4/S4_Stock_Screw_Back.stl) · [STEP](galaxy-s4/S4_Stock_Screw_Back.step) | 后背贴板。检查 USB 插头和侧键能否触达。 |

[后壳与底座同盘 X2D 3MF](galaxy-s4/S4_Back_and_Base_X2D.3mf)里已经有双槽底座，一起打印时可用这一盘。按自己的机器、喷嘴和耗材重切。如果更改支撑料，先核对料槽和擦料塔。开打印前复核贴板、出界、支撑以及预计时间和用料。

后壳用四颗原套件规格 M2.5 圆头螺丝固定到底座，头部完全沉入。前框另用四颗 M2.5 × 12 mm 沉头螺丝与四颗匹配的短热熔螺母。装好后再测触控、前后摄和近远状态。 [完整实装过程](../docs/guide.md#8-实装案例用旧-galaxy-s4-做全包座舱)
