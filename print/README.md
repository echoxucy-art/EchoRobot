# 打印件与装配对照

[完整图文攻略](../docs/guide.md#3-打印和装车) · [原车 V1.1](https://makerworld.com.cn/zh/models/1523135-cyberbrick-mini-t-yao-kong-mi-ni-tan-ke#profileId-1664795)

## 主线 · Galaxy S4 全包座舱

只需打印三个正式件，另建议先试配一个环。所有尺寸以毫米为单位。

| 零件 | 数量 | 下载 | 切片起点 |
| --- | --- | --- | --- |
| S4 试配环 | 1，可选 | [STL](galaxy-s4/S4_closed_fit_ring.stl) · [X2D 3MF](galaxy-s4/S4_Fit_Ring_X2D.3mf) | 薄环平放，检验内轮廓及圆角。 |
| 带长槽的前面框 | 1 | [STL](galaxy-s4/S4_closed_bezel_front_camera.stl) · [STEP](galaxy-s4/S4_closed_bezel_front_camera.step) | 正面贴板。2.2 mm 框厚，长槽名义 30.5 × 4.6 mm，前摄另有喇叭口。 |
| 原装圆头螺丝版后壳 | 1 | [STL](galaxy-s4/S4_Stock_Screw_Back.stl) · [STEP](galaxy-s4/S4_Stock_Screw_Back.step) | 后背贴板。去除开孔上的毛刺，再试 USB 插头和侧键。 |
| 双槽舵机背罩底座 | 1 | [STL](galaxy-s4/MiniT_S4_Stock_Screw_Base.stl) · [STEP](galaxy-s4/MiniT_S4_Stock_Screw_Base.step) | 让与手机后壳相接的一面贴板，原卡臂沿层面方向工作。检查空腔和卡臂旁边的支撑可达性。 |

[后壳与底座同盘 X2D 3MF](galaxy-s4/S4_Back_and_Base_X2D.3mf) 是可编辑工程。选择自己的机器、喷嘴和耗材重新切片。预设含多材料支撑配置时，单喷嘴或同料支撑要重新核对映射，擦料塔按切片器提示保留。这里提供模型工程，开打前确认每件贴板、无遮挡、未出界，复核预计时间、总用料、分耗材和支撑用量。

- 前框用四颗 M2.5 × 12 沉头螺丝与四颗适配的短热熔螺母，螺丝从背面入。铜柱冷却后再装手机。
- 后壳到座用四颗原套件规格 M2.5 圆头螺丝。四颗螺丝头都应完全沉入，开盖时摸不到凸点。
- 底座朝向看车顶的宽槽、窄槽和舵机活动区。无手机时先卡入并试全行程，卡爪太紧先查配合，不强压。
- 连续出现「靠近」时先测无框基准，再加回面框。能稳定判断靠近和离开的机器，才适合启用原红外手势。

## 可选 · 六件式开放手机夹

手机尺寸不合全包壳，或者想保留更多传感器视野时，可以选开放式夹具。夹具限位的名义宽度为 63–83 mm，厚手机壳、按键位置和内外圆角仍需试配。夹具安装到同一个原装圆头螺丝版底座，使用夹具时摆出 **底座 + 六件夹具**，前面框和后壳留作 S4 全包方案。

![开放夹具部件预览](../docs/open-clamp.png)

[六件整盘 X2D 3MF](open-clamp/MiniT_Open_Clamp_X2D.3mf) · [装配 STEP](open-clamp/MiniT_Compact_Open_Clamp.step)

| 部件 | STL |
| --- | --- |
| 固定座 | [01 Fixed Base](open-clamp/01_Fixed_Base.stl) |
| 上活动夹 | [02 Upper Clamp](open-clamp/02_Upper_Clamp.stl) |
| 导向压板 | [03 Open Keeper](open-clamp/03_Open_Keeper.stl) |
| 磁吸环座 | [04 Magnetic Ring Seat](open-clamp/04_Magnetic_Ring_Seat.stl) |
| 手轮与丝杆 | [05 Dial and Lead Screw](open-clamp/05_Dial_and_Lead_Screw.stl) |
| 方螺母 | [06 Square Nut](open-clamp/06_Square_Nut.stl) |

1. 固定座试上背罩底座，四颗原规格螺丝从圆形安装面固定。检查下夹爪方向和按键位置。
2. 先在车外把方螺母顺着丝杆旋进去几圈，把打印毛丝和偏紧处处理干净。把方螺母放进活动夹方形槽，再让丝杆穿过固定座与活动夹。
3. 让导向压板的两只脚入活动夹限位槽，将压板锁在固定座。磁吸环座用它自己的两处螺孔装在固定座上。用合适长度的 M2.5 紧固件试配四个附件孔，螺丝不得碰到滑道或越过夹持面。
4. 如果要加磁吸片，凹位名义外径 57 mm、深 0.40 mm，先量手上磁环。磁吸片作为辅助定位，运动前确认机械夹爪能阻止手机滑出。
5. 上夹活动顺畅后，空夹从最大到最小走一遍，插等重假机再试夹持。丝杆夹住就停，避免用它去压按键或薄屏幕边缘。

X2D 上这版六件盘曾估算约 1 小时 24 分钟、17.91 g PETG、支撑 0 g。手轮端贴板、螺杆竖放，其余按盘内姿态。估算对应该次切片，开打以自己的切片结果为准。已有提交记录，实物装配和跨机型夹持仍需验证。装配 STEP 中的丝杆、方螺母以外廓表示，打印这两件使用 STL 或整盘。
