package com.xingyan.shortlink.mock.attribution;

import com.xingyan.shortlink.common.attribution.AttributionStat;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 归因回传的 batch 信封。
 *
 * @param batchId   内容寻址的批次号，接收端重算比对，不信发送端声明
 * @param tenantId  租户身份，须与 api key 绑定的租户一致
 * @param from      窗口起点，分钟对齐，含
 * @param to        窗口终点，分钟对齐，不含
 * @param checksum  规范化 items 的 sha1，接收端重算，不符直接拒收
 * @param items     分钟桶，顺序无关，规范化时会排序
 */
public record AttributionBatch(String batchId, long tenantId, LocalDateTime from, LocalDateTime to,
                               String checksum, List<AttributionStat> items) {
}
