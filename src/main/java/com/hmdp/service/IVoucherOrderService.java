package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @author G-egg
 * @since 2026-11-26
 */
public interface IVoucherOrderService extends IService<VoucherOrder> {

    /**
     * 优惠券下单
     * @param voucherId
     * @return
     */
    Result seckillVoucher(Long voucherId) throws InterruptedException;

    void createOrderVoucher(VoucherOrder voucherOrder);

    Result normalVoucher(Long voucherId);

    Result queryOrders(Integer current);

    Result queryOrder(Long id);

    Result payOrder(Long id);

    boolean isAwaitingPayment(long orderId);

    boolean cancelIfExpired(long orderId);

    boolean cancelUnpaidAfterFailure(long orderId);

    void closeFailedCreation(VoucherOrder order, boolean seckill);

    Result cancelOrder(Long id);

    Result redeemOrder(Long id);

    Result refundOrder(Long id);

    void createNormalOrder(VoucherOrder voucherOrder);

    void handlerSeckillVoucherOrder(VoucherOrder voucherOrder);
}
