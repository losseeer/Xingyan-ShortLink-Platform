package com.xingyan.shortlink.mock.attribution;

import com.xingyan.shortlink.common.attribution.AttributionBatchCodec;
import com.xingyan.shortlink.common.attribution.AttributionStat;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.mock.MockRejectException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 归因回传接收判定，顺序为重算、幂等、落库。
 * checksum 与 batch_id 在服务端从 items 重算，发送端声明只用于比对；拒收的坏批次不入台账。
 */
@Service
public class MockAttributionService {

    private static final Logger log = LoggerFactory.getLogger(MockAttributionService.class);

    public enum Verdict {ACCEPTED, DUPLICATED}

    public record Outcome(Verdict verdict, String batchId, int itemCount) {
    }

    private final JdbcTemplate jdbc;
    private final long tenantId;

    public MockAttributionService(JdbcTemplate jdbc, @Value("${xsl.mock.tenant-id:1001}") long tenantId) {
        this.jdbc = jdbc;
        this.tenantId = tenantId;
    }

    /** api key 绑定的租户，信封里的 tenant_id 必须与它一致。 */
    public long tenantId() {
        return tenantId;
    }

    @Transactional
    public Outcome ingest(AttributionBatch batch) {
        // 入口判空：持有合法密钥的调用方也可能发缺字段的 JSON，Jackson 绑定成 null。
        // 不在入口挡住，下面 from/to、minute 的 isBefore 会抛 NPE→500，既不走 reject 也不入台账。
        if (batch == null || batch.from() == null || batch.to() == null || batch.checksum() == null
                || batch.batchId() == null) {
            throw reject(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                    "批次缺少必填字段（from/to/checksum/batch_id）");
        }
        List<AttributionStat> items = batch.items() == null ? List.of() : batch.items();
        if (items.isEmpty()) {
            throw reject(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, "items 为空：没有内容的批次不该发出来");
        }
        for (AttributionStat s : items) {
            if (s == null || s.minute() == null) {
                throw reject(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, "items 里有缺 minute 的桶");
            }
        }
        if (!batch.from().isBefore(batch.to())) {
            throw reject(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, "窗口不合法：from 必须早于 to");
        }
        String checksum = AttributionBatchCodec.checksum(items);
        if (!checksum.equals(batch.checksum())) {
            throw reject(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                    "checksum 不符：按 items 重算是 " + checksum + "，发来的是 " + batch.checksum());
        }
        String batchId = AttributionBatchCodec.batchId(batch.tenantId(), batch.from(), batch.to(), items);
        if (!batchId.equals(batch.batchId())) {
            throw reject(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                    "batch_id 与内容不符：按内容应是 " + batchId + "，发来的是 " + batch.batchId());
        }
        for (AttributionStat s : items) {
            if (s.minute().isBefore(batch.from()) || !s.minute().isBefore(batch.to())) {
                throw reject(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                        "桶 " + s.minute() + " 落在信封窗口 [" + batch.from() + ", " + batch.to() + ") 之外");
            }
        }

        // MySQL 受影响行数充当幂等信号：1 是新批次，2 是同 batch_id 已存在（仅 times_received 自增）
        int touched = jdbc.update("INSERT INTO attribution_batch (batch_id, tenant_id, window_from, window_to, item_count, checksum) "
                        + "VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE times_received = times_received + 1",
                batchId, batch.tenantId(), batch.from(), batch.to(), items.size(), checksum);
        if (touched == 2) {
            log.info("[mock] 重复批次被幂等吸收 batch_id={} items={}", batchId, items.size());
            return new Outcome(Verdict.DUPLICATED, batchId, items.size());
        }

        for (AttributionStat s : items) {
            // 按桶覆盖而非累加：修正后的批次会以新 batch_id 重投，覆盖表示该桶取到更准的值
            jdbc.update("INSERT INTO attribution_stat (tenant_id, campaign_id, channel_id, minute, pv, uv, valid_pv, bot_pv, batch_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) AS new "
                            + "ON DUPLICATE KEY UPDATE pv = new.pv, uv = new.uv, valid_pv = new.valid_pv, "
                            + "bot_pv = new.bot_pv, batch_id = new.batch_id",
                    batch.tenantId(), s.campaignId(), s.channelId(), s.minute(),
                    s.pv(), s.uv(), s.validPv(), s.botPv(), batchId);
        }
        log.info("[mock] 批次已入账 batch_id={} items={}", batchId, items.size());
        return new Outcome(Verdict.ACCEPTED, batchId, items.size());
    }

    private static MockRejectException reject(HttpStatus status, ErrorCode code, String message) {
        return new MockRejectException(status, code, message);
    }
}
