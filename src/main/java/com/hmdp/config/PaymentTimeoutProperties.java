package com.hmdp.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Data
@Component
@ConfigurationProperties(prefix = "hmdp.payment-timeout")
public class PaymentTimeoutProperties {
    private Map<String, Policy> policies = new LinkedHashMap<>();

    public Policy policy(String business) {
        Policy policy = policies.get(business);
        if (policy == null) {
            throw new IllegalArgumentException("未配置支付超时策略: " + business);
        }
        return policy;
    }

    @Data
    public static class Policy {
        private Duration waitTime;
        private List<Duration> checkIntervals;
        private String cancelHandler;

        public void validate(String business) {
            if (waitTime == null || waitTime.toMillis() < 1 || checkIntervals == null
                    || checkIntervals.stream().anyMatch(d -> d == null || d.toMillis() < 1)) {
                throw new IllegalArgumentException("支付等待时间及每轮间隔必须为正毫秒数: " + business);
            }
        }

        // 所有检查点从受理时间起算。跳过积压期间错过的轮次，最后一轮对齐截止时间。
        public long nextCheck(long acceptedAt, long expiresAt, long now) {
            long next = acceptedAt;
            for (Duration interval : checkIntervals) {
                if (interval.toMillis() >= expiresAt - next) {
                    break;
                }
                next += interval.toMillis();
                if (next > now) {
                    return next;
                }
            }
            return expiresAt;
        }
    }
}
