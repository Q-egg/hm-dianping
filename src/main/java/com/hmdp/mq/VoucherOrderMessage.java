package com.hmdp.mq;

import com.hmdp.entity.VoucherOrder;
import lombok.Data;

@Data
public class VoucherOrderMessage {

    private Long orderId;

    private Long userId;

    private Long voucherId;
    private Long acceptedAt;
    private Long payExpireAt;

    public VoucherOrder toOrder() {
        return new VoucherOrder().setId(orderId).setUserId(userId).setVoucherId(voucherId)
                .setAcceptedAt(acceptedAt).setPayExpireAt(payExpireAt);
    }

    public String pendingMember() {
        String ids = orderId + "|" + userId + "|" + voucherId;
        return acceptedAt == null ? ids : ids + "|" + acceptedAt + "|" + payExpireAt;
    }
}