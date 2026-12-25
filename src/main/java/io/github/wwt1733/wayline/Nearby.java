package io.github.wwt1733.wayline;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.bind.annotation.*;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.args.GeoUnit;
import redis.clients.jedis.params.GeoSearchParam;
import static io.github.wwt1733.wayline.Protocol.*;

/** Redis is a recoverable, eventually consistent candidate index. SQL owns positions. */
@RestController
public class Nearby {
    private static final String UPDATE = """
            local old=redis.call('HGET',KEYS[2],ARGV[1])
            if old and tonumber(old)>tonumber(ARGV[2]) then return 0 end
            redis.call('GEOADD',KEYS[1],ARGV[3],ARGV[4],ARGV[1])
            redis.call('HSET',KEYS[2],ARGV[1],ARGV[2])
            return 1
            """;
    public record Match(Vehicle vehicle, double metres) {}
    public record Result(String source, List<Match> matches) {}

    private final JedisPooled redis;
    private final String locations;
    private final String times;
    private final JdbcTemplate db;
    private final FleetQueries query;
    private final MeterRegistry metrics;
    private final AtomicBoolean ready = new AtomicBoolean();
    private final ThreadPoolExecutor updates = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2048),new ThreadPoolExecutor.AbortPolicy());

    public Nearby(@Value("${REDIS_URL:}") String uri, @Value("${GEO_NAMESPACE:wayline}") String prefix,
                  JdbcTemplate db, FleetQueries query, MeterRegistry metrics) {
        this.redis = uri.isBlank() ? null : new JedisPooled(URI.create(uri),600);
        this.locations = "{"+prefix+"}:vehicles";
        this.times = "{"+prefix+"}:versions";
        this.db = db;
        this.query = query;
        this.metrics = metrics;
    }

    private void index(Vehicle v) {
        if (v.lat()==null) return;
        redis.eval(UPDATE,List.of(locations,times),List.of(v.id(),Long.toString(v.fixMs()),
                v.lon().toString(),v.lat().toString()));
    }

    @TransactionalEventListener
    public void position(PositionChanged update) {
        if (redis==null) return;
        try {
            updates.execute(()->{
                try { index(update.value()); }
                catch (RuntimeException unavailable) { degraded(); }
            });
        } catch (RejectedExecutionException busy) { degraded(); }
    }

    private void degraded() {
        ready.set(false);
        metrics.counter("wayline.geo.failures").increment();
    }

    @Scheduled(fixedDelayString="${GEO_REBUILD_MS:60000}", initialDelay=500)
    public void rebuild() {
        if (redis==null) return;
        try {
            redis.ping();
            String after="";
            while (true) {
                List<Vehicle> page = query.vehicles(after,300);
                for (var v : page) index(v);
                if (page.size()<300) break;
                after=page.get(page.size()-1).id();
            }
            ready.set(true);
        } catch (RuntimeException failure) { degraded(); }
    }

    @GetMapping("/api/nearby")
    public Result find(@RequestParam @DecimalMin("-85") @DecimalMax("85") double lat,
                       @RequestParam @DecimalMin("-180") @DecimalMax("180") double lon,
                       @RequestParam(defaultValue="3000") @Min(1) @Max(100000) int radiusM,
                       @RequestParam(defaultValue="50") @Min(1) @Max(200) int limit,
                       @RequestParam(defaultValue="false") boolean strict) {
        if (!strict && ready.get() && redis!=null) {
            try {
                var ids = redis.geosearch(locations, new GeoSearchParam().fromLonLat(lon,lat)
                        .byRadius(radiusM * 1.002 + 2,GeoUnit.M).asc().count(Math.min(500,limit+32)))
                        .stream().map(r->r.getMemberByString()).toList();
                if (!ids.isEmpty()) {
                    var vehicles = new NamedParameterJdbcTemplate(db).query(
                            "select * from vehicle where vehicle_id in (:ids)",Map.of("ids",ids),FleetQueries.VEHICLE);
                    return result("redis",vehicles.stream(),lat,lon,radiusM,limit);
                }
            } catch (RuntimeException failure) { degraded(); }
        }
        // Latitude prefilter is safe even for a radius that spans the antimeridian.
        double band = radiusM/110_000.0;
        var rows = db.query("select * from vehicle where latitude between ? and ?",FleetQueries.VEHICLE,lat-band,lat+band);
        return result("sql",rows.stream(),lat,lon,radiusM,limit);
    }

    private Result result(String source, Stream<Vehicle> rows, double lat, double lon, int radius, int limit) {
        var hits = rows.filter(v -> v.lat()!=null)
                .map(v->new Match(v,Geo.metres(lat,lon,v.lat(),v.lon())))
                .filter(m->m.metres()<=radius)
                .sorted(Comparator.comparingDouble(Match::metres).thenComparing(m->m.vehicle().id()))
                .limit(limit).toList();
        return new Result(source,hits);
    }

    @PreDestroy public void shutdown() {
        updates.shutdownNow();
        if (redis!=null) redis.close();
    }
}
