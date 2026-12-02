package com.hmdp.utils;

public class MqConstants {

    public static final String ORDER_EXCHANGE = "hmdp.voucher.order.exchange";
    public static final String ORDER_DEAD_EXCHANGE = "hmdp.voucher.order.dlx";
    public static final String ORDER_DEAD_QUEUE = "hmdp.voucher.order.dead";
    public static final String ORDER_FAILED_KEY = "voucher.order.failed";

    public static final String PAYMENT_TIMEOUT_QUEUE = "hmdp.order.payment.timeout";

    public static final String NORMAL_ORDER_QUEUE = "hmdp.voucher.order.normal";
    public static final String SECKILL_ORDER_QUEUE = "hmdp.voucher.order.seckill";

    public static final String NORMAL_ORDER_KEY = "voucher.order.normal";
    public static final String SECKILL_ORDER_KEY = "voucher.order.seckill";

}
