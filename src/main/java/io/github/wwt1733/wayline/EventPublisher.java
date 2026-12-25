package io.github.wwt1733.wayline;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import tools.jackson.databind.ObjectMapper;

@Component
public class EventPublisher {
    private final Outbox outbox;
    private final ObjectMapper mapper;
    private final String topic;
    private final MeterRegistry meters;
    private final Producer<String,String> producer;

    public EventPublisher(Outbox outbox, ObjectMapper mapper, MeterRegistry meters,
                          @Value("${KAFKA_BOOTSTRAP:}") String bootstrap,
                          @Value("${KAFKA_TOPIC:wayline.visits.v1}") String topic) {
        this.outbox=outbox;
        this.mapper=mapper;
        this.meters=meters;
        this.topic=topic;
        producer=bootstrap.isBlank() ? null : new KafkaProducer<>(Map.of(
                "bootstrap.servers", bootstrap,"acks","all","enable.idempotence",true,
                "max.block.ms",3000,"request.timeout.ms",5000,"delivery.timeout.ms",12000),
                new StringSerializer(),new StringSerializer());
    }

    @Scheduled(fixedDelayString="${OUTBOX_POLL_MS:1000}")
    public void dispatch() {
        if (producer==null) return;
        var claim=outbox.claim();
        if (claim==null) return;
        try {
            var futures=new ArrayList<Future<RecordMetadata>>();
            long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
            for (var event:claim.events()) {
                if (System.nanoTime()>=deadline) throw new TimeoutException();
                futures.add(producer.send(new ProducerRecord<>(topic,event.vehicle(),mapper.writeValueAsString(event))));
            }
            for (var f:futures) f.get(Math.max(1,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
            if (outbox.acknowledge(claim)) meters.counter("wayline.events.sent").increment(futures.size());
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RuntimeException failed) {
            // A retry after a broker acknowledgement can duplicate events. Consumers deduplicate by id.
            meters.counter("wayline.events.retry").increment();
        }
    }

    @PreDestroy public void stop() {
        if (producer!=null) producer.close(Duration.ofSeconds(4));
    }
}
