package com.hmdp.mq;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class SeckillOrderRetryTask {

    private static final long RETRY_AFTER_MILLIS = 30_000;
    private static final int BATCH_SIZE = 50;
    private static final DefaultRedisScript<List> CLAIM_SCRIPT = new DefaultRedisScript<>();

    static {
        CLAIM_SCRIPT.setLocation(new ClassPathResource("claim_pending_orders.lua"));
        CLAIM_SCRIPT.setResultType(List.class);
    }

    private final StringRedisTemplate stringRedisTemplate;
    private final SeckillOrderPublisher publisher;

    @Scheduled(fixedDelay = 5000)
    public void retryPendingOrders() {
        long now = System.currentTimeMillis();
        List<?> members = stringRedisTemplate.execute(CLAIM_SCRIPT,
                Collections.singletonList(SeckillOrderPublisher.PENDING_KEY),
                Long.toString(now - RETRY_AFTER_MILLIS), Long.toString(now), Integer.toString(BATCH_SIZE));
        if (members == null) {
            return;
        }
        for (Object member : members) {
            String[] ids = member.toString().split("\\|", -1);
            if (ids.length != 3 && ids.length != 5) {
                log.error("秒杀待投递记录格式错误，member={}", member);
                continue;
            }
            VoucherOrderMessage message = new VoucherOrderMessage();
            try {
                message.setOrderId(Long.valueOf(ids[0]));
                message.setUserId(Long.valueOf(ids[1]));
                message.setVoucherId(Long.valueOf(ids[2]));
                if (ids.length == 5) {
                    message.setAcceptedAt(Long.valueOf(ids[3]));
                    message.setPayExpireAt(Long.valueOf(ids[4]));
                }
            } catch (NumberFormatException e) {
                log.error("秒杀待投递记录包含无效 ID，member={}", member);
                continue;
            }
            publisher.publish(message);
        }
    }
}
