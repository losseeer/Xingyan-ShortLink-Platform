#!/usr/bin/env bash
# M4-02：把历史行的 bit0（被频控拦下）回填进 risk_flags。
#
# 为什么不写进 deploy/compose/init/clickhouse/01-click-event.sql：ClickHouse 的 init SQL 没有条件判断，
# 放进去等于每次 make ch-schema 都新起一条 mutation 并重写 part；幂等重放的文件里不该藏重写数据的动作。
# DDL 留在 init SQL（ADD COLUMN IF NOT EXISTS 是真幂等），回填单独放这里，可重跑：
# 第二次跑时待回填为 0，语句根本不会发。
#
# 只针对评分层上线前的历史行，且要赶在读侧开始按 bit0 判定之前跑完。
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
# 末行计数顺带复查读侧即时性：mutation 完成后立刻能读到新值
echo "RESULT risk-backfill pending=$PENDING before=$BEFORE after=$AFTER seconds=$(( $(date +%s) - T0 ))"
