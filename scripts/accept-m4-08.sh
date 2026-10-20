#!/usr/bin/env bash
# M4-08 反作弊层验收（M4 出口标准的落点）。样本形态来自 scripts/gen-risk-traffic.sh，
# 判定由本脚本**独立再算一遍**——不复用 jump 的任何一行代码（两边共用一份实现时，比对了个寂寞）。
#
#   A. 逐击 0 容差：每一击落库的 risk_flags / risk_score / is_bot，都要等于"本脚本按库里当前的规则表 +
#      脚本自己知道的事实（UA、Referer、来源 IP、收到的状态码）"算出来的那份
#   B. 评分不改跳转结果：四条规则全部关掉，再投同一批形态——状态码分布必须与开着时逐类相同，
#      且落库的位只剩 bit0（它是"频控真的拦下了"这个事实，与规则表无关）。本期只标记不处置，
#      这条就是"只标记"的可证伪版本
#   C. 负向一组：关掉 ua_headless → 那一类 bit1 必须归零；开回来 → 必须亮回来
#   D. 负向二组：打开 idc_cidr → idc 那一类 bit3 必须亮起；关掉 → 回去。再把 ua_headless 的分值调过阈值 →
#      is_bot 必须跟着亮（阈值不动、只改表里的分）
#   E. is_bot 阈值是配置项不在库里：XSL_RISK_IS_BOT_THRESHOLD=0 重建两台 jump → 必须全 bot；复原 40 → 又回去。
#      这一格顺带证明 compose 那句透传不是装饰（不透传的话这个旋钮只在宿主机 java -jar 时才存在）
#   F. 脏数据必须可数：raw SQL 各注入一行认不出的 rule_type / feature_key（绕开写侧校验，模拟手工改库），
#      两台 jump 的 *_unusable_total 都要 +1 且判定不受影响，然后删掉——8.5 那条"每个指标名都要被读到过一次"在这里兑现
#   G. 指标名单：8.5 写下的每一族都要被本脚本读到过一次
#   H. 看板接口与宣发平台台账同一个数（stats 逐链接 + 一轮真实回传）
#
# 只跑其中几段：SECTIONS="A G" bash scripts/accept-m4-08.sh
# 全程约 6–10 分钟（E 段要重建 jump 两次）。夹具按本次 campaign 前缀在退出时清掉，规则表复原成开局读到的那份。
set -uo pipefail
source "$(dirname "$0")/lib-devenv.sh"

ADMIN="${ADMIN_DIRECT:-http://localhost:8030}"
CONSUMER="${CONSUMER_DIRECT:-http://localhost:8040}"
ORIGIN="http://xy1.test:8081"
RESOLVE=(--resolve "xy1.test:8081:${NGINX_ENTRY_IP:-127.0.0.1}")
TENANT=1001
J1=http://127.0.0.1:8020; J2=http://127.0.0.1:8022
REFRESH_SECONDS="${REFRESH_SECONDS:-30}"
COUNT="${COUNT:-6}"; SEED="${SEED:-7}"; RATE_LIMIT="${RATE_LIMIT:-2}"; THRESHOLD="${THRESHOLD:-40}"
SECTIONS="${SECTIONS:-A B C D E F G H}"
CAM_BASE="m408-$(date +%s)"
HITS="/tmp/m408-hits.$$.tsv"; EVENTS="/tmp/m408-events.$$.tsv"; : > "$HITS"
RULES_JSON="/tmp/m408-rules.$$.json"; RULES_ORIG="/tmp/m408-rules-orig.$$.json"
FEATURES_ORIG="/tmp/m408-features-orig.$$.json"
CAM_NOW=""; pass=0; fail=0

check() { if [[ "$2" == "$3" ]]; then echo "PASS $1 ($3)"; pass=$((pass+1)); else echo "FAIL $1 expect=$2 actual=$3"; fail=$((fail+1)); fi; }
truthy() { if [[ "$2" == "1" ]]; then echo "PASS $1 ($3)"; pass=$((pass+1)); else echo "FAIL $1 ($3)"; fail=$((fail+1)); fi; }
note() { echo "     · $*"; }
want() { [[ " $SECTIONS " == *" $1 "* ]]; }
CHQ() { curl -s -m 90 -u "$CH_CRED" http://127.0.0.1:8123/ --data-binary "$1" | tr -d '\r'; }
MY() { $MYSQL_CLI -N -B -e "$1" 2>/dev/null | tr -d '\r'; }
metric() { local v; v=$(curl -s -m 8 "$1/actuator/prometheus" 2>/dev/null | grep -F "$2" | awk '{s+=$NF} END{print s+0}')
           echo "${v:-0}"; }
# codes 串（wechat=ABC,desktop=DEF,...）→ SQL 的 IN 列表 ('ABC','DEF',...)
in_list() { echo "$1" | tr ',' '\n' | sed "s/^[^=]*=/'/; s/$/'/" | paste -sd, - | sed 's/^/(/; s/$/)/'; }

# 断言跑在哪一段都要求两份字典能读回来；先各存一份开局状态，退出时复原
read_rules() { curl -s -m 10 "$ADMIN/api/v1/risk/rules" > "$RULES_JSON"; }
restore_rules() {
  python3 -c "
import json
d=json.load(open('$RULES_ORIG'))['data']
json.dump({'rules':d['rules']},open('/tmp/m408-restore.json','w'),ensure_ascii=False)" 2>/dev/null || return 0
  curl -s -m 10 -X PUT "$ADMIN/api/v1/risk/rules" -H 'Content-Type: application/json' --data-binary @/tmp/m408-restore.json >/dev/null
}
restore_features() {
  python3 -c "
import json
d=json.load(open('$FEATURES_ORIG'))['data']
json.dump({'features':[f for f in d['features'] if f['key']!='m408_bogus_key']},open('/tmp/m408-restore-f.json','w'),ensure_ascii=False)" 2>/dev/null || return 0
  curl -s -m 10 -X PUT "$ADMIN/api/v1/ua/features" -H 'Content-Type: application/json' --data-binary @/tmp/m408-restore-f.json >/dev/null
}
set_rule() { # set_rule <type> <enabled> [score]
  python3 -c "
import json,sys
d=json.load(open('$RULES_JSON'))['data']
for r in d['rules']:
    if r['type']==sys.argv[1]:
        r['enabled']=int(sys.argv[2])
        if len(sys.argv)>3 and sys.argv[3]: r['score']=int(sys.argv[3])
json.dump({'rules':d['rules']},open('/tmp/m408-put.json','w'))" "$1" "$2" "${3:-}"
  curl -s -m 10 -X PUT "$ADMIN/api/v1/risk/rules" -H 'Content-Type: application/json' --data-binary @/tmp/m408-put.json >/dev/null
  read_rules
  verify_rule "$1" "$2" "${3:-}"
}
# verify_rule：改完立刻读回来核对。不核对的话，"扳手没扳动"会伪装成"产品判定错了"——
# 这一格第一轮跑就是这样红了四条（GET 的信封被当裸数组读，PUT 一次都没发生）。
# 逻辑放在 helper 文件里而不是 $( python3 -c "多行…" )：bash 3.2 解析这种嵌套会错乱。
verify_rule() { # verify_rule <type> <enabled> [score]
  local bad
  bad=$(python3 "$VERIFY_PY" rule "$RULES_JSON" "$1" "$2" "${3:-}")
  [[ -n "$bad" ]] && { echo "FAIL 规则没真的写进库（$1：$bad）——本段后续断言不可信"; fail=$((fail+1)); }
  return 0
}
count_enabled_rules() { python3 "$VERIFY_PY" count "$RULES_JSON"; }

set_all_off() {
  python3 -c "
import json
d=json.load(open('$RULES_JSON'))['data']
for r in d['rules']: r['enabled']=0
json.dump({'rules':d['rules']},open('/tmp/m408-put.json','w'))"
  curl -s -m 10 -X PUT "$ADMIN/api/v1/risk/rules" -H 'Content-Type: application/json' --data-binary @/tmp/m408-put.json >/dev/null
  read_rules
  n=$(count_enabled_rules)
  [[ "$n" == "0" ]] || { echo "FAIL 四条规则没有全部关掉（还剩 $n 条）——B 段不可信"; fail=$((fail+1)); }
}

# campaign 名由调用方先设进 CAM_NOW——gen() 是在 $( … ) 里跑的，函数内赋值出不了子 shell，
# 后面按 ${CAM_NOW} 查台账就会永远查到空。
use_campaign() { CAM_NOW="${CAM_BASE}.$1"; }
gen() { # 用当前 CAM_NOW 投一批样本 → "class=code,..."（每击一行进 $HITS：类/序号/状态码/来源IP/标签）
  : > "$HITS"
  if ! bash "$REPO_ROOT/scripts/gen-risk-traffic.sh" --count "$COUNT" --seed "$SEED" --rate-limit "$RATE_LIMIT" \
        --campaign "$CAM_NOW" --hits-out "$HITS" --wait 150 > /tmp/m408-gen.log 2>&1; then
    echo "FATAL 样本生成失败（$CAM_NOW）"; tail -12 /tmp/m408-gen.log; exit 1
  fi
  grep -o 'codes=[^ ]*' /tmp/m408-gen.log | head -1 | cut -d= -f2-
}
dump_events() { # dump_events <codes> → 行数（tag UA Referer flags score bot device os）
  CHQ "SELECT JSONExtractString(utm_params,'utm_content') AS tag, user_agent, referer, risk_flags, risk_score,
              is_bot, device_type, os FROM xsl.click_event FINAL
       WHERE short_code IN $(in_list "$1") FORMAT TSV" > "$EVENTS"
  grep -c . "$EVENTS"
}
bitcount() { # bitcount <codes> <位掩码> → 命中该位的行数
  CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code IN $(in_list "$1") AND bitAnd(risk_flags, $2) = $2"
}
code_of() { echo "$1" | tr ',' '\n' | awk -F= -v k="$2" '$1==k{print $2}'; }

VERIFY_PY="/tmp/m408-verify.$$.py"
cat > "$VERIFY_PY" <<'PYVERIFY'
# 两个小工具：核对一条规则是否已按期望写进库；数一下当前启用了几条。
import json, sys
mode = sys.argv[1]; path = sys.argv[2]
rules = json.load(open(path))["data"]["rules"]
if mode == "count":
    print(sum(1 for r in rules if int(r["enabled"]) == 1))
else:
    typ, want_en = sys.argv[3], int(sys.argv[4])
    want_score = int(sys.argv[5]) if len(sys.argv) > 5 and sys.argv[5] else None
    for r in rules:
        if r["type"] == typ:
            if int(r["enabled"]) != want_en:
                print("enabled=%s，期望 %s" % (r["enabled"], want_en))
            if want_score is not None and int(r["score"]) != want_score:
                print("score=%s，期望 %s" % (r["score"], want_score))
            break
    else:
        print("库里没有这一条")
PYVERIFY

RECON_PY="/tmp/m408-recon.$$.py"
cat > "$RECON_PY" <<'PYRECON'
# 位语义在这里**重写一遍**：bit0=被频控拦下（依据是这一击收到的 429，不是分数）、bit1=UA 命中 ua_headless 的任一子串、
# bit2=没带 Referer、bit3=来源 IP 落在 idc_cidr 的任一 CIDR；is_bot=分数过阈值。
# CIDR 匹配走标准库 ipaddress，与 jump 里那份手写 IpRange 是两条独立实现——两边同时写错才算这条断言可信。
import ipaddress, json, sys
hits_file, rules_file, events_file, threshold = sys.argv[1:5]
rules = {}
for r in json.load(open(rules_file))["data"]["rules"]:
    if int(r["enabled"]) == 1:
        rules[r["type"]] = ([t.strip() for t in r["match_value"].split(",") if t.strip()], int(r["score"]))
cidrs = []
for tok in rules.get("idc_cidr", ([], 0))[0]:
    try:
        cidrs.append(ipaddress.ip_network(tok, strict=False))
    except ValueError:
        pass
hits = {}
for line in open(hits_file):
    f = line.rstrip("\n").split("\t")
    if len(f) == 5:
        hits[f[4]] = (f[2], f[3])

def expect(tag, ua, referer):
    status, ip = hits.get(tag, ("302", "0.0.0.0"))
    flags = 1 if status == "429" else 0
    score = rules.get("rate_over", ([], 0))[1] if status == "429" else 0
    low = (ua or "").lower()
    toks, sc = rules.get("ua_headless", ([], 0))
    if any(t and t in low for t in toks):
        flags |= 2; score += sc
    if "referer_absent" in rules and not (referer or "").strip():
        flags |= 4; score += rules["referer_absent"][1]
    try:
        addr = ipaddress.ip_address(ip)
    except ValueError:
        addr = None
    if addr is not None and any(addr in n for n in cidrs):
        flags |= 8; score += rules["idc_cidr"][1]
    score = min(score, 100)
    return flags, score, 1 if score >= int(threshold) else 0

rows = [l.split("\t") for l in open(events_file) if l.strip()]
bad = 0
for tag, ua, referer, flags, score, is_bot, dev, osv in rows:
    got = (int(flags), int(score), int(is_bot))
    exp = expect(tag, ua, referer)
    if got != exp:
        bad += 1
        print("MISMATCH %s 落库 flags=%s score=%s bot=%s / 独立算 flags=%s score=%s bot=%s" % (tag, *got, *exp))
print("EVENTS %d BAD %d" % (len(rows), bad))
sys.exit(1 if bad or not rows else 0)
PYRECON

sweep() {
  local codes IN
  codes=$(MY "SELECT group_concat(ShortC) FROM (
              SELECT DISTINCT short_code AS ShortC FROM xsl_00.short_link WHERE campaign_id LIKE '${CAM_BASE}%'
              UNION ALL SELECT DISTINCT short_code AS ShortC FROM xsl_01.short_link WHERE campaign_id LIKE '${CAM_BASE}%') t")
  [[ -z "${codes:-}" || "$codes" == "NULL" ]] && return 0
  IN=$(echo "$codes" | tr ',' '\n' | sed "s/^/'/; s/$/'/" | paste -sd, - | sed 's/^/(/; s/$/)/')
  CHQ "ALTER TABLE xsl.click_event DELETE WHERE short_code IN $IN" >/dev/null
  for db in xsl_00 xsl_01; do
    MY "DELETE FROM $db.link_route WHERE short_code IN $IN; DELETE FROM $db.code_tenant_index WHERE short_code IN $IN;
        DELETE FROM $db.short_link WHERE short_code IN $IN; DELETE FROM $db.short_code_pool WHERE short_code IN $IN;
        DELETE FROM $db.outbox WHERE aggregate_id IN $IN;" >/dev/null
  done
  for c in ${codes//,/ }; do
    for k in $($COMPOSE exec -T redis redis-cli KEYS "sl:rl:$c:*" | tr -d '\r'); do $COMPOSE exec -T redis redis-cli DEL "$k" >/dev/null; done
    $COMPOSE exec -T redis redis-cli DEL "sl:r:$c" "sl:r:nx:$c" "sl:cnt:$c" "sl:code:$c" >/dev/null
  done
  MY "DELETE FROM xsl_mock.attribution_stat WHERE campaign_id LIKE '${CAM_BASE}%';
      DELETE FROM xsl_mock.attribution_batch WHERE campaign_id LIKE '${CAM_BASE}%';" >/dev/null
  note "已清理本次夹具：$(echo "$codes" | tr ',' ' ')"
}
trap 'restore_rules; restore_features; sweep' EXIT

echo "== M4-08 反作弊层验收  campaign前缀=$CAM_BASE  每类 $COUNT 击  限额 $RATE_LIMIT  阈值 $THRESHOLD  段落[$SECTIONS] =="
read_rules
curl -s -m 10 "$ADMIN/api/v1/risk/rules" > "$RULES_ORIG"
curl -s -m 10 "$ADMIN/api/v1/ua/features" > "$FEATURES_ORIG"
python3 -c "
import json
d=json.load(open('$RULES_JSON'))['data']['rules']
print('   当前规则：', ' '.join('%s=%s分/%s' % (r['type'], r['score'], '开' if r['enabled'] else '关') for r in d))
f=json.load(open('$FEATURES_ORIG'))['data']['features']
print('   特征表：', len(f), '行')"

# ---------------- A ----------------
if want A; then
echo; echo "-- A 逐击 0 容差（分类 == 本脚本独立实现的那份算式）"
use_campaign a
C=$(gen); n=$(dump_events "$C")
check "A-landed-every-hit" "$((COUNT * 6))" "$n"
if python3 "$RECON_PY" "$HITS" "$RULES_JSON" "$EVENTS" "$THRESHOLD" > /tmp/m408-a.out 2>&1; then
  truthy "A-per-event-zero-tolerance" 1 "$(tail -1 /tmp/m408-a.out)"
else
  echo "FAIL A-per-event-zero-tolerance"; fail=$((fail+1)); sed 's/^/     · /' /tmp/m408-a.out | head -10
fi
check "A-headless-bit1-only-class" "$COUNT" "$(bitcount "$(echo "$C" | grep -o 'headless=[^,]*')" 2)"
check "A-idc-bit3-zero(默认关)"      0        "$(bitcount "$(echo "$C" | grep -o 'idc=[^,]*')"      8)"
check "A-noreferer-bit2-zero(默认关)" 0        "$(bitcount "$(echo "$C" | grep -o 'noreferer=[^,]*')" 4)"
note "burst 那一类里 bit0 的颗数 = 超出限额的击数 = $((COUNT - RATE_LIMIT))（下一段与状态码对齐）"
fi

# ---------------- B ----------------
if want B; then
echo; echo "-- B 评分不改跳转结果：四条规则全关，状态码分布与落库的位各自要成什么样"
set_all_off
use_campaign b
C=$(gen)
n302=$(awk -F'\t' '$3=="302"' "$HITS" | grep -c .)
n429=$(awk -F'\t' '$3=="429"' "$HITS" | grep -c .)
other=$(awk -F'\t' '$3!="302" && $3!="429"' "$HITS" | grep -c .)
check "B-happy-path-all-302" "$((COUNT * 6 - (COUNT - RATE_LIMIT)))" "$n302"
check "B-429-count-unchanged" "$((COUNT - RATE_LIMIT))" "$n429"
check "B-no-other-status" 0 "$other"
check "B-bits-only-bit0-ua"     0 "$(bitcount "$C" 2)"
check "B-bits-only-bit0-refer"  0 "$(bitcount "$C" 4)"
check "B-bits-only-bit0-idc"    0 "$(bitcount "$C" 8)"
check "B-no-bot" 0 "$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code IN $(in_list "$C") AND is_bot=1")"
note "关掉全部规则之后 burst 那 $n429 颗仍然是 429、位图里仍然只有 bit0：第 2 层的事实不依赖评分表（M4-04 那条口径）"
restore_rules
fi

# ---------------- C ----------------
if want C; then
echo; echo "-- C 负向一组：ua_headless 关掉 → bit1 归零；开回来 → 亮回来"
set_rule ua_headless 0
use_campaign c-off
C=$(gen)
C2=$(code_of "$C" headless)
check "C-off-headless-bit1-zero" 0 "$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code='$C2' AND bitAnd(risk_flags,2)=2")"
set_rule ua_headless 1
use_campaign c-on
C=$(gen)
C2=$(code_of "$C" headless)
check "C-on-headless-bit1-all" "$COUNT" "$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code='$C2' AND bitAnd(risk_flags,2)=2")"
note "同一串 UA、同一段规则表，只差 enabled 一位：分类跟着翻，才说明它由表驱动而不是硬编码"
fi

# ---------------- D ----------------
if want D; then
echo; echo "-- D 负向二组：idc_cidr 开 → bit3 亮起；关 → 回去；再把 ua_headless 的分值调过阈值 → is_bot 跟着亮"
set_rule idc_cidr 1
use_campaign d-on
C=$(gen); c2=$(code_of "$C" idc)
check "D-on-idc-bit3-all" "$COUNT" "$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code='$c2' AND bitAnd(risk_flags,8)=8")"
n=$(dump_events "$C")
if python3 "$RECON_PY" "$HITS" "$RULES_JSON" "$EVENTS" "$THRESHOLD" > /tmp/m408-d.out 2>&1; then
  truthy "D-recon-with-idc-on" 1 "$(tail -1 /tmp/m408-d.out)"
else
  echo "FAIL D-recon-with-idc-on"; fail=$((fail+1)); sed 's/^/     · /' /tmp/m408-d.out | head -8
fi
set_rule idc_cidr 0
use_campaign d-off
C=$(gen); c2=$(code_of "$C" idc)
check "D-off-idc-bit3-zero" 0 "$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code='$c2' AND bitAnd(risk_flags,8)=8")"
set_rule ua_headless 1 40
use_campaign d-bot
C=$(gen); c2=$(code_of "$C" headless)
check "D-score-past-threshold-makes-bot" "$COUNT" "$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code='$c2' AND is_bot=1")"
set_rule ua_headless 1 20
note "阈值没动（还是 40），只把表里的分从 20 调到 40，is_bot 就亮了——分数不参与判定，但阈值确实拿分数比"
fi

# ---------------- E ----------------
if want E; then
echo; echo "-- E is_bot 阈值（配置项，不在库里）：压到 0 必须全 bot，复原 $THRESHOLD 又回去"
XSL_RISK_IS_BOT_THRESHOLD=0 $COMPOSE up -d --no-deps --force-recreate jump-1 jump-2 >/dev/null 2>&1
bash "$REPO_ROOT/scripts/nginx-reload-verified.sh" >/dev/null 2>&1
sleep 15
use_campaign e-zero
C=$(gen); n=$(dump_events "$C")
bots=$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code IN $(in_list "$C") AND is_bot=1")
check "E-threshold-0-every-hit-is-bot" "$n" "$bots"
XSL_RISK_IS_BOT_THRESHOLD="$THRESHOLD" $COMPOSE up -d --no-deps --force-recreate jump-1 jump-2 >/dev/null 2>&1
bash "$REPO_ROOT/scripts/nginx-reload-verified.sh" >/dev/null 2>&1
sleep 15
use_campaign e-back
C=$(gen); n2=$(dump_events "$C")
bots2=$(CHQ "SELECT count() FROM xsl.click_event FINAL WHERE short_code IN $(in_list "$C") AND is_bot=1")
check "E-threshold-restored-no-bot" 0 "$bots2"
note "两段各 $n / $n2 击。这一格同时验证 compose 的 XSL_RISK_IS_BOT_THRESHOLD 透传不是装饰——不透传的话它永远是 40"
fi

# ---------------- F ----------------
if want F; then
echo; echo "-- F 脏数据必须可数：raw SQL 注入一行越界的 rule_type 与一行越界的 feature_key"
b1r=$(metric "$J1" 'xsl_jump_risk_rule_unusable_total'); b2r=$(metric "$J2" 'xsl_jump_risk_rule_unusable_total')
b1u=$(metric "$J1" 'xsl_jump_ua_feature_unusable_total'); b2u=$(metric "$J2" 'xsl_jump_ua_feature_unusable_total')
MY "INSERT INTO xsl_base.risk_rule (rule_type, match_value, score, priority, enabled) VALUES ('m408_bogus_rule','', 5, 900, 1)" >/dev/null
MY "INSERT INTO xsl_base.ua_feature (dim, seq, feature_key, tokens) VALUES ('container', 950, 'm408_bogus_key', 'm408bogus')" >/dev/null
# 两份快照都是**读时刷新**的：注入之后必须过完 TTL（30s）再打第一击，那一次才会真的回源。
# 不等就计数为 0 是合法行为而不是缺陷——M3-09 的 R3 格记过同族教训（"热路径不会回源"）。
note "注入完先等 ${REFRESH_SECONDS}s 过 TTL，再打第一击（那一次才回源、才会计数）"
sleep "$REFRESH_SECONDS"
use_campaign f-dirty
C=$(gen); n=$(dump_events "$C")
if python3 "$RECON_PY" "$HITS" "$RULES_JSON" "$EVENTS" "$THRESHOLD" > /tmp/m408-f.out 2>&1; then
  truthy "F-dirty-rows-do-not-change-verdict" 1 "$(tail -1 /tmp/m408-f.out)"
else
  echo "FAIL F-dirty-rows-do-not-change-verdict"; fail=$((fail+1)); sed 's/^/     · /' /tmp/m408-f.out | head -8
fi
a1r=$(metric "$J1" 'xsl_jump_risk_rule_unusable_total'); a2r=$(metric "$J2" 'xsl_jump_risk_rule_unusable_total')
a1u=$(metric "$J1" 'xsl_jump_ua_feature_unusable_total'); a2u=$(metric "$J2" 'xsl_jump_ua_feature_unusable_total')
truthy "F-risk-rule-unusable-counted-on-both" "$( [[ $((a1r-b1r)) -ge 1 && $((a2r-b2r)) -ge 1 ]] && echo 1 || echo 0 )" \
  "jump-1 $b1r→$a1r、jump-2 $b2r→$a2r"
truthy "F-ua-feature-unusable-counted-on-both" "$( [[ $((a1u-b1u)) -ge 1 && $((a2u-b2u)) -ge 1 ]] && echo 1 || echo 0 )" \
  "jump-1 $b1u→$a1u、jump-2 $b2u→$a2u"
MY "DELETE FROM xsl_base.risk_rule WHERE rule_type='m408_bogus_rule'" >/dev/null
MY "DELETE FROM xsl_base.ua_feature WHERE dim='container' AND seq=950" >/dev/null
restore_rules; restore_features
note "写侧校验本来就会挡掉这种行；这里绕开它是为了量那条退路（跳过 + 计数）真的存在"
fi

# ---------------- G ----------------
if want G; then
echo; echo "-- G 8.5 那条：每一族指标都要被本脚本读到过（计数 > 0）"
for m in xsl_jump_risk_score_total xsl_jump_is_bot_total xsl_jump_risk_snapshot_total xsl_jump_ua_snapshot_total \
         xsl_jump_risk_rule_unusable_total xsl_jump_ua_feature_unusable_total; do
  tot=$(( $(metric "$J1" "$m") + $(metric "$J2" "$m") ))
  truthy "G-jump-$m" "$( ((tot > 0)) && echo 1 || echo 0 )" "两台合计 $tot"
done
for m in xsl_risk_rule_total xsl_ua_feature_total; do
  v=$(metric "$ADMIN" "$m"); truthy "G-admin-$m" "$( ((v > 0)) && echo 1 || echo 0 )" "$v"
done
note "名单里没有 xsl_risk_rule_compile_total：规则没有独立编译步骤（编译发生在 jump 读侧），8.5 那行已按现实改过"
fi

# ---------------- H ----------------
if want H; then
echo; echo "-- H 看板接口与宣发平台台账：同一个数（先造得出 bot，再比三处）"
# is_bot 要有真值才谈得上"疑似刷量这一档端到端对不对"：把 ua_headless 的分调过阈值（阈值仍是默认 40）。
# 这一手在 D 段已经验过是表驱动的，这里只是把同样的形态端到端再看一遍。
set_rule ua_headless 1 40
use_campaign h
C=$(gen); hd=$(code_of "$C" headless); br=$(code_of "$C" burst)
FROM=$(TZ=Asia/Shanghai date -v-20M '+%Y-%m-%dT%H:%M:00'); TO=$(TZ=Asia/Shanghai date -v+2M '+%Y-%m-%dT%H:%M:00')
R=$(curl -s -m 20 "${RESOLVE[@]}" "$ORIGIN/api/v1/stats/links/$hd?from=$FROM&to=$TO&granularity=minute")
python3 - "$R" "$COUNT" > /tmp/m408-h1.out <<'PYH'
import json, sys
d = json.loads(sys.argv[1])["data"]["totals"]; want = int(sys.argv[2])
print("yes" if d["bot_pv"] >= want and d["valid_pv"] == 0 else "no")
print("pv=%s valid=%s blocked=%s bot=%s" % (d["pv"], d["valid_pv"], d["blocked_pv"], d["bot_pv"]))
PYH
check "H-headless-link-all-bot" yes "$(head -1 /tmp/m408-h1.out)"; note "$(tail -1 /tmp/m408-h1.out)"
R2=$(curl -s -m 20 "${RESOLVE[@]}" "$ORIGIN/api/v1/stats/links/$br?from=$FROM&to=$TO&granularity=minute")
python3 - "$R2" > /tmp/m408-h2.out <<'PYH'
import json, sys
d = json.loads(sys.argv[1])["data"]["totals"]
print("yes" if d["blocked_pv"] > 0 and d["pv"] == d["valid_pv"] + d["blocked_pv"] else "no")
print("pv=%s valid=%s blocked=%s" % (d["pv"], d["valid_pv"], d["blocked_pv"]))
PYH
check "H-blocked-tier-sums-into-pv" yes "$(head -1 /tmp/m408-h2.out)"; note "$(tail -1 /tmp/m408-h2.out)"

# 回传只看"已关闭的分钟"（M3-03 的口径），所以不能"随便等 80 秒"：要等到**本次点击所在那一分钟关掉**再推。
# 第一版就是等过头了——窗口一路往前挪，自己的数据反而掉出回看范围，四轮都推不到（台账读回 NULL）。
SEC=$(date +%S); sleep $(( 70 - 10#$SEC ))
ledger=""
for round in 1 2 3; do
  P=$(curl -s -m 60 -X POST "$CONSUMER/internal/attribution/push")
  echo "   push 第 $round 轮 → $(echo "$P" | python3 -c "import json,sys;d=json.load(sys.stdin).get('data',{});print('window=%s~%s items=%s query_millis=%s' % (d.get('window_from'),d.get('window_to'),d.get('items'),d.get('query_millis')))" 2>/dev/null)"
  ledger=$(MY "SELECT concat(sum(pv),'|',sum(valid_pv),'|',sum(bot_pv)) FROM xsl_mock.attribution_stat WHERE campaign_id='${CAM_NOW}' AND channel_id='c-m4gen-headless'")
  [[ -n "${ledger:-}" && "$ledger" != "NULL" ]] && break
  sleep 20
done
MY "SELECT concat('台账 ', channel_id, ' pv=', pv, ' valid=', valid_pv, ' bot=', bot_pv) FROM xsl_mock.attribution_stat WHERE campaign_id='${CAM_NOW}' ORDER BY channel_id" | sed 's/^/   /'
check "H-ledger-headless-all-bot" "${COUNT}|0|${COUNT}" "${ledger// /}"
set_rule ua_headless 1 20
fi

echo "== 合计 PASS=$pass FAIL=$fail =="
echo "RESULT accept-m4-08 pass=$pass fail=$fail campaign_prefix=$CAM_BASE count=$COUNT seed=$SEED rate_limit=$RATE_LIMIT threshold=$THRESHOLD sections=[$SECTIONS]"
[[ $fail -eq 0 ]] || exit 1
