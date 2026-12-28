package com.sevtinge.hyperceiler.stepmodifier.data

import android.content.Context
import android.util.Base64
import com.sevtinge.hyperceiler.stepmodifier.core.StepDeployer
import com.sevtinge.hyperceiler.stepmodifier.core.StepRootShell
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * 步数修改数据仓库层：封装对 nibu_web.sh 的命令调用与 JSON/Base64 解析。
 */
object StepRepository {

    data class StepStatus(
        val steps: Int = 0,
        val target: Int = 38888,
        val enabled: Boolean = false,
        val process: Int = 0,
        val state: String = "未知",
        val start: String = "07:30",
        val end: String = "22:30",
        val now: String = "",
        val lastWrite: String = "暂无记录",
        val stopReason: String = "",
        val guardAlive: Boolean = false,
        val added: Int = 0,
        val real: Int = 0,
        val pace: String = "手动",
        val follow: Boolean = false,
        val mult: Int = 2,
        val source: String = ""
    )

    data class StepBootResult(
        val deployState: StepDeployer.DeployState,
        val status: StepStatus? = null,
        val config: Map<String, String> = emptyMap(),
        val version: String = "",
        val error: String? = null
    )

    data class StepActionResult(
        val ok: Boolean,
        val message: String = "",
        val status: StepStatus? = null,
        val steps: Int = 0,
        val added: Int = 0
    )

    data class StepRecordItem(
        val time: String,
        val steps: Int,
        val spanSeconds: Int
    )

    data class StepDayRecords(
        val date: String,
        val total: Int,
        val added: Int,
        val real: Int,
        val count: Int,
        val records: List<StepRecordItem>
    )

    data class StepRecordsBoot(
        val dates: List<String>,
        val record: StepDayRecords
    )

    data class StepExportResult(
        val ok: Boolean,
        val path: String = "",
        val error: String = ""
    )

    private fun webCmd(vararg args: String): String {
        val quoted = args.joinToString(" ") { StepRootShell.shellQuote(it) }
        return "/system/bin/sh ${StepDeployer.WEB_SCRIPT} $quoted"
    }

    private fun extractJsonObject(raw: String): JSONObject? {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        for (line in lines.asReversed()) {
            if (line.startsWith("{") && line.endsWith("}")) {
                return runCatching { JSONObject(line) }.getOrNull()
            }
        }
        return runCatching { JSONObject(raw.trim()) }.getOrNull()
    }

    private fun extractJsonArray(raw: String): JSONArray? {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        for (line in lines.asReversed()) {
            if (line.startsWith("[") && line.endsWith("]")) {
                return runCatching { JSONArray(line) }.getOrNull()
            }
        }
        return runCatching { JSONArray(raw.trim()) }.getOrNull()
    }

    private fun parseStatus(obj: JSONObject): StepStatus {
        return StepStatus(
            steps = obj.optInt("steps", 0),
            target = obj.optInt("target", 38888),
            enabled = obj.optInt("enabled", 0) == 1,
            process = obj.optInt("process", 0),
            state = obj.optString("state", "未知"),
            start = obj.optString("start", "07:30"),
            end = obj.optString("end", "22:30"),
            now = obj.optString("now", ""),
            lastWrite = obj.optString("last_write", "暂无记录"),
            stopReason = obj.optString("stop_reason", ""),
            guardAlive = obj.optInt("guard", 0) == 1,
            added = obj.optInt("added", 0),
            real = obj.optInt("real", 0),
            pace = obj.optString("pace", "手动"),
            follow = obj.optInt("follow", 0) == 1,
            mult = obj.optInt("mult", 2),
            source = obj.optString("source", "")
        )
    }

    private fun parseConfig(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optString(k, "")
        }
        return map
    }

    private fun parseDayRecords(obj: JSONObject): StepDayRecords {
        val arr = obj.optJSONArray("records")
        val items = ArrayList<StepRecordItem>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                items.add(
                    StepRecordItem(
                        time = item.optString("time", ""),
                        steps = item.optInt("steps", 0),
                        spanSeconds = item.optInt("span", 0)
                    )
                )
            }
        }
        return StepDayRecords(
            date = obj.optString("date", ""),
            total = obj.optInt("total", 0),
            added = obj.optInt("added", 0),
            real = obj.optInt("real", 0),
            count = obj.optInt("count", items.size),
            records = items
        )
    }

    fun decodeBase64Utf8(b64: String): String {
        val clean = b64.trim()
        if (clean.isEmpty()) return ""
        return try {
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            String(bytes, StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * 校验设备与 Root、按需释放脚本并拉取首屏 boot 数据。
     * 若首次部署后守护尚未运行，自动拉起守护进程（restartall）一次。
     */
    fun ensureReadyAndBootAsync(context: Context, onComplete: (StepBootResult) -> Unit) {
        val appCtx = context.applicationContext
        StepRootShell.runSerialAsync(
            task = {
                val deploy = StepDeployer.ensureDeployedSync(appCtx)
                if (deploy !is StepDeployer.DeployState.Ready) {
                    return@runSerialAsync StepBootResult(deployState = deploy)
                }

                val res = StepRootShell.execSync(webCmd("boot"), 15_000L)
                val rootObj = extractJsonObject(res.stdout)
                if (rootObj == null) {
                    return@runSerialAsync StepBootResult(
                        deployState = deploy,
                        error = res.stderr.ifBlank { res.stdout.ifBlank { "读取状态失败(exit=${res.exitCode})" } }
                    )
                }

                var statusObj = rootObj.optJSONObject("status")
                var status = statusObj?.let { parseStatus(it) }

                // 首次部署且守护未运行时，自动以脱离 cgroup 方式拉起守护
                if (deploy.deployedNow && status != null && !status.guardAlive) {
                    StepRootShell.execSync(webCmd("restartall"), 20_000L)
                    val refreshed = StepRootShell.execSync(webCmd("get"), 15_000L)
                    extractJsonObject(refreshed.stdout)?.let {
                        statusObj = it
                        status = parseStatus(it)
                    }
                }

                StepBootResult(
                    deployState = deploy,
                    status = status,
                    config = parseConfig(rootObj.optJSONObject("config")),
                    version = rootObj.optString("version", StepDeployer.SCRIPT_VERSION)
                )
            },
            onComplete = onComplete
        )
    }

    fun refreshStatusAsync(onComplete: (StepStatus?, String?) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val res = StepRootShell.execSync(webCmd("get"), 15_000L)
                val obj = extractJsonObject(res.stdout)
                if (obj != null) {
                    parseStatus(obj) to null
                } else {
                    null to res.stderr.ifBlank { res.stdout.ifBlank { "刷新失败(exit=${res.exitCode})" } }
                }
            },
            onComplete = { (status, err) -> onComplete(status, err) }
        )
    }

    fun getConfigAsync(onComplete: (Map<String, String>?, String?) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val res = StepRootShell.execSync(webCmd("config"), 10_000L)
                val obj = extractJsonObject(res.stdout)
                if (obj != null) {
                    parseConfig(obj) to null
                } else {
                    null to res.stderr.ifBlank { res.stdout.ifBlank { "读取配置失败" } }
                }
            },
            onComplete = { (cfg, err) -> onComplete(cfg, err) }
        )
    }

    fun saveConfigAsync(updates: Map<String, String>, onComplete: (StepActionResult) -> Unit) {
        if (updates.isEmpty()) {
            onComplete(StepActionResult(ok = true))
            return
        }
        StepRootShell.runSerialAsync(
            task = {
                val args = ArrayList<String>(updates.size + 1)
                args.add("save")
                for ((k, v) in updates) {
                    args.add("$k=$v")
                }
                val res = StepRootShell.execSync(webCmd(*args.toTypedArray()), 15_000L)
                val obj = extractJsonObject(res.stdout)
                if (res.isSuccess && obj != null) {
                    StepActionResult(ok = true, status = parseStatus(obj))
                } else {
                    StepActionResult(
                        ok = false,
                        message = res.stderr.ifBlank { res.stdout.ifBlank { "保存配置失败" } }
                    )
                }
            },
            onComplete = onComplete
        )
    }

    fun startAsync(onComplete: (StepActionResult) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val res = StepRootShell.execSync(webCmd("start"), 25_000L)
                val obj = extractJsonObject(res.stdout)
                if (obj != null) {
                    val status = parseStatus(obj)
                    val running = status.process > 0 || (status.enabled && status.guardAlive)
                    if (running) {
                        StepActionResult(ok = true, message = "计步进程已启动", status = status)
                    } else {
                        val reasonMsg = when {
                            !status.enabled && status.stopReason == "target" -> "今日步数已达到目标，已自动停止"
                            !status.enabled && status.stopReason == "endtime" -> "当前已超过活跃结束时间，已自动停止"
                            !status.enabled && status.stopReason == "nextday" -> "已设置 24 点后不自动运行"
                            !status.guardAlive -> "守护进程未能拉起，请尝试重启守护"
                            else -> "计步进程启动失败，请查看运行日志"
                        }
                        StepActionResult(ok = false, message = reasonMsg, status = status)
                    }
                } else {
                    StepActionResult(ok = false, message = res.stderr.ifBlank { res.stdout.ifBlank { "启动失败" } })
                }
            },
            onComplete = onComplete
        )
    }

    fun stopAsync(onComplete: (StepActionResult) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val res = StepRootShell.execSync(webCmd("stop"), 15_000L)
                val obj = extractJsonObject(res.stdout)
                if (obj != null) {
                    val status = parseStatus(obj)
                    val stopped = !status.enabled && status.process == 0
                    StepActionResult(
                        ok = stopped,
                        message = if (stopped) "计步进程已停止" else "停止计步进程失败，请重试",
                        status = status
                    )
                } else {
                    StepActionResult(ok = false, message = res.stderr.ifBlank { res.stdout.ifBlank { "停止失败" } })
                }
            },
            onComplete = onComplete
        )
    }

    private const val SHELL_RESULT_SEP = "__HT_STEP_STATUS_SEP__"

    private data class CombinedExecResult(
        val primaryOut: String,
        val primaryExitCode: Int,
        val stderr: String,
        val status: StepStatus?
    )

    /**
     * 在单次 su -c 中串行执行主命令与 get 状态查询，减少重复拉起 su 进程开销，
     * 同时保留主命令真实退出码与 stderr，避免异常信息丢失。
     */
    private fun execWithStatusRefresh(primaryCmd: String, timeoutMs: Long): CombinedExecResult {
        val combined = "$primaryCmd; _ht_rc=$?; printf '\\n%s:%s\\n' '$SHELL_RESULT_SEP' \"\$_ht_rc\"; ${webCmd("get")}"
        val res = StepRootShell.execSync(combined, timeoutMs)
        val sepIdx = res.stdout.indexOf(SHELL_RESULT_SEP)
        if (sepIdx < 0) {
            return CombinedExecResult(res.stdout.trim(), res.exitCode, res.stderr, null)
        }
        val primaryOut = res.stdout.substring(0, sepIdx).trim()
        val afterSep = res.stdout.substring(sepIdx + SHELL_RESULT_SEP.length)
        val nlIdx = afterSep.indexOf('\n')
        val rcPart = (if (nlIdx >= 0) afterSep.substring(0, nlIdx) else afterSep).removePrefix(":").trim()
        val primaryRc = rcPart.toIntOrNull() ?: res.exitCode
        val statusOut = if (nlIdx >= 0) afterSep.substring(nlIdx + 1).trim() else ""
        val status = extractJsonObject(statusOut)?.let { parseStatus(it) }
        return CombinedExecResult(primaryOut, primaryRc, res.stderr, status)
    }

    fun restartAllAsync(onComplete: (StepActionResult) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val r = execWithStatusRefresh(webCmd("restartall"), 30_000L)
                val obj = extractJsonObject(r.primaryOut)
                val bothRunning = obj?.optBoolean("ok", false) == true
                val guardAlive = r.status?.guardAlive == true || obj?.optInt("guard", 0) == 1
                val finalOk = bothRunning || guardAlive
                val msg = when {
                    bothRunning -> "守护与计步进程已重启"
                    guardAlive -> {
                        val st = r.status?.state.orEmpty()
                        if (st.isNotBlank()) "守护进程已重启（$st）" else "守护进程已重启"
                    }
                    else -> r.stderr.ifBlank { r.primaryOut.ifBlank { "重启失败" } }
                }
                StepActionResult(
                    ok = finalOk,
                    message = msg,
                    status = r.status
                )
            },
            onComplete = onComplete
        )
    }

    fun addStepsAsync(steps: Int, onComplete: (StepActionResult) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val r = execWithStatusRefresh(webCmd("addsteps", steps.toString()), 20_000L)
                val obj = extractJsonObject(r.primaryOut)
                if (obj != null && obj.optBoolean("ok", false)) {
                    StepActionResult(
                        ok = true,
                        steps = obj.optInt("steps", r.status?.steps ?: 0),
                        added = obj.optInt("added", steps),
                        status = r.status
                    )
                } else {
                    val err = obj?.optString("error").orEmpty().ifBlank {
                        r.stderr.ifBlank { r.primaryOut.ifBlank { "写入步数失败" } }
                    }
                    StepActionResult(ok = false, message = err, status = r.status)
                }
            },
            onComplete = onComplete
        )
    }

    fun undoStepsAsync(steps: Int?, onComplete: (StepActionResult) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val cmd = if (steps != null && steps > 0) {
                    webCmd("undo", steps.toString())
                } else {
                    webCmd("undo")
                }
                val r = execWithStatusRefresh(cmd, 25_000L)
                val obj = extractJsonObject(r.primaryOut)
                val ok = if (obj != null) {
                    obj.optBoolean("ok", !obj.has("error")) && !obj.has("error")
                } else {
                    r.primaryExitCode == 0 && r.primaryOut.isNotBlank()
                }
                val undoneSteps = when {
                    obj == null -> -1
                    obj.has("steps") -> obj.optInt("steps", -1)
                    obj.has("undone") -> obj.optInt("undone", -1)
                    else -> -1
                }
                val msg = when {
                    obj != null && obj.has("error") -> obj.optString("error")
                    ok && undoneSteps > 0 -> "已撤销 $undoneSteps 步"
                    ok && undoneSteps == 0 -> "当前无可撤销的写入记录"
                    ok -> "已撤销写入步数"
                    !ok && obj != null && undoneSteps >= 0 -> "撤销部分失败（已撤销 $undoneSteps 步）"
                    else -> r.stderr.ifBlank { r.primaryOut.ifBlank { "撤销失败" } }
                }
                StepActionResult(ok = ok, message = msg, status = r.status)
            },
            onComplete = onComplete
        )
    }

    fun getLogListAsync(onComplete: (List<String>) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val res = StepRootShell.execSync(webCmd("loglist"), 10_000L)
                val arr = extractJsonArray(res.stdout)
                val list = ArrayList<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val name = arr.optString(i, "")
                        if (name.isNotEmpty()) list.add(name)
                    }
                }
                list
            },
            onComplete = onComplete
        )
    }

    fun readLogAsync(fileName: String, onComplete: (String) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val res = StepRootShell.execSync(webCmd("logread", fileName), 10_000L)
                decodeBase64Utf8(res.stdout)
            },
            onComplete = onComplete
        )
    }

    fun getRecordsBootAsync(date: String? = null, onComplete: (StepRecordsBoot?) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val cmd = if (date.isNullOrBlank()) webCmd("recordsboot") else webCmd("recordsboot", date)
                val res = StepRootShell.execSync(cmd, 15_000L)
                val obj = extractJsonObject(res.stdout) ?: return@runSerialAsync null
                val datesArr = obj.optJSONArray("dates")
                val dates = ArrayList<String>()
                if (datesArr != null) {
                    for (i in 0 until datesArr.length()) {
                        val d = datesArr.optString(i, "")
                        if (d.isNotEmpty()) dates.add(d)
                    }
                }
                val recObj = obj.optJSONObject("record") ?: JSONObject()
                StepRecordsBoot(dates = dates, record = parseDayRecords(recObj))
            },
            onComplete = onComplete
        )
    }

    fun getDayRecordsAsync(date: String, onComplete: (StepDayRecords?) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val res = StepRootShell.execSync(webCmd("records", date), 15_000L)
                val obj = extractJsonObject(res.stdout) ?: return@runSerialAsync null
                parseDayRecords(obj)
            },
            onComplete = onComplete
        )
    }

    fun exportDiagnosticReportAsync(onComplete: (StepExportResult) -> Unit) {
        StepRootShell.runSerialAsync(
            task = {
                val res = StepRootShell.execSync(webCmd("collect"), 25_000L)
                val obj = extractJsonObject(res.stdout)
                if (obj != null && obj.optBoolean("ok", false)) {
                    StepExportResult(ok = true, path = obj.optString("path", ""))
                } else {
                    StepExportResult(
                        ok = false,
                        error = obj?.optString("error").orEmpty().ifBlank { res.stderr.ifBlank { "导出失败" } }
                    )
                }
            },
            onComplete = onComplete
        )
    }
}
