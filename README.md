# SwitchMate · 场景开关

按应用自动切换 **定位 / 自动亮度 / 自动旋转** 系统开关，离开应用后自动还原，让不同应用无感使用不同的系统策略。

典型场景：导航应用需要定位与自动亮度，地图/拍照类应用需要自动旋转，其余时间保持关闭以省电、减少隐私暴露；进入应用时自动打开，退出后恢复原状，无需手动来回开关。

仓库提供两套实现，针对 ColorOS 等国产 ROM 深度适配：

| 方案 | 目录 | 依赖 | 前台检测 | 特点 |
| --- | --- | --- | --- | --- |
| **SwitchMate（推荐）** | `SwitchMate/` | Root（Magisk / KernelSU / APatch） | 前台服务 + root `dumpsys` 轮询 | 不依赖 LSPosed，直接管理设备上全部应用 |
| **ContextGuard** | `ContextGuard/` | LSPosed（作用域勾选「系统框架」） | Hook `ITaskStackListener` | 无轮询、零延迟、不以 root shell 改开关 |

## 功能

- **按应用独立配置**：可为每一个已安装应用（含系统应用与第三方应用）分别设置是否启用，以及定位、自动亮度、自动旋转三项开关
- **覆盖冷启动与热启动**：无论从桌面新开、从后台切回还是从其他应用跳转，都能识别前台变化
- **灵活的退出恢复策略**：
  - `退出后恢复原状态`：恢复进入该应用前的开关值，本来开着的不误关（默认）
  - `退出后强制关闭`：离开时强制关闭该策略管理的开关，优先于恢复原状态
  - `尊重手动修改`：在应用内手动改过某项开关时，退出时不覆盖你的手动修改（默认开启）
- **全局总开关、开机自启、后台保活白名单一键授权**
- **实时状态面板**：Root / 服务 / 模块激活状态、当前前台应用、三项开关读数与最近切换日志
- **批量设置**：一键为全部 / 仅第三方 / 仅已配置应用开启指定开关
- **残留状态保护**：服务被杀或设备重启后，自动恢复上次未正常还原的开关，避免开关卡在开启状态

## 快速开始（SwitchMate Root 版）

### 环境要求

- Android 10（API 30）及以上，已获取 root（Magisk / KernelSU / APatch）
- 已在 realme Neo7 Turbo / ColorOS 17（Android 17）实测适配

### 安装与授权

1. 下载预编译 APK：[Releases](https://github.com/MeALiYeYe/SwitchMate/releases)（`apk/SwitchMate-release.apk` 或 `SwitchMate-debug.apk`），也可自行从源码构建
2. 在 root 管理器中给「场景开关」授予 root 权限（KernelSU 首次需在弹窗中确认）
3. 打开应用，若弹出「获取应用列表」权限请点允许（详见下方「应用列表权限」说明）
4. 点击 **启动监控**，再点击 **后台保活授权**（将本应用加入省电与后台白名单）
5. 在应用列表中找到目标应用，打开右侧总开关并勾选需要的三项开关即可，配置即时生效

### 全局设置说明

- **启用策略**：总开关，关闭时不改动任何系统开关
- **开机自动启动**：开机后自动恢复监控服务
- **退出后恢复原状态 / 退出后强制关闭**：见上文退出恢复策略
- **尊重手动修改**：见上文，避免覆盖应用内手动调整
- **检测间隔**：500 / 700 / 1000 / 1500 ms，越小响应越快、开销略增（默认 700 ms）
- **定位控制方式**：
  - `自动`（默认）：`cmd location set-location-enabled` + 同步 `location_mode` 兼容字段
  - `cmd`：仅使用 `cmd location`
  - `键值`：仅使用 `settings put secure location_mode`
  ColorOS 分支若某一种方式无效，可切换尝试

## 应用列表权限（ColorOS / HyperOS / OriginOS 等国产 ROM）

Android 11+ 引入包可见性限制，而 ColorOS 等中国 ROM 还执行 **TAF TTAF 108-2022** 标准，额外需要运行时权限 `com.android.permission.GET_INSTALLED_APPS`。因此本项目的 Manifest 同时声明：

```xml
<uses-permission android:name="android.permission.QUERY_ALL_PACKAGES" />
<uses-permission android:name="com.android.permission.GET_INSTALLED_APPS" />
```

并在启动时主动请求 `GET_INSTALLED_APPS`。即使 ROM 未弹出权限框或拒绝授权，两个版本都内建了 **root 兜底读取通道**：通过 `pm list packages` / `pm list packages -3` 获取全量包名，并从 `dumpsys package` 解析中文应用名，确保所有第三方应用都能出现在配置列表中。

若列表未显示图标或未出现权限弹窗，可在界面提示处点 **去授权** 跳转系统权限页，或点 **刷新** 重新加载。

## ContextGuard（LSPosed 版）使用说明

适合已安装 LSPosed、希望零轮询即时响应的场景：

1. 安装 `apk/ContextGuard-release.apk`（或 `ContextGuard-debug.apk`）
2. 在 LSPosed 中启用「场景开关」，作用域**只需勾选「系统框架 (android)」**一个（无需逐个勾选目标应用；建议顺带勾选模块自身）
3. 重启设备
4. 打开「场景开关」配置每个应用的策略，无需再次重启

> 需要支持 Android 17 的 LSPosed（如 JingMatrix LSPosed_mod / lsposed.cn v2.0.1+）。Hook 代码运行在 `system_server`，直接调用 `LocationManagerService.setLocationEnabledForUser` 与 `Settings.System`，因此定位状态栏与系统设置页会同步更新。

## 工作原理

**SwitchMate**

```
GuardService（前台服务，HandlerThread 定时轮询）
        │  su -c "dumpsys activity activities | grep mResumedActivity"（自适应 3 种输出格式）
        ▼
PolicyEngine（状态机）── 读取策略 ──► SwitchDriver
        │                              ├─ settings put system screen_brightness_mode
        │                              ├─ settings put system accelerometer_rotation
        │                              └─ cmd location set-location-enabled / settings put secure location_mode
        └── 进入前保存快照，退出后按策略恢复，快照持久化以防服务重启残留
```

**ContextGuard**

```
LSPosed 注入 system_server
        ├─ hook ActivityTaskManagerService.registerTaskStackListener
        │    └─ onActivityResumed（覆盖冷启动、热启动、切回、按 Home 回桌面）
        ├─ StateMachine 按策略计算目标状态
        └─ SwitchController 以系统身份调用 LocationManagerService / Settings.System
配置同步：Binder 服务 "contextguard_config" + XSharedPreferences + 心跳检测兜底
```

## 从源码构建

需要 **JDK 21**、**Android SDK Platform 37**、Gradle 9.4.1（工程已包含 Gradle Wrapper，AGP 9.2.1 / Kotlin 2.2.10）。

```bash
# Root 独立版
cd SwitchMate
./gradlew assembleRelease        # Windows: gradlew.bat assembleRelease

# LSPosed 模块版
cd ../ContextGuard
./gradlew assembleRelease
```

产物位于各自工程的 `app/build/outputs/apk/release/app-release.apk`。Release 构建使用 debug 签名，与 debug 包同签名可直接覆盖安装，方便自用与升级；正式分发时建议替换为你自己的签名配置。

两个目录都是独立的 Gradle 工程，可直接用 Android Studio 打开。

## 目录结构

```
.
├── SwitchMate/                  # Root 独立版 Android 工程
│   └── app/src/main/java/com/switchmate/
│       ├── MainActivity.kt      # Compose 配置界面
│       ├── GuardService.kt      # 常驻前台监控服务
│       ├── ForegroundDetector.kt# 前台应用识别（3 种 dumpsys 格式自适应）
│       ├── PolicyEngine.kt      # 进入/退出状态机与恢复策略
│       ├── SwitchDriver.kt      # root 命令读写三开关与白名单
│       ├── AppListSource.kt     # 全量应用列表（PM + root 兜底）
│       ├── RootShell.kt         # su 执行封装
│       └── PolicyStore.kt       # 策略、快照与运行日志持久化
├── ContextGuard/                # LSPosed 模块工程
│   └── app/src/main/java/com/contextguard/
│       ├── HookEntry.kt         # Xposed 入口
│       ├── core/                # system_server Hook、状态机、开关控制、配置总线
│       ├── model/               # 策略与状态序列化
│       └── ui/                  # Compose 配置界面与应用列表
└── apk/                         # 预编译 debug / release APK
```

## 已知限制与排错

- **ColorOS 后台限制**：若服务被冻结，请使用界面中的「后台保活授权」，并在系统设置中允许本应用自启动、关联启动与后台运行
- **响应延迟**：SwitchMate 为轮询方案，有约 0.5–1.5 秒延迟和少量 `dumpsys` 开销；需要零延迟请选择 ContextGuard
- **短暂离开前台**：应用内拉起系统相机、分享面板、权限弹窗时可能触发一次恢复再激活，属正常行为
- **某项开关未生效**：查看界面「运行日志」；定位开关可尝试切换「定位控制方式」，或抓取 `logcat -s ContextGuard`（LSPosed 版）反馈 Issue

## 免责声明

本工具仅供个人持有的已 root / 已安装 LSPosed 的设备做系统开关自动化使用。修改系统设置可能影响依赖定位或自动亮度/旋转的应用行为，请按自身需求配置策略并自行承担使用风险。
