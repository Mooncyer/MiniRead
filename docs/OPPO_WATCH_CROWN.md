# OPPO Watch 表冠适配

当前验证设备：OPPO Watch 3 Pro，型号 `OWW211`（Android 11，API 30）。

## 框架分发

自 `0.2.1-Beta` 起，MiniRead 移除本地手写的表冠解析及旧版 `AXIS_HSCROLL` 垂直滚动回退，统一委托给 `MiniUI 0.2.2-Beta` 的 `CrownDispatcher`：

- 提供三种标准模式：`STANDARD`、`VERTICAL_WHEEL` 与 `ROTARY_ENCODER`。
- 已移除旧版 `CrownMode.OPPO` 兼容路径与 `AXIS_HSCROLL` 无条件回退。
- 在滚动边界不强吞事件，优先保留标准滚动容器默认行为。
- Manifest 保留可选 shared library 声明：

```xml
<uses-library
    android:name="com.google.android.wearable"
    android:required="false" />
```

## 调试与验收

```powershell
adb shell logcat -b crash -t 200
adb shell dumpsys activity activities | Select-String "ResumedActivity"
```

`adb shell input roll 0 8` 只能验证应用能否处理另一类输入，不能模拟实体表冠的 `REL_WHEEL` 物理刻度、方向与连续手感。最终验收必须旋转实体表冠。

## 灵敏度与验收项

设置页「表冠与交互」提供表冠模式选择与灵敏度调节（范围 1–8，默认值 4）。

- 目录、设置、书架、EPUB 章节列表、阅读、文档操作、编辑页面均不崩溃。
- 连续快速旋转不触发 RSB/共享库崩溃。
- 阅读长文本和编辑长文本均能流畅滚动，返回页面后仍能操作当前滚动容器。
- 操作页调节进度时表冠仅驱动进度条而不误滚底层页面。
