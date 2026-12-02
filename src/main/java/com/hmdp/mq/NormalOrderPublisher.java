package com.hmdp.mq;

import com.hmdp.utils.MqConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class NormalOrderPublisher {

    private static final int RETRY_AFTER_SECONDS = 30;
    private final JdbcTemplate jdbcTemplate;
    private final RabbitTemplate rabbitTemplate;

    @Transactional
    public void enqueue(VoucherOrderMessage message) {
        jdbcTemplate.update("INSERT INTO tb_normal_order_outbox (order_id, user_id, voucher_id, accepted_at, pay_expire_at, retry_time) "
                        + "VALUES (?, ?, ?, ?, ?, DATE_ADD(CURRENT_TIMESTAMP, INTERVAL ? SECOND))",
                message.getOrderId(), message.getUserId(), message.getVoucherId(), message.getAcceptedAt(), message.getPayExpireAt(), RETRY_AFTER_SECONDS);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publish(message);
            }
        });
    }

    @Scheduled(fixedDelay = 5000)
    public void retryPendingOrders() {
        List<VoucherOrderMessage> due = jdbcTemplate.query(
                "SELECT order_id, user_id, voucher_id, accepted_at, pay_expire_at FROM tb_normal_order_outbox "
                        + "WHERE retry_time <= CURRENT_TIMESTAMP ORDER BY retry_time, order_id LIMIT 50",
                (rs, rowNum) -> {
                    VoucherOrderMessage message = new VoucherOrderMessage();
                    message.setOrderId(rs.getLong("order_id"));
                    message.setUserId(rs.getLong("user_id"));
                    message.setVoucherId(rs.getLong("voucher_id"));
                    message.setAcceptedAt((Long) rs.getObject("accepted_at"));
                    message.setPayExpireAt((Long) rs.getObject("pay_expire_at"));
                    return message;
                });
        for (VoucherOrderMessage message : due) {
            // 多个实例可能查到同一行，只有成功推迟重试时间的实例负责本次投递。
            int claimed = jdbcTemplate.update("UPDATE tb_normal_order_outbox "
                            + "SET retry_time = DATE_ADD(CURRENT_TIMESTAMP, INTERVAL ? SECOND) "
                            + "WHERE order_id = ? AND retry_time <= CURRENT_TIMESTAMP",
                    RETRY_AFTER_SECONDS, message.getOrderId());
            if (claimed == 1) {
                publish(message);
            }
        }
    }

    private void publish(VoucherOrderMessage message) {
        Long orderId = message.getOrderId();
        CorrelationData correlation = new CorrelationData();
        correlation.getFuture().addCallback(confirm -> {
            if (confirm == null || !confirm.isAck()) {
                log.warn("普通订单未获投递确认，等待补发，orderId={}", orderId);
                return;
            }
            if (correlation.getReturned() != null) {
                log.warn("普通订单消息被退回，等待补发，orderId={}，原因={}",
                        orderId, correlation.getReturned().getReplyText());
                return;
            }
            try {
                jdbcTemplate.update("DELETE FROM tb_normal_order_outbox WHERE order_id = ?", orderId);
            } catch (DataAccessException e) {
                log.warn("普通订单投递已确认，清理待发记录失败，orderId={}", orderId, e);
            }
        }, error -> log.warn("普通订单投递确认异常，orderId={}", orderId, error));

        try {
            rabbitTemplate.convertAndSend(MqConstants.ORDER_EXCHANGE, MqConstants.NORMAL_ORDER_KEY,
                    message, correlation);
        } catch (AmqpException e) {
            log.warn("普通订单发送失败，等待补发，orderId={}", orderId, e);
        }
    }
}
