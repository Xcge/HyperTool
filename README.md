<div align="center">

<img src="imgs/icon.webp" width="160" height="160" alt="HyperTool" />

# HyperTool

### 基于 HyperCeiler 二次编译 · 澎湃 OS 4 个人精简适配版

</div>

> **个人自用项目**：只保留日常用得到的少量 Hook，不追求上游 HyperCeiler 的全功能覆盖。
> 致谢 [HyperCeiler](https://github.com/Sevtinge/HyperCeiler) 原作者开源。

## 适配目标

| 项 | 说明 |
|---|---|
| 系统 | 小米 HyperOS / 澎湃 OS 4（Android 17，SDK 37）国内版 |
| Root | KernelSU / SukiSU 等，配合 LSPosed 使用 |
| 模块包名 | `com.xc.hypertool` |
| 网络权限 | 无 `INTERNET` / `ACCESS_NETWORK_STATE`，模块本身不联网 |

不支持深度修改的第三方 ROM、国际版 ROM，也不保证覆盖其它 Android / 澎湃版本。

## 澎湃 OS 4 单独适配了什么

1. **拒绝热重载**：OS4 / SDK37 上即使相同 APK 的资源热重载也可能触发 native 资源崩溃。模块检测到热重载会保持旧 Hook 不动（日志里的 `RESTART_REQUIRED`），**覆盖安装后需重启一次**才会加载新版本——这是保护机制，不是安装失败。
2. **安装器 5.5.5.0 混淆类名**：安装器相关 Hook 按 `com.miui.packageinstaller` **5.5.5.0** 反编译定位（按文案 / 资源 ID 反查方法）。系统大版本更新后需重新对齐，否则对应提示可能复现。
3. **总闸保活**：`Application.onCreate` 主动完成 provisioning 并同步 `allow_hook`，避免 OS4 上因缺少触发点导致全部 Hook 静默失效。
4. **安装器禁网**：云控结果返回原生 `NoNetworkError`，不伪造成功配置——伪造配置缺字段会让安装器误判"版本不兼容"。

## 功能清单

所有功能都在 HyperTool 应用内的设置页按分类开关，新增的清理项默认开启，可随时关掉。

### 应用安装器 `com.miui.packageinstaller`

| 功能 | 说明 |
|---|---|
| 去 ICP 备案提示 | 拦截未备案弹窗 |
| 去右上角图标 / 取消安装推广卡 | 清理安装页噪音 |
| 去网络风险提示卡 | 去掉"当前网络环境不佳"列表卡 |
| 跳过高风险确认弹窗 | 点"继续安装"直接安装，不再弹二次确认 |
| 禁止安装器联网 | 云控返回无网络，模块全程不联网 |
| 去安全提醒横幅 / 查找类似应用 / 计数校验 / 应用信息上传 | 其余提示清理 |

### 电量与性能 `com.miui.powerkeeper`

- 自定义高刷应用、锁定刷新率上限
- 禁止获取显示控制码（即温控状态等级，Hook 后永不降频；**代价是手机真发热也不降**）

### Joyose `com.xiaomi.joyose`

- 禁用云控

### 安全中心 / 系统更新 / 系统框架

- 安全中心：应用默认排序、应用禁用、禁用举报
- 系统更新：VAB 更新、关闭自动更新弹窗
- 系统框架：按个人需要保留的少量项

## 使用

1. Root 环境下安装 LSPosed，启用本模块，作用域勾选需要的应用（至少包含**系统框架**、**应用安装器**）。
2. 打开 HyperTool → 设置 → 打开「启用 Hook 功能」总闸。
3. 重启作用域或重启手机。
4. 覆盖安装新版后**务必重启一次**（见上文热重载说明）。

> 排查 Hook 不生效：先看设置页总闸是否开启；再看 LSPosed 作用域是否勾选；最后确认安装器版本是否仍是 5.5.5.0。

## 从源码编译

需要 JDK 25 + Gradle 9.7.1：

```bash
JAVA_HOME=/path/to/jdk-25/Contents/Home ./gradlew :app:assembleRelease --offline
```

GitHub Packages 私服依赖需要 `signing.properties`（`gpr.user` / `gpr.key` 等），该文件不入库，请自行填写；格式见 `signing.properties.example`。

## 许可证

沿用上游 [HyperCeiler](https://github.com/Sevtinge/HyperCeiler) 的 **AGPL-3.0**。本仓库为个人二次编译版本，不对上游功能完整性做承诺。
