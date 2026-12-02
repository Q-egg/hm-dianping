package com.hmdp.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.task.PaymentTimeoutService;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.DigestUtils;

import java.io.IOException;
import java.util.List;

import static com.hmdp.utils.MqConstants.*;

@Service
@Slf4j
@RequiredArgsConstructor
public class DeadLetterReplayService {
    static final String REPLAY_HEADER = "hmdp-replay-id";
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final TransactionTemplate transactions;
    private final IVoucherOrderService orders;
    private final PaymentTimeoutService timeouts;

    @RabbitListener(queues = ORDER_DEAD_QUEUE, containerFactory = "deadLetterListenerFactory")
    public void receive(Message dead) {
        MessageProperties properties = dead.getMessageProperties();
        Object firstQueue = properties.getHeader("x-first-death-queue");
        String source = String.valueOf(firstQueue);
        String key;
        try {
            key = identify(source, dead.getBody());
        } catch (IOException | IllegalArgumentException e) {
            log.error("订单处理失败，死信无法识别，保留原文待核查，来源=" + source, e);
            retainForReview(source, dead.getBody());
            return;
        }
        Object replay = properties.getHeader(REPLAY_HEADER);
        log.error("订单处理失败，收到死信，来源={}，记录={}，原因={}，重放={}",
                source, key, properties.getHeader("x-first-death-reason"), replay != null);
        if (replay == null) {
            save(key, source, dead.getBody(), "PUBLISH");
        } else if (key.equals(replay)) {
            // 例如重放投递时数据库不可用，原监听器未能认领本次执行。
            jdbc.update("UPDATE tb_order_dead_letter SET state='CANCEL', retry_at=NOW(3)"
                    + " WHERE replay_id=? AND state IN ('PUBLISH','SENT')", key);
        } else {
            log.error("死信重放标识与业务消息不匹配，保留原文待核查，记录={}", key);
            retainForReview(source, dead.getBody());
        }
    }

    private void retainForReview(String source, byte[] body) {
        String sourceDigest = DigestUtils.md5DigestAsHex(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        save("invalid/" + sourceDigest + "/" + DigestUtils.md5DigestAsHex(body), source, body, "REVIEW");
    }

    private String identify(String source, byte[] body) throws IOException {
        if (PAYMENT_TIMEOUT_QUEUE.equals(source)) {
            PaymentTimeoutMessage m = json.readValue(body, PaymentTimeoutMessage.class);
            if (m != null && m.getBusiness() != null && !m.getBusiness().isEmpty()
                    && m.getBusiness().length() <= 80 && m.getOrderId() > 0 && m.getRevision() > 0) {
                return timeoutKey(m);
            }
        } else if (NORMAL_ORDER_QUEUE.equals(source) || SECKILL_ORDER_QUEUE.equals(source)) {
            VoucherOrderMessage m = json.readValue(body, VoucherOrderMessage.class);
            if (m != null && m.getOrderId() != null && m.getOrderId() > 0 && m.getVoucherId() != null
                    && m.getVoucherId() > 0 && m.getUserId() != null && m.getUserId() > 0) {
                return source + "/" + m.getOrderId();
            }
        }
        throw new IllegalArgumentException("未知来源或缺少业务标识");
    }

    static String timeoutKey(PaymentTimeoutMessage m) {
        return PAYMENT_TIMEOUT_QUEUE + "/" + m.getBusiness() + "/" + m.getOrderId() + "/" + m.getRevision();
    }

    private void save(String key, String source, byte[] body, String state) {
        jdbc.update("INSERT INTO tb_order_dead_letter(replay_id, source_queue, body, state, retry_at)"
                        + " VALUES (?,?,?,?,IF(?='PUBLISH', NOW(3), NULL)) ON DUPLICATE KEY UPDATE replay_id=replay_id",
                key, source, body, state, state);
    }

    @Value
    private static class Job {
        String key;
        String source;
        String state;
        byte[] body;
    }

    @Scheduled(fixedDelay = 2000)
    public void recover() {
        List<Job> due = jdbc.query("SELECT replay_id, source_queue, state, body FROM tb_order_dead_letter"
                        + " WHERE retry_at<=NOW(3) ORDER BY retry_at LIMIT 50",
                (rs, n) -> new Job(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBytes(4)));
        for (Job job : due) {
            try {
                // 补偿回滚或进程退出后仍可领取，同一订单的旧轮次不能领取新状态。
                int claimed = jdbc.update("UPDATE tb_order_dead_letter SET retry_at=NOW(3)+INTERVAL 30 SECOND"
                        + " WHERE replay_id=? AND state=? AND retry_at<=NOW(3)", job.key, job.state);
                if (claimed == 1) {
                    if ("PUBLISH".equals(job.state)) {
                        publish(job.key, job.source, job.body);
                    } else if ("CANCEL".equals(job.state)) {
                        completeUnderLock(job.key, () -> cancel(job.source, job.body));
                    }
                }
            } catch (RuntimeException e) {
                log.error("死信恢复失败，将重试，记录=" + job.key, e);
            }
        }
    }

    private void completeUnderLock(String key, Runnable action) {
        transactions.executeWithoutResult(tx -> {
            String state = jdbc.queryForObject("SELECT state FROM tb_order_dead_letter WHERE replay_id=? FOR UPDATE",
                    String.class, key);
            if ("CANCEL".equals(state)) {
                action.run();
                finish(key);
            }
        });
    }

    private void publish(String key, String source, byte[] body) {
        Message message = MessageBuilder.withBody(body)
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setHeader(REPLAY_HEADER, key).build();
        CorrelationData confirm = new CorrelationData();
        confirm.getFuture().addCallback(result -> {
            if (result.isAck() && confirm.getReturned() == null) {
                jdbc.update("UPDATE tb_order_dead_letter SET state='SENT', retry_at=NULL"
                        + " WHERE replay_id=? AND state='PUBLISH'", key);
            } else {
                log.warn("死信重放未送达，等待补投，记录={}", key);
            }
        }, error -> log.warn("死信重放确认异常，记录=" + key, error));
        rabbit.send("", source, message, confirm);
    }

    /** 仅重放消息走此入口。先持久化消耗唯一一次机会，再执行带行锁的业务事务。 */
    public void deliver(String replayId, String key, Runnable action) {
        if (replayId == null) {
            action.run();
            return;
        }
        if (!key.equals(replayId)) {
            throw new IllegalArgumentException("重放标识与消息不符");
        }
        int claimed = jdbc.update("UPDATE tb_order_dead_letter SET state='CANCEL', retry_at=NOW(3)+INTERVAL 30 SECOND"
                + " WHERE replay_id=? AND state IN ('PUBLISH','SENT')", key);
        if (claimed == 0) {
            return;
        }
        try {
            completeUnderLock(key, action);
        } catch (RuntimeException e) {
            log.error("订单重放失败，将自动取消待支付订单，记录=" + key, e);
            jdbc.update("UPDATE tb_order_dead_letter SET retry_at=NOW(3) WHERE replay_id=? AND state='CANCEL'", key);
        }
    }

    private void cancel(String source, byte[] body) {
        try {
            if (PAYMENT_TIMEOUT_QUEUE.equals(source)) {
                timeouts.cancelAfterReplayFailure(json.readValue(body, PaymentTimeoutMessage.class));
            } else {
                VoucherOrderMessage m = json.readValue(body, VoucherOrderMessage.class);
                orders.closeFailedCreation(m.toOrder(), SECKILL_ORDER_QUEUE.equals(source));
            }
        } catch (IOException e) {
            throw new IllegalStateException("已登记的死信无法解析", e);
        }
    }

    private void finish(String key) {
        jdbc.update("UPDATE tb_order_dead_letter SET state='DONE', retry_at=NULL WHERE replay_id=?", key);
    }
}
