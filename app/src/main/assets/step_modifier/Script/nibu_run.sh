#!/system/bin/sh
# 修订流水：3
# 拟步 · 计步主循环
# 每轮：读配置 → 取当前步数 → 作息与省电判断 → 息屏累积判断 → 智能配速 → 时间银行补写 → 记账 → 写日志 → 睡眠
# 原有经典逻辑完整保留；新增能力由 pace / agenda / power / ledger 四个引擎提供。
export TZ=Asia/Shanghai
unset LD_LIBRARY_PATH LD_PRELOAD LD_CONFIG_FILE LD_DEBUG   # 同 service.sh：不继承启动者 App 的链接环境
MODDIR=${0%/*}
. "$MODDIR/nibu.sh"

# 兜底脱离 App cgroup：正常由守护拉起时已继承守护的系统 cgroup（此处为幂等空操作）；
# 万一守护脱离失败或被直接拉起，计步进程自己也迁到根 cgroup，避免随 WebUI 退出被回收。
escape_cgroup

echo "$$" > "$TMP/steps.pid"
# 退出时清掉自己的 pid 文件（只清自己的，避免误删新实例刚写入的），诊断里不再留下过期 PID
trap '{ read -r _p < "$TMP/steps.pid"; } 2>/dev/null; [ "$_p" = "$$" ] && rm -f "$TMP/steps.pid"' EXIT
LASTF=$TMP/last_run_time
ERRN=0
SCREEN_HOLD=
# WebUI 保存配置后会发 USR1：打断当前睡眠，立刻重读配置并重新判断（目标值/活跃时间等改动即时生效）
trap 'WAKE=1' USR1
echo "$$" > "$TMP/steps.sig"
rm -f "$TMP/screen-hold"   # 新实例启动时清掉可能残留的息屏标记

while :; do
	# 仅首轮保留 stderr（落盘到 steps.err 供诊断启动失败），之后丢弃
	[ -n "$QUIET" ] && exec 2>/dev/null
	QUIET=1

	set -- $(date '+%Y-%m-%d %H %M %u %s')
	DAY=$1; WD=$4; NOW=$5
	tomin "$2:$3"; MIN=$T
	LOG=$LOGD/$DAY.log
	mkdir -p "$LOGD"

	load_conf
	plan

	# 后台刷新今日步数快照：守护进程常驻，每 60 秒查一次系统库总量写入缓存，
	# 供 WebUI 打开时零查询秒开（节流在函数内部，未到间隔立即返回，极廉价）。
	# 放在循环最顶部，任何运行分支（活跃 / 息屏 / 等待）都会维持缓存新鲜。
	snap_refresh_bg "$STEP" >/dev/null 2>&1

	# ---------- 省电：低电量且未充电时暂停，不累计时间银行 ----------
	if power_lowbat_nibu; then
		echo "$NOW" > "$LASTF"
		desc "当前运行状态: 低电量暂停（$POWER_WHY）"
		nap 60
		continue
	fi

	# ---------- 作息：午休时段暂停，不累计时间银行 ----------
	if agenda_break_nibu "$MIN"; then
		echo "$NOW" > "$LASTF"
		desc "当前运行状态: 午休暂停 $BREAK_S-$BREAK_E"
		nap 30
		continue
	fi

	# ---------- 跨日处理 ----------
	if [ ! -f "$LOG" ]; then
		# 配置暂时读不到（开机后存储刚就绪）时先等，最多约 3 分钟，避免按空配置运行
		if [ "$CFG" = "$NL" ] && [ "${CFGWAIT:=0}" -lt 18 ]; then
			CFGWAIT=$((CFGWAIT+1)); nap 10; continue
		fi
		# 明确设为“不保留日志”时，进入新的一天清空旧日志
		isno 是否保留日志 && rm -rf "$LOGD"/*
		if isno 24点过后是否自动重新运行; then
			log "Exit ! 已设置24点过后不自动运行"
			desc "当前运行状态: Stopped 24点停运"
			echo nextday > "$TMP/disabled"
			exit 1
		fi
		desc "当前运行状态: Running 运行中"
		log ">>开始记录今日运行状态<<"
	rm -f "$TMP/disabled"
fi

	# ---------- 倍数跟随模式：独立循环，跟随真实步数 × 倍数补写 ----------
	# 每轮读系统库实时总量 → 真实步数 = 总量 − 账本写入 → 把模块写入补到 真实×(倍数−1)，
	# 于是系统库总步数 = 真实×倍数。写入同时进系统库和账本，真实步数不被自身污染，逻辑自洽。
	# 绕过时间银行/条/合并/息屏累积：倍写由「真实步数」驱动，与条数、息屏无关；没走路就不写。
	pace_mode_nibu
	if [ "$PACE_MODE" = follow ]; then
		target_of
		FSYS=
		if FSYS=$(sysday "$(date -d "$DAY" +%s)" 2>/dev/null); then
			case $FSYS in ''|*[!0-9]*) FSYS= ;; esac
		fi
		if [ -z "$FSYS" ]; then
			# 读不到系统计步库：纯跟随策略下不臆造步数，30 秒后重试
			desc "当前运行状态: 等待系统计步库（倍数模式跟随真实步数）"
			nap 30
			continue
		fi
		ledger_day_nibu "$DAY"; FADDED=$LEDGER_ADDED
		REAL=$((FSYS - FADDED)); [ "$REAL" -lt 0 ] && REAL=0
		num 真实步数倍数 2; FM=$V
		case $FM in ''|*[!0-9]*) FM=2 ;; esac
		[ "$FM" -lt 1 ] && FM=1
		[ "$FM" -gt 100 ] && FM=100
		SHOWN=$((REAL * FM))
		# 达标判定：按放大后的总步数，用倍数模式独立目标
		if [ "$SHOWN" -ge "$TARGET" ]; then
			log "达到设定值:$SHOWN步（真实 $REAL ×$FM），提前停止运行。"
			desc "当前步数: $SHOWN | 真实 $REAL ×$FM | 已达到设定值停止"
			echo target > "$TMP/disabled"
			exit 2
		fi
		follow_apply_nibu "$REAL" "$FM" "$FADDED" "$NOW" 60
		if [ "$FOLLOW_ERR" -eq 0 ] && [ "$FOLLOW_WROTE" -gt 0 ]; then
			log "倍数跟随: 真实 $REAL ×$FM → 目标 $SHOWN，本轮补写 ${FOLLOW_WROTE} 步"
		fi
		FSTAT=运行中
		[ "$FOLLOW_NEED" -le 0 ] && FSTAT=已同步
		[ "$FOLLOW_ERR" -eq 1 ] && FSTAT=写入失败
		desc "当前步数: $SHOWN | 真实 $REAL ×$FM | $FSTAT"
		echo "$NOW" > "$LASTF"
		power_limits_nibu; nap "$POWER_INTERVAL"
		continue
	fi

	# ---------- 当前步数：账本派生（base + 账本累计），账本/系统库都读不到再兜底 ----------
	total_of "$LOG"
	if [ "$HAS" -eq 0 ]; then
		if SYS=$(sys "$(date -d "$DAY" +%s)"); then
			STEP=$SYS
		else
			log "[系统拦截查询] 原因: $SYS"
			STEP=0
		fi
	fi

	target_of
	if [ "$STEP" -ge "$TARGET" ]; then
		log "达到设定值:$STEP步，提前停止运行。"
		desc "当前步数: $STEP | 已达到设定值停止"
		echo target > "$TMP/disabled"
		exit 2
	fi

	# ---------- 作息与间隔 ----------
	range_of
	# 每条间隔：纯秒数，默认 60 秒；非法值回退默认
	confv 每条间隔 60; IV=$V
	case $IV in ''|*[!0-9]*) SEC=60 ;; *) SEC=$IV ;; esac
	[ "$SEC" -gt 0 ] || SEC=60

	# 条与唤醒周期分离：SEC 决定「每条多少步 / 欠账多少条」，NAP 决定后台多久醒一次。
	# 旧版直接 nap "$SEC"（默认 60 秒），于是息屏时也每分钟写一条；现在默认一个写入间隔
	# 只醒一次，息屏期间更是由下面的「息屏累积」分支完全停写，亮屏后一次性补回欠账。
	power_limits_nibu
	NAP=$POWER_INTERVAL

	# 未到活跃时间：只对齐时间银行；每次最多睡 30 秒且不越过开始时间，到点立即开始
	if [ "$MIN" -lt "$MS" ]; then
		echo "$NOW" > "$LASTF"
		desc "当前运行状态: 等待活跃时间 $S-$E"
		W=$(( (MS-MIN)*60 )); [ "$W" -gt 30 ] && W=30
		nap "$W"
		continue
	fi

	# ---------- 到达结束时间：按收尾方式处理（直接停止 / 瞬间补齐 / 渐进补齐）----------
	if [ "$MIN" -ge "$ME" ]; then
		power_finish_mode_nibu
		case $POWER_FM in
			instant|ramp)
				DIFF=$((TARGET-STEP))
				if [ "$DIFF" -gt 0 ]; then
					[ "$POWER_FM" = ramp ] && log "到达设定结束时间($E)，渐进收尾补齐剩余差值: $DIFF 步"
					[ "$POWER_FM" = instant ] && log "到达设定结束时间($E)，瞬间补齐剩余差值: $DIFF 步"
					if OUT=$(add "$DIFF" "$NOW"); then
						ledger_add_nibu "$DIFF" "$NOW" 1
						desc "当前步数: $TARGET | 收尾补齐: ${DIFF}步 | 已停止"
					else
						log "[收尾补齐失败] 原因: $OUT"
						desc "当前步数: $STEP | 收尾补齐失败 | 已停止"
					fi
				else
					desc "当前步数: $STEP | 已达标 | 已停止"
				fi
				;;
			*)
				log "到达设定结束时间($E)，今日计步结束。"
				desc "当前步数: $STEP | 活跃时间结束已停止" ;;
		esac
		echo endtime > "$TMP/disabled"
		exit 2
	fi

	# ---------- 重启恢复：不追补关机期间的欠账 ----------
	if [ -f "$TMP/boot-recovery" ]; then
		echo "$NOW" > "$LASTF"
		rm -f "$TMP/boot-recovery"
		desc "当前步数: $STEP | 运行中"
		nap "$SEC"
		continue
	fi

	# ---------- 时间银行 ----------
	if [ -f "$LASTF" ]; then read -r LAST < "$LASTF" 2>/dev/null || LAST=; else LAST=; fi
	case $LAST in ''|*[!0-9]*) LAST=$NOW; echo "$NOW" > "$LASTF" ;; esac
	[ "$LAST" -gt "$NOW" ] && LAST=$NOW

	LOOPS=$(( (NOW-LAST) / SEC ))

	# ---------- 息屏累积：屏幕熄灭就停写，欠账留到亮屏后一次性摊回补写 ----------
	# 关键：continue 前绝不更新 LASTF，欠账一直累加；亮屏后由时间银行一次算出 LOOPS 条，
	# 再由 power_merge_nibu 压成少量长记录，日志里就会出现「时光机补写」。
	# 屏幕状态读不到时 screen_state 返回 unknown，这里按亮屏处理，不会误停写。
	if [ "$POWER_SCREEN_MERGE" = 1 ]; then
		screen_state
		if [ "$SCREEN" = off ]; then
			[ "$SCREEN_HOLD" = 1 ] || log "[息屏累积] 停止逐条写入，欠账保留，亮屏后一次性补写。"
			SCREEN_HOLD=1
			: > "$TMP/screen-hold"   # 供 WebUI 状态显示「息屏累积中」
			desc "当前运行状态: 息屏累积中（不写入，亮屏后一次性补写）"
			nap "$POWER_SCREEN_POLL"
			continue
		fi
		rm -f "$TMP/screen-hold"
		if [ "$SCREEN_HOLD" = 1 ]; then
			log "[亮屏恢复] 一次性补写息屏期间累计的 ${LOOPS} 条欠账。"
			SCREEN_HOLD=
		fi
	else
		rm -f "$TMP/screen-hold"
		SCREEN_HOLD=
	fi

	if [ "$LOOPS" -le 0 ]; then
		desc "当前步数: $STEP | 运行中"
		# 还没攒够一条：睡到下一个写入间隔，不要每分钟空转
		W=$(( NAP - (NOW-LAST) )); [ "$W" -ge 1 ] || W=1
		[ "$W" -gt "$NAP" ] && W=$NAP
		nap "$W"
		continue
	fi
	# 休眠追溯上限（默认 2 小时，可在配置里调整；息屏累积超过上限的部分不再补写）
	power_limits_nibu
	CM=$POWER_CATCHUP_MAX
	if [ $((NOW-LAST)) -gt "$CM" ]; then
		LAST=$((NOW-CM))
		LOOPS=$((CM/SEC))
		[ "$LOOPS" -ge 1 ] || LOOPS=1
	fi
	# 合并写入策略：把大量零碎补写压缩成少量长记录，总量不变、更省电
	power_merge_nibu "$LOOPS" "$SEC"

	# ---------- 写入 ----------
	# 自动配速：按活动曲线与剩余目标动态决定每条步数；手动模式沿用原有的随机/固定步数
	pace_mode_nibu
	MODE=$PACE_MODE
	if [ "$MODE" != auto ]; then
		if on 随机步数; then
			num A随机步数 10; RA=$V
			num B随机步数 118; RB=$V
			MODE=rand
		else
			num 固定步数 1; FIXED=$V
			MODE=fixed
		fi
	fi

	ADDED=0; ERR=0; I=1
	while [ "$I" -le "$LOOPS" ]; do
		case $MODE in
			# 配速按「每条」算（SEC），合并后 ADD=BASE*MULT 才等于 MULT 条的总量；
			# 旧版误传 $TS（合并后的条长），自动配速下会把步数放大 MULT 倍
			auto) pace_tick_nibu "$((STEP+ADDED))" "$TARGET" "$MIN" "$ME" "$SEC"; BASE=$R ;;
			rand) rnd "$RA" "$RB"; BASE=$R ;;
			*) BASE=$FIXED ;;
		esac
		[ "$BASE" -le 0 ] && break
		ADD=$((BASE*MULT))
		# 时光机：把补写记录摊回欠账区间
		if [ "$LOOPS" -eq 1 ]; then
			STAMP=$NOW
		else
			STAMP=$((LAST + I*TS))
			[ "$STAMP" -gt "$NOW" ] && STAMP=$NOW
		fi
		if OUT=$(add "$ADD" "$STAMP"); then
			ledger_add_nibu "$ADD" "$STAMP" "$TS"
			ADDED=$((ADDED+ADD))
			I=$((I+1))
			[ $((STEP+ADDED)) -ge "$TARGET" ] && break
		else
			ERR=1
			break
		fi
	done

	if [ "$ERR" -eq 0 ]; then
		ERRN=0
		# 日志只记「事件」，不记每条流水。判断依据是有无事件标签：
		#   事件标签（时光机补写：亮屏后补欠账 / 合并长记录）→ 写入日志；
		#   纯「本轮补写 N 步」及仅带 [智能配速] 修饰的每条流水 → 不写（逐条明细已在账本，
		#   避免像旧版那样每条刷一条、把真正需要关注的事件淹没）。
		# 用户看到的是：本轮补写带方括号事件标签的 + 亮屏恢复/息屏累积/启停/错误/撤销等全部事件。
		EVENT_NOTE=
		if [ "$MULT" -gt 1 ]; then
			EVENT_NOTE=" [时光机补写: ${ALOOPS} 条合并为 ${LOOPS} 条长记录]"
		elif [ "$ALOOPS" -gt 1 ]; then
			EVENT_NOTE=" [时光机补写: ${ALOOPS} 条逐条摊回]"
		fi
		MODE_NOTE=
		[ "$MODE" = auto ] && MODE_NOTE=" [智能配速]"
		if [ -n "$EVENT_NOTE" ]; then
			log "本轮补写 ${ADDED} 步${EVENT_NOTE}${MODE_NOTE}"
		fi
		desc "当前步数: $((STEP+ADDED)) | 运行中"
		# 按真实欠账时长推进，不受合并粒度的取整影响；否则 LASTF 会超前、下一轮少补
		echo $((LAST + ALOOPS*SEC)) > "$LASTF"
		nap "$NAP"
	else
		# 写入失败：已写成功的部分照常记账（避免重复补写），剩余欠账保留到成功后一并补上；30 秒后重试
		if [ "$ADDED" -gt 0 ]; then
			log "[部分写入] 本轮已补 ${ADDED} 步（$((I-1))/${LOOPS} 条成功），余量下轮续补"
			echo $((LAST + (I-1)*TS)) > "$LASTF"
		fi
		# 连续失败只记前几次，避免刷屏
		ERRN=$((ERRN+1))
		if [ "$ERRN" -le 3 ] || [ $((ERRN % 20)) -eq 0 ]; then log "[系统拦截写入] 原因: $OUT"; fi
		desc "当前步数: $STEP | 写入失败，30秒后重试"
		nap 30
	fi
done
