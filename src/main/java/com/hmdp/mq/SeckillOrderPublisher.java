package com.hmdp.mq;

import com.hmdp.utils.MqConstants;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class SeckillOrderPublisher {

    public static final String PENDING_KEY = "seckill:mq:pending";

    private final RabbitTemplate rabbitTemplate;
    private final StringRedisTemplate stringRedisTemplate;

    public void publish(VoucherOrderMessage message) {
        Long orderId = message.getOrderId();
        String pendingMember = message.pendingMember();

        CorrelationData correlation = new CorrelationData();

        correlation.getFuture().addCallback(confirm -> {
            if (confirm == null || !confirm.isAck()) {
                log.warn("秒杀订单投递未获确认，保留待投递记录，orderId={}", orderId);
                return;
            }
            if (correlation.getReturned() != null) {
                log.warn("秒杀订单消息被退回，orderId={}，原因={}",
                        orderId, correlation.getReturned().getReplyText());
                return;
            }

            try {
                stringRedisTemplate.opsForZSet().remove(PENDING_KEY, pendingMember);
            } catch (DataAccessException e) {
                log.warn("秒杀订单已投递，清理待投递记录失败，orderId={}", orderId, e);
            }
        }, error -> log.warn("秒杀订单确认异常，保留待投递记录，orderId={}", orderId, error));

        try {
            rabbitTemplate.convertAndSend(
                    MqConstants.ORDER_EXCHANGE,
                    MqConstants.SECKILL_ORDER_KEY,
                    message,
                    correlation
            );
        } catch (AmqpException e) {
            log.warn("秒杀订单发送失败，保留待投递记录，orderId={}", orderId, e);
        }
    }
}