package com.hmdp.mq;

import com.hmdp.task.PaymentTimeoutRepository;
import com.hmdp.task.PaymentTimeoutRepository.Check;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import static com.hmdp.utils.MqConstants.PAYMENT_TIMEOUT_QUEUE;

@Component
@Slf4j
@RequiredArgsConstructor
public class PaymentTimeoutPublisher {
    private final RabbitTemplate rabbitTemplate;
    private final PaymentTimeoutRepository repository;

    @TransactionalEventListener
    public void afterCommit(Check check) {
        publish(check);
    }

    @Scheduled(fixedDelay = 5000)
    public void retryUnconfirmed() {
        for (Check check : repository.unconfirmed()) {
            if (repository.claim(check.getMessage())) {
                publish(check);
            }
        }
    }

    private void publish(Check check) {
        CorrelationData correlation = new CorrelationData();
        PaymentTimeoutMessage message = check.getMessage();
        correlation.getFuture().addCallback(confirm -> {
            if (confirm != null && confirm.isAck() && correlation.getReturned() == null) {
                try {
                    repository.confirmed(message);
                } catch (DataAccessException e) {
                    log.warn("超时检查已投递，记录确认失败，等待幂等补发 " + message, e);
                }
            } else {
                log.warn("超时检查未获路由确认，等待补发 {}", message);
            }
        }, error -> log.warn("超时检查确认异常 " + message, error));
        try {
            rabbitTemplate.convertAndSend("", PAYMENT_TIMEOUT_QUEUE, message, amqp -> {
                amqp.getMessageProperties().setHeader("x-opt-delivery-time", check.getDeliverAt());
                return amqp;
            }, correlation);
        } catch (AmqpException e) {
            log.warn("超时检查发送失败，等待补发 " + message, e);
        }
    }
}
