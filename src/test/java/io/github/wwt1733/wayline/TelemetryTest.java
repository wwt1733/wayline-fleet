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

    @BeforeEach void setup() {
        String target = System.getenv("TEST_DATABASE_URL");
        if (target != null && !target.split("\\?")[0].endsWith("/wayline_test")) {
            throw new IllegalStateException("Use a dedicated wayline_test database");
        }
        for (String table : List.of("fleet_event","telemetry","visit_state","vehicle","stop_site")) {
            db.update("delete from "+table);
        }
        service.register(new Registration("V1","Blue"));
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
}
