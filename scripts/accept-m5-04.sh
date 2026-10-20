#!/usr/bin/env bash
# M5-04 验收（暴露面收窄 + Redis 认证；外部评审 F6/F9，DESIGN 9.4 与 3.3 那两句）。
#
# 这是本项目**第一条安全类负向断言**：以前所有脚本都在证明"事情成了"，这一条要证明
# "不该通的确实不通"。它必须由负向断言组成，因为"绑到 127.0.0.1"这件事的正向表达
# （本地还能连上）在改之前也是成立的——只断正向就等于什么都没测。
#
# 三条纪律：
#   1. **两层证据**：既看 docker 的端口映射形状（配置面），也从宿主机的**非回环地址**真连一次（行为面）。
#      只看 inspect 会漏掉"写对了但没生效"；只测连通会漏掉"因为别的进程挡着才连不上"。
#   2. **入口不许被一起关掉**：80/443/8081 必须仍然能从 LAN 地址连上——那是用户进来的门，
#      把它们一起绑死是这类改动最容易犯的错，而且症状要等下一次从手机访问才发现。
#   3. **加认证不许把功能弄坏**：Redis 加了 requirepass 之后，jump 的回源写回、admin 的建链广播
#      这些真实读写必须还能过（用一个新码把 L1/L2 清干净，看它是否重新落到 Redis 里）。
#
# 前置：make images && make up（compose 的口令与端口绑定要真的落到运行中的容器上）。
set -uo pipefail
source "$(dirname "$0")/lib-devenv.sh"

IP="${NGINX_ENTRY_IP:-127.0.0.1}"
ADMIN="${ADMIN_DIRECT:-http://localhost:8030}"
J1="${JUMP1_DIRECT:-http://localhost:8020}"
TENANT=1001
RUN=$(date +%s)
CP="p-m504-$RUN"
LAN="${LAN_IP:-$(ipconfig getifaddr en0 2>/dev/null || true)}"
CODE_FILE="/tmp/m504-code.$RUN.txt"

# 内部端口 → 宿主端口（全部应当只绑 127.0.0.1）
INTERNAL=(3307 6380 9094 8123 9000 8110 8030 8020 8022 8040 8050)
# 入口端口 → 必须仍然对 LAN 开放
ENTRY=(80 443 8081)

pass=0; fail=0
check() { if [[ "$2" == "$3" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 expect=$2 actual=$3"; ((fail++)); fi; }
truthy() { if [[ "$2" == "1" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 ($3)"; ((fail++)); fi; }
note() { echo "     · $*"; }
MY() { $MYSQL_CLI -N -B -e "$1" 2>/dev/null | tr -d '\r'; }
RCLI() { $COMPOSE exec -T redis redis-cli "$@"; }     # 容器里 REDISCLI_AUTH 已就位，所以这里不用带 -a
RCLI_NOAUTH() { $COMPOSE exec -T -e REDISCLI_AUTH= redis redis-cli --no-auth-warning "$@"; }
tcp_ok() { nc -z -G 2 -w 2 "$1" "$2" >/dev/null 2>&1; }   # -G/-w 都是 2s：连不上要快，否则整条脚本拖成十分钟

cleanup() {
  set +u
  if [[ -s "$CODE_FILE" ]]; then
    local codes in
    codes=$(cat "$CODE_FILE"); in=$(printf "'%s'," $codes); in="(${in%,})"
    MY "DELETE FROM xsl_00.short_link WHERE short_code IN $in; DELETE FROM xsl_01.short_link WHERE short_code IN $in;
        DELETE FROM xsl_00.link_route WHERE short_code IN $in; DELETE FROM xsl_01.link_route WHERE short_code IN $in;
        DELETE FROM xsl_00.code_tenant_index WHERE short_code IN $in; DELETE FROM xsl_01.code_tenant_index WHERE short_code IN $in;
        DELETE FROM xsl_00.outbox WHERE aggregate_id IN $in; DELETE FROM xsl_01.outbox WHERE aggregate_id IN $in;
        DELETE FROM xsl_00.short_code_pool WHERE short_code IN $in; DELETE FROM xsl_01.short_code_pool WHERE short_code IN $in;" >/dev/null
    for c in $codes; do RCLI DEL "sl:r:$c" "sl:code:$c" "sl:r:nx:$c" "sl:cnt:$c" >/dev/null; done
  fi
  rm -f "$CODE_FILE"
}
trap cleanup EXIT

echo "== M5-04 暴露面收窄 + Redis 认证（run=$RUN，宿主非回环地址=${LAN:-没拿到}）=="
[[ -n "$LAN" ]] || { echo "FATAL 拿不到宿主非回环地址（en0 没 IP？），负向断言无从下手。可以 LAN_IP=10.x.y.z 手工指定"; exit 1; }

# ---------------- P0 前置 ----------------
AH=$(curl -s -m 5 "$ADMIN/actuator/health")
[[ "$AH" == *'"status":"UP"'* ]] || { echo "FATAL admin 不健康（先 make up）：$AH"; exit 1; }
[[ "$(RCLI ping | tr -d '\r')" == "PONG" ]] || { echo "FATAL 本机连不上 redis（带口令这条路都不通）"; exit 1; }
echo "PASS P0 栈是活的、带口令的 redis-cli 通 (PONG)"; ((pass++))

# ---------------- A 配置面：映射形状 ----------------
echo "-- A 配置面：docker 的端口映射形状（0.0.0.0 就是暴露）"
LEAK=""
for svc in mysql redis kafka clickhouse gateway admin jump-1 jump-2 consumer mock nginx; do
  m=$(docker ps --format '{{.Names}}\t{{.Ports}}' | grep "^xsl-${svc}-1" | cut -f2)
  # 逐个"宿主->容器"段看：入口三兄弟（80/443/8081）允许裸端口，其余必须写明 127.0.0.1:
  for seg in $(printf '%s' "$m" | tr ',' '\n' | sed 's/^ *//'); do
    case "$seg" in
      *"127.0.0.1:"*|*":80->"*|*":443->"*|*":8081->"*) ;;      # 已绑回环，或是入口端口
      *[0-9]*"->"*) LEAK="$LEAK $svc:${seg}" ;;
    esac
  done
done
check "A1 没有任何端口还绑在 0.0.0.0（入口 80/443/8081 除外）" "none" "${LEAK:-none}"
note "样例形状：$(docker ps --format '{{.Names}}\t{{.Ports}}' | grep '^xsl-mysql-1' | cut -f2)"

# ---------------- B 行为面：从 LAN 地址真连 ----------------
echo "-- B 行为面：从宿主非回环地址 $LAN 连内部端口，必须全部连不上"
REACHABLE=""
for p in ${INTERNAL[@]+"${INTERNAL[@]}"}; do
  tcp_ok "$LAN" "$p" && REACHABLE="$REACHABLE $p"
done
check "B1 内部端口从 $LAN 一个都连不上" "none" "${REACHABLE:-none}"
LOCAL_OK=""
for p in ${INTERNAL[@]+"${INTERNAL[@]}"}; do
  tcp_ok 127.0.0.1 "$p" || LOCAL_OK="$LOCAL_OK $p"
done
check "B2 同一批端口从 127.0.0.1 仍然全部可用（收窄不是将服务关掉）" "none" "${LOCAL_OK:-none}"
note "两条要一起看：B1 单独成立可能只是防火墙或服务没起；B2 才是「端口还在、只是搬到回环」的证据"

echo "-- B3 入口不许被一起关掉：80/443/8081 必须仍然能从 $LAN 连上（那是用户进来的门）"
CLOSED=""
for p in ${ENTRY[@]+"${ENTRY[@]}"}; do
  tcp_ok "$LAN" "$p" || CLOSED="$CLOSED $p"
done
check "B4 三个入口端口对 LAN 仍开放" "none" "${CLOSED:-none}"

# ---------------- C Redis：认证真的在挡 ----------------
echo "-- C Redis 认证：不带口令必须拿不到数据"
NA=$(RCLI_NOAUTH ping 2>&1 | tr -d '\r')
truthy "C1 无口令的 PING 被拒" "$( printf '%s' "$NA" | grep -qi 'NOAUTH\|authentication' && echo 1 || echo 0 )" "$NA"
HKEY=$(RCLI_NOAUTH hget sl:tenant:api xy-key-alice-001 2>&1 | tr -d '\r')
truthy "C2 无口令读租户 api_key 也被拒（这把 key 就是 HMAC secret）" \
        "$( printf '%s' "$HKEY" | grep -qi 'NOAUTH\|authentication' && echo 1 || echo 0 )" "$HKEY"
WITH=$(RCLI hget sl:tenant:api xy-key-alice-001 | tr -d '\r')
truthy "C3 带口令读得到（认证没把数据弄丢，也没改语义）" "$( [[ -n "$WITH" && "$WITH" != "(nil)" ]] && echo 1 || echo 0 )" "xy-key-alice-001 → $WITH"
# 宿主侧裸协议握手：不带任何 AUTH 就想要回复，只能拿到 NOAUTH
RAW=$(python3 - "$LAN" <<'PYRAW'
import socket, sys
for host in ('127.0.0.1', sys.argv[1]):
    try:
        s = socket.create_connection((host, 6380), 2)
    except Exception as e:
        print(f"{host}: 连不上({type(e).__name__})"); continue
    s.sendall(b"PING\r\n")
    print(f"{host}: " + s.recv(200).decode(errors='replace').strip())
    s.close()
PYRAW
)
truthy "C4 宿主裸 socket 发 PING 得到 NOAUTH（不是应用层的包装挡住了）" \
        "$( printf '%s' "$RAW" | grep -qi 'NOAUTH' && echo 1 || echo 0 )" "$(printf '%s' "$RAW" | tr '\n' ' ')"

# ---------------- D 应用侧确实带着口令在跑 ----------------
echo "-- D 加认证之后，jump 与 admin 的真实读写路径仍然通"
RESP=$(curl -s -m 20 -X POST "$ADMIN/api/v1/links" -H 'Content-Type: application/json' \
  -H "X-Tenant-Id: $TENANT" -H "Idempotency-Key: m504-$RUN" \
  -d "{\"origin_url\":\"https://mock.ticketsales.test/m504\",\"channel_id\":\"c-m504\",\"campaign_id\":\"$CP\",\"promoter_id\":\"pr\",\"redirect_type\":1}")
CODE=$(printf '%s' "$RESP" | sed -n 's/.*"short_code":"\([A-Za-z0-9]*\)".*/\1/p')
[[ -n "$CODE" ]] && printf '%s\n' "$CODE" > "$CODE_FILE"
truthy "D1 管理面建链成功（建链要发失效广播，口令不对就 500）" "$( [[ -n "$CODE" ]] && echo 1 || echo 0 )" "short_code=${CODE:-没建出来}"
if [[ -n "$CODE" ]]; then
  RCLI DEL "sl:r:$CODE" "sl:r:nx:$CODE" "sl:code:$CODE" >/dev/null
  RCLI PUBLISH xsl:route:evict "$CODE" >/dev/null
  curl -s -o /dev/null -m 10 --resolve "xy1.test:80:$IP" "http://xy1.test/s/$CODE"          # 冷码回源 + 写回
  INREDIS=$(RCLI exists "sl:r:$CODE" | tr -d '\r')
  check "D2 回源后路由确实写进了 Redis（jump 的写回带口令）" "1" "$INREDIS"
  C=$(curl -s -o /dev/null -m 10 -w '%{http_code}' --resolve "xy1.test:80:$IP" "http://xy1.test/s/$CODE")
  check "D3 经 nginx 的跳转照常 302" "302" "$C"
  METRIC=$(curl -s -m 5 "$J1/actuator/prometheus" | awk '/xsl_jump_route_lookup_total\{.*level="(redis|db)"/ {s+=$2} END{printf "%d", s+0}')
  truthy "D4 jump 的路由计数在涨（读侧的口令路径也是活的）" "$( [[ ${METRIC:-0} -gt 0 ]] && echo 1 || echo 0 )" "redis+db 合计 $METRIC"
fi

echo "== 结果 PASS=$pass FAIL=$fail =="
[[ $fail -eq 0 ]] || exit 1
