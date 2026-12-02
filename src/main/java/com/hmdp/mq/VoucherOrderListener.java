package com.hmdp.mq;

import com.hmdp.service.IVoucherOrderService;
import org.springframework.messaging.handler.annotation.Header;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;

import static com.hmdp.utils.MqConstants.NORMAL_ORDER_QUEUE;
import static com.hmdp.utils.MqConstants.SECKILL_ORDER_QUEUE;

@Slf4j
@Component
public class VoucherOrderListener {
    @Resource
    private IVoucherOrderService voucherOrderService;

    @Resource
    private DeadLetterReplayService replayService;

    @RabbitListener(queues = NORMAL_ORDER_QUEUE)
    public void receiveNormalOrder(VoucherOrderMessage message,
            @Header(name = DeadLetterReplayService.REPLAY_HEADER, required = false) String replayId) {
        replayService.deliver(replayId, NORMAL_ORDER_QUEUE + "/" + message.getOrderId(), () -> {
            voucherOrderService.createNormalOrder(message.toOrder());
            log.info("普通订单消息处理完成，orderId={}", message.getOrderId());
        });
    }

    @RabbitListener(queues = SECKILL_ORDER_QUEUE)
    public void receiveSeckillOrder(VoucherOrderMessage message,
            @Header(name = DeadLetterReplayService.REPLAY_HEADER, required = false) String replayId) {
        replayService.deliver(replayId, SECKILL_ORDER_QUEUE + "/" + message.getOrderId(), () -> {
            voucherOrderService.handlerSeckillVoucherOrder(message.toOrder());
            log.info("秒杀订单消息处理完成，orderId={}", message.getOrderId());
        });
    }

}
