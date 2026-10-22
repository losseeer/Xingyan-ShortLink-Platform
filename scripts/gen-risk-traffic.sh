#!/usr/bin/env bash
# M4-06 已知形态流量样本生成器（DESIGN 5.3/6.4；M4 落地口径第 6 条：造样本先于验收）。
#
# 六类形态，每类的期望判定写在下面那张表里，且写成**位**而不是分数（口径第 7 条：分数不参与判定）：
#
#   类          UA                     Referer   来源 IP                期望 risk_flags
#   wechat      微信容器串             有        TEST-NET 常规段        0
#   desktop     桌面浏览器串           有        TEST-NET 常规段        0
#   noreferer   微信容器串             **无**    TEST-NET 常规段        0（referer_absent 默认关；开着应是 4）
#   headless    无头/自动化串          有        TEST-NET 常规段        2（ua_headless 默认开）
#   burst       桌面串，同一 IP        有        固定一个 IP            前 R 击 0、其余 1（bit0=被频控拦下，响应 429）
#   idc         微信容器串             有        10.0.0.x（idc 默认段） 0（idc_cidr 默认关；开着应是 8）
#
# 为什么默认走**直连 8020/8022 并自带 X-Real-IP**：经 nginx 时来源 IP 一律是入口地址，
# "来源 IP 可控"这句就做不到（burst 的"同一个 IP"与 idc 的"机房段"都无从表达）。
# 这不是绕过安全断言——accept-m2-13 的 C 段已经钉过"经 nginx 时自带 X-Forwarded-For/X-Real-IP 不改变身份"，
# 伪造只在本机直连这一条路上成立，而这条路正是"我要模拟一个已知来源"所需要的。
# `--via nginx` 仍然提供（前三类够用），脚本会在投之前把限制说出来。
#
# 为什么 IP 取 203.0.113.0/24 与 198.51.100.0/24（RFC 5737 文档地址段）：它们不会被当成真实公网访客，
# 又恰好不落在 idc_cidr 的默认段（10/8、172.16/12、192.168/16）里——所以"idc 那一类是唯一碰到机房位的"
# 由地址段本身保证，而不是靠运气。
#
# 复现性（M4-06 的验收就是这条）：UA 变体、来源 IP、实例轮转全部由 seed 与序号算出来，一次 random 都没有；
# 所以同一参数跑两次的 **DIST 行应逐字节相同**（短码每次不同，比对时只看 DIST 行）。
#
# 用法：
#   bash scripts/gen-risk-traffic.sh --count 12 --seed 7
#   bash scripts/gen-risk-traffic.sh --cleanup m4gen-1792470000-seed7
#   --hits-out <file>：每击一行 class/序号/HTTP状态/来源IP。加上它是为了让 **event 级**的对账成为可能——
#   每一击都带 utm_content=<类>-<序号>，落库后能按这个键把"脚本知道自己收到了什么响应"与
#   "库里那一行的 risk_flags 到底置了哪几位"join 起来（accept-m4-08 的 0 容差就靠它，
#   不然只能比"每类几颗"，比不出"这一颗被拦的那一击"）。
set -uo pipefail
source "$(dirname "$0")/lib-devenv.sh"

ADMIN="${ADMIN_DIRECT:-http://localhost:8030}"
J1="${JUMP1_DIRECT:-http://localhost:8020}"
J2="${JUMP2_DIRECT:-http://localhost:8022}"
IP="${NGINX_ENTRY_IP:-127.0.0.1}"; PORT="${NGINX_PORT:-80}"; DOMAIN="xy1.test"
RCLI="$COMPOSE exec -T redis redis-cli"
TENANT=1001
CLASSES=(wechat desktop noreferer headless burst idc)   # bash 3.2 没有关联数组，一切按下标并行存

COUNT=20; SEED=1; RATE_LIMIT=5; VIA=direct; CAMPAIGN=""; WAIT=90; DO_CLEANUP=""; HITS_OUT=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --count) COUNT=$2; shift 2;;
    --seed) SEED=$2; shift 2;;
    --rate-limit) RATE_LIMIT=$2; shift 2;;
    --via) VIA=$2; shift 2;;
    --campaign) CAMPAIGN=$2; shift 2;;
    --wait) WAIT=$2; shift 2;;
    --cleanup) DO_CLEANUP=$2; shift 2;;
    --hits-out) HITS_OUT=$2; shift 2;;
    *) echo "未知参数：$1"; exit 2;;
  esac
done
[[ "$VIA" == direct || "$VIA" == nginx ]] || { echo "--via 只能是 direct 或 nginx"; exit 2; }
[[ "$COUNT" =~ ^[0-9]+$ ]] && (( COUNT >= 1 )) || { echo "--count 要是正整数"; exit 2; }

CHQ() { curl -s -m 90 -u "$CH_CRED" 'http://127.0.0.1:8123/' --data-binary "$1" | tr -d '\r'; }
MY() { $MYSQL_CLI -N -B -e "$1" 2>/dev/null | tr -d '\r'; }

# --- 清理模式：把某个 campaign 造出来的链接、缓存键与明细行收掉（M4-08 跑完用它复位）---
if [[ -n "$DO_CLEANUP" ]]; then
  # 三个坑都在这条查询上，全都倾向"静默清不干净"，所以这里不吞 stderr：
  #   ① 派生表必须有别名（漏了报 1248）；
  #   ② MySQL 的串是 group_concat，写成 ClickHouse 那套驼峰 groupConcat 会报
  #      **1046 No database selected**——一条与拼写毫不相关的错，很容易顺着 MY() 的 2>/dev/null 变成 codes=none；
  #   ③ 空结果与查询失败在"codes=none"这一行上长得一模一样。
  local_q="SELECT group_concat(ShortC) FROM (
              SELECT DISTINCT short_code AS ShortC FROM xsl_00.short_link WHERE campaign_id='$DO_CLEANUP'
              UNION ALL SELECT DISTINCT short_code AS ShortC FROM xsl_01.short_link WHERE campaign_id='$DO_CLEANUP') t"
  if ! codes=$($MYSQL_CLI -N -B -e "$local_q" 2>/tmp/gen-risk-cleanup.err); then
    echo "FATAL 查本次样本的短码失败：$(tr -d '\r' < /tmp/gen-risk-cleanup.err)"; exit 1
  fi
  codes=$(echo "$codes" | tr -d '\r\n')
  if [[ -z "$codes" || "$codes" == "NULL" ]]; then
    echo "RESULT gen-risk-traffic cleanup=$DO_CLEANUP codes=none"; exit 0
  fi
  list=${codes//,/ }
  # 先去尾逗号再包括号：写成 "($(printf "'%s'," $list))" 之后再 ${in%,} 是剥不掉的
  # （那时串尾是 ")"，% 只剥末尾）——于是 SQL 变成 ('a','b',)，ClickHouse 报错而 >/dev/null 把它吞了，
  # 清理"成功"返回、明细行一颗不少。这类"清不干净但报告说清了"是本脚本最贵的一种错。
  joined=$(printf "'%s'," $list); in="(${joined%,})"
  CHQ "ALTER TABLE xsl.click_event DELETE WHERE short_code IN $in" >/dev/null
  for db in xsl_00 xsl_01; do
    MY "DELETE FROM $db.link_route WHERE short_code IN $in;
        DELETE FROM $db.code_tenant_index WHERE short_code IN $in;
        DELETE FROM $db.short_link WHERE short_code IN $in;
        DELETE FROM $db.short_code_pool WHERE short_code IN $in;
        DELETE FROM $db.outbox WHERE aggregate_id IN $in;" >/dev/null
  done
  for c in $list; do
    for k in $($RCLI KEYS "sl:rl:$c:*" | tr -d '\r'); do $RCLI DEL "$k" >/dev/null; done
    $RCLI DEL "sl:r:$c" "sl:r:nx:$c" "sl:cnt:$c" "sl:code:$c" >/dev/null
  done
  echo "RESULT gen-risk-traffic cleanup=$DO_CLEANUP codes=$(echo "$codes" | tr ',' ' ')"
  exit 0
fi

RUN=$(date +%s)
CAMPAIGN=${CAMPAIGN:-"m4gen-$RUN-seed$SEED"}
echo "== 样本生成器 campaign=$CAMPAIGN seed=$SEED count=$COUNT rate_limit=$RATE_LIMIT via=$VIA =="
if [[ "$VIA" == nginx ]]; then
  echo "   注意：经 nginx 时来源 IP 全是入口地址，idc 那类的机房位与 burst 的「同一个 IP」都无从表达；只有 UA 与 Referer 两类形态还成立。"
fi

# --- UA 变体：每类三条，按 (序号+seed) 取模 ---
ua_wechat() {
  case $(( $1 % 3 )) in
    0) echo 'Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.40(0x18002832) NetType/WIFI Language/zh_CN';;
    1) echo 'Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Mobile/QRCode Clipboard/com.xinwan.android MicroMessenger/8.0.44';;
    2) echo 'Mozilla/5.0 (iPad; CPU OS 17_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.42';;
  esac
}
ua_desktop() {
  case $(( $1 % 3 )) in
    0) echo 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36';;
    1) echo 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36';;
    2) echo 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';;
  esac
}
ua_headless() {
  case $(( $1 % 3 )) in
    0) echo 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) HeadlessChrome/120.0.6099.0 Safari/537.36';;
    1) echo 'Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 (KHTML, like Gecko) PhantomJS/2.1.1 Safari/537.36';;
    2) echo 'python-requests/2.32.3';;
  esac
}
gen_ip() { # 常规来源 IP：两条 TEST-NET 段轮流，序号算出来的（不是随机）
  local i=$1
  if (( (i / 250) % 2 == 0 )); then echo "203.0.113.$(( i % 250 + 1 ))"; else echo "198.51.100.$(( i % 250 + 1 ))"; fi
}
BURST_IP="203.0.113.9"                 # burst 那条链接上，所有击都从这个地址来
idc_ip() { echo "10.0.0.$(( $1 % 250 + 1 ))"; }   # 10/8 就在 idc_cidr 的默认值里

CODES=()
make_link() { # make_link <class> <rate_limit> → short_code
  local cls=$1 rl=$2 resp body
  body=$(printf '{"origin_url":"https://mock.ticketsales.test/m4gen?seat=%s","channel_id":"c-m4gen-%s","campaign_id":"%s","promoter_id":"pr-gen","redirect_type":1,"rate_limit_per_minute":%s,"access_limit":null}' \
    "$cls" "$cls" "$CAMPAIGN" "$rl")
  resp=$(curl -s -X POST "$ADMIN/api/v1/links" -H 'Content-Type: application/json' \
    -H "X-Tenant-Id: $TENANT" -H "Idempotency-Key: m4gen-$CAMPAIGN-$cls" -d "$body")
  if ! python3 -c "import json,sys;print(json.loads(sys.argv[1])['data']['short_code'])" "$resp" 2>/dev/null; then
    echo "FATAL 建夹具链接失败（$cls）：$resp" >&2; exit 1
  fi
}

send() { # send <short_code> <i> <ua> <referer|空> <ip> → HTTP 状态码（UTAG 由调用方设好）
  local code=$1 i=$2 ua=$3 ref=$4 ip=$5 st hdr=()
  [[ -n "$ref" ]] && hdr=(-H "Referer: $ref")
  if [[ "$VIA" == nginx ]]; then
    st=$(curl -s -o /dev/null -m 10 --resolve "$DOMAIN:$PORT:$IP" -H "User-Agent: $ua" \
      ${hdr[@]+"${hdr[@]}"} -w '%{http_code}' "http://$DOMAIN:$PORT/s/$code?utm_content=$UTAG")
  else
    # 实例轮转由序号决定（i 的奇偶），所以"哪一击落到哪一台"也是可复现的
    local base=$J1
    (( i % 2 == 1 )) && base=$J2
    st=$(curl -s -o /dev/null -m 10 -H "User-Agent: $ua" -H "X-Real-IP: $ip" \
      ${hdr[@]+"${hdr[@]}"} -w '%{http_code}' "$base/s/$code?utm_content=$UTAG")
  fi
  echo "$st"
}

for ((j=0; j<${#CLASSES[@]}; j++)); do
  c=${CLASSES[$j]}
  rl=$RATE_LIMIT; [[ "$c" != burst ]] && rl=100000
  CODES[$j]=$(make_link "$c" "$rl")
  printf '   建链接 %-10s → %s (rate_limit=%s)\n' "$c" "${CODES[$j]}" "$rl"
done

SENT_TOTAL=0; BLOCKED=0; CODE_DIST=""
for ((j=0; j<${#CLASSES[@]}; j++)); do
  c=${CLASSES[$j]}
  n=0
  for ((i=0; i<COUNT; i++)); do
    k=$(( i + SEED ))
    case "$c" in
      wechat)    ua=$(ua_wechat $k);   ref='https://mp.weixin.qq.com/s/xslsample'; ip=$(gen_ip $k);;
      desktop)   ua=$(ua_desktop $k);  ref='https://www.google.com/';              ip=$(gen_ip $k);;
      noreferer) ua=$(ua_wechat $k);   ref='';                                     ip=$(gen_ip $k);;
      headless)  ua=$(ua_headless $k); ref='https://example.com/';                 ip=$(gen_ip $k);;
      burst)     ua=$(ua_desktop $k);  ref='https://m.xingyan.com/';               ip=$BURST_IP;;
      idc)       ua=$(ua_wechat $k);   ref='https://mp.weixin.qq.com/s/xslsample'; ip=$(idc_ip $k);;
    esac
    UTAG="${c}-${i}"
    st=$(send "${CODES[$j]}" "$i" "$ua" "$ref" "$ip")
    [[ -n "$HITS_OUT" ]] && printf '%s\t%s\t%s\t%s\t%s\n' "$c" "$i" "$st" "$ip" "$UTAG" >> "$HITS_OUT"
    [[ "$st" == 429 ]] && BLOCKED=$((BLOCKED + 1))
    n=$((n + 1))
  done
  SENT_TOTAL=$((SENT_TOTAL + n))
  CODE_DIST+=",${c}=${CODES[$j]}"
  printf '   投完 %-10s %s 击（本次累计 429=%s）\n' "$c" "$n" "$BLOCKED"
done

echo "== 等落库（上限 ${WAIT}s，按 short_code 查——它是 click_event 的排序键前缀，campaign_id 没索引）=="
deadline=$(( $(date +%s) + WAIT ))
landed_total=0
while :; do
  landed_total=0; parts=()
  for ((j=0; j<${#CLASSES[@]}; j++)); do
    n=$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code = '${CODES[$j]}'"); n=${n:-0}
    landed_total=$((landed_total + n)); parts+=("${CLASSES[$j]}=$n")
  done
  [[ $landed_total -ge $SENT_TOTAL ]] && break
  (( $(date +%s) > deadline )) && break
  sleep 3
done
echo "   落地 ${landed_total}/${SENT_TOTAL}（${parts[*]}）"

# DIST 行只报**位计数与总行**，不含短码、不含数组渲染——所以同参数跑两次应当逐字节相同
# （每击只带一种形态、位互不重叠，所以"按位分别数"与"按 flags 分组"在六类里给的是同一件事，
#   而 burst 那一类里 bit0 与别位不重叠正好把它分开：被拦的 429 击也只有 bit0）。
echo "== 分类分布 =="
for ((j=0; j<${#CLASSES[@]}; j++)); do
  c=${CLASSES[$j]}
  read -r rows bit0 bit1 bit2 bit3 clean bot uniqver anyver ipn <<<"$(CHQ "
    SELECT count(), countIf(bitAnd(risk_flags,1)=1), countIf(bitAnd(risk_flags,2)=2),
           countIf(bitAnd(risk_flags,4)=4), countIf(bitAnd(risk_flags,8)=8),
           countIf(risk_flags=0), countIf(is_bot=1), uniqExact(feature_version),
           any(feature_version), uniqExact(ip_hash)
    FROM xsl.click_event FINAL WHERE short_code = '${CODES[$j]}' FORMAT TSV")"
  printf 'DIST %-10s rows=%s bit0_rate=%s bit1_ua=%s bit2_norefer=%s bit3_idc=%s flags0=%s bot=%s uniq_ip=%s version=%s\n' \
    "$c" "${rows:-0}" "${bit0:-0}" "${bit1:-0}" "${bit2:-0}" "${bit3:-0}" "${clean:-0}" "${bot:-0}" "${ipn:-0}" "${anyver:-none}"
done

echo "RESULT gen-risk-traffic campaign=$CAMPAIGN seed=$SEED count=$COUNT rate_limit=$RATE_LIMIT via=$VIA sent=$SENT_TOTAL landed=$landed_total http_429=$BLOCKED codes=${CODE_DIST#,}"
echo "   清理这批样本：bash scripts/gen-risk-traffic.sh --cleanup $CAMPAIGN"
# 没落全就非 0 退出：consumer 停、CH 读不到、口令失效都会走到这里，
# 而以 0 退出时"没数"与"这一类没有流量"在调用方眼里同形。
(( landed_total >= SENT_TOTAL )) || { echo "FATAL 落地 $landed_total/$SENT_TOTAL，链路没跑通或读不到明细"; exit 1; }
