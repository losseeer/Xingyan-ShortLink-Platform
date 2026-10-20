#!/usr/bin/env bash
# M5-03 验收（有状态容器的重启策略，DESIGN 8.3「应用容器崩溃」那一行的另一半；外部评审 F15）。
#
# 修之前：七个应用容器是 `restart: always`，五个有状态容器**一条策略都没有**。
# 后果只在守护进程或宿主机重启时露出来——应用回来了、数据库没回来，应用对着死库空转，
# 而"修好它"这件事一直是 `make up` 顺手做的（所以没人把它当成缺陷）。
#
# 断言分三条，缺一条就成了转述：
#   S1 配置面：跑着的容器上真正生效的策略（docker inspect），不是 compose 文件里写了什么。
#   S2 手法自证：先证明"kill -9 1"不是崩溃注入——它打不进容器内的 PID 1，容器根本没死。
#   S3 自愈：让 PID 1 **自己退出**（SIGTERM；SIGKILL 打不进 namespaced init，本机实测，见 S2）后 RestartCount 自己 +1——
#      RestartCount 是"Docker 拉的"与"我手动 start 的"唯一的区分证据，光看回到 running 会把它读成假的。
#   S5 不自愈的那一半：`docker stop` 之后 25s 内**不许**自己回来。这是策略本身的语义
#      （ITER-M3 实测：always 与 unless-stopped 都不覆盖人为停止），写清楚免得下一个人把它当 bug 去"修"。
# S3c 顺带钉住"重启不丢数"：数据在卷上，自愈前后关键表的行数必须逐张相等。
#
# 跑法：bash scripts/accept-m5-03.sh（会真实让 MySQL 与 nginx 各退出重启一次、Redis 停起一次，约 3 分钟）。
set -uo pipefail
source "$(dirname "$0")/lib-devenv.sh"

IP="${NGINX_ENTRY_IP:-127.0.0.1}"; PORT="${NGINX_PORT:-80}"; DOMAIN="xy1.test"
ORIGIN="http://$DOMAIN:$PORT"
ADMIN="${ADMIN_DIRECT:-http://localhost:8030}"
RESOLVE=(--resolve "$DOMAIN:$PORT:$IP")
TENANT=1001
RUN=$(date +%s)
TAG="m503-$RUN"
CODES="/tmp/m503-codes.$RUN.txt"; : > "$CODES"
ATTEMPT_FILE="/tmp/m503-attempts.$RUN.txt"; : > "$ATTEMPT_FILE"
STATEFUL=(xsl-mysql-1 xsl-redis-1 xsl-kafka-1 xsl-clickhouse-1 xsl-nginx-1)
APP=(xsl-gateway-1 xsl-admin-1 xsl-jump-1-1 xsl-jump-2-1 xsl-consumer-1 xsl-mock-1)
pass=0; fail=0

check() { if [[ "$2" == "$3" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 expect=$2 actual=$3"; ((fail++)); fi; }
truthy() { if [[ "$2" == "1" ]]; then echo "PASS $1 ($3)"; ((pass++)); else echo "FAIL $1 ($3)"; ((fail++)); fi; }
note() { echo "     · $*"; }
MY() { $MYSQL_CLI -N -B -e "$1" 2>/dev/null | tr -d '\r'; }
policy() { docker inspect -f '{{.HostConfig.RestartPolicy.Name}}' "$1" 2>/dev/null; }
restart_count() { docker inspect -f '{{.RestartCount}}' "$1" 2>/dev/null; }
state() { docker inspect -f '{{.State.Status}}' "$1" 2>/dev/null; }
health() { docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "$1" 2>/dev/null; }
wait_healthy() { # wait_healthy <容器> <上限秒> → 回到 healthy（或 none=没有健康检查）的秒数，超时给 -1
  local c=$1 lim=$2 t0=$(date +%s) h
  while :; do
    h="$(health "$c")"
    [[ "$h" == "healthy" || "$h" == "none" ]] && { echo $(( $(date +%s) - t0 )); return; }
    [[ $(( $(date +%s) - t0 )) -ge $lim ]] && { echo -1; return; }
    sleep 2
  done
}
code_of() { curl -s -o /dev/null -m 20 -w '%{http_code}' "${RESOLVE[@]}" "$@"; }
create_link() { # create_link <后缀> → short_code；**跨崩溃恢复要重试**：
  # MySQL 自己死过一次之后，admin 的连接池里那条连接是僵尸，第一击通常以 500 收场，
  # Hikari 把它标断、下一击就正常了。把"要试第几次"量出来正是这一格要的东西，
  # 只断"最后成功了"就会把"恢复要 30 秒"这种事实咽进肚子里。
  local i resp code last=""
  for i in 1 2 3 4 5 6; do
    resp=$(curl -s -m 25 -X POST "$ADMIN/api/v1/links" -H 'Content-Type: application/json' \
      -H "X-Tenant-Id: $TENANT" -H "Idempotency-Key: m503-$RUN-$1-$i" \
      -d "{\"origin_url\":\"https://mock.ticketsales.test/m503-$1\",\"channel_id\":\"c-$TAG\",\"campaign_id\":\"p-$TAG\",\"promoter_id\":\"pr\",\"redirect_type\":1}")
    code=$(printf '%s' "$resp" | sed -n 's/.*"short_code":"\([A-Za-z0-9]*\)".*/\1/p')
    if [[ -n "$code" ]]; then
      printf '%s\n' "$code" >> "$CODES"
      printf '%s' "$i" > "$ATTEMPT_FILE"       # 命令替换是子 shell：变量在这里赋值带不出去（ITER-M3 §4 同一课）
      echo "$code"
      return
    fi
    last=$resp
    sleep 2
  done
  printf '0' > "$ATTEMPT_FILE"
  echo ""
  note "建链 6 次都没成：$(printf '%s' "$last" | head -c 120)"
}
row_counts() { # 关键表逐张数一遍（崩溃前后各调一次，用来证明"重启不丢数"而不是"重启很快"）。
  # 必须自己 COUNT(*)：information_schema.tables.TABLE_ROWS 对 InnoDB 是**估算值**，
  # 一次崩溃恢复后它就漂几个数，拿它断"不丢数"会得到一条红得没有道理的断言。
  MY "SELECT CONCAT('tenant=',(SELECT COUNT(*) FROM xsl_base.tenant),
                    ' risk_rule=',(SELECT COUNT(*) FROM xsl_base.risk_rule),
                    ' ua_feature=',(SELECT COUNT(*) FROM xsl_base.ua_feature),
                    ' route00=',(SELECT COUNT(*) FROM xsl_00.link_route),
                    ' route01=',(SELECT COUNT(*) FROM xsl_01.link_route),
                    ' index00=',(SELECT COUNT(*) FROM xsl_00.code_tenant_index),
                    ' index01=',(SELECT COUNT(*) FROM xsl_01.code_tenant_index),
                    ' short00=',(SELECT COUNT(*) FROM xsl_00.short_link),
                    ' short01=',(SELECT COUNT(*) FROM xsl_01.short_link),
                    ' outbox00=',(SELECT COUNT(*) FROM xsl_00.outbox),
                    ' outbox01=',(SELECT COUNT(*) FROM xsl_01.outbox));"
}

cleanup() {
  set +u
  # 被中断也必须把状态面复位：这三个容器停在半路的话，下一轮跑什么都是假的
  [[ "$(state xsl-redis-1)" == "exited" ]] && docker start xsl-redis-1 >/dev/null 2>&1
  [[ "$(state xsl-mysql-1)" == "exited" ]] && docker start xsl-mysql-1 >/dev/null 2>&1
  [[ "$(state xsl-nginx-1)" == "exited" ]] && docker start xsl-nginx-1 >/dev/null 2>&1
  wait_healthy xsl-mysql-1 60 >/dev/null
  if [[ -s "$CODES" ]]; then
    local codes in
    codes=$(cat "$CODES"); in=$(printf "'%s'," $codes); in="(${in%,})"
    MY "DELETE FROM xsl_00.short_link WHERE short_code IN $in; DELETE FROM xsl_01.short_link WHERE short_code IN $in;
        DELETE FROM xsl_00.link_route WHERE short_code IN $in; DELETE FROM xsl_01.link_route WHERE short_code IN $in;
        DELETE FROM xsl_00.code_tenant_index WHERE short_code IN $in; DELETE FROM xsl_01.code_tenant_index WHERE short_code IN $in;
        DELETE FROM xsl_00.outbox WHERE aggregate_id IN $in; DELETE FROM xsl_01.outbox WHERE aggregate_id IN $in;
        DELETE FROM xsl_00.short_code_pool WHERE short_code IN $in; DELETE FROM xsl_01.short_code_pool WHERE short_code IN $in;" >/dev/null
  fi
  rm -f "$CODES" "$ATTEMPT_FILE"
}
trap cleanup EXIT

echo "== M5-03 有状态容器重启策略（run=$RUN）=="

# ---------------- P0 前置 ----------------
[[ "$(code_of "$ORIGIN/healthz")" != "000" ]] || { echo "FATAL nginx :$PORT 不可达（先 make up）"; exit 1; }
for c in ${STATEFUL[@]+"${STATEFUL[@]}"}; do
  [[ "$(state "$c")" == "running" ]] || { echo "FATAL $c 现在是 $(state "$c")，演练前提不成立"; exit 1; }
done
echo "PASS P0 状态面五个容器都在跑（$(for c in ${STATEFUL[@]+"${STATEFUL[@]}"}; do printf '%s ' "${c#xsl-}"; done)）"; ((pass++))

# ---------------- S1 配置面 ----------------
echo "-- S1 跑着的容器上真正生效的策略"
BAD_POLICY=""
for c in ${STATEFUL[@]+"${STATEFUL[@]}"}; do
  p="$(policy "$c")"
  [[ "$p" == "unless-stopped" ]] || BAD_POLICY="$BAD_POLICY $c=$p"
done
for c in ${APP[@]+"${APP[@]}"}; do
  p="$(policy "$c")"
  [[ "$p" == "always" ]] || BAD_POLICY="$BAD_POLICY $c=$p"
done
check "S1 五个状态容器=unless-stopped、七个应用容器=always" "none" "${BAD_POLICY:-none}"
check "S1b kafka-init 保持不重启（一次性任务）" "no" "$(policy xsl-kafka-init-1)"
note "策略读自 docker inspect（HostConfig.RestartPolicy.Name），compose 文件里写了不算——没 make up 就是旧容器的策略"

# ---------------- S2 崩溃注入的手法要先被证伪 ----------------
echo "-- S2 先确认注入手法本身：SIGKILL 打不进容器内的 PID 1（本机实测）"
BEFORE_ROWS=$(row_counts)
R0=$(restart_count xsl-mysql-1)
docker exec xsl-mysql-1 sh -c 'kill -9 1' >/dev/null 2>&1
sleep 5
K_STATE=$(state xsl-mysql-1); K_RC=$(restart_count xsl-mysql-1)
check "S2a SIGKILL 之后容器仍在跑、RestartCount 没动（所以它**不是**崩溃注入的手段）" "running" "$K_STATE"
check "S2b 同上：RestartCount 仍为 $R0" "$R0" "$K_RC"
note "内核规则：namespaced init 只收它自己装了 handler 的信号，SIGKILL 的默认动作是终止 ⇒ 直接丢掉"
note "这一条本来就是我想用来做崩溃注入的写法——先把它测红，才没有把「容器根本没死」读成「19 秒自愈」（ITER-M5 §4）"

# ---------------- S3 进程自己结束 ⇒ 重启策略该兜住 ----------------
echo "-- S3 用 SIGTERM 让 PID 1 自己退出（mysqld/nginx/JVM 都装了 SIGTERM handler，走的是「没有 API 停止请求」那条路）"
docker exec xsl-mysql-1 sh -c 'kill -TERM 1' >/dev/null 2>&1
note "kill -TERM 1 @ $(date +%T)（基线 RestartCount=$R0）"
t0=$(date +%s); SELF=-1
while [[ $(( $(date +%s) - t0 )) -lt 60 ]]; do
  R1=$(restart_count xsl-mysql-1)
  if [[ ${R1:-0} -gt ${R0:-0} ]]; then SELF=$(( $(date +%s) - t0 )); break; fi
  sleep 1
done
truthy "S3a MySQL 被 Docker 自己拉起来了（RestartCount 增加，期间我没发过 start）" \
        "$( [[ $SELF -ge 0 ]] && echo 1 || echo 0 )" "RestartCount ${R0}→${R1}、${SELF}s 内自己回来，状态 $(state xsl-mysql-1)"
SEC=$(wait_healthy xsl-mysql-1 120)
truthy "S3b MySQL 回到 healthy" "$( [[ ${SEC:--1} -ge 0 ]] && echo 1 || echo 0 )" "${SEC}s"
AFTER_ROWS=$(row_counts)
check "S3c 自愈前后关键表行数逐张相等（数据在卷上，重启不丢数）" "$BEFORE_ROWS" "$AFTER_ROWS"
note "行数形状：$(printf '%s' "$BEFORE_ROWS" | head -c 150)…"
C=$(create_link after-mysql)
truthy "S3d 自愈后管理面能建链（没再靠 make up 兜）" "$( [[ -n "$C" ]] && echo 1 || echo 0 )" \
        "short_code=${C:-没建出来}，第 $(cat "$ATTEMPT_FILE") 次成功（>1 说明连接池里的僵尸连接被一次失败换掉）"
if [[ -n "$C" ]]; then check "S3e 新建的链接真的能跳" "302" "$(code_of "$ORIGIN/s/$C")"; fi

# ---------------- S4 nginx：全站唯一入口也要自愈 ----------------
echo "-- S4 nginx 自己退出后必须回来，且不许把 502 留在原地"
N0=$(restart_count xsl-nginx-1)
docker exec xsl-nginx-1 sh -c 'kill -TERM 1' >/dev/null 2>&1
note "kill -TERM 1 @ $(date +%T)（基线 RestartCount=$N0）"
t0=$(date +%s); SELF2=-1
while [[ $(( $(date +%s) - t0 )) -lt 60 ]]; do
  N1=$(restart_count xsl-nginx-1)
  if [[ ${N1:-0} -gt ${N0:-0} ]]; then SELF2=$(( $(date +%s) - t0 )); break; fi
  sleep 1
done
truthy "S4a nginx 被自己拉回来（RestartCount 增加）" \
        "$( [[ $SELF2 -ge 0 ]] && echo 1 || echo 0 )" "RestartCount ${N0}→${N1}、${SELF2}s"
SEC=$(wait_healthy xsl-nginx-1 60)
FIVE=""
for _ in 1 2 3 4 5; do FIVE="$FIVE$(code_of "$ORIGIN/healthz") "; done
note "回来后连打五次 /healthz：$FIVE（404 是预期的——这个路径本来没配；502/000 才说明 upstream 坏了）"
truthy "S4b 入口有回话（不是 000/502）" \
        "$( [[ "$FIVE" == *502* || "$FIVE" == *000* ]] && echo 0 || echo 1 )" "${SEC}s 回到 healthy，分布 $FIVE"
C2=$(create_link after-nginx)
if [[ -n "$C2" ]]; then
  check "S4c 经 nginx 的短码照常 302" "302" "$(code_of "$ORIGIN/s/$C2")"
else
  truthy "S4c 经 nginx 的短码照常 302" "0" "建不出链接，这条没法验"
fi

# ---------------- S5 人为停止不自愈（策略的语义的另一半） ----------------
echo "-- S5 docker stop 之后 25s 内不许自己回来：这是语义不是缺陷"
docker stop xsl-redis-1 >/dev/null 2>&1
note "docker stop redis @ $(date +%T)"
sleep 25
S2=$(state xsl-redis-1)
check "S5 人为停止的容器保持 stopped（always/unless-stopped 都不覆盖人为停止，ITER-M3 §4）" "exited" "$S2"
docker start xsl-redis-1 >/dev/null 2>&1
SEC=$(wait_healthy xsl-redis-1 60)
truthy "S5b 手动 start 之后回到 healthy" "$( [[ ${SEC:--1} -ge 0 ]] && echo 1 || echo 0 )" "${SEC}s"
if [[ -n "$C" ]]; then check "S5c Redis 回来后既有链接照常跳转" "302" "$(code_of "$ORIGIN/s/$C")"; fi

echo "== 结果 PASS=$pass FAIL=$fail =="
[[ $fail -eq 0 ]] || exit 1
