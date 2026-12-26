# 步数修改 UI 修复意见（转交 Antigravity 执行）

> 针对真机实测截图发现的 2 项核心 UI 交互问题整理，请按以下方案精确修改。

---

## 问题总览

| 编号 | 问题现象 | 根因定位 | 修复目标 |
|---|---|---|---|
| **P1** | 「步数修改」主控页与「运行日志与账本」页顶部出现**双重 ActionBar**（外层 `← 步数修改` / `← 运行日志与账本` 下方又嵌套了一层 `← HyperTool`） | `StepModifierHomeFragment` 与 `StepModifierLogFragment` 继承了 `fan.appcompat.app.Fragment`（MIUIX Fragment 会自带一层嵌套 `ActionBarOverlayLayout`，标题默认取 `app_name` 即 `HyperTool`），而宿主 `SubSettings` Activity 本身已提供外层 `AppCompatActionBar` | 改为继承标准 `androidx.fragment.app.Fragment`，完全复用 `SubSettings` 单层 ActionBar，消除冗余顶部栏与多余空白 |
| **P2** | 主控页「启动」「停止」「重启守护」3 按钮并列，且在守护已运行（如「等待活跃时间」）时「启动」仍高亮蓝色，状态与操作割裂 | 布局硬编码拆分 `step_btn_start` / `step_btn_stop`，未根据 `StepStatus` 动态切换单按钮文案与样式 | 将「启动」「停止」合并为**单个主切换按钮**（`step_btn_toggle`），与「重启守护」组成 2 按钮栏；运行/等待中显示「停止」，已停止/未运行显示「启动」 |

---

## 详细修改要求

### 1. 消除双重 ActionBar（`StepModifierHomeFragment` & `StepModifierLogFragment`）

- **修改文件**：
  - `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/ui/StepModifierHomeFragment.kt`
  - `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/ui/StepModifierLogFragment.kt`
- **具体改法**：
  1. 将两者的父类由 `fan.appcompat.app.Fragment` 改为 `androidx.fragment.app.Fragment`（与 `StepModifierConfigFragment` 继承 `SettingsPreferenceFragment` → `androidx.fragment.app.Fragment` 保持一致）。
  2. 生命周期方法由 `onInflateView` / `onViewInflated` 改为标准的 `onCreateView` / `onViewCreated`。
  3. 移除 `onContentInsetChanged(insets: Rect)`；如需避让系统栏/ActionBar 边距，通过 `ViewCompat.setOnApplyWindowInsetsListener` 或依赖 `SubSettings` 宿主容器默认 inset 处理，避免顶部内容被遮挡或出现过大留白。
  4. **右上角菜单迁移**：移除旧的 `setHasOptionsMenu(true)` / `onCreateOptionsMenu` / `onOptionsItemSelected`，改在 `onViewCreated` 中通过 `requireActivity().addMenuProvider(object : MenuProvider { ... }, viewLifecycleOwner, Lifecycle.State.RESUMED)` 向 `SubSettings` 的唯一 ActionBar 注册：
     - 主控页：保留「刷新」菜单项；
     - 日志页：保留「刷新」「导出诊断报告」菜单项；
     - 标题由 `SubSettingLauncher.setTitleRes(...)` + `(activity as? AppCompatActivity)?.appCompatActionBar?.setTitle(...)` 统一设置，确保顶部仅有一层返回键与标题。

---

### 2. 合并「启动 / 停止」为单状态切换按钮

- **修改文件**：
  - `app/src/main/res/layout/fragment_step_modifier_home.xml`
  - `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/ui/StepModifierHomeFragment.kt`
  - `app/src/main/res/drawable/bg_step_btn_danger.xml`（新增，用于「停止」态警示底色）
- **布局调整（`fragment_step_modifier_home.xml`）**：
  - 守护进程控制卡片内由 3 按钮改为 **2 按钮等宽（或 1.2 : 1）横排**：
    - 左侧：`step_btn_toggle`（单状态切换主按钮，替代原 `step_btn_start` 与 `step_btn_stop`）
    - 右侧：`step_btn_restart`（「重启守护」，保持 `bg_step_btn_secondary` 次级样式）
- **状态判定与交互逻辑（`StepModifierHomeFragment.kt`）**：
  - 新增成员变量 `private var isStepRunning: Boolean = false`。
  - 在 `renderStatus(status: StepRepository.StepStatus)` 中按后端真实状态计算：
    ```kotlin
    // enabled=true（未生成 disabled 停运标记）或计步进程存活（含运行中、等待活跃时间、息屏累积中等），均视为已启动
    isStepRunning = status.enabled || status.process > 0
    ```
  - 根据 `isStepRunning` 动态更新 `step_btn_toggle`：
    - **`isStepRunning == true`（已启动/运行中/等待活跃时间/息屏累积中）**：
      - 文案：`R.string.step_modifier_btn_stop`（**停止**）
      - 样式：警示样式（新增 `bg_step_btn_danger.xml`，如半透明红底 `#26E05A47` + 圆角，文字色 `#FFE05A47`）
      - 点击动作：调用 `StepRepository.stopAsync(...)`
    - **`isStepRunning == false`（已停止/未运行/达标停止）**：
      - 文案：`R.string.step_modifier_btn_start`（**启动**）
      - 样式：主题蓝高亮（`bg_step_btn_primary`，文字色 `#FFFFFFFF`）
      - 点击动作：调用 `StepRepository.startAsync(...)`
  - 在 `updateButtonsEnabled()` 中同步替换为控制 `btnToggle` 与 `btnRestart`（删除已移除的 `btnStart` / `btnStop` 引用）。

---

## 涉及文件清单

| 文件路径 | 操作 |
|---|---|
| `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/ui/StepModifierHomeFragment.kt` | 改继承 `androidx.fragment.app.Fragment`、`MenuProvider`、单按钮启停状态机 |
| `app/src/main/java/com/sevtinge/hyperceiler/stepmodifier/ui/StepModifierLogFragment.kt` | 改继承 `androidx.fragment.app.Fragment`、`MenuProvider`，消除双重 ActionBar |
| `app/src/main/res/layout/fragment_step_modifier_home.xml` | 合并 `step_btn_start` / `step_btn_stop` 为 `step_btn_toggle` |
| `app/src/main/res/drawable/bg_step_btn_danger.xml` | 新增「停止」态警示圆角按钮背景 |

---

## 验收清单（修改后自测）

- [ ] 进入「步数修改」主控页：顶部**仅有一层** `← 步数修改` 标题栏，无多余 `← HyperTool` 行，右上角「刷新」可用，顶部卡片与标题栏间距正常、不遮挡。
- [ ] 进入「运行日志与账本」页：顶部**仅有一层** `← 运行日志与账本` 标题栏，无多余 `← HyperTool` 行，右上角「刷新」「导出诊断报告」可用。
- [ ] 进入「核心参数配置」页：确认依然只有单层 `← 核心参数配置` 标题栏（无回归）。
- [ ] 启停单按钮联动：
  - 状态为「运行中 / 等待活跃时间 / 息屏累积中」时，左侧主按钮显示红色警示样式 **「停止」**；点击后状态变为已停止，按钮自动切换为蓝色 **「启动」**。
  - 状态为「已停止 / 未运行」时，左侧主按钮显示蓝色 **「启动」**；点击后拉起进程，按钮自动切换为 **「停止」**。
