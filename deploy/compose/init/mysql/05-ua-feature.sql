-- M4-05：UA 特征表（DESIGN 6.2「特征表自维护、可配置」+ 那一格 2026-10-20 补的热更新口径）。
-- 字典库 xsl_base，与 tenant/domain_pool/risk_rule 同库、不分片。
--
-- 这一格解决的是"月度更新已知容器特征表"这句话在单机上的真实代价：迁进表之前，
-- 加一个 token 要改 sl-jump 的 application.yml 再重打镜像、重启两台 jump——"改配置不改代码"
-- 做到一半就停在了"但配置跟着版本走"。表化之后运维改一次行的成本与改一条评分规则相同。
--
-- 没有 enabled 列：一条特征关掉之后那个类别就不存在了（判成 unknown），那与"删掉这一行"
-- 是同一件事，留两副面孔只会让人以为能"临时停用而保住类别"。想停用就从 PUT 的整批里去掉它，
-- 校验器会挡住"把一个 dim 清空"（空表＝所有流量都判 unknown，与 yml 那条启动校验同口径）。
--
-- seq 是求值顺序（同 dim 内升序，首个子串命中即定类）。平手必须排死，同 9.5 选域那条：
-- 没有它，同一批 UA 在"micromessenger"与"wechat"两条之间命中哪条取决于数据库返回顺序。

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
-- 初值就是 M2-32 那份 yml，逐条照搬——yml 仍在（启动初值 + 兜底），这里是"运行期可改的那一份"。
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
