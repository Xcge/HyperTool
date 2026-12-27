<div align="center">

<img src="imgs/icon.webp" width="160" height="160" alt="HyperTool" />

# HyperTool

### 基于 HyperCeiler 二次编译 · 澎湃 OS 4 个人精简适配与 Root 工具箱

</div>

> **个人自用项目**：在精简保留日常高频 Hook 的基础上，集成控制中心调试快捷磁贴与独立 Root 步数修改功能，不追求上游 HyperCeiler 的全功能覆盖。  
> 致谢 [HyperCeiler](https://github.com/Sevtinge/HyperCeiler) 原作者及开源社区。

---

## 适配目标

| 项目 | 说明 |
|---|---|
| 目标系统 | 小米 HyperOS / 澎湃 OS 4（Android 17，SDK 37）国内版 |
| 运行环境 | Root（Magisk / KernelSU / SukiSU / APatch）+ LSPosed |
| 应用包名 | `com.xc.hypertool` |
| 网络权限 | 无 `INTERNET` / `ACCESS_NETWORK_STATE`，应用全程零联网 |

> 不支持深度修改的第三方 ROM 与国际版 ROM，也不保证覆盖其它 Android / 澎湃版本。

---

## 澎湃 OS 4 专项适配要点

1. **拒绝热重载保护**：OS4 / SDK37 上覆盖安装后资源热重载可能触发 native 崩溃。检测到热重载时模块会保持旧 Hook 不动（日志记录 `RESTART_REQUIRED`），**覆盖安装新版后务必重启一次手机**才会加载新代码。
2. **安装器 DexKit 动态定位**：`com.miui.packageinstaller` 相关规则已升级为 DexKit 动态方法定位，降低系统安装器小版本更新导致的混淆失效风险。
3. **总闸保活与启动门禁**：`Application.onCreate` 主动完成 provisioning 并同步 `allow_hook`，避免 OS4 上因缺少触发点导致全部 Hook 静默失效；首次启动提供权限门禁弹窗引导授权。
4. **安装器禁网策略**：云控结果返回原生 `NoNetworkError`，不伪造成功配置，避免缺字段触发"版本不兼容"误判。

---

## 功能总览

主页采用 **「Hook 区」** 与 **「功能区」** 双分区卡片布局，另在系统控制中心与设置页提供 **「调试磁贴」** 能力。

### 一、Hook 区（需 LSPosed 作用域）

所有清理项默认按需开关，可在「设置 → 启用 Hook 功能」统一控制总闸。

#### 1. 应用安装器 `com.miui.packageinstaller`
| 功能 | 说明 |
|---|---|
| 去 ICP 备案提示 | 拦截未备案应用弹窗 |
| 去右上角图标 / 取消安装推广卡 | 清理安装页广告与噪音元素 |
| 去网络风险提示卡 | 移除"当前网络环境不佳"提示卡 |
| 跳过高风险确认弹窗 | 点击"继续安装"直接安装，不再弹二次确认 |
| 禁止安装器联网 | 云控返回无网络，全程不联网 |
| 其余提示清理 | 去安全提醒横幅、查找类似应用、计数校验、应用信息上传 |

#### 2. 电量与性能 `com.miui.powerkeeper`
- 自定义高刷应用、锁定刷新率上限
- 禁止获取显示控制码（拦截温控等级，Hook 后不降频；**代价是设备高热时也不会主动温控降频，请按需开启**）

#### 3. Joyose `com.xiaomi.joyose`
- 禁用云控下发

#### 4. 安全中心 / 系统更新 / 系统框架
- **安全中心** `com.miui.securitycenter`：应用默认排序、应用禁用、禁用举报
- **系统更新** `com.android.updater`：VAB 更新、关闭自动更新弹窗
- **系统框架** `system`：按个人需求保留的少量系统级 Hook

---

### 二、功能区（独立 Root 工具，不依赖 LSPosed）

功能区入口独立于包名安装检测、自定义排序列表与 LSPosed 作用域同步。

#### 步数修改（独立 Root 守护）
- **彻底脱离独立 KSU 模块**：内置裁剪并去 KSU 化的核心脚本，首次进入或升级时通过 Root 自动释放到 `/data/adb/hypertool/step_modifier/`，配置、补写账本与运行日志统一落盘于 `/data/adb/hypertool/step_modifier/data/`。
- **开机自启与防冻结**：自动安装 `/data/adb/service.d/hypertool_step_modifier.sh`（通用 Magisk / KernelSU / APatch），并通过 `setsid` + `escape_cgroup` 脱离 App cgroup，退后台不被系统墓碑冻结。
- **主控页**：
  - 实时展示今日总步数、目标进度条、真实步数与写入步数拆分、运行状态胶囊与守护状态。
  - 单按钮启停切换（运行/等待中显示警示红「停止」，已停止显示蓝色「启动」）+「重启守护」。
  - 直接修改步数：快捷 `+1000` / `+5000`、自定义加步（1 ~ 1,000,000）、撤销已写入步数（支持按步数撤销或撤销今日全部）。
- **核心参数配置页**（修改即热生效，触发 `USR1`）：
  - **递增模式**：手动（固定步数 / A~B 随机区间）、倍数跟随（真实步数 × 倍数 + 倍数模式目标上限）、自动配速。
  - **目标与间隔**：每日停止目标步数、每条间隔、写入间隔。
  - **时段与策略**：活跃开始/结束时间、24 点后自动重新运行、息屏合并补写、合并写入、日志保留开关。
- **运行日志与账本页**：
  - 按日期切换查看倒序运行日志与当日逐条写入账本明细。
  - 支持一键导出完整诊断报告至 `Download/HyperTool/`。

---

### 三、控制中心调试快捷磁贴 & 设置同步

可在系统控制中心添加两个快捷磁贴，并在 HyperTool「设置 → 调试磁贴」中实时查看与配置：

- **固定端口无线调试磁贴**：
  - 一键切换固定端口 TCP ADB（默认 `5555`，可在设置页自定义 `1024 - 65535`，运行中修改端口自动重启 `adbd` 生效）。
  - 实时显示当前局域网 `IP:端口`：优先读取 Wi-Fi（`wlan0`），关闭 Wi-Fi 开启个人热点（`wlan2` / `ap*` / `softap*` / `swlan*`）或 USB 共享网络（`rndis*` / `ncm*`）时自动通过 Root 读取对应局域网 IP 并过滤运营商蜂窝 IP（无需 `INTERNET` 权限）。
- **USB 调试磁贴**：一键开关 USB 调试（关闭时同步清理无线调试端口）。
- **联动与保护项**：
  - 锁屏时禁止操作磁贴（防止误触）
  - 开启固定端口时自动关闭系统原生随机端口无线调试（避免端口冲突）
  - 开启无线调试时联动开启 USB 调试

---

## 使用与排查

1. Root 环境下安装 LSPosed，启用 HyperTool，勾选所需作用域（Hook 功能至少包含**系统框架**、**应用安装器**）。
2. 打开 HyperTool，按门禁弹窗授予 Root 权限，并在「设置」中开启「启用 Hook 功能」总闸。
3. 如使用调试磁贴，从系统控制中心编辑页添加「无线调试」和「USB 调试」磁贴。
4. 如使用「步数修改」，从主页「功能区 → 步数修改」进入，首次进入会自动释放脚本并拉起守护。
5. 覆盖安装新版 APK 后**务必重启一次手机**以加载最新 Hook。

> **常用排查**：
> - Hook 不生效：依次检查设置页总闸是否开启、LSPosed 作用域是否勾选、覆盖安装后是否已重启。
> - 步数修改异常：在「运行日志与账本」右上角导出诊断报告，或检查 `/data/adb/hypertool/step_modifier/Script/tmp/service.log`。
> - 卸载清理步数守护：
>   ```sh
>   pkill -f '/data/adb/hypertool/step_modifier/'
>   rm -rf /data/adb/hypertool/step_modifier /data/adb/service.d/hypertool_step_modifier.sh
>   ```

---

## 从源码编译

需要 **JDK 25** + **Gradle 9.7.1**：

```bash
JAVA_HOME=/path/to/jdk-25/Contents/Home ./gradlew :app:assembleDebug
# 或正式签名包：
JAVA_HOME=/path/to/jdk-25/Contents/Home ./gradlew :app:assembleRelease
```

签名与私服配置放在根目录 `signing.properties`（该文件不入库，格式见 [signing.properties.example](signing.properties.example)）。

---

## 许可证

沿用上游 [HyperCeiler](https://github.com/Sevtinge/HyperCeiler) 的 **AGPL-3.0** 协议。本仓库为个人二次编译版本，不对上游功能完整性做承诺。
