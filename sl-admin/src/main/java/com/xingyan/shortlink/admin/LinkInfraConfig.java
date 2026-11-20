package com.xingyan.shortlink.admin;

import com.xingyan.shortlink.common.admission.UrlAdmissionChecker;
import com.xingyan.shortlink.common.id.SnowflakeIdGenerator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

@Configuration
public class LinkInfraConfig {

    @Bean
    UrlAdmissionChecker urlAdmissionChecker(@Value("${xsl.admission.allowed-hosts:}") String allowedHosts) {
        Set<String> hosts = new HashSet<>(Arrays.asList(allowedHosts.split("\\s*,\\s*")));
        hosts.remove("");
        return new UrlAdmissionChecker(hosts);
    }

    /**
     * 单实例默认用固定身份得到稳定 nodeId：随机节点号每次重启都变，会让 short_link.id 的 node 段含义漂移；
     * 将来 admin 扩容时 compose 给各实例注入不同的 XSL_INSTANCE 即可保证节点号互不相同。
     */
    @Bean
    SnowflakeIdGenerator snowflakeIdGenerator(@Value("${XSL_INSTANCE:admin}") String instance) {
        return SnowflakeIdGenerator.forInstance(instance);
    }
}
