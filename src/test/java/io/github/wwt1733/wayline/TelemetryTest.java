package io.github.wwt1733.wayline;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import static org.assertj.core.api.Assertions.*;
import static io.github.wwt1733.wayline.Protocol.*;

@SpringBootTest
class TelemetryTest {
    @Autowired TelemetryService service;
    @Autowired FleetQueries query;
    @Autowired JdbcTemplate db;
    @Autowired Outbox outbox;
    @Autowired Nearby nearby;
    @Autowired Routes routes;
    @Autowired tools.jackson.databind.ObjectMapper mapper;
    @Autowired io.micrometer.core.instrument.MeterRegistry registry;

    @BeforeEach void setup() {
        String target = System.getenv("TEST_DATABASE_URL");
        if (target != null && !target.split("\\?")[0].endsWith("/wayline_test")) {
            throw new IllegalStateException("Use a dedicated wayline_test database");
        }
        for (String table : List.of("fleet_event","telemetry","visit_state","vehicle_route","vehicle","stop_site")) {
            db.update("delete from "+table);
        }
        service.register(new Registration("V1","Blue"));
        db.update("update publisher_lease set expires_ms=0,owner_id=''");
        service.addSite(new Site("SZ","Dispatch",22.5,114.0,100,20,20,10,3,20,25,40));
    }

    Fix point(int seq, double lon) {
        return new Fix("m"+seq, 1700000000000L + seq*10000L,22.5,lon,3.0);
    }
    Receipt send(Fix... pts) { return service.ingest(new Batch("V1",List.of(pts))); }

    @Test void persistsArrivalOverstayAndDepartureAcrossTransactions() {
        send(point(0,114),point(1,114));
        var first = send(point(2,114),point(3,114),point(4,114),point(5,114));
        assertThat(first.events()).extracting(Event::kind).containsExactly("ARRIVAL","OVERSTAY");
        assertThat(query.visits().get(0).inside()).isTrue();
        send(point(6,114.01),point(7,114.01),point(8,114.01));
        var all = query.events(0,10);
        assertThat(all).extracting(Event::kind).containsExactly("ARRIVAL","OVERSTAY","DEPARTURE");
        assertThat(query.events(all.get(1).id(),5)).containsExactly(all.get(2));
        assertThat(query.visits()).isEmpty();
    }

    @Test void collidingKeyCancelsEntireBatch() {
        send(point(0,114));
        assertThatThrownBy(()->send(point(1,114),point(2,114),point(0,114.01))).isInstanceOf(Conflict.class);
        assertThat(query.track("V1",0,Long.MAX_VALUE,10)).hasSize(1);
        assertThat(query.events(0,10)).isEmpty();
        assertThat(query.visits().get(0).pendingHits()).isEqualTo(1);
        assertThatThrownBy(()->service.register(new Registration("V1","Other"))).isInstanceOf(DuplicateKeyException.class);
    }

    @Test void auditLateAndInaccuratePointsWithoutMovingMarker() {
        var receipt = send(point(0,114),point(2,114),point(1,114.03),
                new Fix("blind",point(3,114).timeMs(),22.5,114.02,180.0));
        assertThat(receipt.late()).isEqualTo(1);
        assertThat(receipt.poorAccuracy()).isEqualTo(1);
        var car = query.vehicles("",10).get(0);
        assertThat(car.fixMs()).isEqualTo(point(2,114).timeMs());
        assertThat(car.lon()).isEqualTo(114);
        assertThat(query.visits()).isEmpty();
        assertThat(query.track("V1",0,Long.MAX_VALUE,10)).hasSize(4);
    }

    @Test void duplicateInsideBatchAndFutureSkew() {
        var first = send(point(0,114),point(0,114));
        assertThat(first.duplicate()).isEqualTo(1);
        var invalid = new Fix("xx",System.currentTimeMillis()+120000,22.5,114.0,3.0);
        assertThatThrownBy(()->send(point(1,114),invalid)).isInstanceOf(IllegalArgumentException.class);
        assertThat(query.vehicles("",1).get(0).watermarkMs()).isEqualTo(point(0,114).timeMs());
    }

    @Test void concurrentReplaysHaveOnlyOneEffect() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        try {
            var calls = new ArrayList<Callable<Receipt>>();
            for (int i=0;i<40;i++) calls.add(()->send(point(0,114),point(1,114),point(2,114)));
            int accepted=0,duplicates=0;
            for (var f : pool.invokeAll(calls)) {
                var r = f.get();
                accepted += r.accepted();
                duplicates += r.duplicate();
            }
            assertThat(accepted).isEqualTo(3);
            assertThat(duplicates).isEqualTo(117);
            assertThat(query.events(0,10)).hasSize(1);
        } finally { pool.shutdownNow(); }
    }

    @Test void expiredPublisherCannotAcknowledgeAnotherLease() {
        send(point(0,114),point(1,114),point(2,114));
        var first=outbox.claim();
        assertThat(outbox.claim()).isNull();
        db.update("update publisher_lease set expires_ms=0");
        var next=outbox.claim();
        assertThat(next.events()).isEqualTo(first.events());
        assertThat(outbox.acknowledge(first)).isFalse();
        assertThat(outbox.acknowledge(next)).isTrue();
        assertThat(outbox.claim()).isNull();
    }

    @Test void sqlDistanceIsIndependentOfRedis() {
        send(point(0,114));
        assertThat(nearby.find(22.5,114.001,500,5,true).matches()).hasSize(1);
        assertThat(nearby.find(22.5,114.001,50,5,true).matches()).isEmpty();
    }

    @Test void versionedRouteRaisesAndClearsOneDeviation() {
        var plan=new Corridor.Plan(0L,80,List.of(new Corridor.Point(22.49,114.03),new Corridor.Point(22.51,114.03)));
        assertThat(routes.replace("V1",plan).revision()).isOne();
        assertThatThrownBy(()->routes.replace("V1",plan)).isInstanceOf(Conflict.class);
        assertThat(send(point(0,114.04),point(1,114.04)).events()).isEmpty();
        send(point(2,114.04),point(3,114.04),point(4,114.03),point(5,114.03),point(6,114.03));
        assertThat(query.events(0,10)).extracting(Event::kind).containsExactly("OFF_ROUTE","BACK_ON_ROUTE");
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="TEST_REDIS",matches=".+")
    void redisProjectionRejectsOldPositionsAndFallsBackWhenUnavailable() {
        send(point(0,114.01),point(1,114));
        var namespace="tests-"+UUID.randomUUID();
        var geo=new Nearby(System.getenv("TEST_REDIS"),namespace,db,query,registry);
        try {
            geo.rebuild();
            var hits=geo.find(22.5,114,100,5,false);
            assertThat(hits.source()).isEqualTo("redis");
            assertThat(hits.matches()).hasSize(1);
            geo.position(new PositionChanged(new Vehicle("V1","Blue",1,1,20.0,100.0,4.0)));
            geo.rebuild();
            assertThat(geo.find(22.5,114,100,5,false).source()).isEqualTo("redis");
        } finally { geo.shutdown(); }
        assertThat(geo.find(22.5,114,100,5,false).source()).isEqualTo("sql");
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="TEST_KAFKA",matches=".+")
    void brokerReceivesVehicleKeyAndPersistentEventId() {
        var topic="wayline-test-"+UUID.randomUUID();
        var brokers=System.getenv("TEST_KAFKA");
        var publisher=new EventPublisher(outbox,mapper,registry,brokers,topic);
        var receipt=send(point(0,114),point(1,114),point(2,114));
        try {
            publisher.dispatch();
            assertThat(db.queryForObject("select count(*) from fleet_event where published=true",Integer.class)).isEqualTo(1);
        } finally { publisher.stop(); }
        var settings=new Properties();
        settings.put("bootstrap.servers",brokers);
        settings.put("enable.auto.commit","false");
        settings.put("auto.offset.reset","earliest");
        var decoder = new org.apache.kafka.common.serialization.StringDeserializer();
        try (var consumer = new org.apache.kafka.clients.consumer.KafkaConsumer<>(settings,decoder,decoder)) {
            var partitions=consumer.partitionsFor(topic,java.time.Duration.ofSeconds(10)).stream()
                    .map(p -> new org.apache.kafka.common.TopicPartition(topic,p.partition())).toList();
            consumer.assign(partitions);
            var rows=consumer.poll(java.time.Duration.ofSeconds(10));
            assertThat(rows.count()).isEqualTo(1);
            var row=rows.iterator().next();
            assertThat(row.key()).isEqualTo("V1");
            assertThat(mapper.readValue(row.value(),Event.class)).isEqualTo(receipt.events().get(0));
        }
    }
}
