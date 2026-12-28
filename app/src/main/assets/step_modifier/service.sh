#!/system/bin/sh
# 内部修订位：0
# 守护进程：拉起/停止 STEPS_nibu.sh，并维护模块描述
MODDIR=${0%/*}/Script
# 清掉从启动者（管理器 / 终端 App）继承来的动态链接环境变量：临时 root 等场景下它们会让系统程序 app_process 找不到 ART 库
# （报 “library libnativeloader.so not found”），导致写入步数失败
unset LD_LIBRARY_PATH LD_PRELOAD LD_CONFIG_FILE LD_DEBUG
. "$MODDIR/nibu.sh"

# 守护自身的简要记录（放模块目录，不依赖内置存储），diag 会读取
SLOG=$TMP/service.log
slog() { printf '%s %s\n' "$(date '+%F %T')" "$1" >> "$SLOG" 2>/dev/null; }
[ -f "$SLOG" ] && { tail -n 60 "$SLOG" > "$SLOG.n" 2>/dev/null && mv -f "$SLOG.n" "$SLOG"; }
slog "service.sh 启动 pid=$$ build=$BUILD"

# 尽早脱离管理器 App 的 cgroup：从 WebUI「重启全部进程」拉起的守护若留在 App cgroup，
# 退出 WebUI 后会被系统连同 App 一起冻结/回收。写入根 cgroup.procs 后与 App 生命周期解耦。
# 写标记供 restartall 与诊断确认；失败不阻断（个别机型可写节点不同，后面会再兜底重试一次）。
escape_cgroup
slog "cgroup 脱离: $CG_ESCAPED (归属 $(proc_cgroup $$))"

# 等待开机完成（不超时退出，避免守护永久缺席）
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done

# 自救：从终端 App 手动启动时，挂载命名空间可能与 init 不同，数据目录视图不可写，守护会一直卡在等待存储。
# 仅当“当前视图不可写 且 挂载命名空间与 init 不同 且 尚未重入过”时，进入 init 命名空间重新运行自己；
# 失败则留在当前环境继续（和以前一样）。开机拉起、或存储本来可写时都不会触发
if [ -z "$ASTEPS_REEXEC" ]; then
	if ! { mkdir -p "$LOGD" 2>/dev/null && : > "$LOGD/.w" 2>/dev/null; }; then
		_me=$(readlink /proc/$$/ns/mnt 2>/dev/null); _in=$(readlink /proc/1/ns/mnt 2>/dev/null)
		if [ -n "$_me" ] && [ -n "$_in" ] && [ "$_me" != "$_in" ] && command -v nsenter >/dev/null 2>&1; then
			case $0 in /*) _self=$0 ;; *) _self=$PWD/$0 ;; esac
			slog "存储不可写且挂载命名空间与 init 不同（$_me / $_in），改在 init 命名空间重新启动"
			ASTEPS_REEXEC=1 nsenter -t 1 -m -- /system/bin/sh "$_self" &
			_c=$!
			trap 'kill "$_c" 2>/dev/null; exit 0' INT TERM
			wait "$_c"; _rc=$?
			trap - INT TERM
			# 子进程正常结束或被信号终止：本实例一并退出；nsenter 自身失败（rc 1~127）才留在原环境
			{ [ "$_rc" -eq 0 ] || [ "$_rc" -gt 128 ]; } && exit "$_rc"
			slog "进入 init 命名空间失败(rc=$_rc)，留在当前环境继续"
		fi
	fi
	rm -f "$LOGD/.w" 2>/dev/null
fi

# 单实例锁：boot_id + PID + cmdline 三重校验（重启后旧锁残留、PID 复用不会误判）
LOCK=$TMP/service_guard
BOOT=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
if ! mkdir "$LOCK" 2>/dev/null; then
	oldpid=$(cat "$LOCK/pid" 2>/dev/null)
	oldboot=$(cat "$LOCK/boot_id" 2>/dev/null)
	if [ -n "$oldpid" ] && [ "$oldboot" = "$BOOT" ] && kill -0 "$oldpid" 2>/dev/null \
		&& tr '\0' ' ' < "/proc/$oldpid/cmdline" 2>/dev/null | grep -q 'service.sh'; then
		slog "已有守护 pid=$oldpid，本实例退出"
		exit 0
	fi
	rm -rf "$LOCK"
	mkdir "$LOCK" 2>/dev/null || { slog "无法创建单实例锁，退出"; exit 0; }
fi
echo "$$" > "$LOCK/pid"
echo "$BOOT" > "$LOCK/boot_id"
trap 'rm -rf "$LOCK"' EXIT
trap 'exit 0' INT TERM

# 等待内置存储可写（数据目录位于 /data/adb/，同时等待用户解锁 CE 就绪再查计步库）
w=0
until mkdir -p "$LOGD" 2>/dev/null && : > "$LOGD/.w" 2>/dev/null && [ -f "$LOGD/.w" ]; do
	w=$((w+1)); [ $((w % 30)) -eq 1 ] && slog "等待数据目录可写（${w}秒）"
	sleep 1
done
rm -f "$LOGD/.w"
w=0
until [ "$(getprop sys.user.0.ce_available)" = "true" ] || [ -d /sdcard/Android ] || [ "$w" -ge 180 ]; do
	w=$((w+1)); [ $((w % 30)) -eq 1 ] && slog "等待用户解锁 CE 就绪（${w}秒）"
	sleep 1
done
# 再等配置文件可读（最多 3 分钟），避免读到空配置
w=0
until [ -s "$CONF" ] || [ "$w" -ge 180 ]; do w=$((w+1)); sleep 1; done
slog "进入守护循环，配置可读=$([ -s "$CONF" ] && echo 是 || echo 否)"

# 仅当手机真的重启过（boot_id 变了）才打“开机恢复”标记：STEPS_nibu.sh 消费后删除，不补写关机期间的欠账
# 守护单独重启（被杀、WebUI 重新拉起）时不打标记，计步进程照常补写欠账
OLDBOOT=; [ -f "$TMP/last_boot_id" ] && read -r OLDBOOT < "$TMP/last_boot_id"
[ "$OLDBOOT" != "$BOOT" ] && : > "$TMP/boot-recovery"
echo "$BOOT" > "$TMP/last_boot_id"
# 计步进程还活着就保留它的 pid 文件，避免诊断/状态里“进程丢失”
p=; [ -f "$TMP/steps.pid" ] && read -r p < "$TMP/steps.pid"
case $p in ''|*[!0-9]*) rm -f "$TMP/steps.pid" ;; *) is_steps "$p" || rm -f "$TMP/steps.pid" ;; esac

# 首屏预热放到后台异步执行，避免开机早期 Provider 尚未就绪时阻塞或中断守护主循环
DAY=$(date +%F); WD=$(date +%u); LOG=$LOGD/$DAY.log
( snap_refresh_bg >/dev/null 2>&1 ) &

FAILS=0
while :; do
	rm -f "$TMP/recheck"
	DAY=$(date +%F); WD=$(date +%u); LOG=$LOGD/$DAY.log

	# WebUI“开始运行”只下发请求，由守护代为拉起：
	# 守护是开机服务的子进程，不属于管理器 App，不会随 App 退后台被系统冻结
	if [ -e "$TMP/start-request" ]; then
		rm -f "$TMP/start-request" "$TMP/start-result" "$TMP/disabled" "$TMP/stopping-exit"
		date +%s > "$TMP/last_run_time"
		kill_steps
		log "<<开始运行:ON>>"
		if start_steps 3; then
			echo ok > "$TMP/start-result"; FAILS=0
		else
			log "[启动失败] STEPS.sh 启动后未检测到进程 原因: $SERR"
			echo fail > "$TMP/start-result"
		fi
		continue
	fi

	# 守护每轮只判断「进程在不在」：steps.pid 校验通过就跳过 ps -ef 全扫描，
	# 省掉常驻后台每 10 秒一轮的 ps+grep 两个进程。残留实例的清理由
	# kill_steps / start_steps 内部完成（它们不设 FIND_FAST，仍走完整扫描）。
	FIND_FAST=1; find_steps; FIND_FAST=

	if [ ! -f "$LOG" ]; then
		# 当天还没有日志：只负责拉起（日志由 STEPS_nibu.sh 创建，这里不能先写，否则会跳过它的跨日初始化）
		if [ "$NPID" -eq 0 ]; then
			if start_steps 3; then FAILS=0; else FAILS=$((FAILS+1)); slog "新的一天拉起失败($FAILS): $SERR"; fi
		fi
	elif [ -e "$TMP/disabled" ]; then
		# 已停止：必须真正结束 STEPS_nibu.sh，否则它从 sleep 醒来还会再写一次
		if [ "$NPID" -ne 0 ]; then
			kill_steps
			if [ ! -f "$TMP/stopping-exit" ]; then
				stop_reason
				if [ "$REASON" = manual ]; then
					desc "当前运行状态: 用户手动停止"
					log "<<用户手动停止>>"
				else
					desc "当前运行状态: 已停止"
					log "<<停止运行:OFF>>"
				fi
				: > "$TMP/stopping-exit"
			fi
		elif load_conf && can_resume; then
			# 非手动停止（达到目标值 / 活跃时间结束）后，用户放宽了设定：自动恢复
			# 手动停止、“24点后不自动运行”不会走到这里
			log "<<自动恢复运行>> $RESUME_WHY"
			rm -f "$TMP/disabled" "$TMP/stopping-exit"
			date +%s > "$TMP/last_run_time"
			if start_steps 3; then
				FAILS=0
				desc "当前运行状态: 运行中"
			else
				FAILS=$((FAILS+1))
				desc "当前运行状态: 启动失败"
				log "[启动失败] STEPS.sh 启动后未检测到进程 原因: $SERR"
				slog "自动恢复拉起失败($FAILS): $SERR"
			fi
		fi
	elif [ "$NPID" -eq 0 ]; then
		rm -f "$TMP/stopping-exit"
		if start_steps 3; then
			FAILS=0
			if [ "$STARTED" = 1 ]; then
				desc "当前运行状态: 运行中"
				case $(tail -n 1 "$LOG" 2>/dev/null) in
					*"<<开始运行:ON>>"*) ;;
					*) log "<<开始运行:ON>>" ;;
				esac
			fi
		else
			FAILS=$((FAILS+1))
			desc "当前运行状态: 启动失败"
			if [ "$FAILS" -le 3 ] || [ $((FAILS % 30)) -eq 0 ]; then
				log "[启动失败] STEPS.sh 启动后未检测到进程 原因: $SERR"
				slog "拉起失败($FAILS): $SERR"
			fi
		fi
	elif [ -f "$TMP/stopping-exit" ]; then
		rm -f "$TMP/stopping-exit"
		desc "当前运行状态: 运行中"
		log "<<取消终止 继续运行>>"
	fi

	rm -f "$CONF.bak"
	# 连续失败时放慢重试（10s → 最长 60s）；拆成 1 秒一跳，及时响应 WebUI 的启动请求
	d=$((10 + FAILS * 5)); [ "$d" -gt 60 ] && d=60
	t=0
	while [ "$t" -lt "$d" ] && [ ! -e "$TMP/start-request" ] && [ ! -e "$TMP/recheck" ]; do sleep 1; t=$((t+1)); done
done
