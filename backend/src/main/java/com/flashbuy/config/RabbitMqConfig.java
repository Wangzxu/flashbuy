package com.flashbuy.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Configuration
@EnableConfigurationProperties(SeckillMqProperties.class)
@ConditionalOnProperty(name = "flashbuy.mq.enabled", havingValue = "true", matchIfMissing = true)
public class RabbitMqConfig {
    public static final String ORDER_EXCHANGE = "flashbuy.seckill.order.exchange";
    public static final String ORDER_QUEUE = "flashbuy.seckill.order.queue";
    public static final String ORDER_ROUTING_KEY = "seckill.order.create";
    public static final String DEAD_EXCHANGE = "flashbuy.seckill.order.dlx";
    public static final String DEAD_QUEUE = "flashbuy.seckill.order.dlq";
    public static final String DEAD_ROUTING_KEY = "seckill.order.dead";

    @Bean
    public Declarables seckillTopology() {
        DirectExchange orders = new DirectExchange(ORDER_EXCHANGE, true, false);
        DirectExchange dead = new DirectExchange(DEAD_EXCHANGE, true, false);
        Queue queue = QueueBuilder.durable(ORDER_QUEUE).withArgument("x-queue-type", "classic")
                .deadLetterExchange(DEAD_EXCHANGE).deadLetterRoutingKey(DEAD_ROUTING_KEY).build();
        Queue deadQueue = QueueBuilder.durable(DEAD_QUEUE).withArgument("x-queue-type", "classic").build();
        return new Declarables(orders, dead, queue, deadQueue,
                BindingBuilder.bind(queue).to(orders).with(ORDER_ROUTING_KEY),
                BindingBuilder.bind(deadQueue).to(dead).with(DEAD_ROUTING_KEY));
    }

    @Bean
    public Jackson2JsonMessageConverter seckillJsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitTemplate seckillRabbitTemplate(ConnectionFactory connectionFactory,
                                                Jackson2JsonMessageConverter seckillJsonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(seckillJsonMessageConverter);
        template.setMandatory(true);
        // 不启用模板内重试，统一由持久 outbox 管理每轮尝试。
        return template;
    }

    @Bean
    public RabbitAdmin seckillRabbitAdmin(ConnectionFactory connectionFactory) {
        return new RabbitAdmin(connectionFactory);
    }

    @Bean
    public ApplicationRunner initializeSeckillTopology(RabbitAdmin seckillRabbitAdmin) {
        // MQ 暂不可用时，RabbitAdmin 会在后续连接建立时再次声明。
        return args -> {
            try {
                seckillRabbitAdmin.initialize();
            } catch (AmqpException unavailable) {
                log.warn("MQ拓扑初始化未完成，后续建立连接时重试", unavailable);
            }
        };
    }

    @Bean(destroyMethod = "close")
    public SeckillPublisherTimeouts seckillPublisherTimeouts() {
        return new SeckillPublisherTimeouts();
    }
}
