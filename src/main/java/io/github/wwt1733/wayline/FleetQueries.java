package io.github.wwt1733.wayline;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import static io.github.wwt1733.wayline.Protocol.*;

@Repository
public class FleetQueries {
    private final JdbcTemplate db;
    public FleetQueries(JdbcTemplate db) { this.db = db; }

    static final RowMapper<Vehicle> VEHICLE = (r,i) -> new Vehicle(r.getString("vehicle_id"),
            r.getString("label"),r.getLong("watermark_ms"), r.getLong("fix_ms"),
            r.getObject("latitude",Double.class),r.getObject("longitude",Double.class),
            r.getObject("accuracy_m",Double.class));

    static final RowMapper<TrackPoint> POINT = (r,i) -> new TrackPoint(new Fix(r.getString("message_id"),
            r.getLong("observed_ms"),r.getDouble("latitude"),r.getDouble("longitude"),
            r.getDouble("accuracy_m")),r.getString("disposition"));

    public Vehicle lock(String id) {
        return db.query("select * from vehicle where vehicle_id=? for update",VEHICLE,id)
                .stream().findFirst().orElseThrow(Missing::new);
    }

    public List<Vehicle> vehicles(String after, int limit) {
        return db.query("select * from vehicle where vehicle_id>? order by vehicle_id limit ?", VEHICLE,after,limit);
    }

    public List<Site> sites() {
        return db.query("select * from stop_site order by site_id", (r,i) -> new Site(
                r.getString("site_id"),r.getString("label"),r.getDouble("latitude"),r.getDouble("longitude"),
                r.getInt("radius_m"),r.getInt("margin_m"),r.getInt("dwell_s"),r.getInt("exit_s"),
                r.getInt("min_fixes"),r.getInt("max_gap_s"),r.getInt("accuracy_m"),r.getInt("overstay_s")));
    }

    public List<TrackPoint> track(String id, long from, long to, int limit) {
        return db.query("""
                select * from telemetry where vehicle_id=? and observed_ms between ? and ?
                order by observed_ms desc,message_id limit ?
                """,POINT,id,from,to,limit);
    }

    public List<Visit> visits() {
        return db.query("""
                select * from visit_state where inside=true or hits>0
                order by last_ms desc,vehicle_id,site_id limit 1000
                """,(r,i)->new Visit(r.getString("vehicle_id"),r.getString("site_id"),
                r.getBoolean("inside"),r.getLong("arrival_ms"),r.getInt("hits")));
    }

    static final RowMapper<Event> EVENT = (r,i) -> new Event(r.getLong("event_id"),
            r.getString("vehicle_id"),r.getString("site_id"),r.getString("event_kind"),
            r.getLong("evidence_ms"),r.getLong("confirmed_ms"),r.getString("message_id"));

    public List<Event> events(long after,int limit) {
        return db.query("select * from fleet_event where event_id>? order by event_id limit ?",EVENT,after,limit);
    }

    public List<Event> latest(int limit) {
        return db.query("select * from fleet_event order by event_id desc limit ?",EVENT,limit);
    }
}
