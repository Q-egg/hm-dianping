package com.hmdp.task;

import com.hmdp.config.PaymentTimeoutProperties;
import com.hmdp.config.PaymentTimeoutProperties.Policy;
import com.hmdp.mq.PaymentTimeoutMessage;
import com.hmdp.task.PaymentTimeoutRepository.Check;
import com.hmdp.task.PaymentTimeoutRepository.Window;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class PaymentTimeoutService {
    private final PaymentTimeoutProperties properties;
    private final Map<String, PaymentTimeoutHandler> handlers;
    private final PaymentTimeoutRepository repository;
    private final ApplicationEventPublisher events;

    @PostConstruct
    public void validatePolicies() {
        properties.getPolicies().forEach((business, policy) -> {
            policy.validate(business);
            if (!handlers.containsKey(policy.getCancelHandler())) {
                throw new IllegalArgumentException("找不到支付超时处理器: " + policy.getCancelHandler());
            }
        });
    }

    public long deadline(String business, long acceptedAt) {
        return Math.addExact(acceptedAt, properties.policy(business).getWaitTime().toMillis());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void register(String business, long orderId, long acceptedAt, long expiresAt) {
        long first = properties.policy(business).nextCheck(acceptedAt, expiresAt, System.currentTimeMillis());
        Check check = new Check(new PaymentTimeoutMessage(business, orderId, 1), first);
        repository.insert(check, acceptedAt, expiresAt);
        events.publishEvent(check);
    }

    @Transactional
    public void cancelAfterReplayFailure(PaymentTimeoutMessage message) {
        if (repository.lockCurrent(message) != null) {
            Policy policy = properties.policy(message.getBusiness());
            handlers.get(policy.getCancelHandler()).cancelAfterReplayFailure(message.getOrderId());
            repository.finish(message);
        }
    }

    @Transactional
    public void onCheck(PaymentTimeoutMessage message) {
        Window window = repository.lockCurrent(message);
        if (window == null) {
            return; // 已完成，或重复收到旧轮次。
        }
        Policy policy = properties.policy(message.getBusiness());
        PaymentTimeoutHandler handler = handlers.get(policy.getCancelHandler());
        long orderId = message.getOrderId();
        if (window.getDatabaseNow() >= window.getExpiresAt()) {
            handler.cancelIfExpired(orderId);
        } else if (handler.isAwaitingPayment(orderId)) {
            long next = policy.nextCheck(window.getAcceptedAt(), window.getExpiresAt(), window.getDatabaseNow());
            Check check = new Check(new PaymentTimeoutMessage(message.getBusiness(), orderId, message.getRevision() + 1), next);
            repository.advance(check);
            events.publishEvent(check);
            return;
        }
        repository.finish(message);
    }
}
