-- UA 特征表：特征表自维护、可配置。字典库 xsl_base，与 tenant/domain_pool/risk_rule 同库、不分片。
--
-- 表化之后，加一个 token 是运维改一行数据，成本与改一条评分规则相同；
-- 否则要改 sl-jump 的 application.yml、重打镜像、重启两台 jump——"改配置不改代码"卡在配置跟着版本走。
-- yml 里那份仍在，是启动初值与读不到库时的回退值；两边同源，改一处要同步另一处。
--
-- 没有 enabled 列：一条特征关掉之后那个类别就不存在（判成 unknown），与"删掉这一行"是同一件事，
-- 留两副面孔只会让人以为能"临时停用而保住类别"。停用就从整批 PUT 里去掉它，
-- 校验器会挡住把一个 dim 清空（空表＝所有流量都判 unknown，与 yml 那条启动校验同口径）。
--
-- seq 是求值顺序（同 dim 内升序，首个子串命中即定类）。平手必须排死，否则同一批 UA 命中
-- "micromessenger" 还是 "wechat" 取决于数据库返回顺序。

CREATE TABLE IF NOT EXISTS xsl_base.ua_feature
(
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    dim         VARCHAR(16)     NOT NULL COMMENT 'container|device：两个独立判定维度，一次 UA 各判一次（DESIGN 6.2）',
    seq         SMALLINT        NOT NULL COMMENT '同 dim 内升序求值，首个子串命中即定类',
    feature_key VARCHAR(32)     NOT NULL COMMENT '词汇表值：同时是 route_rule 的条件值与 click_event.device_type/os 的取值',
    tokens      VARCHAR(512)    NOT NULL COMMENT '逗号分隔的 UA 小写子串，任一命中即算这条特征',
    create_time DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_dim_seq (dim, seq)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

-- 幂等：只插缺失项，不覆盖运行期改动（同 04-risk-rule.sql 那条理由）。
INSERT INTO xsl_base.ua_feature (dim, seq, feature_key, tokens)
VALUES
    ('container', 10, 'wechat',  'micromessenger'),
    ('container', 20, 'douyin',  'douyin,aweme'),
    ('container', 30, 'qq',      'qq/,mqqbrowser,qqbrowser'),
    ('container', 40, 'weibo',   '__weibo,weibo'),
    ('container', 50, 'alipay',  'alipayclient'),
    ('device',    10, 'ios',     'iphone,ipad,ipod'),
    ('device',    20, 'android', 'android'),
    ('device',    30, 'desktop', 'windows nt,macintosh,x11,linux')
ON DUPLICATE KEY UPDATE dim = VALUES(dim);
