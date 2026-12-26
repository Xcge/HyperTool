package com.sevtinge.hyperceiler.stepmodifier.core

import android.content.Context
import android.os.Build
import android.os.SystemProperties
import java.io.File

/**
 * 步数修改脚本部署器：
 * - 校验小米设备与 Root 权限；
 * - 版本比对释放 assets/step_modifier/ 到 /data/adb/hypertool/step_modifier/；
 * - 增量合并默认配置，不覆盖用户已有配置项；
 * - 安装 /data/adb/service.d/hypertool_step_modifier.sh 开机自启守护脚本。
 */
object StepDeployer {

    const val SCRIPT_VERSION = "1.0.24-ht1"
    const val BASE_DIR = "/data/adb/hypertool/step_modifier"
    const val SCRIPT_DIR = "$BASE_DIR/Script"
    const val DATA_DIR = "$BASE_DIR/data"
    const val WEB_SCRIPT = "$SCRIPT_DIR/nibu_web.sh"
    const val SERVICE_SCRIPT = "$BASE_DIR/service.sh"
    const val SERVICE_D_SCRIPT = "/data/adb/service.d/hypertool_step_modifier.sh"

    private val ASSET_FILES = listOf(
        "service.sh",
        "Script/nibu.sh",
        "Script/nibu_run.sh",
        "Script/nibu_web.sh",
        "Script/step_modifier.conf"
    )

    sealed class DeployState {
        data class Ready(val deployedNow: Boolean) : DeployState()
        data object NonXiaomiDevice : DeployState()
        data object RootDenied : DeployState()
        data class Failed(val reason: String) : DeployState()
    }

    fun isXiaomiDevice(): Boolean {
        val prop = try {
            SystemProperties.get("ro.product.manufacturer", "")
        } catch (_: Throwable) {
            ""
        }
        return "Xiaomi".equals(prop, ignoreCase = true) ||
            "Xiaomi".equals(Build.MANUFACTURER, ignoreCase = true)
    }

    /**
     * 在后台串行线程中同步检查并完成必要部署。
     */
    fun ensureDeployedSync(context: Context): DeployState {
        if (!isXiaomiDevice()) {
            return DeployState.NonXiaomiDevice
        }

        val idRes = StepRootShell.execSync("id -u", 6_000L)
        if (!idRes.isSuccess || idRes.stdout.trim() != "0") {
            return DeployState.RootDenied
        }

        // 检查当前版本、核心文件、配置文件与开机自启脚本是否完整
        val checkCmd = """
            if [ -f "$BASE_DIR/.version" ] && [ "$(cat "$BASE_DIR/.version" 2>/dev/null)" = "$SCRIPT_VERSION" ] \
                && [ -x "$WEB_SCRIPT" ] && [ -x "$SERVICE_SCRIPT" ] \
                && [ -f "$DATA_DIR/step_modifier.conf" ] \
                && [ -x "$SERVICE_D_SCRIPT" ]; then
                echo READY
            else
                echo NEED_DEPLOY
            fi
        """.trimIndent()
        val checkRes = StepRootShell.execSync(checkCmd, 6_000L)
        if (checkRes.isSuccess && checkRes.stdout.lineSequence().lastOrNull()?.trim() == "READY") {
            return DeployState.Ready(deployedNow = false)
        }

        // 先将 assets 释放到应用缓存暂存目录
        val stageDir = File(context.applicationContext.cacheDir, "step_modifier_stage")
        try {
            if (stageDir.exists()) {
                stageDir.deleteRecursively()
            }
            val am = context.applicationContext.assets
            for (rel in ASSET_FILES) {
                val outFile = File(stageDir, rel)
                outFile.parentFile?.mkdirs()
                am.open("step_modifier/$rel").use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            }
        } catch (t: Throwable) {
            return DeployState.Failed("释放内置脚本失败: ${t.message ?: t.javaClass.simpleName}")
        }

        val stagePath = StepRootShell.shellQuote(stageDir.absolutePath)
        val deployCmd = """
            set -e
            STAGE=$stagePath
            BASE="$BASE_DIR"
            SCRIPT="$SCRIPT_DIR"
            DATA="$DATA_DIR"
            mkdir -p "${'$'}SCRIPT/tmp" "${'$'}DATA" "/data/adb/service.d"

            cp -f "${'$'}STAGE/service.sh" "${'$'}BASE/service.sh"
            cp -f "${'$'}STAGE/Script/nibu.sh" "${'$'}SCRIPT/nibu.sh"
            cp -f "${'$'}STAGE/Script/nibu_run.sh" "${'$'}SCRIPT/nibu_run.sh"
            cp -f "${'$'}STAGE/Script/nibu_web.sh" "${'$'}SCRIPT/nibu_web.sh"
            cp -f "${'$'}STAGE/Script/step_modifier.conf" "${'$'}SCRIPT/step_modifier.conf"

            chmod 0755 "${'$'}BASE" "${'$'}SCRIPT" "${'$'}SCRIPT/tmp" "${'$'}DATA"
            chmod 0755 "${'$'}BASE/service.sh" "${'$'}SCRIPT/nibu.sh" "${'$'}SCRIPT/nibu_run.sh" "${'$'}SCRIPT/nibu_web.sh"
            chmod 0644 "${'$'}SCRIPT/step_modifier.conf"

            USER_CONF="${'$'}DATA/step_modifier.conf"
            DEF_CONF="${'$'}SCRIPT/step_modifier.conf"
            if [ ! -s "${'$'}USER_CONF" ]; then
                cp -f "${'$'}DEF_CONF" "${'$'}USER_CONF"
                chmod 0644 "${'$'}USER_CONF"
            else
                while IFS= read -r line || [ -n "${'$'}line" ]; do
                    case "${'$'}line" in
                        ''|'#'*) continue ;;
                        *=*)
                            key="${'$'}{line%%=*}"
                            if ! grep -q "^${'$'}key=" "${'$'}USER_CONF" 2>/dev/null; then
                                printf '\n%s\n' "${'$'}line" >> "${'$'}USER_CONF"
                            fi
                            ;;
                    esac
                done < "${'$'}DEF_CONF"
            fi

            printf '%s\n' "$SCRIPT_VERSION" > "${'$'}BASE/.version"
            chmod 0644 "${'$'}BASE/.version"

            cat <<'EOF' > "$SERVICE_D_SCRIPT"
#!/system/bin/sh
# HyperTool Step Modifier boot daemon launcher (Magisk / KernelSU / APatch)
SVC="/data/adb/hypertool/step_modifier/service.sh"
[ -x "${'$'}SVC" ] || exit 0
if command -v setsid >/dev/null 2>&1; then
    setsid /system/bin/sh "${'$'}SVC" </dev/null >/dev/null 2>&1 &
else
    nohup /system/bin/sh "${'$'}SVC" </dev/null >/dev/null 2>&1 &
fi
EOF
            chmod 0755 "$SERVICE_D_SCRIPT"
            echo DEPLOY_OK
        """.trimIndent()

        val deployRes = StepRootShell.execSync(deployCmd, 15_000L)
        try {
            stageDir.deleteRecursively()
        } catch (_: Throwable) {
        }

        if (!deployRes.isSuccess || !deployRes.stdout.contains("DEPLOY_OK")) {
            val err = deployRes.stderr.ifBlank { deployRes.stdout.ifBlank { "exit=${deployRes.exitCode}" } }
            return DeployState.Failed("部署 Root 脚本失败: $err")
        }

        return DeployState.Ready(deployedNow = true)
    }
}
