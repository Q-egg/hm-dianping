package com.hmdp.task;

public interface PaymentTimeoutHandler {
    boolean isAwaitingPayment(long orderId);

    /** 条件更新并释放资源。已支付或已关闭返回 false，业务失败抛异常以便重试。 */
    boolean cancelIfExpired(long orderId);

    /** 重放耗尽后仅取消仍待支付的订单，即使尚未到支付截止时间。 */
    boolean cancelAfterReplayFailure(long orderId);
}
