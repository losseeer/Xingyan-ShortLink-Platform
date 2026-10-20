#!/usr/bin/env bash
# M5-01 验收（归因回传的**跨分钟接缝**，DESIGN 6.3-3；外部评审 F1）。
#
# 这条脚本存在的理由是：accept-m3-03 全程用 POST /internal/attribution/push **手动**触发，
# 一次都没让"定时"自己跑过两轮以上。于是"相邻两轮的首尾相接"这件事从没被断言过——
# 而定时轮次的窗口是 [截断now - lookback, 截断now)，间隔是 interval；
# lookback(3) < interval(5min) 时**每轮之间有 2 个分钟桶永远不会进任何窗口**。
# 看板对不上账的症状就是这个：不是数错，是有些分钟平台根本没收到过。
#
# 所以本脚本刻意把 consumer 配成"违反 lookback ≥ 间隔分钟 + 1"的形状（间隔 2min、回看 1），
# 让缺陷在最小时间尺度上放大：修复前必然缺桶，修复后由代码侧的下限自动抬到 3。
#
# 断言分两层，缺一不可：
#   D 接缝无缝：ClickHouse 里"有点击的分钟"集合 ⊆ 平台账本里"收到的分钟"集合。
#     基准取 CH 而不是脚本自己的记账，是因为两边读的都是**点击侧墙上时钟**（DESIGN 4.2），
#     脚本再记一份只会多一个可能说谎的时钟。
#   F 重叠不重复计：窗口重叠后同一分钟会被推多次，桶必须**覆盖**而不是累加——
#     只证 D 不证 F 的话，"把所有分钟都推 N 遍"也能过。
# 前置：make images && make up && make db-init。跑完会把 push 的三个环境变量复位到 compose 默认。
# 时长：流量 6 分钟 + 末尾等 ≥2 轮，实测 ~11 分钟；这是接缝测试的固有成本（跨轮只能靠真跨轮）。
set -uo pipefail
source "$(dirname "$0")/lib-devenv.sh"

ADMIN="${ADMIN_DIRECT:-http://localhost:8030}"
CONSUMER="${CONSUMER_DIRECT:-http://localhost:8040}"
MOCK="${MOCK_DIRECT:-http://localhost:8050}"
IP="${NGINX_ENTRY_IP:-127.0.0.1}"
PORT="${NGINX_PORT:-80}"
TENANT=1001
RUN=$(date +%s)
CP="p-m501-$RUN"
CH="c-m501-$RUN"
CODE_FILE="/tmp/m501-code.$RUN.txt"
PY="/tmp/m501-verify.$RUN.py"

INTERVAL_MS=120000          # 2 分钟一轮
CFG_LOOKBACK=1              # 只回看 1 个分钟：修复前 = 每两轮丢一轮
TRAFFIC_MINUTES=6           # 每分钟一击，铺出 6 个"该被收到"的分钟
ROUNDS_MIN=3                # 至少跑满 3 轮定时（否则"跨轮"这句不成立）

pass=0; fail=0
check() { if [[ "$2" == "$3" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 expect=$2 actual=$3"; ((fail++)); fi; }
truthy() { if [[ "$2" == "1" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 ($3)"; ((fail++)); fi; }
note() { echo "     · $*"; }

MY() { $MYSQL_CLI -N -B -e "$1"; }
CHQ() { curl -s -u "$CH_CRED" 'http://127.0.0.1:8123/' --data-binary "$1" | tr -d '\r'; }
metric() { # 与 m3-03 同一份写法：无标签指标的名字后面是结尾/空格/{，少"结尾"这支会永远读成 0
  local v
  v=$(curl -s -m 5 "$CONSUMER/actuator/prometheus" \
      | awk -v n="$2" -v l="${3:-}" '$1 ~ ("^" n "($|[[:space:]]|\\{)") && (l == "" || index($1,l)>0) {print $2; exit}')
  echo "${v:-0}"
}
set_push_env() { # <enabled> <interval-ms> <lookback> → 回显容器里真正生效的两个值
  XSL_PUSH_ENABLED=$1 XSL_PUSH_INTERVAL=$2 XSL_PUSH_LOOKBACK=$3 $COMPOSE up -d --wait consumer >/dev/null 2>&1
  printf '%s/%s' \
    "$(docker exec xsl-consumer-1 printenv XSL_PUSH_INTERVAL 2>/dev/null)" \
    "$(docker exec xsl-consumer-1 printenv XSL_PUSH_LOOKBACK 2>/dev/null)"
}
create_link() {
  local body resp code
  body=$(printf '{"origin_url":"https://mock.ticketsales.test/%s","channel_id":"%s","campaign_id":"%s","promoter_id":"pr-m501","redirect_type":1,"rate_limit_per_minute":600}' "$CP" "$CH" "$CP")
  resp=$(curl -s -X POST "$ADMIN/api/v1/links" -H 'Content-Type: application/json' \
    -H "X-Tenant-Id: $TENANT" -H "Idempotency-Key: m501-$RUN-$RANDOM" -d "$body")
  code=$(printf '%s' "$resp" | sed -n 's/.*"short_code":"\([A-Za-z0-9]*\)".*/\1/p')
  [[ -n "$code" ]] || { echo "FATAL 建链失败：$resp" >&2; exit 1; }
  printf '%s\n' "$code" > "$CODE_FILE"
  echo "$code"
}

cat > "$PY" <<'PYVERIFY'
# 读两份 "分钟<TAB>数" 的 TSV，输出一行一行的判定（yes/no + 说明），供 bash 侧 check 消费。
# 为什么写文件而不是 python3 -c "..."：macOS 的 bash 3.2 会把多行 -c 里的引号解析错位（M4-08 踩过）。
import sys

def load(path):
    out = {}
    with open(path) as f:
        for line in f:
            line = line.rstrip("\r\n")
            if not line.strip():
                continue
            minute, value = line.split("\t")
            out[minute.strip()] = value.strip()
    return out

def minutes(d):
    import datetime
    return sorted(datetime.datetime.strptime(m, "%Y-%m-%d %H:%M:%S") for m in d)

mode = sys.argv[1]
expected = load(sys.argv[2])           # CH：有点击的分钟 → 该分钟点击数
received = load(sys.argv[3])           # mock：平台账本里的分钟 → 落账数

if mode == "precondition":
    ms = minutes(expected)
    if not ms:
        print("no|CH 里一个分钟桶都没有：流量没落地，后面的判定不成立"); sys.exit(0)
    span = int((ms[-1] - ms[0]).total_seconds() // 60) + 1
    print(("yes" if span == len(ms) else "no") +
          "|分钟 %d 个、跨度 %d 个：起点 %s 终点 %s" % (len(ms), span, ms[0], ms[-1]))
elif mode == "gap":
    missing = sorted(set(expected) - set(received))
    print(("yes" if not missing else "no") +
          "|应有 %d 个分钟、收到 %d 个%s" % (len(expected), len(set(expected) & set(received)),
             ("；缺 " + "、".join(missing)) if missing else ""))
elif mode == "overlap":
    bad = []
    for m in sorted(set(expected) & set(received)):
        if expected[m] != received[m]:
            bad.append("%s CH=%s mock=%s" % (m, expected[m], received[m]))
    print(("yes" if not bad else "no") +
          "|逐分钟比 pv，%d 个可比桶%s" % (len(set(expected) & set(received)),
             ("；不符 " + "、".join(bad)) if bad else "（重叠窗口是覆盖不是累加）"))
else:
    print("no|未知模式 " + mode); sys.exit(0)
PYVERIFY

cleanup() {
  set +u
  # 复位到 compose 默认（空串让 ${XSL_PUSH_INTERVAL:-300000} 走默认支路），别把 2 分钟一轮留在活体环境里
  XSL_PUSH_ENABLED= XSL_PUSH_INTERVAL= XSL_PUSH_LOOKBACK= $COMPOSE up -d consumer >/dev/null 2>&1
  if [[ -s "$CODE_FILE" ]]; then
    local codes in
    codes=$(cat "$CODE_FILE"); in=$(printf "'%s'," $codes); in="(${in%,})"
    MY "DELETE FROM xsl_00.short_link WHERE short_code IN $in; DELETE FROM xsl_01.short_link WHERE short_code IN $in;
        DELETE FROM xsl_00.link_route WHERE short_code IN $in; DELETE FROM xsl_01.link_route WHERE short_code IN $in;
        DELETE FROM xsl_00.code_tenant_index WHERE short_code IN $in; DELETE FROM xsl_01.code_tenant_index WHERE short_code IN $in;
        DELETE FROM xsl_00.outbox WHERE aggregate_id IN $in; DELETE FROM xsl_01.outbox WHERE aggregate_id IN $in;
        DELETE FROM xsl_00.short_code_pool WHERE short_code IN $in; DELETE FROM xsl_01.short_code_pool WHERE short_code IN $in;" >/dev/null
    for c in $codes; do $COMPOSE exec -T redis redis-cli DEL "sl:r:$c" "sl:code:$c" >/dev/null 2>&1; done
    CHQ "ALTER TABLE xsl.click_event DELETE WHERE short_code IN $in" >/dev/null
  fi
  local seen ids
  seen=$(MY "SELECT DISTINCT batch_id FROM xsl_mock.attribution_stat WHERE campaign_id LIKE 'p-m501-%';")
  MY "DELETE FROM xsl_mock.attribution_stat WHERE campaign_id LIKE 'p-m501-%';" >/dev/null
  ids=$(printf '%s\n%s' "$seen" "" | tr ' ' '\n' | grep -v '^$' | sort -u)
  if [[ -n "$ids" ]]; then
    in=$(printf "'%s'," $ids); in="(${in%,})"
    MY "DELETE FROM xsl_mock.attribution_batch WHERE batch_id IN $in;" >/dev/null
  fi
  rm -f "$PY" "/tmp/m501-ch.$RUN.txt" "/tmp/m501-mock.$RUN.txt" "$CODE_FILE"
}
trap cleanup EXIT

echo "== M5-01 归因回传跨分钟接缝（run=$RUN campaign=$CP，间隔 ${INTERVAL_MS}ms / 配置回看 ${CFG_LOOKBACK}）=="

# ---------------- P0 前置 ----------------
CS=$(curl -s -m 5 "$CONSUMER/actuator/health"); MS=$(curl -s -m 5 "$MOCK/actuator/health")
truthy "P0-consumer-up" "$( [[ "$CS" == *'"status":"UP"'* ]] && echo 1 || echo 0 )" "consumer 健康"
truthy "P0-mock-up" "$( [[ "$MS" == *'"status":"UP"'* ]] && echo 1 || echo 0 )" "mock 宣发平台健康"

# ---------------- A 配置真的透传（interval 从没被断过） ----------------
echo "-- A 透传：容器里真正生效的 interval / lookback"
EFFECTIVE=$(set_push_env true "$INTERVAL_MS" "$CFG_LOOKBACK")
check "A-interval-pass-through" "$INTERVAL_MS/$CFG_LOOKBACK" "$EFFECTIVE"
note "容器内 printenv 读到 $EFFECTIVE（yml 的 \${XSL_PUSH_INTERVAL:...} 只有真透传才算数）"

# ---------------- B 铺跨分钟流量 ----------------
echo "-- B 每分钟一击，铺 $TRAFFIC_MINUTES 个分钟"
CODE=$(create_link)
note "短码 $CODE"
for i in $(seq 1 $TRAFFIC_MINUTES); do
  now=$(date +%s)
  wait=$(( (now / 60 + 1) * 60 + 3 - now ))      # 睡到下一分钟的第 3 秒：保证这一击落进新的一分钟
  [[ "$wait" -gt 0 ]] && sleep "$wait"
  for k in 1 2 3; do
    curl -s -o /dev/null -m 10 --resolve "xy1.test:$PORT:$IP" "http://xy1.test:$PORT/s/$CODE"
  done
  echo "     · 第 $i 分钟已投 3 击（$(date '+%H:%M:%S')）"
done

# 等最后一击真的落进 CH（Kafka 攒批 + async_insert，"发完"到"查得到"中间有窗口）
landed=0; tries=0
while [[ $tries -lt 30 ]]; do
  [[ "$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code='$CODE'")" == "18" ]] && { landed=1; break; }
  sleep 2; tries=$((tries + 1))
done
truthy "B-clicks-landed-in-ch" "$landed" "18 击在 $((tries * 2))s 内落进 ClickHouse"

# ---------------- C 定时真的跨了 ≥3 轮 ----------------
echo "-- C 让定时自己跑：轮次数从容器重建起算"
ROUNDS=$(metric "$CONSUMER" xsl_push_seconds_count)
while [[ "$(printf '%s' "$ROUNDS" | awk '{print ($1>='"$ROUNDS_MIN"')?1:0}')" == "0" ]]; do
  sleep 15
  ROUNDS=$(metric "$CONSUMER" xsl_push_seconds_count)
  [[ $(( $(date +%s) - now )) -gt 420 ]] && break
done
ROUNDS=$(printf '%s' "$ROUNDS" | awk '{printf "%d", $1}')
truthy "C-ran-across-rounds" "$( [[ ${ROUNDS:-0} -ge $ROUNDS_MIN ]] && echo 1 || echo 0 )" "本轮配置下跑过 $ROUNDS 次定时（≥$ROUNDS_MIN 才算跨轮）"

# ---------------- D 接缝：有点击的分钟必须都被收到 ----------------
# 先等"最后一个分钟被关闭之后至少一轮"真的跑完，否则会把「还没来得及推」当成「接缝有洞」——
# 这个错在 M4-08 的 H 段已经记过一次（反向的错：等过头，数据掉出回看范围）。
# 判据用 xsl_push_seconds_count 相对 C 段读到的小于等于即"新轮还没开始跑"，等它 +1 最多再 +120s。
LAST_ROUND_TS=$(curl -s -m 5 "$CONSUMER/actuator/prometheus" | awk '/^xsl_push_seconds_count/ {print $2}')
sleep "$(( INTERVAL_MS / 1000 ))"                     # 一整个轮距：这一轮必然已经开始
for _ in $(seq 1 12); do
  NOW_TS=$(curl -s -m 5 "$CONSUMER/actuator/prometheus" | awk '/^xsl_push_seconds_count/ {print $2}')
  [[ "$(printf '%s' "$NOW_TS $LAST_ROUND_TS" | awk '{print ($1+0>$2+0)?1:0}')" == "1" ]] && break
  sleep 10
done
note "读到最后一个分钟之后又跑完一轮（xsl_push_seconds_count ${LAST_ROUND_TS:-0} → ${NOW_TS:-0}）"
CHQ "SELECT toStartOfMinute(click_time) AS m, count() AS c FROM xsl.click_event FINAL WHERE short_code='$CODE' GROUP BY m ORDER BY m" > "/tmp/m501-ch.$RUN.txt"
MY "SELECT minute, pv FROM xsl_mock.attribution_stat WHERE campaign_id='$CP' AND channel_id='$CH';" | tr -d '\r' > "/tmp/m501-mock.$RUN.txt"
PRE=$(python3 "$PY" precondition "/tmp/m501-ch.$RUN.txt" "/tmp/m501-mock.$RUN.txt")
truthy "D-precondition-traffic-contiguous" "$( [[ "${PRE%%|*}" == yes ]] && echo 1 || echo 0 )" "${PRE#*|}"
GAP=$(python3 "$PY" gap "/tmp/m501-ch.$RUN.txt" "/tmp/m501-mock.$RUN.txt")
truthy "D-window-seam-no-gap" "$( [[ "${GAP%%|*}" == yes ]] && echo 1 || echo 0 )" "${GAP#*|}"

# ---------------- E 下限守卫留痕 ----------------
WARN=$(docker logs xsl-consumer-1 2>&1 | grep -c '回看下限')
truthy "E-guard-warn-logged" "$( [[ ${WARN:-0} -ge 1 ]] && echo 1 || echo 0 )" "启动日志里出现 $WARN 次「回看下限」（守卫要能被观测到，不然等于靠文档提醒）"

# ---------------- F 重叠不重复计 ----------------
FIRST_MIN=$(head -1 "/tmp/m501-ch.$RUN.txt" | cut -f1)
LAST_MIN=$(tail -1 "/tmp/m501-ch.$RUN.txt" | cut -f1)
OV=$(python3 "$PY" overlap "/tmp/m501-ch.$RUN.txt" "/tmp/m501-mock.$RUN.txt")
truthy "F-overlap-not-double-counted" "$( [[ "${OV%%|*}" == yes ]] && echo 1 || echo 0 )" "${OV#*|}"
# 台账按**窗口范围**取，不按 attribution_stat.batch_id 反查：桶被后一轮覆盖之后 stat 里留的是最后那一批的 id，
# 前一批已经从桶上消失——反查会得到"批次数 == 桶数"这个假相等（本脚本第一版就错在这里，红得没有道理）。
# 下界取 FIRST-3（= 回看长度）而不是随便往前五分钟：再早的批次不可能覆盖本次流量，
# 而上一轮 p-m501-* 的台账在它自己的 cleanup 里已经删掉了。
RANGE="tenant_id=$TENANT AND item_count > 0 AND window_from >= '$FIRST_MIN' - INTERVAL 3 MINUTE AND window_from <= '$LAST_MIN'"
BATCH_N=$(MY "SELECT count(*) FROM xsl_mock.attribution_batch WHERE $RANGE;" | head -1)
PUSHED=$(MY "SELECT COALESCE(sum(item_count),0) FROM xsl_mock.attribution_batch WHERE $RANGE;" | head -1)
MINUTES_RECV=$(MY "SELECT count(DISTINCT minute) FROM xsl_mock.attribution_stat WHERE campaign_id='$CP';" | head -1)
RECV_TIMES=$(MY "SELECT COALESCE(sum(times_received),0) FROM xsl_mock.attribution_batch WHERE $RANGE;" | head -1)
note "窗口内台账 $BATCH_N 批、累计投递 $PUSHED 个桶、收到 $MINUTES_RECV 个不同分钟（times_received 合计 $RECV_TIMES）"
truthy "F-cross-round-redundancy" "$( [[ ${PUSHED:-0} -gt ${MINUTES_RECV:-0} ]] && echo 1 || echo 0 )" \
"重叠真的把同一分钟推了不止一遍（$PUSHED 次投递 / $MINUTES_RECV 个分钟）——这一条才是「失败轮不必另设水位」的依据"
truthy "F-ran-at-least-three-rounds" "$( [[ ${BATCH_N:-0} -ge 3 ]] && echo 1 || echo 0 )" "$BATCH_N 个批次落在本次窗口内（≥3 才叫跨轮）"

echo "== 结果 PASS=$pass FAIL=$fail =="
[[ $fail -eq 0 ]] || exit 1
