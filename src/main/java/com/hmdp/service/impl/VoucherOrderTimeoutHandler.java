package com.hmdp.service.impl;

import com.hmdp.service.IVoucherOrderService;
import com.hmdp.task.PaymentTimeoutHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class VoucherOrderTimeoutHandler implements PaymentTimeoutHandler {
    public static final String BUSINESS = "voucher-order";
    private final ObjectProvider<IVoucherOrderService> orders;

    @Override
    public boolean isAwaitingPayment(long orderId) {
        return orders.getObject().isAwaitingPayment(orderId);
    }

    @Override
    public boolean cancelAfterReplayFailure(long orderId) {
        return orders.getObject().cancelUnpaidAfterFailure(orderId);
    }

    @Override
    public boolean cancelIfExpired(long orderId) {
        return orders.getObject().cancelIfExpired(orderId);
    }
}
