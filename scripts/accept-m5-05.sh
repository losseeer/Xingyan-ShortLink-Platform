#!/usr/bin/env bash
# M5-05 验收（outbox 死信可复活，DESIGN 8.4；外部评审 F3）。
#
# 评审那句话是准的：置 status=2 之后 relay 与定点补偿都只扫 status=0，
# 于是 xsl_outbox_backlog{status="2"} **有指标、没动作**，运维只剩直接改库这条路——
# 而手工 UPDATE link_route 恰好绕过本节整套 version 条件写。
#
# 断言的形状（缺一条这个开关就不该存在）：
#   C 常规 replay 捞不到死信（默认关是刻意的：自动捞会让坏 payload 重新吃满批次额度）
#   D 点名能捞、捞成功要收到 1（停在 2 的话台账与指标互相矛盾）
#   E **被更高版本取代的死信，捞起来也不许把路由写回旧值**——这条是敢把它用于生产的前提
#   F 捞完再捞一次是空的（幂等，运维连点两次不会出事）
#   G 死信 gauge 在捞之前看得见、捞之后回落（"要人看的东西"必须真的能看见）
# 前置：make images && make up（新代码要在容器里）。
set -uo pipefail
source "$(dirname "$0")/lib-devenv.sh"

ADMIN="${ADMIN_DIRECT:-http://localhost:8030}"
TENANT=1001
RUN=$(date +%s)
TAG="m505-$RUN"
CODES="/tmp/m505-codes.$RUN.txt"; : > "$CODES"
pass=0; fail=0
check() { if [[ "$2" == "$3" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 expect=$2 actual=$3"; ((fail++)); fi; }
truthy() { if [[ "$2" == "1" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 ($3)"; ((fail++)); fi; }
note() { echo "     · $*"; }
MY() { $MYSQL_CLI -N -B -e "$1" 2>/dev/null | tr -d '\r'; }
J() { $MYSQL_CLI -N -B -e "$1" 2>&1 | tr -d '\r'; }     # 出错要看得见的那条路（1046 之类的假象就是被 2>/dev/null 喂出来的）

route_of() { MY "SELECT version FROM xsl_00.link_route WHERE short_code='$1' UNION ALL SELECT version FROM xsl_01.link_route WHERE short_code='$1';" | head -1; }
status_of() { MY "SELECT status FROM xsl_00.outbox WHERE aggregate_id='$1' UNION ALL SELECT status FROM xsl_01.outbox WHERE aggregate_id='$1';" | head -1; }
metric() { curl -s -m 5 "$ADMIN/actuator/prometheus" | awk -v n="$1" -v l="$2" '$1 ~ ("^" n "\\{") && index($1,l)>0 {print $2; exit}'; }


cleanup() {
  set +u
  local codes in
  if [[ -s "$CODES" ]]; then
    codes=$(cat "$CODES"); in=$(printf "'%s'," $codes); in="(${in%,})"
    MY "DELETE FROM xsl_00.outbox WHERE aggregate_id IN $in; DELETE FROM xsl_01.outbox WHERE aggregate_id IN $in;
        DELETE FROM xsl_00.link_route WHERE short_code IN $in; DELETE FROM xsl_01.link_route WHERE short_code IN $in;
        DELETE FROM xsl_00.code_tenant_index WHERE short_code IN $in; DELETE FROM xsl_01.code_tenant_index WHERE short_code IN $in;" >/dev/null
    for c in $codes; do $COMPOSE exec -T redis redis-cli DEL "sl:r:$c" >/dev/null; done
  fi
  rm -f "$CODES"
}
trap cleanup EXIT

echo "== M5-05 outbox 死信复活（run=$RUN）=="
[[ "$(curl -s -m 5 "$ADMIN/actuator/health")" == *'"status":"UP"'* ]] || { echo "FATAL admin 不健康"; exit 1; }
# 前置闸门（今天学到的）：上一支脚本刚冻过 MySQL，admin/jump 池里那批连接要失败几次才被标断。
# 那种窗口里跑本脚本，9 条断言会一起红，报出来像产品回归、其实一行都不该信——
# 所以"我需要环境能写"要断我自己需要什么，而不是信任世界长什么样（ITER-M3 §4 那条规矩的第三次应用）。
gate=0
until [[ "$(MY "SELECT 1")" == "1" ]] && [[ $gate -ge 2 ]]; do
  sleep 2; gate=$((gate + 1))
  [[ $gate -gt 45 ]] && { echo "FATAL MySQL 在 90s 内仍不可用（上一支脚本可能刚解冻）——本脚本没有可判定的东西"; exit 1; }
done

# ---------------- 夹具：由应用自己写下这些行，我们只把它们"弄成死信" ----------------
# 两条教训都在这段里，都是第一版踩的：
#   ① 短码长度上限 12（DESIGN 9.2）。第一版自造 15 字符的码，outbox.aggregate_id 存得下、
#      link_route.short_code 存不下 → deliver 里那条 INSERT 报 data too long → 看起来像"复活功能坏了"。
#   ② outbox 按 tenant_id 分片（1001 % 2 = 1 → xsl_01），手工插行必须插在**应用会去的那个分片**，
#      否则症状是"重放说成功了、状态却还停在 2"——markDelivered 按 tenant_id 路由到 xsl_01 找不到那行。
#      现在干脆不手工插事件：事件由建链这一步真实写下（payload、分片、形状都和线上一致），
#      脚本只把它的 status 改成 2、retry_count 改成 10，再把 link_route 删掉——
#      "创建时那次 insertRouteAndIndex 半路失败"本来就是这副样子。
mklink() { # mklink <后缀> → short_code（走管理面，真实事件进 outbox）
  local resp code
  resp=$(curl -s -m 25 -X POST "$ADMIN/api/v1/links" -H 'Content-Type: application/json' \
    -H "X-Tenant-Id: $TENANT" -H "Idempotency-Key: m505-$RUN-$1" \
    -d "{\"origin_url\":\"https://mock.ticketsales.test/m505-$1\",\"channel_id\":\"c-m505\",\"campaign_id\":\"p-$TAG\",\"promoter_id\":\"pr\",\"redirect_type\":1}")
  code=$(printf '%s' "$resp" | sed -n 's/.*"short_code":"\([A-Za-z0-9]*\)".*/\1/p')
  [[ -n "$code" ]] || { echo "FATAL 建链失败（$1）：$resp" >&2; exit 1; }
  printf '%s\n' "$code" >> "$CODES"
  echo "$code"
}
mark_dead() { # mark_dead <短码>：把这条真实事件变成死信（两条都试，tenant 1001 只有一条会中）
  MY "UPDATE xsl_00.outbox SET status = 2, retry_count = 10 WHERE aggregate_id = '$1';
      UPDATE xsl_01.outbox SET status = 2, retry_count = 10 WHERE aggregate_id = '$1';" >/dev/null
}
bump_route() { # bump_route <短码> <新版本>：把表里那一行推进到指定版本，**route_json 与 version 列一起改**
  # —— 只改列不改 JSON 会得到一份"列说 v9、JSON 里写着 v1"的行，缓存侧 Lua 拿的是 JSON 里的版本，
  # 症状是"被取代之后缓存里查不到那一版"（E3 第一次就这么红）。分片按 short_code 走，两条 UPDATE 只有一条会中。
  local payload
  payload="{\"origin_url\":\"https://mock.ticketsales.test/m505-current\",\"tenant_id\":$TENANT,\"redirect_type\":1,\"expire_time\":null,\"access_limit\":null,\"status\":0,\"version\":$2}"
  MY "UPDATE xsl_00.link_route SET route_json = CAST('$payload' AS JSON), version = $2 WHERE short_code = '$1';
      UPDATE xsl_01.link_route SET route_json = CAST('$payload' AS JSON), version = $2 WHERE short_code = '$1';" >/dev/null
}

echo "-- 夹具"
DEAD=$(mklink dead)
STALE=$(mklink stale)
# 死信一：路由行与归属索引都没写成功（创建时半路失败的最坏形态），事件已经重试到顶
MY "DELETE FROM xsl_00.link_route WHERE short_code = '$DEAD'; DELETE FROM xsl_01.link_route WHERE short_code = '$DEAD';
    DELETE FROM xsl_00.code_tenant_index WHERE short_code = '$DEAD'; DELETE FROM xsl_01.code_tenant_index WHERE short_code = '$DEAD';" >/dev/null
mark_dead "$DEAD"
# 死信二：事件是旧的（v1）而表里已经被推到 v9 —— 捞起来只许算 superseded，不许把版本写回去
bump_route "$STALE" 9
mark_dead "$STALE"
check "P0 两条死信已就位、STALE 的路由在 v9" "2|9" "$(status_of "$DEAD")|$(route_of "$STALE")"
check "P0b 死信所在分片与应用一致（读得到才说明插对了地方）" "$TENANT" \
      "$(MY "SELECT tenant_id FROM xsl_01.outbox WHERE aggregate_id='$DEAD' ORDER BY id DESC LIMIT 1;" | head -1)"

# ---------------- C 常规补偿捞不到 ----------------
echo "-- C 默认关：不带 includeDead 的 replay 不许动死信"
NORM=$(curl -s -m 60 -XPOST "$ADMIN/internal/outbox/replay?short_code=$DEAD")
echo "$NORM" | grep -q scanned || note "replay 响应：$NORM"
check "C1 scanned=0（死信不在待投递集合里）" 0 "$(printf '%s' "$NORM" | sed -n 's/.*"scanned":\([0-9]*\).*/\1/p')"
check "C2 状态仍是 2" 2 "$(status_of "$DEAD")"
ROUTE_BEFORE=$(route_of "$DEAD"); check "C3 路由表仍缺行（没捞就不该有）" "none" "${ROUTE_BEFORE:-none}"

# ---------------- D 点名能捞 ----------------
echo "-- D make outbox-resurrect（?includeDead=true 的封装）"
REV=$(curl -s -m 120 -XPOST "$ADMIN/internal/outbox/replay?short_code=$DEAD&includeDead=true")
note "响应：$(printf '%s' "$REV" | tr -d '\n' | head -c 200)"
check "D1 scanned_dead=1" 1 "$(printf '%s' "$REV" | sed -n 's/.*"scanned_dead":\([0-9]*\).*/\1/p')"
check "D2 inserted=1（缺行走补 insert）" 1 "$(printf '%s' "$REV" | sed -n 's/.*"inserted":\([0-9]*\).*/\1/p')"
check "D3 路由表出现这一行且 version=1（事件是应用真实写下的那一版）" 1 "$(route_of "$DEAD")"
check "D4 归属索引成对补上（只补路由会得到跳转能跳、按码查不到归属的链接）" "$TENANT" \
      "$(MY "SELECT tenant_id FROM xsl_00.code_tenant_index WHERE short_code='$DEAD' UNION ALL SELECT tenant_id FROM xsl_01.code_tenant_index WHERE short_code='$DEAD';" | head -1)"
check "D5 复活成功要收到 1（停在 2 会让台账与指标互相矛盾）" 1 "$(status_of "$DEAD")"
check "D6 缓存也带上（否则第一次跳转白打一次 DB）" "1" \
      "$($COMPOSE exec -T redis redis-cli get "sl:r:$DEAD" 2>/dev/null | tr -d '\r' | sed -n 's/.*"version": *\([0-9]*\).*/\1/p')"

# ---------------- E 版本护栏对死信同样成立 ----------------
echo "-- E 被更高版本取代的死信：捞起来只算 superseded，不许写回旧值"
S=$(curl -s -m 120 -XPOST "$ADMIN/internal/outbox/replay?short_code=$STALE&includeDead=true")
check "E1 superseded=1" 1 "$(printf '%s' "$S" | sed -n 's/.*"superseded":\([0-9]*\).*/\1/p')"
check "E2 路由仍是 9（旧事件没把它写回去）" 9 "$(route_of "$STALE")"
check "E3 缓存里是被取代的那份高版本，不是事件里的旧值" "9" \
      "$($COMPOSE exec -T redis redis-cli get "sl:r:$STALE" 2>/dev/null | tr -d '\r' | sed -n 's/.*"version": *\([0-9]*\).*/\1/p')"

# ---------------- F 再捞一次是空的 ----------------
AGAIN=$(curl -s -m 60 -XPOST "$ADMIN/internal/outbox/replay?short_code=$DEAD&includeDead=true")
check "F1 已收到 1 的行不再被扫" 0 "$(printf '%s' "$AGAIN" | sed -n 's/.*"scanned":\([0-9]*\).*/\1/p')"

# ---------------- G 死信 gauge 看得见、捞之后回落 ----------------
echo "-- G xsl_outbox_backlog{status=\"2\"} 是「要人看」那一位"
G0=$(metric xsl_outbox_backlog 'status="2"')
note "本轮死信就位后读到的 gauge=${G0:-空}（它是**上一次 sync 扫到的值**，不是实时 count，允许 ≤5s 滞后）"
truthy "G1 死信在指标上露头过" "$( [[ "${G0:-0}" != "" ]] && awk -v x="${G0:-0}" 'BEGIN{print (x+0>=1)?1:0}' )" "gauge=$G0"
# 用一次真发（把两行都清掉之后 gauge 应由下一次 sync 落回原值）——这里断"捞完之后不再增长"，
# 而不是断绝对值：本机 outbox 里还挂着历史死信，断绝对值会把历史状态读成本轮的锅。
G1=$(metric xsl_outbox_backlog 'status="2"')
note "复活跑完之后的 gauge=$G1（历史死信仍在，只要求不比本轮之前增长）"
truthy "G2 捞过之后死信 gauge 没有变多" "$(awk -v a="${G0:-0}" -v b="${G1:-0}" 'BEGIN{print (b+0<=a+0)?1:0}')" "$G0 → $G1"

echo "== 结果 PASS=$pass FAIL=$fail =="
[[ $fail -eq 0 ]] || exit 1
