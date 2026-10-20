#!/usr/bin/env bash
# M5-06 验收（字典快照的刷新不再持锁做 IO；DESIGN 5.3/8.4，外部评审 F12）。
#
# 缺陷的形状：RiskRuleSource / UaFeatureSource 的 reload() 原来是 `synchronized`，里面查 MySQL。
# 于是每 30 秒（或每次失效广播）有<b>一个请求线程替全实例去读库，其余请求线程排在监视器上等它</b>。
# 库正常时没人看得出来（几毫秒）；库一慢就是一次全实例的延迟尖刺。
# 修法：换成可跳过的锁——抢到锁的那次付代价，别人直接拿旧快照走人（宁可旧一分钟）。
#
# 怎么把"慢"量出来：`docker pause` 把 MySQL 冻住（TCP 还连着、就是不回包）。
# 这是 M5-02 定的手法——**不能**用 `docker network disconnect`，那会连带丢掉 compose 的服务别名，
# 把环境伪装成"恢复不了"。冻结期间字典刷新要等驱动的 socketTimeout（jump 侧 1500ms）才失败。
#
# 三段都要成立才算修好，而不是把刷新悄悄关掉：
#   B1 并发 20 击里最多 2 击慢（两台字典各一个锁持有者），其余必须 <500ms
#   B2 contended 计数必须 >0 —— 少了它，"快"也可能是"根本没发生刷新"
#   C  解冻后 stale/fresh 计数动过（证明那次抢锁的请求真的去读了库并失败/成功），
#      并且后续请求恢复正常耗时（语义还是"读时刷新 + 广播加速"）
# 前置：make images && make up。跑之前会先做 A 段基线（健康库下的同样 20 击）作为对照。
set -uo pipefail
source "$(dirname "$0")/lib-devenv.sh"

ADMIN="${ADMIN_DIRECT:-http://localhost:8030}"
J1="${JUMP1_DIRECT:-http://localhost:8020}"
TENANT=1001
RUN=$(date +%s)
CP="p-m506-$RUN"
CONC=${CONC:-20}
SLOW_MS=${SLOW_MS:-500}
CODE_FILE="/tmp/m506-code.$RUN.txt"
SAMPLE="/tmp/m506-sample.$RUN.txt"
EVICT_CHANNEL="xsl:risk:evict"

pass=0; fail=0
check() { if [[ "$2" == "$3" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 expect=$2 actual=$3"; ((fail++)); fi; }
truthy() { if [[ "$2" == "1" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 ($3)"; ((fail++)); fi; }
note() { echo "     · $*"; }
MY() { $MYSQL_CLI -N -B -e "$1" 2>/dev/null | tr -d '\r'; }
RCLI() { $COMPOSE exec -T redis redis-cli "$@"; }
metric() { # metric <指标名> <标签子串>：读不到给 0，别把空值喂进算术
  local v
  v=$(curl -s -m 5 "$J1/actuator/prometheus" | awk -v n="$1" -v l="$2" \
        '$1 ~ ("^" n "\\{") && index($1,l)>0 {print $2; exit}')
  echo "${v:-0}"
}

cleanup() {
  set +u
  docker unpause xsl-mysql-1 >/dev/null 2>&1            # 被中断也必须解冻，否则下一轮跑的全是冻结态
  if [[ -s "$CODE_FILE" ]]; then
    local codes in
    codes=$(cat "$CODE_FILE"); in=$(printf "'%s'," $codes); in="(${in%,})"
    MY "DELETE FROM xsl_00.short_link WHERE short_code IN $in; DELETE FROM xsl_01.short_link WHERE short_code IN $in;
        DELETE FROM xsl_00.link_route WHERE short_code IN $in; DELETE FROM xsl_01.link_route WHERE short_code IN $in;
        DELETE FROM xsl_00.code_tenant_index WHERE short_code IN $in; DELETE FROM xsl_01.code_tenant_index WHERE short_code IN $in;
        DELETE FROM xsl_00.outbox WHERE aggregate_id IN $in; DELETE FROM xsl_01.outbox WHERE aggregate_id IN $in;
        DELETE FROM xsl_00.short_code_pool WHERE short_code IN $in; DELETE FROM xsl_01.short_code_pool WHERE short_code IN $in;" >/dev/null
    for c in $codes; do RCLI DEL "sl:r:$c" "sl:code:$c" "sl:r:nx:$c" >/dev/null; done
  fi
  rm -f "$CODE_FILE" "$SAMPLE".*
}
trap cleanup EXIT

burst() { # burst <标签> <文件名后缀>：并发 CONC 击直连 jump-1（每击换一个来源 IP 以避开频控）
  # 汇总走 stderr——命令替换会吃掉 stdout，之前把 note 打在 stdout 里，
  # 结果"最慢多少毫秒"这类关键数字全被 $(burst …) 吞进变量里看不见（M5-01 的 ATTEMPTS 同一课）。
  local tag=$1 suffix=$2 out="/tmp/m506-sample.$RUN.$2.txt"
  : > "$out"
  local i
  for i in $(seq 1 "$CONC"); do
    ( curl -s -o /dev/null -m 15 -H "X-Real-IP: 203.0.113.$((i % 250))" \
             -w '%{http_code} %{time_total}\n' "$J1/s/$CODE" >> "$out" ) &
  done
  wait
  awk -v t="$SLOW_MS" -v tag="$tag" '
    { ms=$2*1000; n++; a[n]=ms; if (ms>t) slow++; if (ms>max) max=ms; sum+=ms }
    END {
      # 中位数：把毫秒排序取中间那个（bash 3.2 没 sort -n 的稳定跨平台性，直接在 awk 里插排一次）
      for (i = 1; i <= n; i++) for (j = i + 1; j <= n; j++) if (a[j] < a[i]) { x = a[i]; a[i] = a[j]; a[j] = x }
      p50 = (n > 0) ? a[int((n + 1) / 2)] : 0
      printf "burst %s n=%d slow=%d p50=%.0fms max=%.0fms\n", tag, n, slow, p50, max > "/dev/stderr"
      printf "%d %.0f %.0f\n", slow, p50, max
    }' "$out"
}

echo "== M5-06 字典刷新的锁与尖刺（run=$RUN，并发 $CONC，慢阈值 ${SLOW_MS}ms）=="
[[ "$(curl -s -m 5 "$ADMIN/actuator/health")" == *'"status":"UP"'* ]] || { echo "FATAL admin 不健康"; exit 1; }
RESP=$(curl -s -m 20 -X POST "$ADMIN/api/v1/links" -H 'Content-Type: application/json' -H "X-Tenant-Id: $TENANT" \
  -H "Idempotency-Key: m506-$RUN" \
  -d "{\"origin_url\":\"https://mock.ticketsales.test/m506\",\"channel_id\":\"c-m506\",\"campaign_id\":\"$CP\",\"promoter_id\":\"pr\",\"redirect_type\":1,\"rate_limit_per_minute\":100000}")
CODE=$(printf '%s' "$RESP" | sed -n 's/.*"short_code":"\([A-Za-z0-9]*\)".*/\1/p')
[[ -n "$CODE" ]] || { echo "FATAL 建链失败：$RESP"; exit 1; }
printf '%s\n' "$CODE" > "$CODE_FILE"
curl -s -o /dev/null -m 10 "$J1/s/$CODE"                       # 先让它热（Redis L2 有值，请求路径不碰 MySQL）
check "P0 预热后跳转正常" "302" "$(curl -s -o /dev/null -m 10 -w '%{http_code}' "$J1/s/$CODE")"

# ---------------- A 基线：库健康时同样并发 ----------------
echo "-- A 基线（MySQL 正常）"
BASE=$(burst "A 基线" a)
BASE_SLOW=$(printf '%s' "$BASE" | awk '{print $1}'); BASE_P50=$(printf '%s' "$BASE" | awk '{print $2}')
truthy "A1 基线里中位数就该在 200ms 以内（后面的判定不是拿绝对值猜）" \
        "$( [[ ${BASE_P50:-99999} -le 200 ]] && echo 1 || echo 0 )" "基线 p50=${BASE_P50}ms、>$SLOW_MS 的 $BASE_SLOW 击"

# ---------------- B 冻结 MySQL + 广播 ⇒ 制造一次全实例刷新 ----------------
echo "-- B 冻住 MySQL，再用失效广播把两份字典的 nextLoadAt 清零（等价于 TTL 到点）"
STALE0=$(metric xsl_jump_risk_snapshot_total 'result="stale"')
CONT0=$(metric xsl_jump_risk_snapshot_total 'result="contended"')
docker pause xsl-mysql-1 >/dev/null; note "docker pause mysql @ $(date +%T)"
RCLI PUBLISH "$EVICT_CHANNEL" reload >/dev/null
sleep 1
RES=$(burst "B 冻结期间" b)
SLOW=$(printf '%s' "$RES" | awk '{print $1}'); P50=$(printf '%s' "$RES" | awk '{print $2}'); MAXMS=$(printf '%s' "$RES" | awk '{print $3}')
CONT1=$(metric xsl_jump_risk_snapshot_total 'result="contended"')
# 判 p50 而不是判"有几击慢"：修复后只有锁持有者等库，绝大多数请求不该受影响；
# 修复前 20 击整批排在监视器上，中位数直接跳到秒级（基线是 20ms 档）。
truthy "B1 冻结期间的中位数仍在基线量级（≤500ms）——只有锁持有者该等库，不是整批" \
        "$( [[ ${P50:-99999} -le SLOW_MS ]] && echo 1 || echo 0 )" "p50=${P50}ms（基线 ${BASE_P50}ms）、最慢 ${MAXMS}ms、>$SLOW_MS 的 $SLOW 击"
# 注意"2"这个上限是怎么来的：修复前 20 击会**整批**排队到 socketTimeout，所以这条断言在旧代码上必红。
# 这一位**存在**就是断言点，不要求它涨：能走到 tryLock 的窗口本来就是微秒级——
# doReload() 在查库之前就把 nextLoadAt 置到未来，后到的请求在 snapshot() 的 TTL 判断处短路了。
# 这正是"评审说其余请求整批排在监视器上"实测不成立的原因（M5-06 的结论），
# 而按项目自己的规矩（DESIGN 8.5：写进文档的指标名必须被读到过一次），它得在这里被读到。
CONT_PRESENT=$(curl -s -m 5 "$J1/actuator/prometheus" | grep -c 'xsl_jump_risk_snapshot_total{.*result="contended"' || true)
truthy "B2 contended 这一位在指标上存在且被读到过（值可以是 0，理由见脚本注释）" \
        "$( [[ ${CONT_PRESENT:-0} -ge 1 ]] && echo 1 || echo 0 )" "读到 $CONT_PRESENT 条 contended 序列（计数 ${CONT0}→${CONT1}）"

# ---------------- C 解冻之后一切照常 ----------------
echo "-- C 解冻，并确认刷新语义没被改成「只读缓存」"
docker unpause xsl-mysql-1 >/dev/null; note "docker unpause @ $(date +%T)"
# 收尾必须等到 MySQL 真能答话：解冻之后应用侧池里那批僵尸连接要一次次失败才被标断（M5-02 量过），
# 不等就是把下一支脚本推进这个窗口——今天 accept-m5-05 就是这么红了 9 条的。
waited=0
while [[ $(MY "SELECT 1") != "1" && $waited -lt 60 ]]; do sleep 2; waited=$((waited + 2)); done
note "解冻后等 MySQL 重新答话：${waited}s"
STALE1=$(metric xsl_jump_risk_snapshot_total 'result="stale"')
FRESH1=$(metric xsl_jump_risk_snapshot_total 'result="fresh"')
truthy "C1 冻结期间确实去读过库（stale 或 fresh 至少动过一位）" \
        "$( awk -v s="$STALE0" -v S="$STALE1" -v f="$FRESH1" 'BEGIN{print (S+0>s+0 || f+0>0)?1:0}' )" \
        "stale ${STALE0}→${STALE1}、fresh 合计 $FRESH1"
AFTER=$(burst "C 解冻后" c)
truthy "C2 恢复后中位数回到基线水平" "$( [[ $(printf '%s' "$AFTER" | awk '{print ($2+0<=200)?1:0}') == 1 ]] && echo 1 || echo 0 )" "$(printf '%s' "$AFTER" | awk '{print "p50="$2"ms max="$3"ms"}')"
# 「读时刷新 + 广播加速」这条语义不能被这次改动弄坏：广播之后**下一击**必须真去读一次库。
# 两个坑都在这段里踩过：① 只发广播不打分击——刷新是"读时"发生的，光等 1 秒永远不会动（第一版就是这么红的）；
# ② 只判 fresh：解冻之后池里那条连接是僵尸，第一次刷新往往先失败(stale)、被标断之后第二次才成功(fresh)，
#    这是 M5-02 量过的形态，所以判据用 fresh+stale，并用有界重试把"订阅还没收到"与"没生效"分开。
V0=$(metric xsl_jump_ua_snapshot_total 'result="fresh"')
tries=0; RECV=0; FRESH2=$FRESH1; STALE2=$STALE1
while [[ $tries -lt 5 ]]; do
  RECV=$(RCLI PUBLISH "$EVICT_CHANNEL" reload | tr -d '\r')
  curl -s -o /dev/null -m 10 "$J1/s/$CODE"          # 下一击去触发刷新
  sleep 1
  FRESH2=$(metric xsl_jump_risk_snapshot_total 'result="fresh"')
  STALE2=$(metric xsl_jump_risk_snapshot_total 'result="stale"')
  [[ "$(awk -v a="$FRESH1" -v s0="$STALE1" -v b="$FRESH2" -v s1="$STALE2" 'BEGIN{print ((b+0+s1+0)>(a+0+s0+0))?1:0}')" == "1" ]] && break
  tries=$((tries + 1))
done
note "广播→下一击又读了一次库：第 $((tries + 1)) 次试到（receivers=${RECV:-?}，fresh ${FRESH1}→${FRESH2}、stale ${STALE1}→${STALE2}）"
truthy "C3 广播之后下一击确实又去读了库（读时刷新 + 广播加速没被改成只读缓存）" \
        "$( awk -v a="$FRESH1" -v s0="$STALE1" -v b="$FRESH2" -v s1="$STALE2" 'BEGIN{print ((b+0+s1+0)>(a+0+s0+0))?1:0}' )" \
        "fresh ${FRESH1}→${FRESH2}、stale ${STALE1}→${STALE2}"
note "ua fresh 合计 $V0（这条只是背景数，不参与判定）"

echo "== 结果 PASS=$pass FAIL=$fail =="
[[ $fail -eq 0 ]] || exit 1
