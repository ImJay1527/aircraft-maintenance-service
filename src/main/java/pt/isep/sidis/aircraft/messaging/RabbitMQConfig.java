package pt.isep.sidis.aircraft.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.amqp.RabbitTemplateConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String EXCHANGE_NAME = "aisafe.events";
    public static final String DLX_NAME = "aisafe.dlx";
    public static final String DLQ_NAME = "aircraft.events.dlq";
    public static final String SAGA_T3_COMMAND_QUEUE = "saga.sfo.t3.commands";
    public static final String SAGA_T3_DLQ_NAME = "saga.sfo.t3.dlq";

    public static final String ROUTING_KEY_AIRCRAFT_STATUS = "aircraft.status.changed";
    public static final String ROUTING_KEY_AIRCRAFT_CREATED = "aircraft.created";
    public static final String ROUTING_KEY_MAINTENANCE_SCHEDULED = "aircraft.maintenance.scheduled";
    public static final String ROUTING_KEY_MAINTENANCE_COMPLETED = "aircraft.maintenance.completed";
    public static final String ROUTING_KEY_SAGA_T3_COMMAND = "saga.sfo.t3.command";
    public static final String ROUTING_KEY_SAGA_T3_COMPENSATE = "saga.sfo.t3.compensate";
    public static final String ROUTING_KEY_SAGA_T3_REPLY = "saga.sfo.t3.reply";

    @Bean
    public TopicExchange aisafeExchange(@Value("${aisafe.rabbitmq.exchange:" + EXCHANGE_NAME + "}") String exchangeName) {
        return new TopicExchange(exchangeName, true, false);
    }

    @Bean
    public TopicExchange deadLetterExchange() {
        return new TopicExchange(DLX_NAME, true, false);
    }

    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable(DLQ_NAME).build();
    }

    @Bean
    public Binding deadLetterBinding(Queue deadLetterQueue, TopicExchange deadLetterExchange) {
        return BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange).with(DLQ_NAME);
    }

    /**
     * Dedicated queue per replica instance (Publish/Subscribe pattern).
     * Bound to flight.# events from flight-operations-service and aircraft.# events from peer replicas.
     * Expires 10 minutes after its consumer disconnects so terminated k3s pods do not leak orphan queues.
     */
    @Bean
    public Queue aircraftQueue(@Value("${aisafe.rabbitmq.aircraft-queue:aircraft.events.${aircraft.instance-name:instance1}}") String queueName) {
        return QueueBuilder.durable(queueName)
                .withArgument("x-dead-letter-exchange", DLX_NAME)
                .withArgument("x-dead-letter-routing-key", DLQ_NAME)
                .withArgument("x-max-length", 1000)
                .withArgument("x-message-ttl", 86400000)
                .withArgument("x-expires", 600000)
                .build();
    }

    @Bean
    public Binding flightOpsBinding(Queue aircraftQueue, TopicExchange aisafeExchange) {
        return BindingBuilder.bind(aircraftQueue).to(aisafeExchange).with("flight.#");
    }

    @Bean
    public Binding peerAircraftEventsBinding(Queue aircraftQueue, TopicExchange aisafeExchange) {
        return BindingBuilder.bind(aircraftQueue).to(aisafeExchange).with("aircraft.#");
    }

    /**
     * Shared competing-consumer command queue for SFO Saga step T3 across replicas.
     * Unprocessable or dead-lettered commands route to saga.sfo.t3.dlq.
     */
    @Bean
    public Queue sagaT3CommandQueue(@Value("${aisafe.saga.rabbitmq.command-queue:" + SAGA_T3_COMMAND_QUEUE + "}") String queueName) {
        return QueueBuilder.durable(queueName)
                .withArgument("x-dead-letter-exchange", DLX_NAME)
                .withArgument("x-dead-letter-routing-key", SAGA_T3_DLQ_NAME)
                .build();
    }

    @Bean
    public Queue sagaT3DeadLetterQueue() {
        return QueueBuilder.durable(SAGA_T3_DLQ_NAME).build();
    }

    @Bean
    public Binding sagaT3DeadLetterBinding(Queue sagaT3DeadLetterQueue, TopicExchange deadLetterExchange) {
        return BindingBuilder.bind(sagaT3DeadLetterQueue).to(deadLetterExchange).with(SAGA_T3_DLQ_NAME);
    }

    @Bean
    public Binding sagaT3CommandBinding(
            Queue sagaT3CommandQueue,
            TopicExchange aisafeExchange,
            @Value("${aisafe.saga.rabbitmq.command-routing-key:" + ROUTING_KEY_SAGA_T3_COMMAND + "}") String routingKey) {
        return BindingBuilder.bind(sagaT3CommandQueue).to(aisafeExchange).with(routingKey);
    }

    @Bean
    public Binding sagaT3CompensateBinding(
            Queue sagaT3CommandQueue,
            TopicExchange aisafeExchange,
            @Value("${aisafe.saga.rabbitmq.compensate-routing-key:" + ROUTING_KEY_SAGA_T3_COMPENSATE + "}") String routingKey) {
        return BindingBuilder.bind(sagaT3CommandQueue).to(aisafeExchange).with(routingKey);
    }

    @Bean
    public MessageConverter jsonMessageConverter() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return new Jackson2JsonMessageConverter(mapper);
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory,
                                         MessageConverter jsonMessageConverter,
                                         ObjectProvider<RabbitTemplateConfigurer> configurerProvider) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        RabbitTemplateConfigurer configurer = configurerProvider.getIfAvailable();
        if (configurer != null) {
            configurer.configure(template, connectionFactory);
        }
        template.setMessageConverter(jsonMessageConverter);
        return template;
    }
}
