package com.hmdp.service.impl;

import com.baomidou.mybatisplus.extension.conditions.update.UpdateChainWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.Voucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.mapper.SeckillVoucherMapper;
import com.hmdp.mq.NormalOrderPublisher;
import com.hmdp.mq.SeckillOrderPublisher;
import com.hmdp.mq.VoucherOrderMessage;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.service.IVoucherService;
import com.hmdp.utils.*;
import com.hmdp.task.PaymentTimeoutService;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author G-egg
 * @since 2026-11-26
 */
@Service
@Slf4j
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    private static final int UNPAID = 1;
    private static final int PAID = 2;
    private static final int REDEEMED = 3;
    private static final int CANCELED = 4;
    private static final int REFUNDED = 6;
    private static final String DB_NOW_MILLIS = "UNIX_TIMESTAMP(NOW(3)) * 1000";

    @Resource
    private PaymentTimeoutService paymentTimeoutService;

    private static final int DEMO_PAY_TYPE = 0;

    @Resource
    private NormalOrderPublisher normalOrderPublisher;

    @Resource
    private SeckillOrderPublisher seckillOrderPublisher;

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private RedisIdWorker redisIdWorker;

    @Resource
    private SeckillVoucherMapper seckillVoucherMapper;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private RedissonClient redissonClient;

    @Resource
    private IVoucherService voucherService;

    @Resource
    private ObjectProvider<IVoucherOrderService> voucherOrderService;

    @Resource
    private SeckillStockReleaseService seckillStockReleaseService;

    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;

    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill_rabbit.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    public void handlerSeckillVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        lock.lock();
        try {
            voucherOrderService.getObject().createOrderVoucher(voucherOrder);
        } finally {
            lock.unlock();
        }
    }

    public Result seckillVoucher(Long voucherId){
        SeckillVoucher offer = seckillVoucherMapper.findOnSale(voucherId);
        if (offer == null) {
            return Result.fail("秒杀券不存在或未上架");
        }
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(offer.getBeginTime())) {
            return Result.fail("优惠券秒杀尚未开始");
        }
        if (now.isAfter(offer.getEndTime())) {
            return Result.fail("优惠券秒杀已经结束");
        }
        if (offer.getStock() <= 0) {
            return Result.fail("库存不足");
        }
        Long userId = UserHolder.getUser().getId();
        long orderId = redisIdWorker.nextId("order");

        VoucherOrderMessage message = newOrderMessage(orderId, userId, voucherId);
        //1.执行lua脚本
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(), userId.toString(), String.valueOf(orderId),
                message.getAcceptedAt().toString(), message.getPayExpireAt().toString()
        );
        int r = result.intValue();
        //2.判断结果是否为0
        if(r != 0){
            //3.不为0，代表没有购买资格
            return Result.fail(r == 1 ? "库存不足": "无购买资格");
        }
        seckillOrderPublisher.publish(message);
        return Result.ok(String.valueOf(orderId));
    }

//    public Result seckillVoucher(Long voucherId) throws InterruptedException {
//
//        LocalDateTime now = LocalDateTime.now();
//
//        //1.查询优惠券
//        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);
//        //2.判断秒杀是否开始
//        LocalDateTime beginTime = seckillVoucher.getBeginTime();
//        if(beginTime.isAfter(now)){
//            return Result.fail("优惠券秒杀尚未开始");
//        }
//        //3.判断秒杀是否结束
//        LocalDateTime endTime = seckillVoucher.getEndTime();
//        if(now.isAfter(endTime)){
//            return Result.fail("优惠券秒杀已经结束");
//        }
//
//        //4.判断库存是否充足
//        Integer stock = seckillVoucher.getStock();
//        if(stock < 1){
//            return Result.fail("优惠券库存不足");
//        }
//
//        //实现一人一单
//        Long userId = UserHolder.getUser().getId();
//
//        //创建锁对象
//        //SimpleRedisLock lock = new SimpleRedisLock("order:" + userId,stringRedisTemplate);
//        RLock lock = redissonClient.getLock("lock:order:" + userId);
//        //获取锁
//        boolean isLock = lock.tryLock(1L,5L,TimeUnit.SECONDS );
//        if(!isLock){
//            //获取锁失败，返回错误/重试信息
//            return Result.fail("一个人只允许下一单");
//        }
//        try {
//            //获取代理对象（事务），只有使用代理对象才能开启事务，如果使用this调用内部方法，会绕开代理对象，无法开启事务
//            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
//            //7.返回订单id
//            return proxy.createOrderVoucher(voucherId);
//        } finally {
//            //释放锁
//            lock.unlock();
//        }
//
//
//    }

//    @Transactional
//    public Result createOrderVoucher(Long voucherId){
//
//            //实现一人一单
//            Long userId = UserHolder.getUser().getId();
//            //one 查询订单
//            int count = query().eq("user_id", userId).eq("voucher_id", voucherId).count();
//
//            //two 判断订单是否存在
//            if(count > 0){
//                //用户已经购买过了
//                return Result.fail("该优惠券只允许下单一次哦");
//            }
//
//            //5.扣减库存
//            boolean success = seckillVoucherService.update()
//                    .setSql("stock = stock - 1"). //set stock = stock - 1
//                            eq("voucher_id",voucherId).gt("stock",0) //where voucher_id = voucherId and stock > 0
//                    .update();
//            if(!success){
//                //扣减失败
//                return Result.fail("优惠券库存不足");
//            }
//
//            //6.创建订单
//            VoucherOrder voucherOrder = new VoucherOrder();
//            //获取订单id
//            long orderId = redisIdWorker.nextId("order");
//            voucherOrder.setId(orderId);
//            voucherOrder.setUserId(userId);
//            voucherOrder.setVoucherId(voucherId);
//            save(voucherOrder);
//            return Result.ok(orderId);
//
//
//    }

    @Transactional
    public void createOrderVoucher(VoucherOrder voucherOrder){
        // 消息重复投递时，历史订单也不能被重新创建。
        if (getById(voucherOrder.getId()) != null) {
            return;
        }

        if (expiredOnArrival(voucherOrder)) {
            cancelReservation(voucherOrder, "支付时间已过");
            return;
        }

        // 已取消和已退款的订单不占用再次购买资格。
        Long userId = voucherOrder.getUserId();
        int count = query()
                .eq("user_id", userId)
                .eq("voucher_id", voucherOrder.getVoucherId())
                .notIn("status", CANCELED, REFUNDED)
                .count();

        //two 判断订单是否存在
        if(count > 0){
            //用户已经购买过了
            cancelReservation(voucherOrder, "用户已有有效订单");
            return;
        }

        //5.扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1"). //set stock = stock - 1
                        eq("voucher_id",voucherOrder.getVoucherId()).gt("stock",0) //where voucher_id = voucherId and stock > 0
                .update();
        if(!success){
            //扣减失败
            cancelReservation(voucherOrder, "数据库库存不足");
            return;
        }

        voucherOrder.setStatus(UNPAID);
        persistOrder(voucherOrder);
        registerTimeout(voucherOrder);
    }

    private void registerTimeout(VoucherOrder order) {
        if (order.getPayExpireAt() != null) {
            paymentTimeoutService.register(VoucherOrderTimeoutHandler.BUSINESS, order.getId(),
                    order.getAcceptedAt(), order.getPayExpireAt());
        }
    }

    private boolean expiredOnArrival(VoucherOrder order) {
        return order.getPayExpireAt() != null && order.getPayExpireAt() <= System.currentTimeMillis();
    }

    private void cancelReservation(VoucherOrder order, String reason) {
        log.warn("秒杀预订未成交，订单 {}：{}", order.getId(), reason);
        order.setStatus(CANCELED);
        persistOrder(order);
        // 未扣减过 MySQL 库存，只回补本次 Redis 预订。
        seckillStockReleaseService.enqueue(order);
    }

    private void persistOrder(VoucherOrder order) {
        if (!save(order)) {
            throw new IllegalStateException("保存订单失败");
        }
    }

    @Override
    public Result normalVoucher(Long voucherId) {
        if(voucherId <= 0)
        {
            return Result.fail("优惠券ID不合法");
        }
        //1.获取下单用户
        Long userId = UserHolder.getUser().getId();
        //2.查询优惠券信息
        Voucher voucher = voucherService.getById(voucherId);
        if(voucher == null)
        {
            return Result.fail("优惠券不存在");
        }
        Integer type = voucher.getType();
        Integer status = voucher.getStatus();
        if(!Integer.valueOf(0).equals(type)){
            return Result.fail("该优惠券不是普通券");
        }
        if(!Integer.valueOf(1).equals(status)) {
            return Result.fail("该优惠券已经下架或过期");
        }
        long orderId = redisIdWorker.nextId("order");

        normalOrderPublisher.enqueue(newOrderMessage(orderId, userId, voucherId));
        return Result.ok(String.valueOf(orderId));
    }

    private VoucherOrderMessage newOrderMessage(long orderId, long userId, long voucherId) {
        long acceptedAt = System.currentTimeMillis();
        VoucherOrderMessage message = new VoucherOrderMessage();
        message.setOrderId(orderId);
        message.setUserId(userId);
        message.setVoucherId(voucherId);
        message.setAcceptedAt(acceptedAt);
        message.setPayExpireAt(paymentTimeoutService.deadline(VoucherOrderTimeoutHandler.BUSINESS, acceptedAt));
        return message;
    }

    @Override
    public Result queryOrders(Integer current) {
        if (current == null || current < 1) {
            return Result.fail("页码不合法");
        }
        Page<VoucherOrder> page = query()
                .eq("user_id", UserHolder.getUser().getId())
                .orderByDesc("create_time", "id")
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        List<VoucherOrder> orders = page.getRecords();
        if (!orders.isEmpty()) {
            List<Long> voucherIds = orders.stream().map(VoucherOrder::getVoucherId).distinct()
                    .collect(Collectors.toList());
            Map<Long, String> titles = voucherService.listByIds(voucherIds).stream()
                    .collect(Collectors.toMap(Voucher::getId, Voucher::getTitle));
            orders.forEach(order -> order.setVoucherTitle(titles.get(order.getVoucherId())));
        }
        return Result.ok(orders, page.getTotal());
    }

    @Override
    public Result queryOrder(Long id) {
        VoucherOrder order = query()
                .eq("id", id)
                .eq("user_id", UserHolder.getUser().getId())
                .one();
        if (order == null) {
            return Result.fail("订单不存在");
        }
        Voucher voucher = voucherService.getById(order.getVoucherId());
        if (voucher != null) {
            order.setVoucherTitle(voucher.getTitle());
        }
        return Result.ok(order);
    }

    @Override
    public Result payOrder(Long id) {
        boolean updated = orderUpdate(id, UNPAID, PAID)
                .and(w -> w.isNull("pay_expire_at").or().apply("pay_expire_at > " + DB_NOW_MILLIS))
                .set("pay_type", DEMO_PAY_TYPE)
                .set("pay_time", LocalDateTime.now())
                .update();
        return orderUpdateResult(updated);
    }

    @Override
    public boolean isAwaitingPayment(long orderId) {
        return query().eq("id", orderId).eq("status", UNPAID).count() > 0;
    }

    @Override
    @Transactional
    public boolean cancelIfExpired(long orderId) {
        boolean canceled = update().eq("id", orderId).eq("status", UNPAID)
                .apply("pay_expire_at <= " + DB_NOW_MILLIS).set("status", CANCELED).update();
        if (canceled) {
            restoreOrderStock(orderId);
        }
        return canceled;
    }

    @Override
    @Transactional
    public boolean cancelUnpaidAfterFailure(long orderId) {
        boolean updated = update().eq("id", orderId).eq("status", UNPAID).set("status", CANCELED).update();
        if (updated) {
            restoreOrderStock(orderId);
        }
        return updated;
    }

    @Override
    @Transactional
    public void closeFailedCreation(VoucherOrder order, boolean seckill) {
        VoucherOrder existing = getById(order.getId());
        if (existing != null) {
            if (!Objects.equals(existing.getUserId(), order.getUserId())
                    || !Objects.equals(existing.getVoucherId(), order.getVoucherId())) {
                throw new IllegalStateException("死信与已有订单身份不符，orderId=" + order.getId());
            }
            cancelUnpaidAfterFailure(order.getId());
        } else if (seckill) {
            // 建单事务已回滚，只需返还 Redis 预订。
            cancelReservation(order, "死信重放失败");
        } else {
            order.setStatus(CANCELED);
            persistOrder(order);
        }
    }

    @Override
    @Transactional
    public Result cancelOrder(Long id) {
        return finishOrder(id, orderUpdate(id, UNPAID, CANCELED).update());
    }

    @Override
    public Result redeemOrder(Long id) {
        boolean updated = orderUpdate(id, PAID, REDEEMED)
                .eq("pay_type", DEMO_PAY_TYPE)
                .set("use_time", LocalDateTime.now())
                .update();
        return orderUpdateResult(updated);
    }

    @Override
    @Transactional
    public Result refundOrder(Long id) {
        boolean updated = orderUpdate(id, PAID, REFUNDED)
                .eq("pay_type", DEMO_PAY_TYPE)
                .set("refund_time", LocalDateTime.now())
                .update();
        return finishOrder(id, updated);
    }

    @Override
    @Transactional
    public void createNormalOrder(VoucherOrder voucherOrder) {
        voucherOrder.setStatus(expiredOnArrival(voucherOrder) ? CANCELED : UNPAID);

        try {
            persistOrder(voucherOrder);
        } catch (DuplicateKeyException e) {
            VoucherOrder existing = getById(voucherOrder.getId());

            if (existing == null
                    || !Objects.equals(existing.getUserId(), voucherOrder.getUserId())
                    || !Objects.equals(existing.getVoucherId(), voucherOrder.getVoucherId())) {
                throw e;
            }

            log.info("普通订单已处理，忽略重复消息，orderId={}", voucherOrder.getId());
            return;
        }
        if (voucherOrder.getStatus() == UNPAID) {
            registerTimeout(voucherOrder);
        }
    }

    private Result finishOrder(Long id, boolean updated) {
        if (!updated) {
            return orderUpdateResult(false);
        }
        restoreOrderStock(id);
        return Result.ok();
    }

    private void restoreOrderStock(long id) {
        VoucherOrder order = getById(id);
        boolean restored = seckillVoucherService.update()
                .eq("voucher_id", order.getVoucherId())
                .setSql("stock = stock + 1")
                .update();
        if (restored) {
            seckillStockReleaseService.enqueue(order);
        } else {
            Voucher voucher = voucherService.getById(order.getVoucherId());
            if (voucher != null && Integer.valueOf(1).equals(voucher.getType())) {
                throw new IllegalStateException("秒杀库存记录缺失，订单状态已回滚");
            }
        }
    }

    private UpdateChainWrapper<VoucherOrder> orderUpdate(Long id, int status, int nextStatus) {
        return update()
                .eq("id", id)
                .eq("user_id", UserHolder.getUser().getId())
                .eq("status", status)
                .set("status", nextStatus);
    }

    private Result orderUpdateResult(boolean updated) {
        return updated ? Result.ok() : Result.fail("订单不存在或当前状态不允许此操作");
    }
}
