package com.peraon.platform.core;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitConfig {
    public static final String EXCHANGE = "peraon.events";
    public static final String QUEUE_KB_INDEX = "peraon.kb.index";
    public static final String QUEUE_QUALITY_NOTIFY = "peraon.quality.notify";
    public static final String QUEUE_QUALITY_EXPORT = "peraon.quality.export";
    public static final String ROUTING_KB_REBUILD = "kb.rebuild";
    public static final String ROUTING_QUALITY_ALL = "quality.#";
    public static final String ROUTING_QUALITY_EXPORT = "export.quality";

    @Bean
    public TopicExchange peraonEventsExchange() {
        return new TopicExchange(EXCHANGE, true, false);
    }

    @Bean
    public Queue kbIndexQueue() {
        return QueueBuilder.durable(QUEUE_KB_INDEX).build();
    }

    @Bean
    public Queue qualityNotifyQueue() {
        return QueueBuilder.durable(QUEUE_QUALITY_NOTIFY).build();
    }

    @Bean
    public Queue qualityExportQueue() {
        return QueueBuilder.durable(QUEUE_QUALITY_EXPORT).build();
    }

    @Bean
    public Binding qualityExportBinding(Queue qualityExportQueue, TopicExchange peraonEventsExchange) {
        return BindingBuilder.bind(qualityExportQueue).to(peraonEventsExchange).with(ROUTING_QUALITY_EXPORT);
    }

    @Bean
    public Binding kbIndexBinding(Queue kbIndexQueue, TopicExchange peraonEventsExchange) {
        return BindingBuilder.bind(kbIndexQueue).to(peraonEventsExchange).with(ROUTING_KB_REBUILD);
    }

    @Bean
    public Binding qualityNotifyBinding(Queue qualityNotifyQueue, TopicExchange peraonEventsExchange) {
        return BindingBuilder.bind(qualityNotifyQueue).to(peraonEventsExchange).with(ROUTING_QUALITY_ALL);
    }

    @Bean
    public MessageConverter rabbitMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }
}
