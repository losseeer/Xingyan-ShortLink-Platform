#!/usr/bin/env bash
# M4-02：把历史行的 bit0（被频控拦下）回填进 risk_flags。
#
# 为什么不写在 deploy/compose/init/clickhouse/01-click-event.sql 里：ClickHouse 的 init SQL 没有条件判断，
# 把 mutation 放进去等于每次 `make ch-schema` 都新起一条 mutation 记录（本机 48M 行的表上，
# M4-00 实测一次全表 mutation 是 953–1879 ms 并重写 part）——幂等重放的文件里不该藏"每次都重写数据"的动作。
# 所以 DDL 在 init SQL 里（ADD COLUMN IF NOT EXISTS 是真幂等），回填这条单独放这里，可重跑：
# 第二次跑时"待回填"就是 0，语句根本不会发。
#
# 顺序要说清：M4-02…M4-06 期间 jump 写入的 risk_flags 仍是 0（评分层在 M4-04 才置位），
# 看板也还在用旧口径 `risk_score >= 25`；bit0 第一次被读是 M4-07 换公式那一刻。
# 所以这条回填必须赶在那之前跑完，且只针对评分层上线前的历史行。
set -uo pipefail
source "$(dirname "$0")/lib-devenv.sh"

CHQ() { curl -s -m 300 -u "$CH_CRED" 'http://127.0.0.1:8123/' --data-binary "$1" | tr -d '\r'; }
TABLE="xsl.click_event"

HAS=$(CHQ "SELECT count() FROM system.columns WHERE database='xsl' AND table='click_event' AND name='risk_flags'")
if [[ "$HAS" != "1" ]]; then
  echo "risk_flags 列还不存在 —— 先跑 make ch-schema（ADD COLUMN 是幂等的，老卷补列只改元数据）"
  exit 1
fi

PENDING=$(CHQ "SELECT count() FROM $TABLE WHERE risk_score >= 25 AND bitAnd(risk_flags, 1) = 0")
BEFORE=$(CHQ "SELECT count() FROM $TABLE WHERE bitAnd(risk_flags, 1) = 1")
echo "回填前：bit0 已置位 $BEFORE 行，待回填 $PENDING 行（risk_score>=25 且 bit0=0）"
[[ "$PENDING" == "0" ]] && { echo "没有要回填的行（这就是幂等：重复跑不会重发 mutation）"; exit 0; }

T0=$(date +%s)
CHQ "ALTER TABLE $TABLE UPDATE risk_flags = bitOr(risk_flags, 1) WHERE risk_score >= 25 AND bitAnd(risk_flags, 1) = 0" \
  | grep -qiE '^$|^OK' || true
DONE=""
for _ in $(seq 120); do
  N=$(CHQ "SELECT count() FROM system.mutations WHERE database='xsl' AND table='click_event' AND NOT is_done")
  [[ "$N" == "0" ]] && { DONE=1; break; }
  sleep 2
done
[[ -n "$DONE" ]] || { echo "FATAL mutation 120×2s 还没跑完（看 system.mutations 的 latest_fail_*）"; exit 2; }

AFTER=$(CHQ "SELECT count() FROM $TABLE WHERE bitAnd(risk_flags, 1) = 1")
NOW_PENDING=$(CHQ "SELECT count() FROM $TABLE WHERE risk_score >= 25 AND bitAnd(risk_flags, 1) = 0")
echo "回填后：bit0 已置位 $AFTER 行，剩余待回填 $NOW_PENDING 行，耗时 $(( $(date +%s) - T0 ))s"
if [[ "$NOW_PENDING" != "0" ]]; then
  echo "FAIL 还剩 $NOW_PENDING 行没补上（mutation 报成功但读回来不是）"
  exit 3
fi
# 读侧即时性也顺手验一条：M4-00 记下过"排队期间读到的就已是新值"，这里确认回填后立刻读得到
echo "RESULT risk-backfill pending=$PENDING before=$BEFORE after=$AFTER seconds=$(( $(date +%s) - T0 ))"
