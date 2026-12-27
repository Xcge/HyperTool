package com.sevtinge.hyperceiler.help

import android.content.Context
import android.os.Bundle
import com.sevtinge.hyperceiler.home.SubSettingLauncher
import fan.appcompat.app.AlertDialog

/**
 * HyperTool 全站功能说明单一数据源（只读索引）：
 * - 供「关于 → 功能帮助」、长按任意开关 0.5 秒弹窗、子页顶栏 `?` 快捷跳转共用；
 * - 键名严格对应真实 Preference `android:key` 或非 Preference 开关标识，避免多处维护不一致。
 */
object FeatureHelpCatalog {

    data class HelpItem(
        val key: String,
        val module: String,
        val title: String,
        val description: String,
        val effectHint: String = "重启目标应用或系统后生效",
        val riskNote: String? = null,
        val keywords: String = ""
    )

    val MODULES: List<String> = listOf(
        "全部",
        "系统框架",
        "应用包管理",
        "安全服务",
        "电量与性能",
        "系统更新",
        "Joyose",
        "网络管理",
        "步数修改",
        "设置"
    )

    val ITEMS: List<HelpItem> = listOf(
        // ==================== 系统框架 ====================
        HelpItem(
            key = "prefs_key_system_framework_freeform_count",
            module = "系统框架",
            title = "解除小窗数量限制",
            description = "移除系统同时运行自由窗口的数量上限，支持多个应用并行以小窗挂机。",
            effectHint = "需重启系统生效",
            keywords = "多小窗 自由窗口 数量"
        ),
        HelpItem(
            key = "prefs_key_system_framework_disable_freeform_blacklist",
            module = "系统框架",
            title = "允许所有应用开启小窗",
            description = "忽略系统小窗黑名单与软件自身的禁止小窗声明，强行允许在最近任务或侧边栏拖入小窗。",
            effectHint = "需重启系统生效",
            keywords = "强制允许小窗 黑名单 自由窗口"
        ),
        HelpItem(
            key = "prefs_key_system_framework_freeform_foreground_pin",
            module = "系统框架",
            title = "贴边小窗保持前台活跃",
            description = "让贴边挂起的小窗维持前台优先级，降低被系统后台冻结或挂起中断的概率。",
            effectHint = "需重启系统生效",
            keywords = "贴边 强制前台 保活 小窗"
        ),
        HelpItem(
            key = "prefs_key_system_framework_quick_screenshot",
            module = "系统框架",
            title = "禁用截图延迟（秒截图）",
            description = "移除组合键或手势触发截屏时的等待延迟，按下瞬间立刻响应截屏。",
            effectHint = "需重启系统生效",
            keywords = "秒截图 截屏 延迟"
        ),
        HelpItem(
            key = "prefs_key_system_framework_disable_72h_verify",
            module = "系统框架",
            title = "解除 72 小时锁屏密码验证",
            description = "取消系统每 72 小时强制要求输入锁屏密码才能继续使用指纹或人脸解锁的限制。",
            effectHint = "需重启系统生效",
            keywords = "72小时 密码 锁屏 指纹"
        ),
        HelpItem(
            key = "prefs_key_system_framework_other_disable_gesture_monitor",
            module = "系统框架",
            title = "禁用系统手势监控",
            description = "停止部分后台全局手势监控以降低 CPU 占用，但可能影响部分系统快捷手势或手势输入功能。",
            effectHint = "需重启系统生效",
            keywords = "手势 CPU 监控"
        ),
        HelpItem(
            key = "prefs_key_system_framework_disable_verify_can_ve_disabled",
            module = "系统框架",
            title = "解除系统应用禁用校验",
            description = "放开包管理服务对系统应用能否被停用的限制检查，允许冻结受保护的内置组件。",
            effectHint = "需重启系统生效",
            keywords = "禁用APP 校验 冻结 系统应用"
        ),
        HelpItem(
            key = "prefs_key_system_framework_posted_clipboard",
            module = "系统框架",
            title = "隐藏剪贴板粘贴提示弹窗",
            description = "屏蔽应用读取剪贴板时系统底部频繁弹出的“已从剪贴板粘贴”Toast 提示。",
            effectHint = "需重启系统生效",
            keywords = "剪切板 剪贴板 Toast 提示"
        ),
        HelpItem(
            key = "prefs_key_system_framework_bypass_unknown_sources_restrictions",
            module = "系统框架",
            title = "允许全部应用安装未知来源",
            description = "默认对所有应用放行安装未知来源 APK 权限，无需逐个前往系统设置手动授权。",
            effectHint = "需重启系统生效",
            keywords = "未知来源 安装 权限"
        ),
        HelpItem(
            key = "prefs_key_system_framework_clean_share_menu",
            module = "系统框架",
            title = "净化系统分享菜单",
            description = "启用后可隐藏系统分享面板中指定的不常用应用，让分享弹窗更清爽。",
            effectHint = "需重启系统生效",
            keywords = "清理分享菜单 隐藏应用"
        ),
        HelpItem(
            key = "prefs_key_system_framework_clean_share_apps",
            module = "系统框架",
            title = "选择隐藏的分享应用",
            description = "勾选需要在系统分享菜单中隐藏的应用，开启「净化系统分享菜单」后生效。",
            effectHint = "即时保存，重启系统生效",
            keywords = "分享菜单 已选应用"
        ),
        HelpItem(
            key = "prefs_key_system_framework_clean_open_menu",
            module = "系统框架",
            title = "净化打开方式菜单",
            description = "启用后可隐藏“打开方式”弹窗中的指定应用，减少误点冗余打开选项。",
            effectHint = "需重启系统生效",
            keywords = "打开方式 菜单 隐藏"
        ),
        HelpItem(
            key = "prefs_key_system_framework_clean_open_apps",
            module = "系统框架",
            title = "选择隐藏的打开方式应用",
            description = "勾选需要在“打开方式”菜单中隐藏的应用，开启「净化打开方式菜单」后生效。",
            effectHint = "即时保存，重启系统生效",
            keywords = "打开方式 已选应用"
        ),
        HelpItem(
            key = "prefs_key_system_framework_clean_process_text_menu",
            module = "系统框架",
            title = "净化长按文本操作菜单",
            description = "启用后可隐藏选中文本弹出菜单中的冗余第三方入口，仅保留高频操作。",
            effectHint = "需重启系统生效",
            keywords = "文本上下文 长按 菜单"
        ),
        HelpItem(
            key = "prefs_key_system_framework_clean_process_text_apps",
            module = "系统框架",
            title = "选择隐藏的文本菜单应用",
            description = "勾选需要在长按文本操作菜单中隐藏的应用，开启「净化长按文本操作菜单」后生效。",
            effectHint = "即时保存，重启系统生效",
            keywords = "文本菜单 已选应用"
        ),

        // ==================== 应用包管理 ====================
        HelpItem(
            key = "prefs_key_miui_package_installer_disable_ad",
            module = "应用包管理",
            title = "移除安装页推广与广告",
            description = "隐藏安装过程中与安装完成后的应用商店推荐卡片和广告位。",
            effectHint = "重启应用包管理组件生效",
            keywords = "禁用推广 广告 安装器"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_ui_noise",
            module = "应用包管理",
            title = "精简安装器界面元素",
            description = "移除右上角举报、设置图标以及取消安装后弹出的应用商店引导卡片。",
            effectHint = "重启应用包管理组件生效",
            keywords = "精简安装界面 举报 商店"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_safe_model_tip",
            module = "应用包管理",
            title = "移除安全守护提示",
            description = "隐藏安装器中弹出的纯净模式与安全守护横幅提示。",
            effectHint = "重启应用包管理组件生效",
            keywords = "安全守护 纯净模式"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_install_risk",
            module = "应用包管理",
            title = "跳过应用风险检测",
            description = "跳过安装第三方 APK 时的安全风险检测流程，加快本地装包速度。",
            effectHint = "重启应用包管理组件生效",
            keywords = "禁用风险检测 病毒"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_disable_icp",
            module = "应用包管理",
            title = "跳过 ICP 备案提示与拦截",
            description = "移除“未查询到此应用的 ICP 备案信息”弹窗与对应的安装阻断限制。",
            effectHint = "重启应用包管理组件生效",
            keywords = "ICP 备案 拦截"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_net_risk",
            module = "应用包管理",
            title = "跳过网络风险提示",
            description = "离线或弱网安装 APK 时不再弹出“当前网络环境不佳，无法进行联网检测”提示框。",
            effectHint = "重启应用包管理组件生效",
            keywords = "网络风险 联网检测 离线"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_high_risk_dialog",
            module = "应用包管理",
            title = "跳过高风险确认弹窗",
            description = "安装被标记为高风险的 APK 时跳过二次确认弹窗，直接展示单次安装授权入口。",
            effectHint = "重启应用包管理组件生效",
            keywords = "高风险 确认弹窗"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_disable_cloud_check",
            module = "应用包管理",
            title = "阻断云端配置下发",
            description = "拦截安装器向小米云控拉取动态配置的网络请求，改用本地默认配置，减少联网等待。",
            effectHint = "重启应用包管理组件生效",
            keywords = "云控 断网 联网"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_count_checking",
            module = "应用包管理",
            title = "解除频繁安装次数限制",
            description = "短时间内连续安装多个 APK 时不再触发频繁安装校验与拦截。",
            effectHint = "重启应用包管理组件生效",
            keywords = "频繁安装 批量装包"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_update_system_app",
            module = "应用包管理",
            title = "解除系统应用安装限制",
            description = "允许从文件管理器等非系统商店渠道直接更新或安装系统应用包。",
            effectHint = "重启应用包管理组件生效",
            keywords = "系统应用 覆盖更新"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_upload_appinfo",
            module = "应用包管理",
            title = "禁止安装时上传应用信息",
            description = "阻止安装器将待装 APK 的包名与特征上报至云端服务器（开启后将关闭云端病毒扫描）。",
            effectHint = "重启应用包管理组件生效",
            keywords = "上传 隐私 病毒扫描"
        ),
        HelpItem(
            key = "prefs_key_miui_package_installer_install_source",
            module = "应用包管理",
            title = "自定义安装来源包名",
            description = "伪装 APK 的安装来源包名（默认 com.android.fileexplorer），便于绕过渠道校验。",
            effectHint = "重启应用包管理组件生效",
            keywords = "安装来源 包名 伪装"
        ),

        // ==================== 安全服务 ====================
        HelpItem(
            key = "prefs_key_security_center_app_default_sort",
            module = "安全服务",
            title = "自定义应用管理默认排序",
            description = "修改安全中心“应用管理”页面打开时的默认排序方式，避免每次手动切换。",
            effectHint = "重启安全服务生效",
            keywords = "排序 应用管理"
        ),
        HelpItem(
            key = "prefs_key_security_center_disable_ban",
            module = "安全服务",
            title = "移除应用详情举报按钮",
            description = "隐藏安全中心应用信息页底部的“举报”入口，保持操作栏整洁。",
            effectHint = "重启安全服务生效",
            keywords = "举报键 移除"
        ),
        HelpItem(
            key = "prefs_key_security_center_app_disable",
            module = "安全服务",
            title = "允许禁用任意应用",
            description = "在应用信息页解锁“停用”按钮，允许直接停用系统默认禁止停用的内置应用。",
            effectHint = "重启安全服务生效",
            keywords = "应用状态控制 停用 冻结"
        ),
        HelpItem(
            key = "prefs_key_security_center_skip_count_down_limit",
            module = "安全服务",
            title = "跳过高危确认 10 秒倒计时",
            description = "授予无障碍、安装未知应用、USB 调试等敏感权限时直接激活确认按钮，无需读秒等待。",
            effectHint = "重启安全服务生效",
            keywords = "10秒 倒计时 无障碍 危险"
        ),
        HelpItem(
            key = "prefs_key_security_center_disable_root_check",
            module = "安全服务",
            title = "跳过安全中心 Root 检测",
            description = "忽略安全中心体检与授权流程对设备 Root 状态的警告拦截。",
            effectHint = "重启安全服务生效",
            keywords = "Root 检测 安全中心"
        ),
        HelpItem(
            key = "prefs_key_security_center_install_intercept",
            module = "安全服务",
            title = "跳过 USB 安装确认拦截",
            description = "通过 ADB 命令行或电脑工具安装 APK 时直接放行，不再弹出手机端确认弹窗。",
            effectHint = "重启安全服务生效",
            keywords = "USB 安装 ADB 拦截"
        ),
        HelpItem(
            key = "prefs_key_security_center_adb_install_verify",
            module = "安全服务",
            title = "绕过开启 USB 安装网络校验",
            description = "在开发者选项中打开“USB 安装”开关时无需登录小米账号或联网校验。",
            effectHint = "重启安全服务生效",
            keywords = "USB 安装 网络校验 小米账号"
        ),
        HelpItem(
            key = "prefs_key_security_center_disable_root_check_environment",
            module = "安全服务",
            title = "禁用安全环境检查",
            description = "关闭安全中心对设备系统环境完整性的周期性检测与风险提示。",
            effectHint = "重启安全服务生效",
            keywords = "环境检查 体检"
        ),
        HelpItem(
            key = "prefs_key_security_center_disable_safepay_auto_check",
            module = "安全服务",
            title = "禁用支付安全自动检测",
            description = "关闭打开金融或支付应用时触发的安全中心悬浮检测横幅与后台扫描。",
            effectHint = "重启安全服务生效",
            keywords = "支付保护 自动检查 扫描"
        ),
        HelpItem(
            key = "prefs_key_security_center_score",
            module = "安全服务",
            title = "锁定体检 100 分并禁用优化",
            description = "将安全中心首页体检评分固定显示为 100 分，阻止自动弹出体验优化建议。",
            effectHint = "重启安全服务生效",
            keywords = "体检 100分 体验优化"
        ),

        // ==================== 电量与性能 ====================
        HelpItem(
            key = "prefs_key_various_custom_refresh_rate",
            module = "电量与性能",
            title = "解除高刷应用白名单限制",
            description = "移除电量与性能对特定应用强制锁 60Hz 的云端/本地限制，允许自由配置高刷新率。",
            effectHint = "重启电量与性能生效",
            keywords = "高刷 白名单 刷新率 120Hz"
        ),
        HelpItem(
            key = "prefs_key_powerkeeper_lock_max_fps",
            module = "电量与性能",
            title = "锁定当前刷新率上限",
            description = "阻止电量与性能在非游戏或温控场景下动态下调当前设定的最高刷新率。",
            effectHint = "重启电量与性能生效",
            keywords = "锁帧 刷新率 上限"
        ),
        HelpItem(
            key = "prefs_key_powerkeeper_disable_get_display_ctrl_code",
            module = "电量与性能",
            title = "禁止获取显示控制码",
            description = "拦截电量与性能读取显示帧率控制码的逻辑，辅助解决部分应用动态降帧问题。",
            effectHint = "重启电量与性能生效",
            keywords = "显示控制码 降帧"
        ),

        // ==================== 系统更新 ====================
        HelpItem(
            key = "prefs_key_updater_fuck_vab",
            module = "系统更新",
            title = "移除 VAB 升级包校验限制",
            description = "绕过本地手动选择卡刷包时的官方白名单与跨版本权限校验（仅支持 VAB 分区与官方包）。",
            effectHint = "重启系统更新生效",
            keywords = "OTA VAB 卡刷 校验"
        ),
        HelpItem(
            key = "prefs_key_updater_diable_dialog",
            module = "系统更新",
            title = "屏蔽自动更新提示弹窗",
            description = "移除系统更新中反复弹出的“开启自动更新”或夜间自动升级引导弹窗。",
            effectHint = "重启系统更新生效",
            keywords = "自动更新 弹窗 提示"
        ),

        // ==================== Joyose ====================
        HelpItem(
            key = "prefs_key_various_disable_cloud_control",
            module = "Joyose",
            title = "禁用 Joyose 云控调度",
            description = "拦截 Joyose 拉取云端温控限频与游戏帧率调度策略，避免游戏过程中被云控强行降帧。",
            effectHint = "重启 Joyose 生效",
            keywords = "云控 游戏 温控 降帧"
        ),

        // ==================== 网络管理 ====================
        HelpItem(
            key = "net_pref_static_subnet_enable",
            module = "网络管理",
            title = "固定热点网关 IP",
            description = "锁定移动热点每次启动时的网关与子网地址（如 192.168.43.1/24），避免重启热点后 IP 变化导致内网工具断连。",
            effectHint = "下次开启热点时生效",
            keywords = "固定网段 网关 DHCP 192.168"
        ),
        HelpItem(
            key = "net_pref_static_subnet_cidr",
            module = "网络管理",
            title = "自定义热点网关地址",
            description = "配置固定热点的私网 /24 网关 CIDR，如 192.168.43.1/24 或 10.10.0.1/24。",
            effectHint = "重启热点后生效",
            keywords = "CIDR 网关 IP"
        ),
        HelpItem(
            key = "net_pref_boot_enable",
            module = "网络管理",
            title = "开机自动启动热点",
            description = "设备重启后按设定时机自动拉起便携式热点，适合随身 Wi-Fi 或车机/副机场景。",
            effectHint = "下次开机生效（需系统框架作用域）",
            keywords = "开机自启 热点 随身WiFi"
        ),
        HelpItem(
            key = "net_pref_boot_mode",
            module = "网络管理",
            title = "开机自启触发时机",
            description = "选择在系统刚启动完成时立即预启，或等待首次锁屏解锁后再启动热点。",
            effectHint = "下次开机生效",
            keywords = "触发时机 BFU 解锁"
        ),
        HelpItem(
            key = "net_pref_boot_delay",
            module = "网络管理",
            title = "开机自启延迟秒数",
            description = "开机触发热点前的缓冲等待时间（0~120 秒），避免基带与数据网络尚未就绪。",
            effectHint = "下次开机生效",
            keywords = "启动延迟 秒"
        ),
        HelpItem(
            key = "net_pref_skip_wifi",
            module = "网络管理",
            title = "已连 Wi-Fi 时跳过自启",
            description = "开机时若检测到已连接 Wi-Fi 网络，则自动跳过热点启动。",
            effectHint = "下次开机生效",
            keywords = "跳过 Wi-Fi"
        ),
        HelpItem(
            key = "net_pref_skip_no_mobile",
            module = "网络管理",
            title = "无移动数据时跳过自启",
            description = "处于飞行模式或未启用蜂窝移动数据时跳过自动开启热点，节省电量。",
            effectHint = "下次开机生效",
            keywords = "跳过 移动数据 飞行模式"
        ),
        HelpItem(
            key = "net_pref_skip_low_battery",
            module = "网络管理",
            title = "低电量时跳过自启",
            description = "开机检测到电池电量低于 20% 时不自动开启热点，防止电量快速耗尽。",
            effectHint = "下次开机生效",
            keywords = "跳过 低电量 20%"
        ),
        HelpItem(
            key = "net_sec_ap_iso",
            module = "网络管理",
            title = "禁止热点设备互访（AP 隔离）",
            description = "通过 iptables 拦截连接到同一热点的不同客户端之间互相扫描与局域网通信。",
            effectHint = "即时生效",
            keywords = "设备隔离 AP隔离 局域网"
        ),
        HelpItem(
            key = "net_sec_port_guard",
            module = "网络管理",
            title = "本机敏感端口防护",
            description = "阻止热点客户端访问本机指定端口（如 5555 ADB 端口），同时自动放行 53/67/68 避免断网。",
            effectHint = "即时生效",
            keywords = "端口防护 5555 防火墙"
        ),
        HelpItem(
            key = "net_sec_ttl",
            module = "网络管理",
            title = "防热点共享检测（固定 TTL）",
            description = "统一改写移动数据出口数据包 TTL 为 64 或 65，规避部分运营商通过 TTL 识别热点共享（依赖内核 xt_HL 支持）。",
            effectHint = "即时生效（依赖内核支持）",
            keywords = "TTL 64 65 运营商 热点检测"
        ),
        HelpItem(
            key = "net_sec_captive",
            module = "网络管理",
            title = "消除 Wi-Fi 网络感叹号",
            description = "关闭系统默认连通性探测门户标记，消除信号图标旁误报的“网络受限”感叹号。",
            effectHint = "即时生效",
            keywords = "感叹号 连通性 captive portal"
        ),
        HelpItem(
            key = "net_opt_master",
            module = "网络管理",
            title = "启用网口性能优化",
            description = "按需将 USB 网卡 / 网络共享中断与网络队列绑定至大核簇以提升吞吐，关闭时自动还原。",
            effectHint = "即时生效",
            keywords = "网口优化 USB网卡 RPS 绑核"
        ),
        HelpItem(
            key = "net_opt_lock_cores",
            module = "网络管理",
            title = "锁核心防休眠",
            description = "保持大核在线，防止外置高速网卡吞吐因核心休眠掉速。",
            effectHint = "即时生效",
            keywords = "锁核心 core_ctl 休眠"
        ),
        HelpItem(
            key = "net_opt_boot_auto",
            module = "网络管理",
            title = "开机自动启用网口优化",
            description = "开启时在开机自启目录写入脚本实现重启自动启用；关闭后立即移除脚本。",
            effectHint = "下次开机生效",
            keywords = "开机自启 网口"
        ),

        // ==================== 步数修改 ====================
        HelpItem(
            key = "step_cfg_pace_mode",
            module = "步数修改",
            title = "配速模式",
            description = "决定步数增长策略：手动模式按固定或区间随机步数递增；自动模式动态平摊；倍数跟随按真实走路步数成倍放大。",
            effectHint = "保存后即时生效",
            keywords = "配速 模式 手动 倍数跟随"
        ),
        HelpItem(
            key = "step_cfg_random_enable",
            module = "步数修改",
            title = "启用随机步数区间",
            description = "开启后每次写入在上下限之间随机取值，更贴近自然步行曲线；关闭则使用固定步数。",
            effectHint = "保存后即时生效",
            keywords = "随机步数 区间"
        ),
        HelpItem(
            key = "step_cfg_random_min",
            module = "步数修改",
            title = "随机步数下限",
            description = "手动随机模式下，单次自动递增的最小步数值。",
            effectHint = "保存后即时生效",
            keywords = "随机下限 最小步数"
        ),
        HelpItem(
            key = "step_cfg_random_max",
            module = "步数修改",
            title = "随机步数上限",
            description = "手动随机模式下，单次自动递增的最大步数值。",
            effectHint = "保存后即时生效",
            keywords = "随机上限 最大步数"
        ),
        HelpItem(
            key = "step_cfg_fixed_steps",
            module = "步数修改",
            title = "固定步数",
            description = "手动固定模式下，每次触发自动递增的固定步数增量。",
            effectHint = "保存后热生效",
            keywords = "固定步数 匀速"
        ),
        HelpItem(
            key = "step_cfg_follow_mult",
            module = "步数修改",
            title = "真实步数倍数",
            description = "倍数跟随模式下，对真实行走步数的放大倍率（1~100 倍）。",
            effectHint = "保存后热生效",
            keywords = "真实步数 倍数 放大"
        ),
        HelpItem(
            key = "step_cfg_follow_target",
            module = "步数修改",
            title = "倍数模式目标步数",
            description = "倍数跟随模式下的每日总步数封顶上限，达到后自动停止放大。",
            effectHint = "保存后热生效",
            keywords = "倍数模式 目标 上限"
        ),
        HelpItem(
            key = "step_cfg_stop_target",
            module = "步数修改",
            title = "每日停止目标步数",
            description = "今日总步数达到该上限后守护进程自动暂停递增，避免步数异常暴涨。",
            effectHint = "保存后热生效",
            keywords = "目标步数 上限 停止"
        ),
        HelpItem(
            key = "step_cfg_item_interval",
            module = "步数修改",
            title = "每条间隔与写入间隔",
            description = "控制单条计步记录时间跨度以及向系统计步数据库写入的频率，间隔越长越省电。",
            effectHint = "保存后热生效",
            keywords = "间隔 写入 频率"
        ),
        HelpItem(
            key = "step_cfg_write_interval",
            module = "步数修改",
            title = "写入间隔（秒）",
            description = "守护进程每次唤醒执行数据库写入的时间周期（5~21600 秒）。",
            effectHint = "保存后热生效",
            keywords = "写入间隔 周期"
        ),
        HelpItem(
            key = "step_cfg_active_start",
            module = "步数修改",
            title = "活跃时间段",
            description = "仅在设定的活跃时段（开始时间 ~ 结束时间）内自动递增步数，夜间自动休眠更拟真。",
            effectHint = "保存后热生效",
            keywords = "活跃时间 开始 结束 时段"
        ),
        HelpItem(
            key = "step_cfg_active_end",
            module = "步数修改",
            title = "活跃结束时间",
            description = "超过该时间点后当日不再自动递增步数，等待次日活跃开始时间恢复。",
            effectHint = "保存后热生效",
            keywords = "活跃结束 时段"
        ),
        HelpItem(
            key = "step_cfg_auto_restart_midnight",
            module = "步数修改",
            title = "24 点后自动重新运行",
            description = "跨日 00:00 后自动清零当日计数并恢复新一天的守护计步任务。",
            effectHint = "保存后热生效",
            keywords = "跨日 24点 自动重新运行"
        ),
        HelpItem(
            key = "step_cfg_screen_off_merge",
            module = "步数修改",
            title = "息屏合并补写",
            description = "熄屏期间不频繁唤醒写库，待点亮屏幕后一次性合并补齐期间应增步数，显著省电。",
            effectHint = "保存后热生效",
            keywords = "息屏 省电 补写"
        ),
        HelpItem(
            key = "step_cfg_merge_write",
            module = "步数修改",
            title = "合并写入记录",
            description = "将多笔欠账步数压缩为少量长记录写入，降低数据库 IO 与电量消耗。",
            effectHint = "保存后热生效",
            keywords = "合并写入 省电 IO"
        ),
        HelpItem(
            key = "step_cfg_keep_log",
            module = "步数修改",
            title = "保留历史运行日志",
            description = "开启时保留每日运行日志方便排查问题；关闭后跨日自动清理旧日志节省空间。",
            effectHint = "保存后热生效",
            keywords = "日志 清理"
        ),

        // ==================== 设置 ====================
        HelpItem(
            key = "prefs_key_settings_hide_app_icon",
            module = "设置",
            title = "隐藏桌面图标",
            description = "从系统桌面隐藏 HyperTool 启动图标，后续仍可通过 LSPosed 管理器或控制中心磁贴进入。",
            effectHint = "即时生效",
            keywords = "桌面图标 隐藏"
        ),
        HelpItem(
            key = "prefs_key_settings_float_nav",
            module = "设置",
            title = "悬浮磨砂胶囊导航",
            description = "开启后底部采用悬浮磨砂胶囊切换栏；关闭则切换为传统贴边底部标签栏。",
            effectHint = "即时生效",
            keywords = "悬浮底栏 导航 胶囊"
        ),
        HelpItem(
            key = "prefs_key_adb_fixed_port",
            module = "设置",
            title = "固定无线调试端口",
            description = "为控制中心「无线调试」磁贴固定 TCP 端口（默认 5555）。未开启时外层隐藏端口；开启后直接展示 IP:端口 胶囊，单击一键复制，点右侧编辑图标可随时改端口。",
            effectHint = "运行中修改自动平滑切换端口",
            keywords = "无线调试 ADB 端口 5555 复制"
        ),
        HelpItem(
            key = "prefs_key_adb_tile_lock_guard",
            module = "设置",
            title = "锁屏时禁止操作磁贴",
            description = "锁屏状态下点击控制中心的 USB / 无线调试磁贴将不执行切换，防止他人误开调试端口。",
            effectHint = "即时生效",
            keywords = "锁屏 保护 磁贴"
        ),
        HelpItem(
            key = "prefs_key_adb_tile_close_random_tls",
            module = "设置",
            title = "关闭系统随机端口无线调试",
            description = "开启固定端口 ADB 时自动关闭系统原生随机端口无线调试，避免端口冲突。",
            effectHint = "下次开启磁贴生效",
            keywords = "随机端口 TLS 冲突"
        ),
        HelpItem(
            key = "prefs_key_adb_tile_link_usb",
            module = "设置",
            title = "联动开启 USB 调试",
            description = "打开无线调试磁贴时同步自动启用系统 USB 调试开关。",
            effectHint = "下次开启磁贴生效",
            keywords = "USB 调试 联动"
        ),
        HelpItem(
            key = "prefs_key_enable_hook",
            module = "设置",
            title = "启用 Hook 总开关",
            description = "全局 Hook 总闸。关闭后全部 Xposed Hook 规则暂停生效（不影响独立 Root 工具）。",
            effectHint = "重启目标应用后生效",
            keywords = "Hook 总开关 allow_hook"
        ),
        HelpItem(
            key = "prefs_key_settings_scope_sync",
            module = "设置",
            title = "与 LSPosed 作用域同步",
            description = "自动根据 LSPosed 已勾选作用域控制主页 Hook 模块显隐与自定义排序同步。",
            effectHint = "即时生效",
            keywords = "作用域 同步 LSPosed"
        ),
        HelpItem(
            key = "prefs_key_safe_mode",
            module = "设置",
            title = "主动安全模式",
            description = "当目标应用连续崩溃时自动临时熔断对该应用的 Hook，防止无限重启或卡死。",
            effectHint = "需勾选系统框架作用域",
            keywords = "安全模式 崩溃 熔断"
        )
    )

    private val ITEM_MAP: Map<String, HelpItem> = ITEMS.associateBy { it.key }

    fun findByKey(key: String?): HelpItem? = if (key.isNullOrEmpty()) null else ITEM_MAP[key]

    fun hasHelp(key: String?): Boolean = findByKey(key) != null

    fun search(query: String, moduleFilter: String): List<HelpItem> {
        val q = query.trim().lowercase()
        val filterAll = moduleFilter.isBlank() || moduleFilter == "全部"
        return ITEMS.filter { item ->
            val modOk = filterAll || item.module == moduleFilter
            if (!modOk) return@filter false
            if (q.isEmpty()) return@filter true
            item.title.lowercase().contains(q) ||
                item.description.lowercase().contains(q) ||
                item.module.lowercase().contains(q) ||
                item.keywords.lowercase().contains(q)
        }
    }

    fun showHelpDialog(context: Context, key: String) {
        val item = findByKey(key) ?: return
        val sb = StringBuilder()
        sb.append(item.description)
        if (item.effectHint.isNotBlank()) {
            sb.append("\n\n生效方式：").append(item.effectHint)
        }
        AlertDialog.Builder(context)
            .setTitle("${item.title} · ${item.module}")
            .setMessage(sb.toString())
            .setNeutralButton("查看本模块帮助") { _, _ ->
                openHelpCenter(context, item.module)
            }
            .setPositiveButton("知道了", null)
            .show()
    }

    fun openHelpCenter(context: Context, moduleName: String? = null) {
        val args = Bundle().apply {
            if (!moduleName.isNullOrBlank()) {
                putString(FeatureHelpFragment.EXTRA_MODULE_FILTER, moduleName)
            }
        }
        SubSettingLauncher(context)
            .setDestination(FeatureHelpFragment::class.java.name)
            .setTitleText("功能帮助与说明")
            .setArguments(args)
            .setIsSecondLayerPage(true)
            .launch()
    }

    fun installBridge() {
        FeatureHelpBridge.setProvider(object : FeatureHelpBridge.Provider {
            override fun hasHelp(key: String): Boolean = this@FeatureHelpCatalog.hasHelp(key)

            override fun showHelpDialog(context: Context, key: String) {
                this@FeatureHelpCatalog.showHelpDialog(context, key)
            }

            override fun openHelpCenter(context: Context, moduleName: String?) {
                this@FeatureHelpCatalog.openHelpCenter(context, moduleName)
            }
        })
    }
}
