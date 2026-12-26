#!/system/bin/sh
# 拟步 · 核心库（融合公共函数与全部引擎；由 nibu_run.sh / service.sh / nibu_web.sh 载入）
# 调用方先设置 MODDIR=<模块根>/Script ，再 . "$MODDIR/nibu.sh"
# 约定变量：DAY 日期  WD 星期(1-7)  LOG 当天日志路径

MODDIR=${MODDIR:-${0%/*}}
MODPATH=${MODDIR%/Script}
TMP=$MODDIR/tmp
PROP=$MODPATH/.version
DIR=/data/adb/hypertool/step_modifier/data
CONF=$DIR/step_modifier.conf
DEF_CONF=$MODDIR/step_modifier.conf
LOGD=$DIR/运行日志
URI=content://com.miui.providers.steps/item
# 构建标记：诊断信息里会打印，用来区分“同一个版本号下的不同构建”
BUILD=1.0.24-r1
# 内部打包序号：1

NL='
'
CR=$(printf '\r')

[ -d "$TMP" ] || mkdir -p "$TMP" 2>/dev/null

# ===== 引擎实现（已融合进本核心库，不再依赖外部引擎文件）=====

# ==================== pace_nibu.sh ====================
# 权重表修订：3
# 拟步 · 配速引擎
# 已并入本核心库，仅声明函数；载入本身无副作用。
# 依赖本核心库的 confv / num / rnd 等取值helper。
# 职责：给定待补总量，结合时段密度系数，算出下一条写多少步。
# 密度系数让作息不同的时段有各自的写入节奏，避免全天一个速率平铺。

W_CURVE=

# 24 段密度系数（对应 0…23 点），数值为相对倍率基准。
# 三种作息各存成一行逗号分隔的序列，取用时按小时序号截取对应字段。
_wtab_uniform='100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100,100'
_wtab_work='8,5,5,5,5,12,45,180,200,70,45,40,110,95,45,45,55,70,175,195,120,85,45,20'
_wtab_night='10,5,5,5,5,12,30,55,70,65,60,65,85,75,65,70,90,130,200,280,210,110,55,25'

# 曲线切换时才执行一次：把逗号序列拆进 W_0…W_23 的固定槽位。
# 放入槽位后，取值就是一次变量展开，热路径里无需再做任何拆分或循环。
pace_weights_nibu() {
	W_CURVE=$1
	case $W_CURVE in
		均匀) W_TAB=$_wtab_uniform ;;
		上班) W_TAB=$_wtab_work ;;
		夜跑) W_TAB=$_wtab_night ;;
	esac
	IFS=,; set -- $W_TAB; unset IFS
	W_I=0
	while [ $# -gt 0 ]; do
		eval "W_$W_I=$1"
		shift; W_I=$((W_I + 1))
	done
}

# 取某小时的密度系数，越界按 100 处理。
# 直接展开对应槽位，单次查表、无循环无外部进程。
pace_weight_nibu() {
	_wh=$1
	[ "$_wh" -ge 0 ] && [ "$_wh" -lt 24 ] || { W_V=100; return 0; }
	eval "W_V=\${W_$_wh:-100}"
}

# pace_tick_nibu <当前总量> <目标> <当前分钟> <结束分钟> <每条秒数>
# 返回 R：这一条应补的步数；R=0 表示目标已达成。
pace_tick_nibu() {
	_cur=$1; _target=$2; _min=$3; _me=$4; _sec=$5
	_remain=$((_target - _cur))
	if [ "$_remain" -le 0 ]; then R=0; return 0; fi
	[ "$_sec" -gt 0 ] || _sec=60

	confv 活动曲线 均匀; _curve=$V
	[ "$_curve" = "$W_CURVE" ] || pace_weights_nibu "$_curve"
	num 单条步频上限 130; _cadence=$V
	[ "$_cadence" -lt 10 ] && _cadence=10
	confv 收尾方式; _fill=$V
	num 渐进补齐时长 60; _fw=$V
	[ "$_fw" -lt 5 ] && _fw=5

	_h=$((_min / 60)); _eh=$((_me / 60))
	[ "$_eh" -gt 23 ] && _eh=23
	[ "$_eh" -lt "$_h" ] && _eh=$_h

	# 统计当前到结束这段的系数均值，作为归一基准
	_ws=0; _cnt=0; _hi=$_h
	while [ "$_hi" -le "$_eh" ]; do
		pace_weight_nibu "$_hi"
		_ws=$((_ws + W_V)); _cnt=$((_cnt + 1))
		_hi=$((_hi + 1))
	done
	[ "$_cnt" -gt 0 ] || _cnt=1
	_avg=$((_ws / _cnt)); [ "$_avg" -lt 1 ] && _avg=1
	pace_weight_nibu "$_h"

	_remsec=$(( (_me - _min) * 60 ))
	[ "$_remsec" -lt "$_sec" ] && _remsec=$_sec
	_ticks=$((_remsec / _sec)); [ "$_ticks" -lt 1 ] && _ticks=1

	_base=$((_remain / _ticks))
	# 渐进补齐：临近结束时抛开时段系数，按剩余量 / 剩余条数直接补齐
	if [ "$_fill" = 渐进补齐 ] && [ $((_me - _min)) -le "$_fw" ]; then
		_base=$((_remain / _ticks + 1))
	else
		_base=$((_base * W_V / _avg))
	fi

	# 单条步频封顶：步/分钟 × 每条秒数 / 60
	_cap=$((_cadence * _sec / 60))
	[ "$_cap" -lt 1 ] && _cap=1
	[ "$_base" -gt "$_cap" ] && _base=$_cap
	[ "$_base" -lt 1 ] && _base=1

	# 轻微浮动，避免每条数值雷同
	rnd 88 112
	R=$((_base * R / 100))
	[ "$R" -lt 1 ] && R=1
	return 0
}

# 配速模式归一：自动 / 倍数 / 手动（手动即原有的随机或固定步数）
pace_mode_nibu() {
	confv 配速模式 手动
	case $V in
		自动|auto|智能) PACE_MODE=auto ;;
		倍数|倍数跟随|倍数模式|follow|multiple) PACE_MODE=follow ;;
		*) PACE_MODE=manual ;;
	esac
}

# ---------- 倍数跟随 ----------
# 系统库总量 = 真实走路 + 模块写入，账本只记模块写入这部分。
#   真实量 REAL = 总量 − 账本写入。
#   想让总量放大到 REAL×倍数，模块需补 WANT = REAL×(倍数−1)，再减掉已写的差额。
#   写一笔就同时进系统库和账本，REAL 不受自己影响，不会滚雪球。
#   REAL=0 时 WANT=0，不补写（纯跟随，无保底）。
#
# follow_apply_nibu <真实量> <倍数> <账本已写> <当前时间戳> <摊开秒>
#   → FOLLOW_NEED 待补差额 / FOLLOW_WROTE 实际写入 / FOLLOW_ERR 失败标志
follow_apply_nibu() {
	local real=$1 m=$2 added=$3 now=$4 sec=$5
	local want need cap n per part stamp left i wrote=0 err=0 OUT
	want=$(( real * (m - 1) ))
	need=$(( want - added ))
	FOLLOW_NEED=$need; FOLLOW_WROTE=0; FOLLOW_ERR=0
	[ "$need" -le 0 ] && return 0
	confv 单条步频上限 130; cap=$V
	case $cap in ''|*[!0-9]*) cap=130 ;; esac
	[ "$cap" -lt 1 ] && cap=130
	[ "$cap" -gt 500 ] && cap=500
	# 拆成多条写入，时间戳摊在最近的一段窗口，避免一条超大记录被风控
	n=$(( (need + cap - 1) / cap ))
	per=$(( (need + n - 1) / n ))
	[ "$per" -lt 1 ] && per=1
	left=$need; i=1
	while [ "$left" -gt 0 ]; do
		part=$per; [ "$left" -lt "$part" ] && part=$left
		stamp=$(( now - (n - i) * sec )); [ "$stamp" -gt "$now" ] && stamp=$now
		[ "$stamp" -lt 1 ] && stamp=$now
		if OUT=$(add "$part" "$stamp"); then
			ledger_add_nibu "$part" "$stamp" "$sec"
			wrote=$(( wrote + part )); left=$(( left - part )); i=$(( i + 1 ))
		else
			err=1; break
		fi
	done
	FOLLOW_WROTE=$wrote; FOLLOW_ERR=$err
	return 0
}

# ==================== agenda_nibu.sh ====================
# 拟步 · 作息计划引擎
# 已并入本核心库，只定义函数。依赖 CFG / confv / num / on / hhmm / tomin。

# agenda_special_nibu <星期(1=周一 … 7=周日)>
# 返回 0 表示今天使用「独立计划」（配置里以「周末…」开头的那组参数）。
# 默认 06：0=周日、6=周六；可填任意数字串，例如 135 表示周一/周三/周五。
agenda_special_nibu() {
	_wd=$1
	confv 独立计划星期 06; _days=$V
	case $_days in ''|*[!0-6]*) _days=06 ;; esac
	[ "$_wd" = 7 ] && _wd=0
	case $_days in *"$_wd"*) return 0 ;; esac
	return 1
}

# agenda_break_nibu <当前分钟> → 0=处于午休暂停，1=不在午休
# 命中时同时给出 BREAK_S / BREAK_E，供状态栏显示。
agenda_break_nibu() {
	confv 午休暂停
	case $V in 开启|是|开|on|1) ;; *) return 1 ;; esac
	confv 午休开始时间; _bs=$V
	confv 午休结束时间; _be=$V
	hhmm "$_bs" || return 1
	hhmm "$_be" || return 1
	tomin "$_bs"; _bms=$T
	tomin "$_be"; _bme=$T
	[ "$_bms" -lt "$_bme" ] || return 1
	if [ "$1" -ge "$_bms" ] && [ "$1" -lt "$_bme" ]; then
		BREAK_S=$_bs; BREAK_E=$_be
		return 0
	fi
	return 1
}

# 作息摘要（状态页/统计页使用）
agenda_summary_nibu() {
	confv 活跃开始时间; AGENDA_S=$V
	confv 活跃结束时间; AGENDA_E=$V
	confv 午休暂停
	case $V in 开启|是|开|on|1)
		confv 午休开始时间; AGENDA_BS=$V
		confv 午休结束时间; AGENDA_BE=$V ;;
		*) AGENDA_BS=; AGENDA_BE= ;;
	esac
	confv 独立计划星期 06; AGENDA_DAYS=$V
}

# ==================== power_nibu.sh ====================
# 拟步 · 省电与写入策略引擎
# 已并入本核心库，只定义函数。依赖 CFG / confv / num / on。

# 读取省电参数 → POWER_CATCHUP_MAX / POWER_RECORD_MAX / POWER_INTERVAL /
#                 POWER_SCREEN_POLL / POWER_MERGE / POWER_SCREEN_MERGE
# 「写入间隔」是后台真正睡多久（默认 60 秒）：屏幕亮着时每周期补写一次，
# 息屏时由 STEPS_nibu.sh 完全停写、只按「息屏检查周期」醒来看屏幕，亮屏后一次性补回欠账。
# 条（每条间隔，单位秒）只决定每条步数与欠账条数，两者分离后总量不受唤醒频率影响。
power_limits_nibu() {
	num 休眠最多追溯 7200; POWER_CATCHUP_MAX=$V
	[ "$POWER_CATCHUP_MAX" -lt 300 ] && POWER_CATCHUP_MAX=300
	[ "$POWER_CATCHUP_MAX" -gt 86400 ] && POWER_CATCHUP_MAX=86400
	num 单条记录最长覆盖 600; POWER_RECORD_MAX=$V
	[ "$POWER_RECORD_MAX" -lt 60 ] && POWER_RECORD_MAX=60
	num 写入间隔 60; POWER_INTERVAL=$V
	[ "$POWER_INTERVAL" -lt 5 ] && POWER_INTERVAL=5
	[ "$POWER_INTERVAL" -gt 21600 ] && POWER_INTERVAL=21600
	num 息屏检查周期 60; POWER_SCREEN_POLL=$V
	[ "$POWER_SCREEN_POLL" -lt 15 ] && POWER_SCREEN_POLL=15
	[ "$POWER_SCREEN_POLL" -gt "$POWER_INTERVAL" ] && POWER_SCREEN_POLL=$POWER_INTERVAL
	confv 合并写入
	case $V in 开启|是|开|on|1) POWER_MERGE=1 ;; *) POWER_MERGE=0 ;; esac
	confv 息屏合并补写
	case $V in 关闭|否|关|off|0) POWER_SCREEN_MERGE=0 ;; *) POWER_SCREEN_MERGE=1 ;; esac
}

# power_merge_nibu <欠账条数> <每条秒数> → LOOPS / MULT / TS / ALOOPS
# 合并写入：把欠账的 N 条压成少量长记录（每条覆盖 MULT 条、步数为 MULT 条之和），
# 总量不变、写入次数更少更省电。只要欠账超过 1 条就合并，不再要求「超过 60 条」——
# 旧阈值配合每分钟唤醒时永远命中不了，合并写入等于没开。
power_merge_nibu() {
	ALOOPS=$1; SEC=$2
	LOOPS=$ALOOPS; MULT=1; TS=$SEC
	[ "$ALOOPS" -gt 0 ] || return 0
	power_limits_nibu
	[ "$POWER_MERGE" = 1 ] || return 0
	[ "$ALOOPS" -gt 1 ] || return 0

	# 一条记录最多覆盖 RECORD_MAX 秒；粒度取「写入间隔」与 RECORD_MAX 的较小值
	_maxm=$((POWER_RECORD_MAX / SEC))
	[ "$_maxm" -lt 1 ] && _maxm=1
	_gran=$((POWER_INTERVAL / SEC))
	[ "$_gran" -lt 1 ] && _gran=1
	[ "$_gran" -gt "$_maxm" ] && _gran=$_maxm
	MULT=$_gran
	[ "$MULT" -gt "$ALOOPS" ] && MULT=$ALOOPS
	[ "$MULT" -lt 1 ] && MULT=1
	LOOPS=$(( (ALOOPS + MULT - 1) / MULT ))
	[ "$LOOPS" -lt 1 ] && LOOPS=1
	TS=$((SEC * MULT))
}

# power_lowbat_nibu → 0 表示需要暂停，并给出 POWER_WHY
power_lowbat_nibu() {
	confv 低电量暂停
	case $V in 开启|是|开|on|1) ;; *) return 1 ;; esac
	num 低电量阈值 15; _th=$V
	[ "$_th" -lt 1 ] && _th=1
	[ "$_th" -gt 90 ] && _th=90

	_cap=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null) || return 1
	case $_cap in ''|*[!0-9]*) return 1 ;; esac
	[ "$_cap" -lt "$_th" ] || return 1

	_st=$(cat /sys/class/power_supply/battery/status 2>/dev/null)
	case $_st in
		*'Not charging'*|*'Discharging'*|*'discharging'*) ;;
		*Charging*|*Full*|*charging*|*full*) return 1 ;;
	esac
	POWER_WHY="电量 ${_cap}% 低于 ${_th}% 且未充电"
	return 0
}

# power_finish_mode_nibu → POWER_FM = off / instant / ramp
# 「收尾方式」是活跃结束时间的唯一入口：直接停止 / 瞬间补齐 / 渐进补齐。
# 旧的独立开关已移除，不再做双入口兼容；留空或无法识别时退回「直接停止」。
power_finish_mode_nibu() {
	confv 收尾方式; _fm=$V
	case $_fm in
		瞬间补齐|instant) POWER_FM=instant ;;
		渐进补齐|ramp) POWER_FM=ramp ;;
		*) POWER_FM=off ;;
	esac
}

# ==================== ledger_nibu.sh ====================
# 拟步 · 补写账本与统计引擎
# 已并入本核心库，只定义函数。
# 账本按天存放：每行「时间 步数 起始秒 结束秒」，只记录由本模块写入的记录，
# 因此可以精确撤销，也能把「真实步数」和「模块补写」分开统计。

LEDGERD=$DIR/补写账本

ledger_ready_nibu() { mkdir -p "$LEDGERD" 2>/dev/null; }

# ledger_add_nibu <步数> <结束时间戳(秒)> <覆盖秒数>
ledger_add_nibu() {
	ledger_ready_nibu
	_n=$1; _e=$2
	_b=$((_e - 1))
	[ "$_b" -lt 0 ] && _b=0
	printf '%s %s %s %s\n' "$(date '+%H:%M:%S')" "$_n" "$_b" "$_e" >> "$LEDGERD/$DAY.txt"
}

# ledger_day_nibu <YYYY-MM-DD> → LEDGER_ADDED / LEDGER_COUNT
ledger_day_nibu() {
	LEDGER_ADDED=0; LEDGER_COUNT=0; LEDGER_LAST=
	_f=$LEDGERD/$1.txt
	[ -s "$_f" ] || return 0
	while IFS= read -r _l; do
		set -- $_l
		case $2 in ''|*[!0-9]*) continue ;; esac
		LEDGER_ADDED=$((LEDGER_ADDED + $2))
		LEDGER_COUNT=$((LEDGER_COUNT + 1))
		LEDGER_LAST=$1
	done < "$_f"
}

# 某天模块写入总量：账本优先；账本缺失（老日志 / 只保留今天的账本）时，
# 从当天运行日志的「增加步数」明细重建，避免历史真实步数被算成「全部步数」。
# → WEEK_ADDED
week_added_nibu() {
	WEEK_ADDED=0
	ledger_day_nibu "$1"
	WEEK_ADDED=$LEDGER_ADDED
	[ "$WEEK_ADDED" -gt 0 ] && return 0
	local lf=$LOGD/$1.log n
	[ -f "$lf" ] || return 0
	for n in $(grep '增加步数:' "$lf" | sed -n 's/.*增加步数:\([0-9][0-9]*\).*/\1/p'); do
		WEEK_ADDED=$((WEEK_ADDED + n))
	done
}

# 历史日期无账本时，从运行日志重建逐条写入明细，供记录页展示
# → WEEK_RECORDS_JSON / WEEK_ADDED / WEEK_COUNT
week_log_records_nibu() {
	WEEK_RECORDS_JSON=; WEEK_ADDED=0; WEEK_COUNT=0
	local lf=$LOGD/$1.log tmp=$TMP/week-rec.$$ tm s
	[ -f "$lf" ] || return 0
	grep '增加步数:' "$lf" | sed -n 's/^\([0-9][0-9]:[0-9][0-9]:[0-9][0-9]\): .*增加步数:\([0-9][0-9]*\).*/\1 \2/p' > "$tmp" 2>/dev/null
	while IFS=' ' read -r tm s; do
		case $s in ''|*[!0-9]*) continue ;; esac
		[ "$s" -gt 0 ] || continue
		[ -n "$WEEK_RECORDS_JSON" ] && WEEK_RECORDS_JSON="$WEEK_RECORDS_JSON,"
		WEEK_RECORDS_JSON="$WEEK_RECORDS_JSON{\"time\":\"$tm\",\"steps\":$s,\"span\":1}"
		WEEK_ADDED=$((WEEK_ADDED + s)); WEEK_COUNT=$((WEEK_COUNT + 1))
	done < "$tmp"
	rm -f "$tmp"
}

# 撤销今日补写 [步数]
#   不传 / 0 / all = 撤销全部；正整数 = 从最新记录往前逐条撤销，累计达到该步数为止。
#   按账本逐条精确删除系统记录；删除成功的行移出账本并备份到 .undone，
#   删除失败的行留在账本里，下次仍可重试。返回实际撤销步数与剩余可撤销步数。
ledger_undo_nibu() {
	_want=${1:-0}
	case $_want in
		''|all|0) _want=0 ;;
		*[!0-9]*) printf '{"ok":false,"error":"invalid_steps","removed":0,"steps":0,"left":0}\n'; return 2 ;;
	esac

	ledger_day_nibu "$DAY"
	_total=$LEDGER_ADDED; _cnt=$LEDGER_COUNT
	[ "$_cnt" -gt 0 ] || { printf '{"ok":true,"removed":0,"steps":0,"left":0}\n'; return 0; }
	[ "$_want" -gt "$_total" ] && _want=$_total
	_f=$LEDGERD/$DAY.txt
	_t=$LEDGERD/.undo.$$
	_rev=$_t.rev; _sel=$_t.sel; _keep=$_t.keep
	_batch=$_t.batch; _done=$_t.done; _failf=$_t.fail

	_rev_file() {
		if command -v tac >/dev/null 2>&1; then tac "$1" 2>/dev/null
		else sed '1!G;h;$!d' "$1" 2>/dev/null; fi
	}

	# 倒序挑出本次要撤销的行（最新优先），其余行保留
	_rev_file "$_f" > "$_rev"
	: > "$_sel"; : > "$_keep"
	_acc=0; _nsel=0
	while IFS= read -r _l; do
		set -- $_l
		case $2 in ''|*[!0-9]*) printf '%s\n' "$_l" >> "$_keep"; continue ;; esac
		if [ "$_want" -eq 0 ] || [ "$_acc" -lt "$_want" ]; then
			printf '%s\n' "$_l" >> "$_sel"
			_acc=$((_acc + $2)); _nsel=$((_nsel + 1))
		else
			printf '%s\n' "$_l" >> "$_keep"
		fi
	done < "$_rev"
	[ "$_nsel" -gt 0 ] || {
		rm -f "$_t"*
		printf '{"ok":true,"removed":0,"steps":0,"left":%s}\n' "$_total"
		return 0
	}

	# 分批提交删除；每批整批成功才算撤销，失败批的行原样保留
	_where=; _k=0; _ok=0; _fail=0; _steps=0
	: > "$_batch"; : > "$_done"; : > "$_failf"
	_flush() {
		[ -s "$_batch" ] || return 0
		_out=$(as_system "content delete --user 0 --uri $URI --where \"$_where\"")
		_rc=$?
		if failed "$_out" "$_rc"; then
			cat "$_batch" >> "$_failf"; _fail=$((_fail + _k))
		else
			cat "$_batch" >> "$_done"; _ok=$((_ok + _k))
			while IFS= read -r _bl; do
				set -- $_bl
				case $2 in ''|*[!0-9]*) ;; *) _steps=$((_steps + $2)) ;; esac
			done < "$_batch"
		fi
		_where=; _k=0; : > "$_batch"
	}
	while IFS= read -r _l; do
		set -- $_l
		_b=$3; _e=$4; _s=$2
		case $_b$_e in ''|*[!0-9]*) continue ;; esac
		_c="(_begin_time='${_b}000' AND _end_time='${_e}000' AND _steps=$_s)"
		[ -n "$_where" ] && _where="$_where OR $_c" || _where=$_c
		printf '%s\n' "$_l" >> "$_batch"
		_k=$((_k + 1))
		[ "$_k" -ge 30 ] && _flush
	done < "$_sel"
	_flush

	# 重写账本（保留行 + 删除失败行，恢复时间正序），成功撤销的行备份到 .undone
	if [ -s "$_keep" ] || [ -s "$_failf" ]; then
		cat "$_keep" "$_failf" > "$_t.new"
		_rev_file "$_t.new" > "$_f"
	else
		: > "$_f"
	fi
	[ -s "$_done" ] && cat "$_done" >> "$_f.undone"

	# 账本是写入量的唯一数据源：撤销后账本已重写，total_of/base_of 派生出的 STEP
	# 会自动回退（base 不变、账本累计减少），无需再往日志写「预估总计校准」行。
	# 这里只让今日快照立即失效，界面下次读取即为撤销后的新数字。
	[ "$_steps" -gt 0 ] && snap_invalidate
	rm -f "$_t"*

	ledger_day_nibu "$DAY"
	_left=$LEDGER_ADDED
	if [ "$_fail" -eq 0 ]; then
		log "撤销今日补写 ${_steps} 步（${_ok} 条）"
		printf '{"ok":true,"removed":%s,"steps":%s,"left":%s}\n' "$_ok" "$_steps" "$_left"
	else
		log "[撤销部分失败] 成功 ${_steps} 步（${_ok} 条），失败 ${_fail} 条保留在账本"
		printf '{"ok":false,"removed":%s,"steps":%s,"left":%s}\n' "$_ok" "$_steps" "$_left"
	fi
}

# 清理过期账本，保留最近 N 天
ledger_purge_nibu() {
	num 账本保留天数 30; _keep=$V
	[ "$_keep" -lt 1 ] && _keep=1
	[ -d "$LEDGERD" ] || return 0
	_i=0
	for _f in $(ls -1 "$LEDGERD"/*.txt 2>/dev/null | sort -r); do
		_i=$((_i + 1))
		[ "$_i" -gt "$_keep" ] && rm -f "$_f" "$_f.undone" 2>/dev/null
	done
}

# ledger_stats_nibu [天数] → 单行 JSON
# 今日步数统一取自 day_snapshot（与首页/记录页/曲线同源），不再独立查系统计步库。
# 历史日期结果按天缓存，避免每次打开界面都重复扫描几十个日志文件；界面只消费 today。
ledger_stats_nibu() {
	_days=${1:-30}
	case $_days in ''|*[!0-9]*) _days=30 ;; esac
	[ "$_days" -gt 90 ] && _days=90
	[ "$_days" -lt 7 ] && _days=7

	RO=1
	load_conf; plan; target_of
	_goal=$TARGET
	num 步幅厘米 70; _stride=$V
	[ "$_stride" -lt 30 ] && _stride=30
	num 体重千克 60; _weight=$V
	[ "$_weight" -lt 20 ] && _weight=20

	day_snapshot
	_today=$SNAP_TOTAL; _added=$SNAP_ADDED; _real=$SNAP_REAL
	_dist10=$((_today * _stride / 10000))
	_kcal=$((_today * _weight / 2000))

	_now=$(date +%s)
	_cache=$TMP/day-stats.cache
	_WEEKSYS=$(sysweek 2>/dev/null) || _WEEKSYS=
	_out=; _i=$((_days - 1))
	while [ "$_i" -ge 0 ]; do
		_d=$(date -d "@$((_now - _i * 86400))" +%F)
		if [ "$_d" = "$DAY" ]; then
			_tot=$_today; _add=$_added; _r=$_real
		else
			_cached=
			set -- $(grep "^$_d " "$_cache" 2>/dev/null | tail -n 1)
			[ -n "$1" ] && _cached="$2 $3 $4"
			if [ -n "$_cached" ]; then
				set -- $_cached; _tot=$1; _add=$2; _r=$3
			else
				# 历史总量优先系统计步库该日总量；写入量账本优先、缺失时从日志重建，
				# 与七日曲线历史点保持同一口径（不再把全部步数当作真实步数）。
				_tot=
				if [ -n "$_WEEKSYS" ]; then
					_wl=$(printf '%s\n' "$_WEEKSYS" | grep "^$_d " | tail -n 1)
					[ -n "$_wl" ] && { set -- $_wl; _tot=${2:-}; }
				fi
				case $_tot in ''|*[!0-9]*) _tot= ;; esac
				[ -n "$_tot" ] || { total_of "$LOGD/$_d.log"; _tot=$STEP; }
				case $_tot in ''|*[!0-9]*) _tot=0 ;; esac
				week_added_nibu "$_d"; _add=$WEEK_ADDED
				[ "$_tot" -lt "$_add" ] && _tot=$_add
				_r=$((_tot - _add)); [ "$_r" -lt 0 ] && _r=0
				_tot=$((_r + _add))
				grep -v "^$_d " "$_cache" > "$_cache.n" 2>/dev/null
				mv -f "$_cache.n" "$_cache" 2>/dev/null
				printf '%s %s %s %s\n' "$_d" "$_tot" "$_add" "$_r" >> "$_cache"
			fi
		fi
		[ -n "$_out" ] && _out="$_out,"
		_out="$_out{\"date\":\"$_d\",\"total\":$_tot,\"added\":$_add,\"real\":$_r}"
		_i=$((_i - 1))
	done
	[ -f "$_cache" ] && { tail -n 90 "$_cache" > "$_cache.n" && mv -f "$_cache.n" "$_cache"; }

	printf '{"today":{"steps":%s,"added":%s,"real":%s,"target":%s,"distance":%s,"calories":%s},"days":[%s],"weeks":[]}\n' \
		"$_today" "$_added" "$_real" "$_goal" "$_dist10" "$_kcal" "$_out"
	ledger_purge_nibu
}

# 引擎文件万一缺失，用等价的空实现兜底：主循环照常运行，自动退回经典行为
command -v pace_mode_nibu >/dev/null 2>&1 || pace_mode_nibu() { PACE_MODE=manual; }
command -v pace_tick_nibu >/dev/null 2>&1 || pace_tick_nibu() { R=0; }
command -v agenda_special_nibu >/dev/null 2>&1 || agenda_special_nibu() { case $1 in 6|7) return 0 ;; *) return 1 ;; esac; }
command -v agenda_break_nibu >/dev/null 2>&1 || agenda_break_nibu() { return 1; }
command -v power_lowbat_nibu >/dev/null 2>&1 || power_lowbat_nibu() { return 1; }
command -v power_limits_nibu >/dev/null 2>&1 || power_limits_nibu() { POWER_CATCHUP_MAX=7200; POWER_RECORD_MAX=600; POWER_MERGE=0; POWER_INTERVAL=60; }
command -v power_merge_nibu >/dev/null 2>&1 || power_merge_nibu() { ALOOPS=$1; SEC=$2; LOOPS=$ALOOPS; MULT=1; TS=$SEC; }
command -v power_finish_mode_nibu >/dev/null 2>&1 || power_finish_mode_nibu() { POWER_FM=off; }
command -v ledger_add_nibu >/dev/null 2>&1 || ledger_add_nibu() { :; }
command -v ledger_day_nibu >/dev/null 2>&1 || ledger_day_nibu() { LEDGER_ADDED=0; LEDGER_COUNT=0; }
command -v ledger_stats_nibu >/dev/null 2>&1 || ledger_stats_nibu() { printf '{"today":{},"days":[],"weeks":[]}\n'; }
command -v ledger_undo_nibu >/dev/null 2>&1 || ledger_undo_nibu() { printf '{"ok":false,"removed":0,"steps":0}\n'; }
command -v week_added_nibu >/dev/null 2>&1 || week_added_nibu() { WEEK_ADDED=0; }
command -v week_log_records_nibu >/dev/null 2>&1 || week_log_records_nibu() { WEEK_RECORDS_JSON=; WEEK_ADDED=0; WEEK_COUNT=0; }

# ksud 探测一次并缓存
if command -v ksud >/dev/null 2>&1; then _KSUD=1; else _KSUD=0; fi

# ---------- 配置 ----------
# 整份配置读入变量 CFG，每行前后带换行；之后取值不再起子进程
load_conf() {
	CFG=$NL
	[ -f "$CONF" ] || return 0
	local line
	while IFS= read -r line || [ -n "$line" ]; do
		line=${line%$CR}
		case $line in ''|'#'*) continue ;; *=*) CFG="$CFG$line$NL" ;; esac
	done < "$CONF"
}

# confv <键> [默认值] → V
confv() {
	local v=${CFG#*$NL"$1"=}
	if [ "$v" = "$CFG" ]; then V=${2-}; else V=${v%%$NL*}; fi
}

# 明确为“开”才为真
on() { confv "$1"; case $V in 是|开|开启|启用|保留|y|Y|yes|YES|运行) return 0 ;; *) return 1 ;; esac; }
# 明确为“关”才为真（配置读不到/留空时不当作关闭，避免误停运、误删日志）
isno() { confv "$1"; case $V in 否|关|关闭|禁用|不运行|不保留|n|N|no|NO) return 0 ;; *) return 1 ;; esac; }
# 取正整数 → V，非法用默认值
num() { confv "$1" "$2"; case $V in ''|*[!0-9]*) V=${2-0} ;; esac; }

# ---------- 通用 ----------
# 随机数 [lo,hi] → R
rnd() {
	local lo=$1 hi=$2
	[ "$lo" -le "$hi" ] || { local t=$lo; lo=$hi; hi=$t; }
	R=$(( ${RANDOM:-$(date +%s)} % (hi - lo + 1) + lo ))
}

# 更新模块描述：KernelSU 用 override.description，Magisk 改 module.prop；内容未变不重复写
# - ksud 靠环境变量 KSU_MODULE 判断“当前是哪个模块”。开机脚本里有，但 WebUI 的 exec、
#   以及部分 KernelSU-Next 版本的脚本环境里没有，所以这里显式带上模块 id
# - ksud 不支持/调用失败（旧版 Next 没有 module config）时，回退为直接改 module.prop
desc() {
	[ "$1" = "$_DESC" ] && return 0
	_DESC=$1
	printf '%s
' "$1" > "$TMP/status.desc" 2>/dev/null
}

log() { printf '%s: %s\n' "$(date '+%T')" "$1" >> "${2:-$LOG}"; }

# ---------- 统一写入统计：账本是唯一的「模块写入」数据源 ----------
# 账本每行「时间 步数 起始秒 结束秒」，按天存放。日志已降级为纯事件记录，不再写
# 「实际总步数/增加步数/预估总计」这类与账本重复的写入明细。所有需要「累计写入」
# 的地方（主循环 STEP、撤销校准、最后写入时间、今日统计）统一从账本派生。
#
# STEP 语义与旧版「预估总计」完全一致 = 当日写入前的真实基准 + 账本累计写入。
# 真实基准 base 存于 $TMP/day-base.cache（格式「日期 基准」按天缓存，跨日首次查询一次）：
#   base = 当日系统库总量 − 当日账本累计写入（即模块介入前的真实步数）
#   STEP = base + 账本累计写入
# 这样撤销（账本减少）后 STEP 自动回退、一键增加（账本增多）后自动前进，无需再往日志
# 写「校准」行；且账本写入多少，STEP 就精确累计多少，与系统库的走路增量互不干扰。
#
# total_of [日期日志路径] → HAS STEP WT
#   兼容旧调用：参数只用来推断「日期」（取文件名 YYYY-MM-DD），不再读取日志内容。
#   数据来自账本 + 当日基准（跨日首次查一次系统库并缓存），正常恒 HAS=1。
base_of() { # base_of <YYYY-MM-DD> → BASE（当日写入前真实基准），结果按天缓存
	local d=$1 f=$TMP/day-base.cache line bd sv led
	case $d in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]) ;; *) d=$DAY ;; esac
	line=$(grep "^$d " "$f" 2>/dev/null | tail -n 1)
	bd=${line#* }; [ "$bd" = "$line" ] && bd=
	case $bd in ''|*[!0-9]*) ;; *) printf '%s' "$bd"; return 0 ;; esac
	ledger_day_nibu "$d"; led=$LEDGER_ADDED
	if sv=$(sysday "$(date -d "$d" +%s)" 2>/dev/null); then
		case $sv in ''|*[!0-9]*) sv= ;; *) bd=$((sv - led)); [ "$bd" -lt 0 ] && bd=0 ;; esac
	fi
	case $bd in ''|*[!0-9]*) bd=0 ;; esac
	grep -v "^$d " "$f" > "$f.n" 2>/dev/null; mv -f "$f.n" "$f" 2>/dev/null
	printf '%s %s\n' "$d" "$bd" >> "$f" 2>/dev/null
	printf '%s' "$bd"
}

total_of() {
	local d=${1:-$LOG} f led
	d=${d##*/}; d=${d%.log}
	case $d in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]) ;; *) d=$DAY ;; esac
	HAS=0; STEP=0; WT=暂无记录
	ledger_day_nibu "$d"; led=$LEDGER_ADDED
	f=$LEDGERD/$d.txt
	# 最后写入时间取账本最后一行的时间字段
	if [ -s "$f" ]; then
		WT=$(tail -n 1 "$f" 2>/dev/null | awk '{print $1}')
		[ -n "$WT" ] || WT=暂无记录
	fi
	# base_of 内部按天缓存：账本有无记录都只会在跨日首次查一次系统库
	STEP=$(( $(base_of "$d") + led )); HAS=1
}

# 当前步数 → STEP：账本优先；账本为空时由 total_of 回退系统库（与 STEPS_nibu.sh 一致）
# 依赖调用方已设置 DAY / LOG；查询失败（HAS=0）返回 1
cur_steps() {
	total_of "$LOG"
	[ "$HAS" -eq 1 ] && return 0
	return 1
}

# 停止原因：manual 用户手动 / target 达到目标值 / endtime 到活跃结束时间 / nextday 24点后不自动运行
# 旧版本留下的空标记按“手动”处理（宁可不自动启动，也不能违背用户的停止操作）→ REASON
stop_reason() {
	REASON=
	[ -f "$TMP/disabled" ] && read -r REASON < "$TMP/disabled" 2>/dev/null
	case $REASON in
		manual|target|endtime|nextday) ;;
		*)
			# 旧版（升级后尚未重启）写的空标记：按当天日志里最后一条停止记录推断，推断不出按手动处理
			local l
			l=$(grep -E '达到设定值|到达设定结束时间|Exit ! 已设置24点|<<用户手动停止>>|<<停止运行:OFF>>|<<开始运行:ON>>|<<自动恢复运行>>' "$LOG" 2>/dev/null | tail -n 1)
			case $l in
				*达到设定值*) REASON=target ;;
				*到达设定结束时间*) REASON=endtime ;;
				*"Exit ! 已设置24点"*) REASON=nextday ;;
				*) REASON=manual ;;
			esac ;;
	esac
}

# 因“按设定自动停止”而停着时，设定是否已被放宽 → 0=应当自动恢复，RESUME_WHY 为日志说明
# 只处理 target / endtime：用户手动停止与“24点后不自动运行”永远不自动恢复
# 恢复条件 = 步数低于今日目标 且 当前仍在活跃时间之前/之内，避免刚启动又立刻因同一原因停下，造成反复启停刷日志
# 依赖调用方已设置 DAY / WD / LOG，并已 load_conf
can_resume() {
	RESUME_WHY=
	stop_reason
	case $REASON in target|endtime) ;; *) return 1 ;; esac
	local now_m _follow; _follow=0
	RO=; plan; target_of; range_of   # 停止期间当天日志必然已存在，可放心生成随机目标
	set -- $(date '+%H:%M')
	tomin "$1"; now_m=$T
	# 倍数跟随是全天独立循环、不受活跃时段约束：达到目标停止后放宽设定时，
	# 恢复判定也须跳过活跃结束时间门槛，否则 22:30 后切模式会永远卡在「已达到目标值」。
	pace_mode_nibu
	[ "$PACE_MODE" = follow ] && _follow=1
	if [ "$_follow" -eq 1 ] && [ "$REASON" = target ]; then
		:   # 全天跟随，跳过活跃结束门槛
	else
		[ "$now_m" -lt "$ME" ] || return 1
	fi
	# 倍数模式：达标按「放大后总步数」判定，恢复也必须用同口径（系统库总量快照），
	# 否则账本派生步数远小于倍数目标，会误判成「目标被调高」而反复自动恢复刷日志。
	confv 配速模式 手动
	case $V in
		倍数|倍数跟随|倍数模式|follow|multiple)
			day_snapshot_cached
			num 真实步数倍数 2; _fm=$V
			[ "$_fm" -lt 1 ] && _fm=1
			STEP=$(( SNAP_REAL * _fm )) ;;
		*) cur_steps || return 1 ;;
	esac
	[ "$STEP" -lt "$TARGET" ] || return 1
	case $REASON in
		target) RESUME_WHY="目标值已调高至${TARGET}步（当前${STEP}步）" ;;
		endtime) RESUME_WHY="活跃结束时间已延长至${E}" ;;
	esac
	return 0
}

# ---------- 即时生效：配置一保存就唤醒后台，不必等一个间隔 ----------
# 可被打断的睡眠：nap <秒>。USR1 信号（由 poke 发出）会让它立刻返回，调用方回到循环顶部重读配置
# 信号若恰好落在两次睡眠之间，WAKE 标记会让下一次 nap 直接返回，不会漏掉
nap() {
	[ -n "$WAKE" ] && { WAKE=; return 0; }
	sleep "$1" &
	NAPID=$!
	[ -n "$WAKE" ] || wait "$NAPID" 2>/dev/null
	WAKE=
	kill "$NAPID" 2>/dev/null
	wait "$NAPID" 2>/dev/null
	return 0
}

# ---------- 屏幕状态：息屏期间不写入，亮屏后一次性补写 ----------
# 只用系统自带 dumpsys power，取前两行即可（grep -m 让它提前结束，不读完整输出）。
# 取不到或字段不认识时返回 unknown，调用方一律按「亮屏」处理，绝不因为检测失败就停写。
screen_state() {
	local o
	o=$(dumpsys power 2>/dev/null | grep -m 2 -E 'mWakefulness=|mScreenOn=')
	case "$o" in
		*mWakefulness=Asleep*|*mWakefulness=Doze*|*mWakefulness=Dozing*) SCREEN=off; return 0 ;;
		*mWakefulness=Awake*) SCREEN=on; return 0 ;;
		*mScreenOn=false*) SCREEN=off; return 0 ;;
		*mScreenOn=true*) SCREEN=on; return 0 ;;
		*) SCREEN=unknown; return 1 ;;
	esac
}

# 通知后台“配置变了”：守护进程立即复查，STEPS_nibu.sh 立即醒来
# 只给登记过 steps.sig 的新版 STEPS_nibu.sh 发信号（旧版没装 USR1 处理，收到信号会直接退出）
poke() {
	: > "$TMP/recheck"
	local p=
	[ -f "$TMP/steps.sig" ] && read -r p < "$TMP/steps.sig"
	case $p in ''|*[!0-9]*) return 0 ;; esac
	is_steps "$p" && kill -USR1 "$p" 2>/dev/null
	return 0
}

# ---------- 进程管理 ----------
# 进程存在且不是僵尸。僵尸进程对 kill -0 同样返回成功，必须再看 /proc/PID/stat 的状态位
pid_alive() {
	local s
	kill -0 "$1" 2>/dev/null || return 1
	{ read -r s < "/proc/$1/stat"; } 2>/dev/null || return 0
	s=${s##*) }
	case ${s%% *} in Z|X) return 1 ;; esac
	return 0
}

# 命令行是否就是“<shell> …/STEPS.sh”。不能只做子串匹配：命令行里恰好带 STEPS_nibu.sh 字样的任何进程
# （调用方自己的 sh -c 包装、查看日志的命令等）都会被误认，进而被 kill_steps 误杀
is_steps_cmd() {
	local last
	set -f; set -- $1; set +f
	[ "$#" -ge 2 ] && [ "$#" -le 4 ] || return 1
	case $1 in *sh) ;; *) return 1 ;; esac
	for last; do :; done
	case $last in */nibu_run.sh|*/STEPS_nibu.sh|*/STEPS.sh) return 0 ;; esac
	return 1
}

# 指定 PID 是否是存活的 STEPS_nibu.sh（读 cmdline 校验，同时防 PID 复用）
is_steps() {
	local c
	pid_alive "$1" || return 1
	c=$(tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null)
	is_steps_cmd "$c"
}

# 找出 STEPS_nibu.sh 进程 → PIDS NPID
# 来源 1：steps.pid（STEPS_nibu.sh 自己写的，完全不依赖 ps）
# 来源 2：ps 扫描，用来补抓 pid 文件之外的残留实例。busybox 与 toybox 的 ps 列顺序不同
#         （busybox 第 1 列是 PID，toybox -ef 第 2 列才是），所以不按固定列取，
#         而是把前三列里的数字逐个拿去核对 /proc/PID/cmdline，核对通过的才算
find_steps() {
	PIDS=; NPID=0
	local line p t
	p=; [ -f "$TMP/steps.pid" ] && read -r p < "$TMP/steps.pid"
	case $p in ''|*[!0-9]*|"$$") ;; *) is_steps "$p" && { PIDS=" $p"; NPID=1; } ;; esac
	# 只读快速路径（WebUI 状态/轮询）：pid 文件校验通过就不再 ps -ef 全量扫描。
	# ps -ef 在手机上要拉起 ps+grep 两个进程并遍历全部进程，是打开界面最慢的一步；
	# 残留实例的清理只在 kill_steps / 启动路径里需要，那里不设 FIND_FAST，仍走完整扫描。
	[ -n "$FIND_FAST" ] && [ "$NPID" -gt 0 ] && return 0
	while IFS= read -r line; do
		[ -n "$line" ] || continue
		set -f; set -- $line; set +f
		for t in "$1" "$2" "$3"; do
			case $t in ''|*[!0-9]*|"$$") continue ;; esac
			case " $PIDS " in *" $t "*) break ;; esac
			if is_steps "$t"; then PIDS="$PIDS $t"; NPID=$((NPID+1)); break; fi
		done
	done <<EOF
$(ps -ef 2>/dev/null | grep -E '[n]ibu_run\.sh|[S]TEPS(_nibu)?\.sh')
EOF
}

# 结束所有 STEPS_nibu.sh（先 TERM 后 KILL）
kill_steps() {
	local pid
	find_steps
	if [ "$NPID" -gt 0 ]; then
		for pid in $PIDS; do kill -TERM "$pid" 2>/dev/null; done
		sleep 1
		find_steps
		for pid in $PIDS; do kill -KILL "$pid" 2>/dev/null; done
	fi
	rm -f "$TMP/steps.pid"
}

# 拉起 STEPS_nibu.sh 并确认存活：start_steps [最长等待秒数]
# 用 sh 显式解释脚本，不依赖可执行位；返回 0=在运行或已按设定正常结束，1=启动失败(原因在 SERR)
# 存活判断只看自己刚拉起的那个子进程（$!），不依赖 ps 输出格式，所以 busybox/toybox 下行为一致
start_steps() {
	local err=$TMP/steps.err n=0 max=${1:-3} spid rc
	STARTED=0; SERR=
	: > "$err" 2>/dev/null
	nohup /system/bin/sh "$MODDIR/nibu_run.sh" >/dev/null 2>"$err" &
	spid=$!
	while [ "$n" -lt "$max" ]; do
		sleep 1; n=$((n+1))
		pid_alive "$spid" || break
	done
	if pid_alive "$spid"; then STARTED=1; return 0; fi
	wait "$spid" 2>/dev/null; rc=$?   # 回收子进程并取退出码
	# 达到设定值 / 到结束时间 / 设为“24点后不自动运行”时，STEPS_nibu.sh 都是先写 disabled(含原因) 再退出：
	# 这是按设定正常结束，不是启动失败
	[ -e "$TMP/disabled" ] && return 0
	SERR=$(grep -v 'nohup: ignoring input' "$err" 2>/dev/null | head -n 3 | tr '\n' ' ')
	[ -n "$SERR" ] || SERR="进程已退出且无错误输出"
	SERR="$SERR(返回码 $rc)"
	return 1
}

# 开机守护是否在运行（锁里的 PID 存活且 boot_id 一致）
service_alive() {
	local p b
	p=; [ -f "$TMP/service_guard/pid" ] && read -r p < "$TMP/service_guard/pid"
	case $p in ''|*[!0-9]*) return 1 ;; esac
	b=; [ -f "$TMP/service_guard/boot_id" ] && read -r b < "$TMP/service_guard/boot_id"
	local cur=; { read -r cur < /proc/sys/kernel/random/boot_id; } 2>/dev/null
	[ "$b" = "$cur" ] || return 1
	pid_alive "$p"
}

# ---------- 守护进程识别（供「重启全部进程」使用） ----------
# 系统里其他模块、其他进程也可能带 service.sh 字样，所以按「本模块 service.sh 的完整路径」
# 精确匹配命令行最后一个参数，绝不模糊匹配，避免误杀别人的守护。
is_service_cmd() {
	local last
	set -f; set -- $1; set +f
	[ "$#" -ge 2 ] && [ "$#" -le 6 ] || return 1
	for last; do :; done
	[ "$last" = "$MODPATH/service.sh" ] && return 0
	return 1
}

is_service() {
	local c
	pid_alive "$1" || return 1
	c=$(tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null)
	is_service_cmd "$c"
}

# 找出本模块全部守护进程 → SPIDS SNPID（锁里登记的 + ps 补抓残留实例）
find_service() {
	SPIDS=; SNPID=0
	local line p t
	p=; [ -f "$TMP/service_guard/pid" ] && read -r p < "$TMP/service_guard/pid" 2>/dev/null
	case $p in ''|*[!0-9]*|"$$") ;; *) is_service "$p" && { SPIDS=" $p"; SNPID=1; } ;; esac
	while IFS= read -r line; do
		[ -n "$line" ] || continue
		set -f; set -- $line; set +f
		for t in "$1" "$2" "$3"; do
			case $t in ''|*[!0-9]*|"$$") continue ;; esac
			case " $SPIDS " in *" $t "*) break ;; esac
			if is_service "$t"; then SPIDS="$SPIDS $t"; SNPID=$((SNPID+1)); break; fi
		done
	done <<EOF
$(ps -ef 2>/dev/null | grep '[s]ervice\.sh')
EOF
}

# 结束全部守护进程（先 TERM 后 KILL）并释放单实例锁，让新守护能干净接管
kill_service() {
	local pid
	find_service
	if [ "$SNPID" -gt 0 ]; then
		for pid in $SPIDS; do kill -TERM "$pid" 2>/dev/null; done
		sleep 1
		find_service
		for pid in $SPIDS; do kill -KILL "$pid" 2>/dev/null; done
	fi
	rm -rf "$TMP/service_guard" 2>/dev/null
}

# ---------- 脱离管理器 App 的 cgroup（解决「退出 WebUI 后进程被回收」） ----------
# KernelSU / Magisk 的 WebUI（ksu.exec / createRootShell）拉起的进程会继承管理器 App 的
# cgroup（cgroup v2 里形如 0::/apps/uid_xxx/pid_xxx，memcg 里形如 com.xxx）。WebUI 一关，
# 系统冻结并回收整个 app cgroup，里面的常驻进程随之停摆。setsid / nohup 只改父进程和会话，
# 改不了 cgroup，所以单靠它们挡不住——这正是「重启全部进程刚点完在跑、退出 WebUI 就掉」的根因。
#
# 参考 Magisk 的 switch_cgroups()：进程启动后尽早把自身 PID 写进各根 cgroup 的 cgroup.procs，
# 迁到系统根 cgroup，从此与 App 生命周期无关。开机脚本拉起的守护本就在系统 cgroup，重复写幂等。
# 所有候选路径都尝试，能写进任意一个即视为脱离；全失败也不阻断主流程（如实记 CG_ESCAPED=0，
# 供诊断提示），避免个别机型 SELinux 拦截时反而起不来。
CG_ESCAPED=0
proc_cgroup() { # proc_cgroup <pid> → 打印该进程 cgroup v2 归属行，读不到输出 unknown
	local p=$1 c
	c=$(grep '^0::' "/proc/$p/cgroup" 2>/dev/null | head -n 1)
	[ -n "$c" ] || c=$(head -n 1 "/proc/$p/cgroup" 2>/dev/null)
	printf '%s' "${c:-unknown}"
}
escape_cgroup() {
	local p=$$ f
	for f in /sys/fs/cgroup/cgroup.procs /sys/fs/cgroup/system/cgroup.procs \
		/dev/cg2_bpf/cgroup.procs /acct/cgroup.procs \
		/dev/memcg/cgroup.procs /dev/memcg/apps/cgroup.procs; do
		[ -e "$f" ] || continue
		printf '%s' "$p" > "$f" 2>/dev/null && CG_ESCAPED=1
	done
	if [ "$CG_ESCAPED" -eq 1 ]; then
		printf 'pid=%s cgroup=%s\n' "$p" "$(proc_cgroup "$p")" > "$TMP/cgroup-escaped" 2>/dev/null
	else
		rm -f "$TMP/cgroup-escaped" 2>/dev/null
	fi
	return 0
}

# ---------- 步数读写（MIUI 计步 Provider，与 1101 相同的 su 1000 调用） ----------
# 写入通道：以 system(1000) 身份执行 content 命令。不同设备/KernelSU 版本下 su 的行为不一致
# （例如开机守护环境里 app_process 可能报 “library libnativeloader.so not found”），
# 所以依次尝试多种方式；成功的方式记在 $TMP/su-way，下次优先使用
ARTLIB=/apex/com.android.art/lib64:/apex/com.android.i18n/lib64:/apex/com.android.runtime/lib64:/system/lib64
shq() { printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"; }
init_env() { tr '\0' '\n' < /proc/1/environ 2>/dev/null | grep -E '^[A-Za-z_][A-Za-z0-9_]*=[^ ]*$' | tr '\n' ' '; }
wlog() { printf '%s %s\n' "$(date '+%F %T')" "$1" >> "$TMP/service.log" 2>/dev/null; }

# way_run <方式> <命令>
#  1 原样 su 1000    2 显式补全 ART 库路径    3 以 init 的环境变量重建环境
#  4 进入 init 的挂载命名空间再 su    5 su 参数顺序对调    6 直接以 root 执行（最后手段）
way_run() {
	case $1 in
		1) su 1000 -c "$2" 2>&1 ;;
		2) su 1000 -c "export LD_LIBRARY_PATH=$ARTLIB; $2" 2>&1 ;;
		3) su 1000 -c "env -i $(init_env) /system/bin/sh -c $(shq "$2")" 2>&1 ;;
		4) nsenter -t 1 -m -- su 1000 -c "$2" 2>&1 ;;
		5) su -c "$2" 1000 2>&1 ;;
		6) /system/bin/sh -c "$2" 2>&1 ;;
	esac
}

# 判断“命令根本没跑起来”：只要输出里没有 provider 自己的 Java 异常，就认为是调用环境的问题，可以换方式重试
# （provider 已经执行并报错时才算“跑起来了”，此时不换方式，避免重复写入）
launch_fail() {
	case $1 in *Exception*|*"Error while accessing provider"*|*"Permission Denial"*) return 1 ;; esac
	return 0
}

# 首次需要换方式时，把环境快照记进 service.log（每次开机一次），方便定位
probe_note() {
	local b f=$TMP/probe-boot
	b=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
	[ -f "$f" ] && [ "$(cat "$f" 2>/dev/null)" = "$b" ] && return 0
	printf '%s' "$b" > "$f"
	wlog "[写入通道] 默认方式失败，环境: uid=$(id -u) LD_LIBRARY_PATH=[$LD_LIBRARY_PATH] 挂载ns=$([ "$(readlink /proc/self/ns/mnt)" = "$(readlink /proc/1/ns/mnt)" ] && echo 同init || echo 异于init) libnativeloader=$([ -e /apex/com.android.art/lib64/libnativeloader.so ] && echo 可见 || echo 不可见) su=$(su -v 2>&1 | head -n 1)"
}

as_system() {
	local way= w out rc first= firstrc=1 tried=
	[ -f "$TMP/su-way" ] && read -r way < "$TMP/su-way"
	for w in $way 1 2 3 4 5 6; do
		case " $tried " in *" $w "*) continue ;; esac
		tried="$tried $w"
		out=$(way_run "$w" "$1"); rc=$?
		if [ -z "$first" ]; then first=$out; firstrc=$rc; fi
		if ! failed "$out" "$rc"; then
			if [ "$w" != "$way" ]; then
				printf '%s' "$w" > "$TMP/su-way"
				# 首次就用默认方式 1 成功不算“改用”，不写日志
				{ [ "$w" != 1 ] || [ -n "$way" ]; } && wlog "[写入通道] 改用方式$w 成功（1原样 2补ART库路径 3重建环境 4进init命名空间 5参数对调 6root直接执行）"
			fi
			printf '%s' "$out"; return 0
		fi
		launch_fail "$out" || { printf '%s' "$out"; return "$rc"; }
		probe_note
	done
	printf '%s' "$first"; return "$firstrc"
}

# 判定输出是否表示失败：failed <输出> <返回码>
failed() {
	case $1 in *Error*|*Exception*|*"not found"*|*"Permission denied"*) return 0 ;; esac
	[ "$2" -ne 0 ]
}

# 写入一条：add <步数> <结束时间(秒)>；失败输出原因并返回 1（最多 2 次）
add() {
	local out rc n=1
	while :; do
		out=$(as_system "content insert --user 0 --uri $URI --bind _begin_time:s:$(($2-1))000 --bind _end_time:s:${2}000 --bind _mode:i:2 --bind _steps:i:$1"); rc=$?
		failed "$out" "$rc" || return 0
		[ "$n" -ge 2 ] && break
		n=$((n+1)); sleep 2
	done
	printf '%s' "${out:-返回码 $rc}"
	return 1
}

# 当天系统步数：sys <当天0点时间戳(秒)>，逐条求和（自检同款，最可靠）
sys() {
	local out rc n t=0
	out=$(as_system "content query --user 0 --uri $URI --projection _steps --where '_begin_time>=${1}000 AND _begin_time<$(( $1 + 86400 ))000'"); rc=$?
	failed "$out" "$rc" && { printf '%s' "${out:-返回码 $rc}"; return 1; }
	for n in $(printf '%s\n' "$out" | grep -oE '_steps=[0-9]+' | cut -d= -f2); do t=$((t+n)); done
	printf '%s\n' "$t"
}

# 某一天系统步数总和（优先聚合查询，失败回退逐条求和）：sysday <当天0点时间戳>
# 部分机型的 provider 不支持 SUM / 别名，或聚合结果恒为 0；此时必须回退 sys()，
# 否则今日总步数会被读成 0，进而把「真实步数」算没。
sysday() {
	local out v
	out=$(as_system "content query --user 0 --uri $URI --projection 'SUM(_steps) AS s' --where '_begin_time>=${1}000 AND _begin_time<$(( $1 + 86400 ))000'")
	v=$(printf '%s' "$out" | grep -oE '(^|[ ,])s=[0-9]+' | head -n 1 | grep -oE '[0-9]+$')
	case $v in ''|*[!0-9]*) ;; *) [ "$v" -gt 0 ] && { printf '%s' "$v"; return 0; } ;; esac
	sys "$1"
}

# 近 7 天系统计步库每日总量：输出每行「YYYY-MM-DD 步数」（只含过去 6 天，今天走快照）。
# 旧实现一次查整个七日窗口并把全部记录读进变量：记录多的机型上输出超过 128KB，
# 外部 printf 报 “Argument list too long”，sysweek 每次都失败，调用方只好退回逐日串行查询
# （每次 su+content 约 1 秒，强制刷新要 9~11 秒；守护进程每轮还白跑一次大查询）。
# 新实现：每天只做一次轻量 SUM 聚合（1 行返回），缺的天并行发起，结果永久存进
# day-total.cache（过去的日子不会再变，查过一次以后零查询）；当天再命中 week-system.cache。
sysweek() {
	local f=$TMP/week-system.cache tf=$TMP/day-total.cache first today0 d0 i d t0 v l T=$NL need= out=
	first=$(date +%F)
	if [ -f "$f" ]; then
		d0=; IFS=' ' read -r d0 < "$f" 2>/dev/null || :
		[ "$d0" = "$first" ] && { sed -n '2,$p' "$f"; return 0; }
	fi
	today0=$(date -d "$first" +%s) || return 1
	if [ -f "$tf" ]; then
		while IFS= read -r l; do [ -n "$l" ] && T="$T$l$NL"; done < "$tf"
	fi
	i=6
	while [ "$i" -ge 1 ]; do
		day_minus "$first" "$i"; d=$DM
		case $T in *"$NL$d "*) ;; *) need="$need $i" ;; esac
		i=$((i-1))
	done
	if [ -n "$need" ]; then
		for i in $need; do
			t0=$((today0 - i * 86400)); day_minus "$first" "$i"; d=$DM
			( v=$(sysday "$t0" 2>/dev/null) && case $v in ''|*[!0-9]*) ;; *) printf '%s' "$v" > "$TMP/pd.$d" ;; esac ) &
		done
		wait
		for i in $need; do
			day_minus "$first" "$i"; d=$DM
			v=; [ -f "$TMP/pd.$d" ] && { read -r v < "$TMP/pd.$d" || :; }
			rm -f "$TMP/pd.$d" 2>/dev/null
			case $v in ''|*[!0-9]*) continue ;; esac
			printf '%s %s\n' "$d" "$v" >> "$tf" 2>/dev/null
			T="$T$d $v$NL"
		done
		[ -f "$tf" ] && { tail -n 14 "$tf" > "$tf.n" 2>/dev/null && mv -f "$tf.n" "$tf"; }
	fi
	i=6
	while [ "$i" -ge 1 ]; do
		day_minus "$first" "$i"; d=$DM; i=$((i-1))
		v=${T##*$NL"$d "}; [ "$v" = "$T" ] && continue
		v=${v%%$NL*}
		[ "$v" -gt 0 ] 2>/dev/null && out="$out$d $v$NL"
	done
	[ -n "$out" ] || return 1
	{ printf '%s\n' "$first"; printf '%s' "$out"; } > "$f" 2>/dev/null || return 1
	printf '%s' "$out"
}

# ---------- 今日步数统一快照 ----------
# 界面上所有「总步数 = 真实步数 + 模块写入步数」都必须来自同一份数据。
#   SNAP_TOTAL  系统计步库今日总步数 = 系统自身记录(含用户真实走路) + 模块写入记录
#   SNAP_ADDED  账本今日写入总和
#   SNAP_REAL   真实步数 = TOTAL - ADDED（下限 0）
#   SNAP_SOURCE system / fallback（系统库读不到时降级到本地日志）
#
# 总步数必须取系统计步库：只有它同时包含「用户真实走路」和「模块写入」。
# 不能用日志里的「预估总计」——主循环只在跨日首轮查一次系统库，之后每轮做的是
# 「上轮估值 + 本轮写入」，用户走路带来的增量完全进不来。用它当总量会让
# 真实步数 = 估值 − 写入 = 开机初始值，被钉死成固定小数且永远不变。
#
# 统一快照（一次查询、全站复用）解决的是旧版首页/记录页/曲线各自独立查询、
# 各自回退导致的「数字互相矛盾」；不能靠换掉数据源来提速。
# 缓存 10 秒且带账本指纹（写入总和 + 条数）：撤销补写 / 一键增加后立即失效重算；
# 用户真实走路的增量最多 10 秒后进入，真实步数会持续变化。
SNAP_READY=
day_snapshot() {
	[ -n "$SNAP_READY" ] && return 0
	local _now _cf _cd _ct _ca _cc _cs _csrc _add _cnt _tot _base _SY
	_now=$(date +%s)
	_cf=$TMP/day-snap.cache
	total_of "$LOG"; _base=$STEP; SNAP_LASTWRITE=$WT
	ledger_day_nibu "$DAY"
	_add=$LEDGER_ADDED; _cnt=$LEDGER_COUNT
	_cd=; _ct=0; _ca=-1; _cc=-1; _cs=; _csrc=
	[ -f "$_cf" ] && { IFS=' ' read -r _cd _ct _ca _cc _cs _csrc < "$_cf" 2>/dev/null || :; }
	case $_ct in ''|*[!0-9]*) _ct=0 ;; esac
	case $_cs in ''|*[!0-9]*) _cs= ;; esac
	[ -n "$_csrc" ] || _csrc=system
	# 同一天、10 秒内、账本指纹未变 → 复用，避免轮询每次都 su 查询
	if [ "$_cd" = "$DAY" ] && [ "$_ca" = "$_add" ] && [ "$_cc" = "$_cnt" ] &&
	   [ -n "$_cs" ] && [ $((_now - _ct)) -ge 0 ] && [ $((_now - _ct)) -lt 10 ]; then
		_tot=$_cs; SNAP_SOURCE=$_csrc
	else
		# 系统计步库是唯一权威；sysday() 内部 SUM 聚合失败会自动回退逐条求和
		_tot=; SNAP_SOURCE=system
		if _SY=$(sysday "$(date -d "$DAY" +%s)" 2>/dev/null); then
			case $_SY in
				''|*[!0-9]*) ;;
				*) [ "$_SY" -ge 0 ] && _tot=$_SY ;;
			esac
		fi
		# 整体查询失败（无 root / provider 拒绝）：降级到本地日志。仍全站共用这一份，
		# 不会像旧版那样各页各自回退导致数字打架；来源标记供诊断提示。
		if [ -z "$_tot" ]; then
			_tot=$_base; SNAP_SOURCE=fallback
		fi
		case $_tot in ''|*[!0-9]*) _tot=0 ;; esac
		# 系统库读数小于账本写入（记录被系统清理或查询异常）：保证 总 ≥ 写入
		[ "$_tot" -lt "$_add" ] && _tot=$_add
		printf '%s %s %s %s %s %s\n' "$DAY" "$_now" "$_add" "$_cnt" "$_tot" "$SNAP_SOURCE" > "$_cf" 2>/dev/null
	fi
	SNAP_ADDED=$_add; SNAP_COUNT=$_cnt
	SNAP_REAL=$((_tot - _add)); [ "$SNAP_REAL" -lt 0 ] && SNAP_REAL=0
	SNAP_TOTAL=$((SNAP_REAL + SNAP_ADDED))
	SNAP_READY=1
}

# ---------- 记录页专用只读快照（全程零 content query） ----------
# 背景：点一次「记录」会新起一个 shell 进程，若沿用 day_snapshot() 会再走一遍
#   sysday() → as_system() → content query（真机上数百毫秒到数秒，失败还会重试 sleep 2），
#   这正是「点记录就卡住」的根因。首页 boot/status 早把今日总量算好写进 day-snap.cache，
#   记录页只需读这份缓存 + 当前账本增量即可，不必再碰系统库。
# 缓存里的 added 之后可能有新写入：用当前账本增量补齐（写入只会增）；缓存缺失/失效时
#   宁可降级显示也不查库，保证「点记录」永远即时响应。
day_snapshot_cached() {
	[ -n "$SNAP_READY" ] && return 0
	local _cf=$TMP/day-snap.cache _cd _ct _ca _cc _cs _csrc _add _cnt _tot
	ledger_day_nibu "$DAY"; _add=$LEDGER_ADDED; _cnt=$LEDGER_COUNT
	_cd=; _ct=0; _ca=-1; _cc=-1; _cs=; _csrc=system
	[ -f "$_cf" ] && { IFS=' ' read -r _cd _ct _ca _cc _cs _csrc < "$_cf" 2>/dev/null || :; }
	case $_ca in ''|*[!0-9]*) _ca=-1 ;; esac
	case $_cs in ''|*[!0-9]*) _cs= ;; esac
	[ -n "$_csrc" ] || _csrc=system
	if [ "$_cd" = "$DAY" ] && [ -n "$_cs" ]; then
		_tot=$_cs
		[ "$_ca" -ge 0 ] 2>/dev/null && [ "$_add" -gt "$_ca" ] && _tot=$((_tot + _add - _ca))
		SNAP_SOURCE=$_csrc
	else
		_tot=$_add; SNAP_SOURCE=fallback
	fi
	[ "$_tot" -lt "$_add" ] && _tot=$_add
	SNAP_ADDED=$_add; SNAP_COUNT=$_cnt
	SNAP_REAL=$((_tot - _add)); [ "$SNAP_REAL" -lt 0 ] && SNAP_REAL=0
	SNAP_TOTAL=$((SNAP_REAL + SNAP_ADDED))
	# 最后写入时间取账本最后一行的时间字段（缓存路径不查库，这里读本地账本）
	local _f=$LEDGERD/$DAY.txt
	SNAP_LASTWRITE=
	[ -s "$_f" ] && SNAP_LASTWRITE=$(tail -n 1 "$_f" 2>/dev/null | awk '{print $1}')
	SNAP_READY=1
}

# 账本写入 / 撤销后调用：下一次读取立即按最新账本与系统库重算
snap_invalidate() { SNAP_READY=; rm -f "$TMP/day-snap.cache" 2>/dev/null; }

# ---------- 每日真实步数存档 ----------
# 真实步数（TOTAL − 写入）在当天由系统库实时算出，但跨日后系统计步库的历史记录
# 常被 ROM 清理或查询不到，导致七日曲线回退到日志估算、真实被算成 0。
# 这里在守护进程每轮刷新时把当天真实步数落盘（按天覆盖），作为跨日后的权威存档：
# 曲线历史优先读它，不再依赖已失效的系统库历史查询。格式每行「日期 真实步数」。
real_archive_save() { # real_archive_save <日期> <真实步数>
	local d=$1 r=$2 f=$TMP/real-archive.cache
	case $d in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]) ;; *) return 1 ;; esac
	case $r in ''|*[!0-9]*) return 1 ;; esac
	grep -v "^$d " "$f" > "$f.n" 2>/dev/null
	mv -f "$f.n" "$f" 2>/dev/null
	printf '%s %s\n' "$d" "$r" >> "$f" 2>/dev/null
	# 只留最近 14 天，避免无限增长
	tail -n 14 "$f" > "$f.n" 2>/dev/null && mv -f "$f.n" "$f" 2>/dev/null || :
}
real_archive_get() { # real_archive_get <日期> → 真实步数；找到返回 0，否则返回 1
	local d=$1 v
	case $d in [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]) ;; *) return 1 ;; esac
	v=$(grep "^$d " "$TMP/real-archive.cache" 2>/dev/null | tail -n 1 | awk '{print $2}')
	case $v in ''|*[!0-9]*) return 1 ;; esac
	printf '%s' "$v"; return 0
}

# 曲线强制刷新的快速版：历史日读当天缓存、今日用守护快照，常规 0 次查询，最多 1 次轻量 SUM。
# 原 recalc_history 对过去每一天各查一次（SUM 读到 0 还会再逐条查一次），再加七日窗口
# 与今日快照，一次点“刷新”要 8~14 次 su+content query，真机上数秒到十几秒。
# 做法：删掉 sysweek 缓存重查一次 → ①过去 6 天：总量−账本写入 落盘存档；
# ②今天：总量直接写进 day-snap.cache，之后 web_snapshot 零查询。查不到的天不覆盖原存档。
recalc_week_fast() {
	local f=$TMP/week-system.cache cd= ws= l first=1 d i=6 tot added v ct=0 sd= _rest=
	# 历史日总量不会再变：当天已建好的 sysweek 缓存直接读（read 循环，零 fork、零查询）；
	# 缓存缺失/过期才查一次七日窗口
	[ -f "$f" ] && { IFS=' ' read -r cd < "$f" 2>/dev/null || :; }
	if [ "$cd" = "$DAY" ]; then
		while IFS= read -r l; do
			[ -n "$first" ] && { first=; continue; }
			[ -n "$l" ] && ws="$ws$l$NL"
		done < "$f"
	fi
	if [ -z "$ws" ]; then
		ws=$(sysweek 2>/dev/null) || ws=
		[ -n "$ws" ] || return 1
		ws="$ws$NL"
	fi
	ws=$NL$ws
	while [ "$i" -ge 1 ]; do
		day_minus "$DAY" "$i"; d=$DM; i=$((i-1))
		v=${ws##*$NL"$d "}; [ "$v" = "$ws" ] && continue
		tot=${v%%$NL*}
		case $tot in ''|*[!0-9]*) continue ;; esac
		week_added_nibu "$d"; added=$WEEK_ADDED
		[ "$tot" -le "$added" ] && continue
		real_archive_save "$d" "$((tot - added))"
	done
	# 今天：守护快照 90 秒内就直接用（守护每 60 秒刷新）；否则作废，由 web_snapshot 做一次轻量 SUM 查询
	[ -f "$TMP/day-snap.cache" ] && { IFS=' ' read -r sd ct _rest < "$TMP/day-snap.cache" 2>/dev/null || :; }
	case $ct in ''|*[!0-9]*) ct=0 ;; esac
	if [ "$sd" = "$DAY" ] && [ $(( $(date +%s) - ct )) -lt 90 ]; then :; else snap_invalidate; fi
	return 0
}

# 从系统计步库逐日重算历史真实步数并落盘存档（旧实现，逐日查库，较慢；仅作兜底保留）。
# 与 sysweek 的七日窗口/按天缓存不同：sysday 按单日 0 点时间戳直查系统库，
# 只要 ROM 还保留该日记录就能读出来。真实 = 系统库该日总量 − 该日写入量。
# 仅当读到合法且大于写入量的总量时才写存档，避免查库失败/历史被清理时把 0 固化。
# recalc_history [天数，默认7] → stdout 打印实际重算成功的天数
recalc_history() {
	local n=${1:-7} now=$(date +%s) i d ts tot added real ok=0
	i=$((n - 1))
	while [ "$i" -ge 0 ]; do
		d=$(date -d "@$((now - i*86400))" +%F); i=$((i-1))
		[ "$d" = "$DAY" ] && continue   # 今天走实时快照，不从历史重算
		ts=$(date -d "$d" +%s) || continue
		tot=$(sysday "$ts" 2>/dev/null)
		case $tot in ''|*[!0-9]*) continue ;; esac
		week_added_nibu "$d"; added=$WEEK_ADDED
		[ "$tot" -le "$added" ] && continue
		real=$((tot - added))
		real_archive_save "$d" "$real"
		ok=$((ok + 1))
	done
	printf '%s' "$ok"
}

# ---------- WebUI 极速快照（打开零 content query） ----------
# 背景：冷启动打开 WebUI 时 day-snap.cache 往往已过期（10 秒）或不存在，
#   boot/status/today/week 里任何一处 day_snapshot() 都会现场 sysday→content query，
#   真机上每次 su+content query 数百毫秒到数秒，叠加就是「打开要等 4-5 秒」。
# 解法分两步：
#   1) 守护进程每轮调用 snap_refresh_bg()：带节流（默认 60 秒）查一次系统库总量写进
#      day-snap.cache。它取代了原先 WebUI 轮询每 12 秒一次 content query，净查询更少；
#   2) WebUI 侧统一用 web_snapshot()：只要当天缓存存在就只读缓存 + 账本增量补齐，
#      全程零 content query；仅当缓存完全缺失（守护进程尚未跑过首轮）才回退一次查库。
# 这样真实步数由后台每分钟刷新（走路是慢变量，无感滞后），用户打开界面则瞬时响应。
snap_refresh_bg() {
	# 后台守护进程调用：带节流地查一次系统库总量，刷新 day-snap.cache。
	# 带账本指纹，WebUI 侧 web_snapshot 可读缓存 + 账本增量补齐，做到零查询。
	# 节流默认 60 秒（SNAP_BG_SEC 可覆盖）：守护进程常驻，查询频率远低于原先
	# WebUI 轮询（每 12 秒一次 status 都会触发查库），总体更省电。
	local cf=$TMP/day-snap.cache cd ct _rest ca cc tot src now
	now=$(date +%s)
	# 顺带预热七日系统库缓存（sysweek 自带按天缓存，命中即返回、几乎零开销）；
	# 这样 WebUI 的 week_json 也无需现场查库。失败静默，不影响今日快照。
	sysweek >/dev/null 2>&1 || :
	cd=; ct=0
	# 缓存是 6 段「日期 时间戳 写入 条数 总量 来源」：read 变量必须给够，
	# 否则最后一个变量会吞掉后面全部字段，ct 变成「时间戳 写入 条数 …」含空格，
	# 被 case 归零后 now-ct 永远远大于节流阈值 → 60 秒节流从不生效、守护每轮查库。
	[ -f "$cf" ] && { IFS=' ' read -r cd ct _rest < "$cf" 2>/dev/null || :; }
	case $ct in ''|*[!0-9]*) ct=0 ;; esac
	[ "$cd" = "$DAY" ] && [ $((now - ct)) -ge 0 ] && [ $((now - ct)) -lt "${SNAP_BG_SEC:-60}" ] && return 0
	ledger_day_nibu "$DAY"; ca=$LEDGER_ADDED; cc=$LEDGER_COUNT
	tot=; src=system
	# 系统计步库是权威：SUM 聚合失败 sysday 内部会逐条求和兜底
	if tot=$(sysday "$(date -d "$DAY" +%s)" 2>/dev/null); then
		case $tot in ''|*[!0-9]*) tot= ;; esac
	fi
	if [ -z "$tot" ]; then
		# 查库失败：沿用旧缓存总量，并用账本基准派生，保证不显示 0
		tot=$(( $(base_of "$DAY" 2>/dev/null) + ca )); src=fallback
	fi
	[ "$tot" -lt "$ca" ] && tot=$ca
	printf '%s %s %s %s %s %s\n' "$DAY" "$now" "$ca" "$cc" "$tot" "$src" > "$cf" 2>/dev/null
	# 真实步数落盘存档：仅系统库读取成功时写，降级值不污染存档。
	# 这样跨日后系统库历史被清理，曲线仍能读到当天算出的真实值。
	if [ "$src" = system ]; then
		real_archive_save "$DAY" "$((tot - ca))"
	fi
}
web_snapshot() {
	# WebUI 专用：优先读后台守护已写好的快照（零查询），缓存缺失才回退 day_snapshot 查库。
	[ -n "$SNAP_READY" ] && return 0
	local _cf=$TMP/day-snap.cache _cd _ct _ca _cc _cs _csrc _add _cnt _tot
	ledger_day_nibu "$DAY"; _add=$LEDGER_ADDED; _cnt=$LEDGER_COUNT
	_cd=; _ct=0; _ca=-1; _cc=-1; _cs=; _csrc=system
	[ -f "$_cf" ] && { IFS=' ' read -r _cd _ct _ca _cc _cs _csrc < "$_cf" 2>/dev/null || :; }
	case $_ca in ''|*[!0-9]*) _ca=-1 ;; esac
	case $_cs in ''|*[!0-9]*) _cs= ;; esac
	[ -n "$_csrc" ] || _csrc=system
	if [ "$_cd" = "$DAY" ] && [ -n "$_cs" ]; then
		_tot=$_cs
		[ "$_ca" -ge 0 ] 2>/dev/null && [ "$_add" -gt "$_ca" ] && _tot=$((_tot + _add - _ca))
		SNAP_SOURCE=$_csrc
	else
		# 缓存不存在（守护进程还没跑首轮）：此时才真正查一次系统库并落盘
		day_snapshot
		return 0
	fi
	[ "$_tot" -lt "$_add" ] && _tot=$_add
	SNAP_ADDED=$_add; SNAP_COUNT=$_cnt
	SNAP_REAL=$((_tot - _add)); [ "$SNAP_REAL" -lt 0 ] && SNAP_REAL=0
	SNAP_TOTAL=$((SNAP_REAL + SNAP_ADDED))
	SNAP_LASTWRITE=$LEDGER_LAST
	SNAP_READY=1
}

# 纯 shell 日历减法（零 fork）：day_minus <YYYY-MM-DD> <天数> → DM
day_minus() {
	local y=${1%%-*} r=${1#*-} m d z era doe yoe doy mp
	m=${r%%-*}; d=${r#*-}; m=${m#0}; d=${d#0}
	[ "$m" -le 2 ] && y=$((y - 1))
	era=$((y / 400)); yoe=$((y - era * 400))
	if [ "$m" -gt 2 ]; then mp=$((m - 3)); else mp=$((m + 9)); fi
	doy=$(( (153 * mp + 2) / 5 + d - 1 ))
	doe=$((yoe * 365 + yoe / 4 - yoe / 100 + doy))
	z=$((era * 146097 + doe - $2))
	era=$((z / 146097)); doe=$((z - era * 146097))
	yoe=$(( (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365 ))
	y=$((yoe + era * 400)); doy=$((doe - (365 * yoe + yoe / 4 - yoe / 100)))
	mp=$(( (5 * doy + 2) / 153 )); d=$((doy - (153 * mp + 2) / 5 + 1))
	if [ "$mp" -lt 10 ]; then m=$((mp + 3)); else m=$((mp - 9)); fi
	[ "$m" -le 2 ] && y=$((y + 1))
	[ "$m" -lt 10 ] && m=0$m
	[ "$d" -lt 10 ] && d=0$d
	DM=$y-$m-$d
}

# ---------- 时间与计划 ----------
hhmm() { case $1 in [01][0-9]:[0-5][0-9]|2[0-3]:[0-5][0-9]) return 0 ;; *) return 1 ;; esac; }
tomin() { local h=${1%%:*} m=${1##*:}; T=$(( ${h#0} * 60 + ${m#0} )); }

# P=周末（开启独立计划，且今天属于「独立计划星期」指定的日子），否则为空。
# 具体哪几天由作息引擎判断，默认周六、周日；引擎缺失时回退为固定周六日。
plan() {
	P=
	on 启用周末独立计划 || return 0
	if command -v agenda_special_nibu >/dev/null 2>&1; then
		agenda_special_nibu "${WD:-$(date +%u)}" && P=周末
	else
		case ${WD:-$(date +%u)} in 6|7) P=周末 ;; esac
	fi
}

# 今日作息 → S E MS ME；非法或跨午夜回退为全天
range_of() {
	confv 活跃开始时间; S=$V
	confv 活跃结束时间; E=$V
	if [ -n "$P" ]; then
		confv 周末活跃开始时间; hhmm "$V" && S=$V
		confv 周末活跃结束时间; hhmm "$V" && E=$V
	fi
	hhmm "$S" || S=00:00
	hhmm "$E" || E=23:59
	tomin "$S"; MS=$T
	tomin "$E"; ME=$T
	[ "$MS" -lt "$ME" ] || { S=00:00; E=23:59; MS=0; ME=1439; }
}

# 今日目标 → TARGET（随机最终目标按天缓存；RO=1 时只读缓存，不生成、不写日志）
# 倍数跟随模式：用独立的「倍数模式目标步数」，按放大后的总步数判定，跳过常规/随机目标。
target_of() {
	confv 配速模式 手动
	case $V in 倍数|倍数跟随|倍数模式|follow|multiple)
		num 倍数模式目标步数 10000; TARGET=$V
		[ "$TARGET" -lt 1 ] && TARGET=10000
		return 0 ;;
	esac
	confv "${P}步数到达多少停止运行"; TARGET=$V
	case $TARGET in ''|*[!0-9]*|0) num 步数到达多少停止运行 2000; TARGET=$V ;; esac
	[ "$TARGET" -gt 0 ] || TARGET=2000
	on "${P}启用随机目标" || return 0
	local f=$TMP/rt-$P.conf lo hi d v
	if [ -n "$P" ]; then lo=20000; hi=30000; else lo=48000; hi=51000; fi
	num "${P}随机目标最小值" "$lo"; lo=$V
	num "${P}随机目标最大值" "$hi"; hi=$V
	[ "$lo" -le "$hi" ] || { local t=$lo; lo=$hi; hi=$t; }
	[ "$lo" -gt 0 ] || lo=1
	d=; v=
	[ -f "$f" ] && { read -r d; read -r v; } < "$f"
	if [ "$d" = "$DAY" ] && [ "$v" -ge "$lo" ] 2>/dev/null && [ "$v" -le "$hi" ] 2>/dev/null; then
		TARGET=$v; return 0
	fi
	[ -n "$RO" ] && return 0
	rnd "$lo" "$hi"; TARGET=$R
	printf '%s\n%s\n' "$DAY" "$TARGET" > "$f"
	log "${P:-工作日}随机最终目标已生成：${TARGET}步（范围 ${lo}-${hi}）"
}
