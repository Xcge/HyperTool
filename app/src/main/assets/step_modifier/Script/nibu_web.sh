#!/system/bin/sh
# 接口流水：6
# 拟步 · WebUI 后端：界面所有读写统一走这里（避免 WebView 直接访问 root 数据目录得到空数据）
MODDIR=${0%/*}
. "$MODDIR/nibu.sh"

_dt=$(date '+%F %u %H:%M %s'); set -- $_dt "$@"; DAY=$1; WD=$2; HM=$3; NOW=$4; shift 4; LOG=$LOGD/$DAY.log
RO=1   # 界面只读状态时不生成随机目标、不写日志，避免抢先创建当天日志而跳过 STEPS.sh 的跨日初始化

# 允许界面写入的配置项（同时决定 config 接口返回哪些项）
KEYS='24点过后是否自动重新运行 是否保留日志 每条间隔 活跃开始时间 活跃结束时间 启用周末独立计划 周末活跃开始时间 周末活跃结束时间 随机步数 A随机步数 B随机步数 固定步数 步数到达多少停止运行 周末步数到达多少停止运行 启用随机目标 随机目标最小值 随机目标最大值 周末启用随机目标 周末随机目标最小值 周末随机目标最大值 配速模式 真实步数倍数 倍数模式目标步数 活动曲线 单条步频上限 收尾方式 渐进补齐时长 午休暂停 午休开始时间 午休结束时间 独立计划星期 写入间隔 息屏合并补写 息屏检查周期 合并写入 单条记录最长覆盖 休眠最多追溯 低电量暂停 低电量阈值 账本保留天数 步幅厘米 体重千克'

valid() { case " $KEYS " in *" $1 "*) return 0 ;; *) return 1 ;; esac; }

setval() { # setval <键> <值>
	[ -f "$CONF" ] || : > "$CONF"
	local esc=$(printf '%s' "$2" | sed 's/[\\|&]/\\&/g')
	if grep -q "^$1=" "$CONF"; then
		sed -i "s|^$1=.*|$1=$esc|" "$CONF"
	else
		printf '\n%s=%s\n' "$1" "$2" >> "$CONF"
	fi
}

status() { # 单行 JSON（ksu.exec 对多行 stdout 会截断）
	if [ "$1" != hot ]; then   # boot / get 已在入口取过时间，直接复用，省一次 date
		set -- $(date '+%Y-%m-%d %H:%M %u %s')
		DAY=$1; HM=$2; WD=$3; NOW=$4
	fi
	LOG=$LOGD/$DAY.log
	load_conf; plan; target_of; range_of

	# 统一快照一次读齐今日步数与最后写入时间；优先读守护刷新的缓存，零 content query
	web_snapshot
	local steps=$SNAP_TOTAL added=$SNAP_ADDED real=$SNAP_REAL lw=$SNAP_LASTWRITE
	# 当天日志还没生成时（刚跨日），沿用最近一天日志的最后写入时间
	if [ -z "$lw" ] || [ "$lw" = 暂无记录 ]; then
		local recent
		recent=$(ls -1t "$LOGD"/*.log 2>/dev/null | head -n 1)
		[ -f "$recent" ] && { total_of "$recent"; lw=$WT; }
	fi
	[ -n "$lw" ] || lw=暂无记录

	FIND_FAST=1; find_steps; FIND_FAST=; local proc=$NPID enabled=1 reason= guard=0
	service_alive && guard=1
	[ -e "$TMP/disabled" ] && { enabled=0; stop_reason; reason=$REASON; }

	# 倍数跟随走 nibu_run.sh 独立循环，不受活跃时段约束：这里必须跳过作息判定，
	# 否则 22:30 后会误报「活跃时间结束」，界面状态与实际写入脱节。
	pace_mode_nibu; local follow=0 mult=2
	[ "$PACE_MODE" = follow ] && follow=1
	num 真实步数倍数 2; mult=$V
	case $mult in ''|*[!0-9]*) mult=2 ;; esac

	tomin "$HM"; local min=$T state
	if [ "$enabled" -eq 0 ]; then state=已停止
	elif [ "$proc" -le 0 ] && [ "$guard" -eq 0 ]; then state=守护未运行
	elif [ "$follow" -eq 0 ] && [ "$min" -lt "$MS" ]; then state=等待活跃时间
	elif [ "$follow" -eq 0 ] && [ "$min" -ge "$ME" ]; then state=活跃时间结束
	elif [ "$proc" -gt 0 ] && [ -f "$TMP/screen-hold" ]; then state=息屏累积中
	elif [ "$proc" -gt 0 ]; then state=运行中
	else state=待启动
	fi

	confv 配速模式 手动; local pace=$V
	confv 活动曲线 均匀; local curve=$V
	confv 收尾方式 直接停止; local fill=$V
	confv 午休暂停; local nb=$V brk=
	case $nb in
		开启|是|开|on|1)
			confv 午休开始时间; local bs=$V
			confv 午休结束时间; local be=$V
			brk="$bs-$be" ;;
	esac

	printf '{"steps":%s,"target":%s,"enabled":%s,"process":%s,"state":"%s","start":"%s","end":"%s","now":"%s","last_write":"%s","stop_reason":"%s","guard":%s,"added":%s,"real":%s,"pace":"%s","follow":%s,"mult":%s,"curve":"%s","fill":"%s","break_range":"%s","source":"%s"}\n' \
		"$steps" "$TARGET" "$enabled" "$proc" "$state" "$S" "$E" "$HM" "$lw" "$reason" "$guard" \
		"$added" "$real" "$pace" "$follow" "$mult" "$curve" "$fill" "$brk" "$SNAP_SOURCE"
}

config() {
	# 单次 printf：逐项 printf 在真机上每开一次 WebUI 会拉起上百个外部 printf 进程，
	# 这里改为纯 shell 拼好整串再一次性输出。转义也用参数展开，不再起 sed/printf。
	load_conf
	local first=1 k v out='{'
	for k in $KEYS; do
		confv "$k"; v=$V
		[ -n "$v" ] || continue
		case $v in *[\\\"]*) v=$(printf '%s' "$v" | sed 's/\\/\\\\/g;s/"/\\"/g') ;; esac
		if [ $first -eq 1 ]; then first=0; else out="$out,"; fi
		out="$out\"$k\":\"$v\""
	done
	printf '%s}\n' "$out"
}

# ---------- 统一数据出口 ----------
# 所有涉及「今日步数」的接口都经由 day_snapshot 取值，保证首页 / 记录页 /
# 今日统计 / 七日曲线显示完全一致。下面三个函数只做拼装，不重复查系统库。

# 今日统计（轻量）：步数构成 + 目标 + 距离 + 卡路里
today_json() {
	web_snapshot
	load_conf; plan; target_of
	local goal=$TARGET stride weight d10 kcal
	num 步幅厘米 70; stride=$V; [ "$stride" -lt 30 ] && stride=30
	num 体重千克 60; weight=$V; [ "$weight" -lt 20 ] && weight=20
	d10=$((SNAP_TOTAL * stride / 10000))
	kcal=$((SNAP_TOTAL * weight / 2000))
	printf '{"steps":%s,"added":%s,"real":%s,"target":%s,"distance":%s,"calories":%s}\n' \
		"$SNAP_TOTAL" "$SNAP_ADDED" "$SNAP_REAL" "$goal" "$d10" "$kcal"
}

# 七日曲线（统一口径）：今日取快照；历史取「系统计步库当日总量 − 当日模块写入」。
# 历史日期往往没有账本（老日志 / 账本只留最近 N 天），此时必须从运行日志的
# 「增加步数」明细重建写入量；日志「预估总计」本身只含跨日初始值 + 累计写入，
# 不含当天真实走路，所以总量要优先读系统计步库，否则橙线会贴着蓝线、今日暴跌。
week_json() {
	if [ "$1" = force ] || [ "$1" = rebuild ]; then
		# rebuild（界面长按“刷新”）：连同历史日总量缓存一并丢弃，全部从系统计步库重新查、重新落盘存档，
		# 用来纠正缓存里可能固化的错误值；force（普通点击）只用缓存，快。
		[ "$1" = rebuild ] && rm -f "$TMP/day-total.cache" "$TMP/week-system.cache" 2>/dev/null
		# 强制刷新：先从系统计步库逐日重算历史真实并落盘存档，再清曲线缓存全量重算。
		# sysday 按单日时间戳直查，不受 sysweek 七日窗口/缓存限制——ROM 还留着的那几天
		# 就能读回来；读不到的天保留原存档/基准兜底，不会被 0 覆盖。
		# 快速版：一次七日窗口查询搞定；整体查不到（返回非 0）才回退到旧的逐日查询
		rm -f "$TMP/weekstats.cache" 2>/dev/null
		recalc_week_fast || { snap_invalidate; recalc_history 7 >/dev/null 2>&1; }
		[ "$1" = rebuild ] && snap_invalidate   # 重算时今天也现查一次
	fi
	# 优化：曲线缓存整份读入一次（原先每天 grep+tail 两个进程）；日期用纯 shell 推算
	# （原先每天一次 date）；sysweek 仅在确实有未缓存的历史日时才惰性读取；
	# 缓存没有变化就不再 tail+mv 重写。命中缓存的常规打开路径零 fork。
	local cache=$TMP/weekstats.cache i=6 out= d total real added cached lf ws ar _wl _v WEEKSYS= WSLOAD= WC=$NL wchg=
	if [ -f "$cache" ]; then
		while IFS= read -r _wl; do [ -n "$_wl" ] && WC="$WC$_wl$NL"; done < "$cache"
	fi
	while [ "$i" -ge 0 ]; do
		day_minus "$DAY" "$i"; d=$DM; i=$((i-1))
		if [ "$d" = "$DAY" ]; then
			web_snapshot
			total=$SNAP_TOTAL; real=$SNAP_REAL
		else
			lf=$LOGD/$d.log; cached=
			_v=${WC##*$NL"$d "}
			[ "$_v" != "$WC" ] && cached=${_v%%$NL*}
			if [ -n "$cached" ]; then
				set -- $cached; total=$1; real=$2
				# 零值纠正：旧缓存可能把历史真实固化成 0（升级前的 bug 数据）。
				# 命中缓存但真实为 0 时，用存档或当天基准兜底重算，避免继续显示错误的 0。
				if [ "$real" -le 0 ] 2>/dev/null; then
					week_added_nibu "$d"; added=$WEEK_ADDED
					if ar=$(real_archive_get "$d"); then
						real=$ar
					else
						real=$(base_of "$d" 2>/dev/null)
						case $real in ''|*[!0-9]*) real=0 ;; esac
					fi
					[ "$real" -lt 0 ] && real=0
					total=$((real + added))
					grep -v "^$d " "$cache" > "$cache.n" 2>/dev/null
					mv -f "$cache.n" "$cache" 2>/dev/null
					printf '%s %s %s\n' "$d" "$total" "$real" >> "$cache"
					wchg=1
				fi
			else
				week_added_nibu "$d"; added=$WEEK_ADDED
				# 历史真实步数优先级：①当天落盘的存档（跨日权威）②系统库该日总量−写入
				# ③日志/账本基准兜底。绝不再用「估算总量≈写入量」硬算出 0。
				if ar=$(real_archive_get "$d"); then
					real=$ar
				else
					if [ -z "$WSLOAD" ]; then WSLOAD=1; WEEKSYS=$(sysweek 2>/dev/null) || WEEKSYS=; fi
					total=
					if [ -n "$WEEKSYS" ]; then
						ws=$(printf '%s\n' "$WEEKSYS" | grep "^$d " | tail -n 1)
						[ -n "$ws" ] && { set -- $ws; total=$2; }
					fi
					case $total in ''|*[!0-9]*) total= ;; esac
					if [ -n "$total" ] && [ "$total" -gt "$added" ]; then
						real=$((total - added))
					else
						# 系统库历史读不到/被清理：用当天写入前真实基准兜底，避免归零
						real=$(base_of "$d" 2>/dev/null)
						case $real in ''|*[!0-9]*) real=0 ;; esac
					fi
					[ "$real" -lt 0 ] && real=0
				fi
				total=$((real + added))
				grep -v "^$d " "$cache" > "$cache.n" 2>/dev/null
				mv -f "$cache.n" "$cache" 2>/dev/null
				printf '%s %s %s\n' "$d" "$total" "$real" >> "$cache"
				wchg=1
			fi
		fi
		[ -n "$out" ] && out="$out,"
		out="$out{\"date\":\"$d\",\"steps\":$total,\"real\":$real}"
	done
	[ -n "$wchg" ] && [ -f "$cache" ] && { tail -n 14 "$cache" > "$cache.n" && mv -f "$cache.n" "$cache"; }
	printf '{"source":"module_logs","days":[%s]}\n' "$out"
}

# 首屏合并接口：一次 ksu.exec 返回全部数据，只做一次系统库查询。
# 字段与旧接口一一对应，旧版前端 / 预览页仍可各自单独调用。
boot() {
	load_conf; plan; target_of; range_of
	web_snapshot
	local ver st cfg td wk
	ver=; [ -f "$PROP" ] && read -r ver < "$PROP" 2>/dev/null
	st=$(status hot)
	cfg=$(config)
	td=$(today_json)
	wk=$(week_json)
	printf '{"version":"%s","status":%s,"config":%s,"today":%s,"week":%s}\n' \
		"$ver" "$st" "$cfg" "$td" "$wk"
}

# ---------- 记录页数据出口（recordlist / records / recentlogs / recordsboot 共用） ----------
# 三条接口原本各自内联实现，记录页首屏要连发三次 ksu.exec（每次冷启动 shell + 载入 lib_nibu.sh）。
# 这里抽成函数，让 recordsboot 能在一次 ksu.exec 内一次拿齐，显著加快「记录」页打开速度。

# 账本里有记录的日期列表（修改时间倒序）→ JSON 数组
record_dates_json() {
	# 同 config()：拼好一次输出，避免每个日期一次外部 printf
	local first=1 f n out='['
	for f in $(ls -1t "$LEDGERD"/*.txt 2>/dev/null); do
		n=${f##*/}; n=${n%.txt}
		case $n in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]) ;; *) continue ;; esac
		if [ $first -eq 1 ]; then first=0; else out="$out,"; fi
		out="$out\"$n\""
	done
	printf '%s]' "$out"
}

# 某日账本记录 → 单行 JSON（今日取统一快照，历史取系统库+账本，口径与曲线一致）
record_day_json() {
	local d=${1:-$DAY} _f _added=0 _cnt=0 _rj= _l _tm _s _b _e _dur _tot _real _WS _wl
	case $d in
		[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]) ;;
		*) printf '{"date":"%s","total":0,"added":0,"real":0,"count":0,"records":[]}\n' "$d"; return 2 ;;
	esac
	_f=$LEDGERD/$d.txt
	if [ -s "$_f" ]; then
		while IFS= read -r _l; do
			set -- $_l
			case $2 in ''|*[!0-9]*) continue ;; esac
			_tm=$1; _s=$2; _b=$3; _e=$4
			_dur=$((_e - _b)); [ "$_dur" -lt 0 ] && _dur=0
			_added=$((_added + _s)); _cnt=$((_cnt + 1))
			[ -n "$_rj" ] && _rj="$_rj,"
			_rj="$_rj{\"time\":\"$_tm\",\"steps\":$_s,\"span\":$_dur}"
		done < "$_f"
	fi
	if [ "$d" = "$DAY" ]; then
		# 只读首页已算好的快照缓存，绝不再查系统库（点记录卡顿的根因就是这里
		# 每次新进程都 sysday → content query，真机慢且失败会重试 sleep 2）。
		day_snapshot_cached
		_tot=$SNAP_TOTAL; _added=$SNAP_ADDED; _real=$SNAP_REAL
	else
		_WS=$(sysweek 2>/dev/null) || _WS=
		_tot=
		if [ -n "$_WS" ]; then
			_wl=$(printf '%s\n' "$_WS" | grep "^$d " | tail -n 1)
			[ -n "$_wl" ] && { set -- $_wl; _tot=${2:-}; }
		fi
		case $_tot in ''|*[!0-9]*) _tot= ;; esac
		[ -n "$_tot" ] || { total_of "$LOGD/$d.log"; _tot=$STEP; }
		case $_tot in ''|*[!0-9]*) _tot=0 ;; esac
		if [ -s "$_f" ]; then
			week_added_nibu "$d"; _added=$WEEK_ADDED
		else
			week_log_records_nibu "$d"
			_added=$WEEK_ADDED; _cnt=$WEEK_COUNT; _rj=$WEEK_RECORDS_JSON
		fi
		[ "$_tot" -lt "$_added" ] && _tot=$_added
		_real=$((_tot - _added)); [ "$_real" -lt 0 ] && _real=0
		_tot=$((_real + _added))
	fi
	printf '{"date":"%s","total":%s,"added":%s,"real":%s,"count":%s,"records":[%s]}\n' \
		"$d" "$_tot" "$_added" "$_real" "$_cnt" "$_rj"
}

# 跨日志文件最近 n 条（文件名倒序=时间倒序），每行「日期|原始行」→ base64 单行（无尾换行，便于嵌入 JSON）
recentlogs_b64() {
	local n=${1:-5} f _fn _d _l _got=0
	local _part=$TMP/.rl.part.$$
	case $n in ''|*[!0-9]*) n=5 ;; esac
	[ "$n" -gt 200 ] && n=200
	{
		# 按文件名倒序（最新日志先），只取每个文件末尾还需要的条数再倒序。
		# 取满 _got>=n 立即 break：不再对余下所有日志文件逐个起 tac / sed 进程
		# （旧实现靠 head 截断，head 关闭管道后 for 仍会跑完每个文件，日志一多就卡）。
		# tail 只读文件尾部，避免对大日志做全量 tac。
		for f in $(ls -1 "$LOGD"/*.log 2>/dev/null | sort -r); do
			[ "$_got" -ge "$n" ] && break
			_fn=${f##*/}
			case $_fn in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9].log) ;; *) continue ;; esac
			_d=${_fn%.log}
			if command -v tac >/dev/null 2>&1; then
				tail -n "$((n - _got))" "$f" 2>/dev/null | tac > "$_part"
			else
				tail -n "$((n - _got))" "$f" 2>/dev/null | sed '1!G;h;$!d' > "$_part"
			fi
			# 用输入重定向（非管道）让 while 在当前 shell 累加 _got，break 才能生效
			while IFS= read -r _l; do
				[ -n "$_l" ] || continue
				printf '%s|%s\n' "$_d" "$_l"
				_got=$((_got + 1))
				[ "$_got" -ge "$n" ] && break
			done < "$_part"
		done
	} | base64 | tr -d '\n'
	rm -f "$_part" 2>/dev/null
}

# 内部辅助：系统级拉起守护进程（setsid/nohup + 守护启动早期 escape_cgroup 脱离 App cgroup）
_boot_guard_and_wait() {
	local svc=$MODPATH/service.sh n=0
	rm -rf "$TMP/service_guard" 2>/dev/null
	rm -f "$TMP/start-request" "$TMP/start-result" "$TMP/recheck" \
		"$TMP/disabled" "$TMP/stopping-exit" \
		"$TMP/screen-hold" "$TMP/steps.sig" "$TMP/steps.err" 2>/dev/null
	date +%s > "$TMP/last_run_time"
	if command -v setsid >/dev/null 2>&1; then
		setsid /system/bin/sh "$svc" </dev/null >/dev/null 2>&1 &
	else
		nohup /system/bin/sh "$svc" </dev/null >/dev/null 2>&1 &
	fi
	while [ "$n" -lt 12 ]; do
		sleep 1; n=$((n+1))
		if service_alive; then
			find_steps
			if [ "$NPID" -gt 0 ] || [ -e "$TMP/disabled" ]; then
				break
			fi
		fi
	done
}

# 开始/重启：优先交由已运行的守护进程拉起；若守护未运行或无响应，则以系统级方式自动拉起守护并启动计步
launch() {
	if ! service_alive; then
		kill_steps
		_boot_guard_and_wait
		status
		return 0
	fi
	rm -f "$TMP/start-result"; : > "$TMP/start-request"
	local n=0 res=
	while [ "$n" -lt 10 ] && [ ! -f "$TMP/start-result" ]; do sleep 1; n=$((n+1)); done
	[ -f "$TMP/start-result" ] && read -r res < "$TMP/start-result" 2>/dev/null
	if [ "$res" != "ok" ] && [ ! -e "$TMP/disabled" ]; then
		rm -f "$TMP/start-request"
		# 守护卡死或拉起失败时兜底重建守护一次
		kill_service
		kill_steps
		_boot_guard_and_wait
	fi
	status
}

# 重启全部进程：结束「守护 + 计步」两类进程，再以系统级方式重建守护，守护按既有
# 机制重新拉起计步进程。用于守护卡死 / 进程被系统回收 / 升级后不便重启手机的场景。
#
# 为什么不能只靠 setsid：WebUI 的 ksu.exec 属于管理器 App 的执行上下文，由它拉起的进程
# 会继承「管理器 App 的 cgroup」——setsid 只脱离父进程与会话，改不了 cgroup，所以退出
# WebUI 后整个 app cgroup 被系统冻结/回收，进程照样掉。这里用 setsid 新建会话 + 三路 fd
# 全脱离 + 后台，让父退出后由 init 收养；更关键的是守护 / 计步进程启动早期各自调用
# escape_cgroup() 把自身 PID 写进根 cgroup.procs，真正脱离 App cgroup，从此不受 App
# 退后台影响（与开机服务、模块 Action 拉起的形态一致）。没有 setsid 的设备退回 nohup。
#
# 顺序很重要：必须先结束守护，否则守护一发现计步进程没了就会立刻重新拉起，
# 刚杀掉的进程又活过来。时间银行 last_run_time 不重置，守护重启后照常补写欠账
# （受「休眠最多追溯」上限约束），不会丢数据也不会重启瞬间暴涨。
restartall() {
	local svc=$MODPATH/service.sh mode n=0 guard=0 proc=0 cgo=0

	# 1) 结束全部进程
	kill_service
	kill_steps

	# 2) 清理单实例锁与一次性标记，让新守护干净接管、计步进程能真正跑起来
	rm -rf "$TMP/service_guard" 2>/dev/null
	rm -f "$TMP/start-request" "$TMP/start-result" "$TMP/recheck" \
		"$TMP/disabled" "$TMP/stopping-exit" \
		"$TMP/screen-hold" "$TMP/steps.sig" "$TMP/steps.err" "$TMP/cgroup-escaped" 2>/dev/null

	# 3) 系统级重新拉起守护：三路 fd 全部脱离，& 后台，父退出后由 init 收养
	if command -v setsid >/dev/null 2>&1; then
		mode=setsid
		setsid /system/bin/sh "$svc" </dev/null >/dev/null 2>&1 &
	else
		mode=nohup
		nohup /system/bin/sh "$svc" </dev/null >/dev/null 2>&1 &
	fi

	# 4) 等守护起来并接管计步（最多 12 秒）；守护启动早期会写 cgroup-escaped 脱离标记
	while [ "$n" -lt 12 ]; do
		sleep 1; n=$((n+1))
		if service_alive; then
			find_steps
			[ "$NPID" -gt 0 ] && break
		fi
	done
	service_alive && guard=1
	find_steps; proc=$NPID
	[ -s "$TMP/cgroup-escaped" ] && cgo=1

	# 5) 记录到当天日志（仅在日志已存在时写，避免抢先创建当天日志跳过跨日初始化）
	if [ -f "$LOG" ]; then
		log "<<全部重启>> 启动方式=$mode 守护=$([ "$guard" -eq 1 ] && echo 运行中 || echo 未运行) 计步进程=$proc cgroup脱离=$([ "$cgo" -eq 1 ] && echo 是 || echo 否)"
	fi
	printf '{"ok":%s,"mode":"%s","guard":%s,"process":%s,"waited":%s,"cgroup":%s}\n' \
		"$([ "$guard" -eq 1 ] && [ "$proc" -gt 0 ] && echo true || echo false)" \
		"$mode" "$guard" "$proc" "$n" "$cgo"
}

# 结构化自检正文：设备/系统、Root、计步库读写、进程与耗电、电源、账本、标记与最近日志。
# 全部为本地只读探测，不写入系统计步库；供 diag 与 collect 共用。
diag_body() {
	day_snapshot   # 先取统一快照，后面各节与界面口径对照
	echo "== HyperTool 步数修改 自检  $(date '+%F %T %z') =="
	echo "版本: $(cat "$PROP" 2>/dev/null || echo unknown)  构建: $BUILD"

	echo
	echo "[设备与系统]"
	echo "厂商: $(getprop ro.product.manufacturer)   型号: $(getprop ro.product.marketname) $(getprop ro.product.model)"
	echo "系统: Android $(getprop ro.build.version.release)  SDK $(getprop ro.build.version.sdk)  系统增量: $(getprop ro.mi.os.version.incremental)"
	echo "内核: $(uname -r)  SELinux: $(getenforce 2>/dev/null)"
	echo "本地时间: $(date '+%F %T %z')  自动时间: $(settings get global auto_time 2>/dev/null)  自动时区: $(settings get global auto_time_zone 2>/dev/null)"

	echo
	echo "[Root 与写入通道]"
	if command -v ksud >/dev/null 2>&1; then echo "方案: KernelSU (ksud $(ksud -V 2>&1 | head -n 1))"
	elif command -v magisk >/dev/null 2>&1; then echo "方案: Magisk ($(magisk -v 2>&1 | head -n 1))"
	elif [ -d /data/adb/ap ]; then echo "方案: APatch"
	else echo "方案: 未识别"; fi
	echo "写入通道: 方式 $(cat "$TMP/su-way" 2>/dev/null || echo 未记录)  su: $(command -v su)"
	echo "运行状态摘要: $(cat "$TMP/status.desc" 2>/dev/null || echo 无)"

	echo
	echo "[系统计步库]"
	_day0=$(date -d "$DAY" +%s)
	_q=$(as_system "content query --user 0 --uri $URI --projection _id:_begin_time:_end_time:_steps --where '_begin_time>=${_day0}000 AND _begin_time<$(( _day0 + 86400 ))000'" 2>&1)
	case $_q in
		*Exception*|*Error*|*"Permission denied"*|*"not found"*)
			echo "以 system 身份读取: 失败 → $(printf '%s' "$_q" | head -n 2 | tr '\n' ' ' | cut -c1-200)" ;;
		*)
			_n=$(printf '%s\n' "$_q" | grep -c '_steps=')
			_sum=0
			for _v in $(printf '%s\n' "$_q" | grep -oE '_steps=[0-9]+' | cut -d= -f2); do _sum=$((_sum + _v)); done
			echo "以 system 身份读取: 正常，今日 $_n 条记录，逐条合计 $_sum 步"
			echo "界面今日总步数(统一快照): $SNAP_TOTAL 步（来源 $SNAP_SOURCE）— 与上列合计应一致；不一致说明查询被拦截或缓存未刷新"
			printf '%s\n' "$_q" | tail -n 1 | cut -c1-180 | sed 's/^/最新一条: /' ;;
	esac
	_rq=$(as_system "content query --user 0 --uri $URI --projection _id --where '_id<0'" 2>&1)
	case $_rq in
		*ACTIVITY_RECOGNITION*) echo "以 root 身份读取: 被拒（计步库要求身体活动权限，属正常；写入走 system 身份）" ;;
		*Exception*|*Error*|*"Permission denied"*) echo "以 root 身份读取: 异常 → $(printf '%s' "$_rq" | head -n 1 | cut -c1-160)" ;;
		*) echo "以 root 身份读取: 可用" ;;
	esac

	echo
	echo "[后台进程]"
	find_steps
	echo "计步进程: 数量=$NPID PID=$PIDS  steps.pid=$(cat "$TMP/steps.pid" 2>/dev/null)"
	echo "守护进程: $(service_alive && echo 运行中 || echo 未运行)"
	# cgroup 归属：判定是否已脱离管理器 App 的 cgroup（导致退出 WebUI 进程被回收的根因）
	_gp=; [ -f "$TMP/service_guard/pid" ] && read -r _gp < "$TMP/service_guard/pid" 2>/dev/null
	_sp=; [ -f "$TMP/steps.pid" ] && read -r _sp < "$TMP/steps.pid" 2>/dev/null
	echo "守护 cgroup: $([ -n "$_gp" ] && proc_cgroup "$_gp" || echo 无进程)"
	echo "计步 cgroup: $([ -n "$_sp" ] && proc_cgroup "$_sp" || echo 无进程)"
	if [ -s "$TMP/cgroup-escaped" ]; then
		echo "脱离 App cgroup: 已脱离（$(cat "$TMP/cgroup-escaped")）— 退出 WebUI 不会被回收"
	else
		echo "脱离 App cgroup: 未确认 — 若在 WebUI 手动拉起后退出即停摆，请点「重启全部进程」重建"
	fi
	echo "如需结束并重建全部进程: 配置页「运行控制 → 重启全部进程」（setsid 脱离会话 + 进程自身迁入系统 cgroup，不依赖管理器 App，不会被冻结）"
	_dup=$(ps -ef 2>/dev/null | grep -c '[S]TEPS\.sh')
	[ "${_dup:-0}" -gt 1 ] && echo "注意: 检测到 $_dup 个计步进程同时运行，建议重启手机"
	_sp=$(cat "$TMP/steps.pid" 2>/dev/null)
	case $_sp in
		''|*[!0-9]*) ;;
		*) if [ -r "/proc/$_sp/stat" ]; then
			set -- $(sed 's/^[0-9]* ([^)]*) //' "/proc/$_sp/stat")
			_cpu=$(( ${12} + ${13} + ${14} + ${15} ))
			read -r _up _x < /proc/uptime; _up=${_up%%.*}
			_run=$((_up - ${20} / 100)); [ "$_run" -lt 1 ] && _run=1
			echo "计步占用: 已运行 $((_run / 3600)) 小时 $(((_run % 3600) / 60)) 分，CPU $((_cpu / 100)).$((_cpu % 100 / 10)) 秒"
		fi ;;
	esac

	echo
	echo "[电源]"
	echo "电量: $(cat /sys/class/power_supply/battery/capacity 2>/dev/null)%  状态: $(cat /sys/class/power_supply/battery/status 2>/dev/null)"
	echo "省电模式: low_power=$(settings get global low_power 2>/dev/null)"

	echo
	echo "[息屏与写入间隔]"
	load_conf
	screen_state 2>/dev/null || :
	case "$SCREEN" in
		off) echo "当前屏幕: 熄灭（后台不写入，欠账累积，亮屏后一次性补写）" ;;
		on) echo "当前屏幕: 点亮" ;;
		*) echo "当前屏幕: 状态未知（按亮屏处理，不会误停写）" ;;
	esac
	echo "息屏标记: $([ -f "$TMP/screen-hold" ] && echo 累积中 || echo 无)"
	power_limits_nibu
	confv 每条间隔 60; _tick=$V
	echo "写入间隔: ${POWER_INTERVAL} 秒（后台多久醒一次）   每条间隔: ${_tick} 秒（每条代表多少秒，两者互不影响）"
	echo "息屏合并补写: $([ "$POWER_SCREEN_MERGE" = 1 ] && echo 开启 || echo 关闭)   息屏检查周期: ${POWER_SCREEN_POLL} 秒"
	echo "合并写入: $([ "$POWER_MERGE" = 1 ] && echo 开启 || echo 关闭)   单条记录最长覆盖: ${POWER_RECORD_MAX} 秒   休眠最多追溯: ${POWER_CATCHUP_MAX} 秒（$(( POWER_CATCHUP_MAX / 3600 )) 小时）"
	echo "说明: 息屏期间不产生任何计步库写入；最近日志出现「时光机补写」即表示亮屏后已一次性补回欠账。"
	echo "如出现「<<全部重启>>」日志，表示曾通过配置页以系统级方式重建守护与计步进程。"

	echo
	echo "[账本与配置]"
	day_snapshot
	echo "今日总步数: $SNAP_TOTAL 步 = 真实 $SNAP_REAL + 模块写入 $SNAP_ADDED"
	case $SNAP_SOURCE in
		system) echo "数据来源: 系统计步库（正常，含用户真实走路与模块写入）" ;;
		*) echo "数据来源: 降级到本地日志 —— 系统计步库读取失败，真实步数可能偏小且不会随走路变化，请检查上方 [系统计步库] 与 [Root 与写入通道]" ;;
	esac
	echo "今日模块写入: $SNAP_ADDED 步 / $SNAP_COUNT 条（唯一来源：补写账本）"
	echo "账本天数: $(ls -1 "$LEDGERD"/*.txt 2>/dev/null | wc -l)（账本是写入明细的唯一数据源；日志只记启动/停止/重启/息屏等事件，不再重复记写入）"
	_wk=$(sysweek 2>/dev/null) || _wk=
	if [ -n "$_wk" ]; then
		echo "七日历史总量: 系统计步库已读，$(printf '%s\n' "$_wk" | wc -l) 天有记录；曲线按「当日总量 − 当日写入」显示真实步数"
	else
		echo "七日历史总量: 系统计步库读取失败，历史真实步数按运行日志估算（可能偏低）"
	fi
	load_conf; plan; target_of; range_of
	confv 收尾方式 直接停止; echo "今日目标: $TARGET   活跃时段: $S–$E   收尾方式: $V"
	echo "停止标记: $(cat "$TMP/disabled" 2>/dev/null || echo 无)"

	echo
	echo "[标记文件]"
	ls -l "$TMP" 2>&1
	echo
	echo "[最近日志]"
	tail -n 15 "$LOG" 2>/dev/null
	echo
	echo "[运行错误与守护日志]"
	cat "$TMP/steps.err" 2>/dev/null
	tail -n 20 "$TMP/service.log" 2>/dev/null
}

case $1 in
	version) cat "$PROP" 2>/dev/null ;;
	stats) ledger_stats_nibu "$2" ;;
	undo) ledger_undo_nibu "$2" ;;
	recordlist) # 账本里有记录的日期（倒序）
		record_dates_json; printf '\n'
		;;
	records) # records [YYYY-MM-DD] → 该日账本逐条写入 + 汇总（单行 JSON）
		record_day_json "${2:-$DAY}"
		;;
	recordsboot) # 记录页首屏聚合：日期列表 + 当前日记录 + 最近日志，一次 ksu.exec 拿齐
		_rb_day=${2:-$DAY}
		case $_rb_day in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]) ;; *) _rb_day=$DAY ;; esac
		printf '{"dates":%s,"record":%s,"logs":"%s"}\n' \
			"$(record_dates_json)" "$(record_day_json "$_rb_day")" "$(recentlogs_b64 5)"
		;;
	get) status hot ;;
	config) config ;;
	save)
		shift
		for p in "$@"; do valid "${p%%=*}" && setval "${p%%=*}" "${p#*=}"; done
		poke
		status
		;;
	start|restart) launch ;;
	restartall) restartall ;;
	stop)
		echo manual > "$TMP/disabled"; : > "$TMP/stopping-exit"
		rm -f "$TMP/screen-hold" "$TMP/start-request" "$TMP/start-result" 2>/dev/null
		date +%s > "$TMP/last_run_time"
		total_of "$LOG"
		desc "当前步数: $STEP | 用户手动停止"
		tail -n 3 "$LOG" 2>/dev/null | grep -q '<<用户手动停止>>' || log "<<用户手动停止>>"
		kill_steps
		status
		;;
	addsteps)
		n=$2
		case $n in ''|*[!0-9]*) printf '{"error":"invalid_steps"}\n'; exit 2 ;; esac
		[ "$n" -ge 1 ] && [ "$n" -le 1000000 ] || { printf '{"error":"steps_out_of_range"}\n'; exit 2; }
		total_of "$LOG"
		if [ "$HAS" -eq 1 ]; then cur=$STEP
		elif SYS=$(sys "$(date -d "$DAY" +%s)"); then cur=$SYS
		else cur=0; fi
		_stamp=$(date +%s)
		if OUT=$(add "$n" "$_stamp"); then
			# 一键增加同样记入账本——账本是写入量唯一数据源，写入后 total_of 自动包含它
			ledger_add_nibu "$n" "$_stamp" 1
			snap_invalidate
			log "[一键增加] ${n} 步"
			desc "当前步数: $((cur+n)) | 手动增加: ${n}步"
			printf '{"steps":%s,"added":%s,"ok":true}\n' "$((cur+n))" "$n"
		else
			log "[一键增加失败] 增加步数:$n 原因:$OUT"
			printf '{"error":"insert_failed"}\n'
			exit 1
		fi
		;;
	weekstats) # 强制刷新时记录耗时到 tmp/week-timing.log，方便定位慢在哪
		if [ "$2" = force ] || [ "$2" = rebuild ]; then
			_t0=$(date +%s); week_json "$2"; _t1=$(date +%s)
			echo "$(date '+%F %T') weekstats $2 总耗时 $((_t1 - _t0))s 快照来源=$SNAP_SOURCE" >> "$TMP/week-timing.log" 2>/dev/null
			tail -n 20 "$TMP/week-timing.log" > "$TMP/week-timing.log.n" 2>/dev/null && mv -f "$TMP/week-timing.log.n" "$TMP/week-timing.log"
		else week_json "$2"; fi ;;
	boot) boot ;;
	today) today_json ;;
	loglist)
		printf '['
		first=1
		for f in $(ls -1t "$LOGD"/*.log 2>/dev/null); do
			n=${f##*/}
			case $n in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9].log) ;; *) continue ;; esac
			[ $first -eq 1 ] && first=0 || printf ','
			printf '"%s"' "$n"
		done
		printf ']\n'
		;;
	logread) # 倒序 + base64，避免多行输出被截断
		n=$2
		case $n in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9].log) ;; *) printf '\n'; exit 2 ;; esac
		[ -f "$LOGD/$n" ] || { printf '\n'; exit 0; }
		if command -v tac >/dev/null 2>&1; then
			tac "$LOGD/$n" | base64 | tr -d '\n'
		else
			sed '1!G;h;$!d' "$LOGD/$n" | base64 | tr -d '\n'
		fi
		printf '\n'
		;;
	recentlogs) # 跨日志文件最近 n 条（默认 5），base64 单行输出
		recentlogs_b64 "${2:-5}"; printf '\n'
		;;
	diag|diag64)
		{ diag_body; } > "$DIR/诊断信息.txt" 2>/dev/null
		if [ "$1" = diag ]; then cat "$DIR/诊断信息.txt"; else base64 < "$DIR/诊断信息.txt" | tr -d '\n'; printf '\n'; fi
		;;
	collect) # 导出完整诊断报告到 Download/拟步（设备明细、相关应用权限、计步库记录、自检）
		_stamp=$(date '+%Y%m%d-%H%M%S')
		# 优先导出到公共下载目录，方便在文件管理器里直接查看/分享；
		# 外部存储不可用时回退到模块数据目录，避免导出失败。
		_sd=/sdcard
		[ -d "$_sd/Download" ] || _sd=/storage/emulated/0
		_outdir=$_sd/Download/HyperTool
		if ! mkdir -p "$_outdir" 2>/dev/null || [ ! -w "$_outdir" ]; then
			_outdir=$DIR
			mkdir -p "$_outdir" 2>/dev/null
		fi
		_report=$_outdir/步数修改诊断报告_$_stamp.txt
		{
			echo "HyperTool 步数修改 诊断报告  生成于 $(date '+%F %T %z')"
			echo
			echo "========== 设备明细 =========="
			for _p in ro.product.marketname ro.product.model ro.product.device ro.build.fingerprint \
				ro.build.version.release ro.build.version.sdk ro.build.version.security_patch \
				ro.mi.os.version.incremental persist.sys.timezone ro.product.cpu.abi; do
				echo "$_p=$(getprop $_p)"
			done
			echo "uptime=$(cut -d' ' -f1 /proc/uptime)s"
			echo
			echo "========== 相关应用与身体活动权限 =========="
			for _pkg in com.tencent.mm com.eg.android.AlipayGphone com.mi.health; do
				_d=$(dumpsys package $_pkg 2>/dev/null)
				[ -z "$_d" ] && { echo "$_pkg 未安装"; continue; }
				_v=$(printf '%s' "$_d" | grep -m1 versionName= | tr -d ' ')
				_ar=$(printf '%s' "$_d" | grep -m1 'ACTIVITY_RECOGNITION: granted=' | grep -o 'granted=[a-z]*')
				[ -z "$_ar" ] && _ar=未记录
				echo "$_pkg $_v 身体活动权限:$_ar"
			done
			echo
			echo "========== 系统计步库今日记录（最近 40 条） =========="
			as_system "content query --user 0 --uri $URI --projection _id:_begin_time:_end_time:_mode:_steps --where '_begin_time>=$(date -d "$DAY" +%s)000'" 2>&1 | tail -n 40
			echo
			echo "========== 自检 =========="
			diag_body
			echo
			echo "========== 报告结束 =========="
		} > "$_report" 2>/dev/null
		if [ -s "$_report" ]; then
			chmod 644 "$_report" 2>/dev/null
			printf '{"ok":true,"path":"%s"}\n' "$_report"
		else
			printf '{"ok":false,"error":"写入失败"}\n'
		fi
		;;
	*) echo "usage: webui.sh {boot|get|config|today|save|start|stop|restart|restartall|addsteps <n>|weekstats [force|rebuild]|stats [days]|undo [steps]|recordlist|records [date]|loglist|logread <file>|recentlogs [n]|recordsboot [date]|diag|diag64|collect|version|updatecheck}"; exit 1 ;;
esac
