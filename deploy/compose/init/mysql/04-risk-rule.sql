-- M4-03：行为评分规则表（DESIGN 5.3 第 3 层）。字典库 xsl_base，与 tenant/domain_pool 同库、不分片。
--
-- 为什么把规则放进库里而不是写死在 jump 里：5.3 那句"以可配置规则表落地"要解决的是
-- "调一次阈值就要发一次版"。同时它必须是**行式真源 + 编译快照**这一对（复用 6.2 路由规则的做法），
-- jump 读的是编译好的快照，不逐请求查库。
--
-- 位（risk_flags 的 bit）不在表里存：它由 rule_type 在代码里定死（RiskRuleType），
-- 存进表等于让"哪一位代表什么"有两个真源——历史行已经写进 ClickHouse 的那些位会失去解释。

CREATE TABLE IF NOT EXISTS xsl_base.risk_rule
(
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    rule_type   VARCHAR(32)     NOT NULL COMMENT 'rate_over|ua_headless|referer_absent|idc_cidr',
    match_value VARCHAR(512)    NOT NULL DEFAULT '' COMMENT 'ua_headless=逗号分隔 UA 子串；idc_cidr=逗号分隔 CIDR；另两类留空',
    score       TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '贡献分，只用于展示与排序；分类读 risk_flags（DESIGN 6.4）',
    priority    SMALLINT        NOT NULL DEFAULT 100 COMMENT '升序求值；相等时按 rule_type 字典序（平手必须排死，同 9.5 选域那条）',
    enabled     TINYINT         NOT NULL DEFAULT 1,
    remark      VARCHAR(255)    NOT NULL DEFAULT '',
    create_time DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_rule_type (rule_type)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

-- 幂等：只插缺失项，**不覆盖运行期改动**（改一条规则是运维动作，重放 `make db-init` 不该把它刷回去；
-- 这与 domain_pool 那条 seed 故意刷新 status 的做法不同——那个的语义就是"复位到种子形态"）。
INSERT INTO xsl_base.risk_rule (rule_type, match_value, score, priority, enabled, remark)
VALUES
    ('rate_over',       '', 25, 10, 1, '第 2 层频控命中；分值从 M2-11 的常量搬进表，默认仍 25 以保持旧断言可读'),
    ('ua_headless',     'headlesschrome,phantomjs,puppeteer,selenium,playwright,python-requests,okhttp,curl/,spider,bot',
                        20, 20, 1, '默认开：这些串没有一个是真实粉丝的浏览器会带的'),
    ('referer_absent',  '', 20, 30, 0, '默认关：从 App 内点开常常没有 Referer，单它当 bot 证据会成片误伤真实流量'),
    ('idc_cidr',        '10.0.0.0/8,172.16.0.0/12,192.168.0.0/16',
                        30, 40, 0, '默认关，且这两段在本机会把全部测试流量判成机房（docker 网段 172.17-172.31、宿主来源 127.0.0.1）——开它之前先按真实出口改值')
ON DUPLICATE KEY UPDATE rule_type = VALUES(rule_type);
