package com.hmdp.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.retry.ImmediateRequeueMessageRecoverer;
import org.springframework.amqp.support.converter.SimpleMessageConverter;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static com.hmdp.utils.MqConstants.*;

@Configuration
public class RabbitMqConfig {



    @Bean
    public Jackson2JsonMessageConverter rabbitMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public DirectExchange orderExchange() {
        return new DirectExchange(ORDER_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange orderDeadExchange() {
        return new DirectExchange(ORDER_DEAD_EXCHANGE, true, false);
    }

    @Bean
    public SimpleRabbitListenerContainerFactory deadLetterListenerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer, ConnectionFactory connectionFactory) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        // 先收原始消息。数据库不可用时退回死信队列，待恢复后再登记。
        factory.setMessageConverter(new SimpleMessageConverter());
        factory.setAdviceChain(RetryInterceptorBuilder.stateless().maxAttempts(3)
                .backOffOptions(1000, 2, 5000).recoverer(new ImmediateRequeueMessageRecoverer()).build());
        return factory;
    }

    @Bean
    public Queue orderDeadQueue() {
        return new Queue(ORDER_DEAD_QUEUE, true);
    }

    @Bean
    public Binding orderDeadBinding(
            @Qualifier("orderDeadQueue") Queue queue,
            @Qualifier("orderDeadExchange") DirectExchange exchange) {
        return BindingBuilder.bind(queue).to(exchange).with(ORDER_FAILED_KEY);
    }

    @Bean
    public Queue paymentTimeoutQueue() {
        return QueueBuilder.durable(PAYMENT_TIMEOUT_QUEUE).quorum()
                .deadLetterExchange(ORDER_DEAD_EXCHANGE).deadLetterRoutingKey(ORDER_FAILED_KEY).build();
    }

    @Bean
    public Queue normalOrderQueue() {
        return new Queue(NORMAL_ORDER_QUEUE, true);
    }

    @Bean
    public Queue seckillOrderQueue() {
        return new Queue(SECKILL_ORDER_QUEUE, true);
    }

    @Bean
    public Binding normalOrderBinding(
            @Qualifier("normalOrderQueue") Queue queue,
            @Qualifier("orderExchange") DirectExchange orderExchange) {
        return BindingBuilder.bind(queue)
                .to(orderExchange)
                .with(NORMAL_ORDER_KEY);
    }

    @Bean
    public Binding seckillOrderBinding(
            @Qualifier("seckillOrderQueue") Queue queue,
            @Qualifier("orderExchange") DirectExchange orderExchange) {
        return BindingBuilder.bind(queue)
                .to(orderExchange)
                .with(SECKILL_ORDER_KEY);
    }
}
