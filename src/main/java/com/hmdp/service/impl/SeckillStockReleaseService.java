package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import javax.annotation.Resource;
import java.util.Collections;
import java.util.List;

@Service
@Slf4j
public class SeckillStockReleaseService {

    private static final DefaultRedisScript<Long> RELEASE_SCRIPT;

    static {
        RELEASE_SCRIPT = new DefaultRedisScript<>();
        RELEASE_SCRIPT.setLocation(new ClassPathResource("releaseSeckillStock.lua"));
        RELEASE_SCRIPT.setResultType(Long.class);
    }

    @Resource
    private JdbcTemplate jdbcTemplate;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private ApplicationEventPublisher eventPublisher;

    // 与订单状态及 MySQL 库存一起提交，供 Redis 回补失败时重试。
    public void enqueue(VoucherOrder order) {
        jdbcTemplate.update(
                "INSERT INTO tb_seckill_stock_release (order_id, voucher_id, user_id) VALUES (?, ?, ?)",
                order.getId(), order.getVoucherId(), order.getUserId());
        eventPublisher.publishEvent(new StockRelease(order.getId(), order.getVoucherId(), order.getUserId()));
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void syncAfterCommit(StockRelease release) {
        sync(release);
    }

    @Scheduled(fixedDelay = 5000)
    public void retryReleases() {
        List<StockRelease> releases = jdbcTemplate.query(
                "SELECT order_id, voucher_id, user_id FROM tb_seckill_stock_release "
                        + "WHERE retry_time <= CURRENT_TIMESTAMP ORDER BY retry_time, order_id LIMIT 50",
                (rs, rowNum) -> new StockRelease(rs.getLong("order_id"), rs.getLong("voucher_id"), rs.getLong("user_id")));
        releases.forEach(this::sync);
    }

    private void sync(StockRelease release) {
        try {
            Long result = stringRedisTemplate.execute(RELEASE_SCRIPT, Collections.emptyList(),
                    Long.toString(release.getVoucherId()), Long.toString(release.getUserId()),
                    Long.toString(release.getOrderId()));
            if (Long.valueOf(1).equals(result)) {
                jdbcTemplate.update("DELETE FROM tb_seckill_stock_release WHERE order_id = ?", release.getOrderId());
                return;
            }
            log.warn("秒杀库存键暂不可用，等待回补重试，订单ID：{}", release.getOrderId());
        } catch (RuntimeException e) {
            log.warn("回补秒杀库存失败，等待重试，订单ID：" + release.getOrderId(), e);
        }
        postpone(release.getOrderId());
    }

    private void postpone(long orderId) {
        try {
            jdbcTemplate.update("UPDATE tb_seckill_stock_release "
                    + "SET retry_time = DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 5 SECOND) WHERE order_id = ?", orderId);
        } catch (RuntimeException e) {
            log.warn("更新库存回补重试时间失败，订单ID：" + orderId, e);
        }
    }

    @Value
    public static class StockRelease {
        long orderId;
        long voucherId;
        long userId;
    }
}
