# HyperTool 集成「步数修改」执行方案（定稿）

> 本文档为最终确认版，面向 Antigravity 直接执行交付。

---

## 1. 目标与边界

### 本次做什么
1. **主页分区重构**：在主页列表顶部增加「Hook 区」分组头（归类现有 6 个系统/应用 Hook 入口），在其下方新增「功能区」分组头与 **「步数修改」** 独立入口（自定义矢量图标，不参与包名安装检测、自定义排序列表与 LSPosed 作用域同步）。
2. **彻底脱离 KSU 模块独立运行**：
   - 将裁剪并去 KSU 化后的核心脚本内置到 `app/src/main/assets/step_modifier/`。
   - 首次进入或版本升级时由 App 通过 Root 释放到 `/data/adb/hypertool/step_modifier/`（`0755`），配置、账本、运行日志统一存放于 `/data/adb/hypertool/step_modifier/data/`。
   - 通过 `/data/adb/service.d/hypertool_step_modifier.sh`（通用 Magisk / KernelSU / APatch）实现开机自启守护，保留原 `escape_cgroup` 与 `nsenter` 脱离 App cgroup 机制。
3. **HyperTool 原生 MIUIX UI（一期高频核心项）**：
   - **主控页（`StepModifierHomeFragment`）**：今日总步数、目标进度条、真实步数与写入步数拆分、运行状态胶囊、启动/停止/重启守护；**直接修改步数**（快捷 `+1000` / `+5000` / 自定义步数增减、撤销已写入步数）；入口跳转至配置页与日志页。
   - **核心配置页（`StepModifierConfigFragment`）**：支持手动（固定步数 / 随机步数区间 A~B）、倍数跟随（真实步数 × 倍数）、自动配速 3 种递增模式；支持每条间隔、写入间隔、每日停止目标、活跃开始/结束时间、24 点后自动重启、息屏合并补写、合并写入、是否保留日志。修改即调用 `nibu_web.sh save` 并触发 `USR1` 热生效。
   - **日志与账本页（`StepModifierLogFragment`）**：按日期切换查看运行日志（Base64 解码倒序展示）与当日写入账本明细，支持一键导出诊断报告。

### 本次不做什么
- 不检测、不禁用旧独立 KSU 模块（`/data/adb/modules/A-STEPS`），不迁移 `/data/adb/拟步/` 老数据。
- 不打包原模块 `webroot/`（HTML/星轨/6 套主题）、`customize.sh`、`META-INF/` 及在线更新检测逻辑。
- 一期 UI 暂不暴露低频高级项（周末/指定星期独立计划、随机目标上下限、午休暂停、低电量暂停、收尾渐进时长、休眠追溯上限、步幅/体重），配置文件保留安全默认值。
- 不改动现有 LSPosed Hook 代码、不新增第三方库依赖、不新增 `INTERNET` 权限。

---

## 2. 架构与底层契约

### 2.1 运行时目录布局
- **脚本目录**：`/data/adb/hypertool/step_modifier/`
  - `service.sh`（守护进程）
  - `Script/nibu.sh`、`Script/nibu_run.sh`、`Script/nibu_web.sh`、`Script/step_modifier.conf`
  - `Script/tmp/`（PID、单实例锁、缓存快照、`status.desc`）
  - `.version`（记录当前已释放版本号，用于升级覆盖判定）
- **数据目录**：`/data/adb/hypertool/step_modifier/data/`
  - `step_modifier.conf`（用户配置，保留原中文字段键名，升级时按模板增量合并）
  - `运行日志/YYYY-MM-DD.log`
  - `补写账本/YYYY-MM-DD.tsv`
- **开机自启脚本**：`/data/adb/service.d/hypertool_step_modifier.sh`（`0755`，开机后台拉起 `/data/adb/hypertool/step_modifier/service.sh`）

### 2.2 脚本去 KSU 化最小改造点
- `nibu.sh`：`DIR` 改为 `/data/adb/hypertool/step_modifier/data`，`CONF` 改为 `$DIR/step_modifier.conf`，`DEF_CONF` 指向 `$MODDIR/step_modifier.conf`；`desc()` 改为写入 `$TMP/status.desc`，不再改写 `module.prop`。
- `service.sh`：移除对 `/data/adb/modules/` 路径的硬编码假设，统一按 `${0%/*}/Script` 解析 `MODDIR`。
- `nibu_web.sh`：保留并统一使用以下单行 JSON / Base64 子命令：
  - 状态与首屏：`boot`、`get`、`config`
  - 控制与改步数：`start`、`stop`、`restartall`、`save <键=值>...`、`addsteps <步数>`、`undo <步数>`
  - 日志与诊断：`recordsboot [日期]`、`records [日期]`、`loglist`、`logread <文件名>`、`recentlogs [条数]`、`diag64`、`collect`

### 2.3 一期核心配置键映射（`StepModifierConfigFragment`）
| 分组 | UI 控件 | 配置键名 | 说明 |
|---|---|---|---|
| **递增模式** | 单选列表 | `配速模式` | `手动` / `倍数跟随` / `自动`（切换时动态显隐下方对应项） |
| **手动递增** | 开关 | `随机步数` | `开启` / `关闭` |
| **手动递增** | 数值输入 | `A随机步数`、`B随机步数` | 随机步数下限/上限（`随机步数=开启` 时显示） |
| **手动递增** | 数值输入 | `固定步数` | 每次固定增加步数（`随机步数=关闭` 时显示） |
| **倍数跟随** | 数值输入 | `真实步数倍数` | 真实步数放大倍数（`配速模式=倍数跟随` 时显示） |
| **倍数跟随** | 数值输入 | `倍数模式目标步数` | 倍数模式上限（`配速模式=倍数跟随` 时显示） |
| **目标与间隔** | 数值输入 | `步数到达多少停止运行` | 每日停止目标 |
| **目标与间隔** | 数值输入 | `每条间隔`、`写入间隔` | 秒级间隔配置 |
| **时段与策略** | 时间输入 | `活跃开始时间`、`活跃结束时间` | `HH:MM` 格式 |
| **时段与策略** | 开关 | `24点过后是否自动重新运行` | `是` / `否` |
| **时段与策略** | 开关 | `息屏合并补写`、`合并写入` | `开启` / `关闭` |
| **日志** | 开关 | `是否保留日志` | `保留` / `不保留` |

---

## 3. 涉及文件清单

### 修改现有文件
| 文件路径 | 修改要点 |
|---|---|
| `app/src/main/res/xml/settings_header.xml` | 顶部新增无 `fragment/intent` 的分组头（`Hook 区`）；`joyose` 下方新增分组头（`功能区`）及入口 `<header>`（`id=@+id/step_modifier`、`title=@string/step_modifier_title`、`summary=@string/step_modifier_summary`、`icon=@drawable/ic_step_modifier`、`fragment=com.sevtinge.hyperceiler.stepmodifier.ui.StepModifierHomeFragment`），`summary` 不可包含 `.` |
| `app/src/main/java/com/sevtinge/hyperceiler/home/utils/HeaderManager.java` | `getCustomOrderHeaders()` 过滤掉 `header.fragment == null && header.intent == null` 的纯分组头，避免出现在排序/显隐弹窗中 |
| `app/src/main/java/com/sevtinge/hyperceiler/home/adapter/HeaderAdapter.java` | `setIconAndTitle()` 跳过 `id == R.id.step_modifier`，直接使用矢量图标资源 |
| `app/src/main/java/com/sevtinge/hyperceiler/home/HomePageFragment.java` | `buildAdapter()` 图标预加载循环排除 `h.id == R.id.step_modifier` |
| `app/src/main/res/values/strings.xml`、`app/src/main/res/values-zh-rCN/strings.xml` | 新增 `Hook 区`、`功能区`、`步数修改` 及相关界面文案 |

### 新增文件
| 文件路径 | 职责 |
|---|---|
| `app/src/main/assets/step_modifier/service.sh` | 去 KSU 化守护进程脚本 |
| `app/src/main/assets/step_modifier/Script/nibu.sh` | 去 KSU 化核心库（路径指向 `/data/adb/hypertool/step_modifier/data`） |
| `app/src/main/assets/step_modifier/Script/nibu_run.sh` | 计步主循环脚本 |
| `app/src/main/assets/step_modifier/Script/nibu_web.sh` | CLI JSON 接口后端脚本 |
| `app/src/main/assets/step_modifier/Script/step_modifier.conf` | 默认配置模板 |
| `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/core/StepRootShell.kt` | 独立异步 Root 执行器（stdout/stderr/exitCode 捕获、超时控制、单线程串行写队列） |
| `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/core/StepDeployer.kt` | 版本比对释放 `assets/step_modifier/`、设置 `0755`、增量同步配置、写入 `/data/adb/service.d/hypertool_step_modifier.sh` |
| `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/data/StepRepository.kt` | 封装 `nibu_web.sh` 命令调用与 `org.json` 模型解析 |
| `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/ui/StepModifierHomeFragment.kt` | 步数修改主控页（状态卡片、启停/重启守护、快捷加步与撤销弹窗、配置/日志入口） |
| `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/ui/StepModifierConfigFragment.kt` | 高频核心配置页（继承 `SettingsPreferenceFragment`，支持模式联动显隐与即时保存） |
| `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/ui/StepModifierLogFragment.kt` | 运行日志与账本查看页（按日切换、Base64 日志解码、诊断报告导出） |
| `app/src/main/res/drawable/ic_step_modifier.xml` | 主页「步数修改」入口矢量图标 |
| `app/src/main/res/layout/fragment_step_modifier_home.xml` | 主控页布局（适配 HyperOS 深/浅色主题） |
| `app/src/main/res/xml/prefs_step_modifier_config.xml` | 核心配置页 Preference XML |

---

## 4. 风险点与回滚方式

| 风险项 | 表现与原因 | 规避措施 |
|---|---|---|
| **主页分组头影响排序弹窗** | `settings_header.xml` 新增无 `fragment` 的分组头后，若不过滤会混入 `CustomOrderFragment` | `HeaderManager.getCustomOrderHeaders()` 显式排除分组头 |
| **SELinux / `su 1000` 通道失败** | Android 15/16 下 App 拉起 `su 1000 content` 易因 `LD_LIBRARY_PATH` 或 mount ns 报 `libnativeloader.so not found` | 保留 `nibu.sh` 6 通道探测、`unset LD_LIBRARY_PATH` 与 `nsenter -t 1 -m` 自救；启停由已脱离 cgroup 的 `service.sh` 代理 |
| **退后台被 HyperOS 冻结** | 直接在 App 进程内拉起子进程会随 App cgroup 被墓碑回收 | 首次部署通过 `setsid` + `escape_cgroup` 拉起 `service.sh` 迁入根 cgroup |
| **Root 耗时阻塞主线程/写冲突** | `content query/insert` 单次 0.3–2s，连续点击易 ANR 或并发写坏配置 | `StepRootShell` 全异步单线程串行执行，UI 按钮防抖并展示加载态 |
| **非小米设备兼容** | `content://com.miui.providers.steps/item` 仅小米系存在 | `StepDeployer` 校验 `ro.product.manufacturer == Xiaomi`，非小米设备拦截部署并提示 |

### 回滚方式
- **代码回滚**：业务代码收拢在 `stepmodifier/` 与 `assets/step_modifier/`，直接 `git revert` 对应提交即可完全还原。
- **设备端清理**：
  ```sh
  pkill -f '/data/adb/hypertool/step_modifier/'
  rm -rf /data/adb/hypertool/step_modifier /data/adb/service.d/hypertool_step_modifier.sh
  ```

---

## 5. 本地与真机验收清单

### 本地验收
- [ ] `:app:assembleDebug` 编译通过，无资源 ID 冲突与编译警告。
- [ ] APK 内 `assets/step_modifier/` 仅含 5 个脚本/配置文件，无多余 `webroot/`、`META-INF/`。
- [ ] `settings_header.xml` 中 `step_modifier` 的 `summary` 不含 `.`，且 `HeaderManager` / `HeaderAdapter` / `HomePageFragment` 均已完成对应排除。

### 真机验收（设备端由开发者亲自执行）
- [ ] **主页分区**：确认上方显示「Hook 区」（6 项），下方显示「功能区」及「步数修改」自定义图标；打开排序/显隐弹窗确认无分组头混入；开启作用域同步时「步数修改」不被隐藏。
- [ ] **首次释放与守护**：首次进入授权 Root 后，确认 `/data/adb/hypertool/step_modifier/` 与 `/data/adb/service.d/hypertool_step_modifier.sh` 已生成且权限 `0755`。
- [ ] **直接修改步数**：测试 `+1000`、自定义加步与「撤销步数」，确认主控页数值与小米运动健康/微信运动同步生效。
- [ ] **自动递增配置**：分别验证「手动固定」「手动随机区间（A~B）」「倍数跟随（真实×倍数）」保存后即时生效，观察 1–2 个间隔周期步数按配置递增。
- [ ] **息屏合并补写**：开启息屏合并补写，息屏 3–5 分钟后亮屏，日志页可见 `[息屏累积]` 与 `[亮屏恢复]` 记录。
- [ ] **日志与诊断**：日志页可按日期查看运行日志与账本明细；关闭「是否保留日志」跨日清理生效；导出诊断报告成功。
- [ ] **脱离 KSU 重启验证**：卸载原 KSU 拟步模块后重启手机，不打开 HyperTool，开机 1 分钟后检查 `ps -ef | grep step_modifier` 确认 `service.sh` 与 `nibu_run.sh` 已自动运行。
