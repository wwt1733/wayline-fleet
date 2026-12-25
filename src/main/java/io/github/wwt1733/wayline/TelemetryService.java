package io.github.wwt1733.wayline;

import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static io.github.wwt1733.wayline.Protocol.*;

/** No network calls inside the ingestion transaction. All writers lock one vehicle first. */
@Service
public class TelemetryService {
    private final JdbcTemplate db;
    private final FleetQueries read;
    private final Clock clock;
    private final ApplicationEventPublisher publisher;
    private final long skew;
    private final NamedParameterJdbcTemplate named;
    private final Routes routes;

    public TelemetryService(JdbcTemplate db, FleetQueries read, Clock clock, ApplicationEventPublisher publisher,
                            @Value("${wayline.max-skew-ms}") long skew, Routes routes) {
        this.routes = routes;
        this.db = db;
        this.read = read;
        this.clock = clock;
        this.publisher = publisher;
        this.skew = skew;
        this.named = new NamedParameterJdbcTemplate(db);
    }

    public void register(Registration r) {
        db.update("insert into vehicle(vehicle_id,label) values(?,?)", r.id(), r.label());
    }

    public void addSite(Site s) {
        s.rule(); // enforce cross-field constraints before persistence
        db.update("""
                insert into stop_site(site_id,label,latitude,longitude,radius_m,margin_m,dwell_s,
                    exit_s,min_fixes,max_gap_s,accuracy_m,overstay_s) values(?,?,?,?,?,?,?,?,?,?,?,?)
                """,s.id(),s.label(),s.lat(),s.lon(),s.radiusM(),s.marginM(),s.dwellSec(),s.exitSec(),
                s.minFixes(),s.maxGapSec(),s.maxAccuracyM(),s.overstaySec());
    }

    private record VisitState(Fence.State status, long arrival, boolean warned) {}

    private Map<String,VisitState> loadStates(String id) {
        var states = new HashMap<String,VisitState>();
        db.query("select * from visit_state where vehicle_id=?", rs -> {
            states.put(rs.getString("site_id"),new VisitState(
                    new Fence.State(rs.getBoolean("inside"),rs.getLong("candidate_ms"),
                            rs.getInt("hits"),rs.getLong("last_ms")),
                    rs.getLong("arrival_ms"),rs.getBoolean("warned")));
        },id);
        return states;
    }

    private void persist(String id, String site, VisitState visit, boolean existing) {
        var s = visit.status();
        String sql = existing ? """
                update visit_state set inside=?,candidate_ms=?,hits=?,last_ms=?,arrival_ms=?,warned=?
                where vehicle_id=? and site_id=?
                """ : """
                insert into visit_state(inside,candidate_ms,hits,last_ms,arrival_ms,warned,vehicle_id,site_id)
                values(?,?,?,?,?,?,?,?)
                """;
        db.update(sql,s.inside(),s.since(),s.hits(),s.lastTime(),visit.arrival(),visit.warned(),id,site);
    }

    private VisitState evaluate(String vehicle, Site site, VisitState current, Fix fix, List<Event> pending) {
        double distance = Geo.metres(fix.lat(),fix.lon(),site.lat(),site.lon());
        var step = Fence.observe(site.rule(),current.status(),fix.timeMs(),distance,fix.accuracyM());
        long arrival = current.arrival();
        boolean warned = current.warned();
        if (step.event() != null) {
            pending.add(new Event(0,vehicle,site.id(),step.event().name(),
                    step.firstEvidenceMs(),fix.timeMs(),fix.messageId()));
            arrival = step.state().inside() ? step.firstEvidenceMs() : 0;
            warned = false;
        }
        if (step.state().inside() && !warned && site.overstaySec() > 0
                && fix.timeMs() - arrival >= site.overstaySec() * 1000L
                && fix.accuracyM() <= site.maxAccuracyM() && distance + fix.accuracyM() <= site.radiusM()) {
            pending.add(new Event(0,vehicle,site.id(),"OVERSTAY",arrival,fix.timeMs(),fix.messageId()));
            warned = true;
        }
        return new VisitState(step.state(),arrival,warned);
    }

    private List<Event> appendEvents(List<Event> pending) {
        if (pending.isEmpty()) return List.of();
        long sequence = db.queryForObject("select last_id from stream_head where stream_id=1 for update",Long.class);
        var result = new ArrayList<Event>();
        for (var e : pending) {
            var event = new Event(++sequence,e.vehicle(),e.site(),e.kind(),e.evidenceMs(),e.confirmedMs(),e.messageId());
            db.update("""
                    insert into fleet_event(event_id,vehicle_id,site_id,event_kind,evidence_ms,confirmed_ms,message_id)
                    values(?,?,?,?,?,?,?)
                    """,sequence,e.vehicle(),e.site(),e.kind(),e.evidenceMs(),e.confirmedMs(),e.messageId());
            result.add(event);
        }
        db.update("update stream_head set last_id=? where stream_id=1",sequence);
        return result;
    }

    private Map<String,Fix> previous(Batch batch) {
        var stored = new HashMap<String,Fix>();
        named.query("select * from telemetry where vehicle_id=:v and message_id in (:ids)",
                Map.of("v",batch.vehicle(),"ids",batch.fixes().stream().map(Fix::messageId).toList()),
                FleetQueries.POINT).forEach(row -> stored.put(row.fix().messageId(),row.fix()));
        return stored;
    }

    @Transactional
    public Receipt ingest(Batch batch) {
        String id = batch.vehicle();
        var vehicle = read.lock(id);
        long now = clock.millis();
        var known = previous(batch);
        var before = loadStates(id);
        var states = new HashMap<>(before);
        var sites = read.sites();
        var route = routes.get(id).orElse(null);
        var pending = new ArrayList<Event>();
        var writes = new ArrayList<Object[]>();
        long watermark = vehicle.watermarkMs();
        Fix last = null;
        int accepted=0, duplicate=0, late=0, poor=0;

        for (Fix fix : batch.fixes()) {
            if (fix.timeMs() > now + skew) throw new IllegalArgumentException("Future timestamp");
            Fix old = known.putIfAbsent(fix.messageId(),fix);
            if (old != null) {
                if (!old.equals(fix)) throw new Conflict();
                duplicate++;
                continue;
            }
            String disposition;
            if (fix.timeMs() <= watermark) {
                late++;
                disposition = "LATE";
            } else {
                watermark = fix.timeMs();
                if (fix.accuracyM() > 100) {
                    poor++;
                    disposition = "LOW_ACCURACY";
                } else {
                    last = fix;
                    accepted++;
                    disposition = "ACCEPTED";
                }
                for (Site site : sites) {
                    var state = states.getOrDefault(site.id(),new VisitState(Fence.State.outside(),0,false));
                    states.put(site.id(),evaluate(id,site,state,fix,pending));
                }
                if (route != null) route = routes.observe(id,route,fix,pending);
            }
            writes.add(new Object[]{id,fix.messageId(),fix.timeMs(),now,fix.lat(),fix.lon(),fix.accuracyM(),disposition});
        }
        if (!writes.isEmpty()) db.batchUpdate("""
                insert into telemetry(vehicle_id,message_id,observed_ms,received_ms,latitude,longitude,accuracy_m,disposition)
                values(?,?,?,?,?,?,?,?)
                """,writes);
        if (watermark != vehicle.watermarkMs()) {
            if (route != null) routes.save(id,route);
            for (var e : states.entrySet()) persist(id,e.getKey(),e.getValue(),before.containsKey(e.getKey()));
            if (last != null) {
                db.update("""
                        update vehicle set watermark_ms=?,fix_ms=?,latitude=?,longitude=?,accuracy_m=? where vehicle_id=?
                        """,watermark,last.timeMs(),last.lat(),last.lon(),last.accuracyM(),id);
                publisher.publishEvent(new PositionChanged(new Vehicle(id,vehicle.label(),watermark,
                        last.timeMs(),last.lat(),last.lon(),last.accuracyM())));
            } else {
                db.update("update vehicle set watermark_ms=? where vehicle_id=?",watermark,id);
            }
        }
        return new Receipt(accepted,duplicate,late,poor,appendEvents(pending),watermark);
    }
}
