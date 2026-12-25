package io.github.wwt1733.wayline;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import static io.github.wwt1733.wayline.Corridor.*;
import static io.github.wwt1733.wayline.Protocol.*;

@Service
public class Routes {
    private final JdbcTemplate db;
    private final FleetQueries vehicles;
    private final ObjectMapper json;

    public Routes(JdbcTemplate db,FleetQueries vehicles,ObjectMapper json) {
        this.db=db;
        this.vehicles=vehicles;
        this.json=json;
    }

    public Optional<Route> get(String vehicle) {
        return db.query("select * from vehicle_route where vehicle_id=?", (rs,i)-> new Route(
                rs.getLong("revision"),rs.getInt("width_m"),
                Arrays.asList(json.readValue(rs.getString("points"),Point[].class)),
                new Fence.State(rs.getBoolean("on_route"),rs.getLong("candidate_ms"),
                        rs.getInt("hits"),rs.getLong("last_ms"))),vehicle).stream().findFirst();
    }

    @Transactional
    public Route replace(String vehicle, Plan plan) {
        var v=vehicles.lock(vehicle);
        long current=get(vehicle).map(Route::revision).orElse(0L);
        if (plan.expectedRevision()!=current) throw new Conflict();
        for (int i=1;i<plan.path().size();i++) {
            double d=distance(plan.path().get(i-1),plan.path().get(i));
            if (d<1 || d>100_000) throw new IllegalArgumentException("Invalid segment");
        }
        db.update("delete from vehicle_route where vehicle_id=?",vehicle);
        db.update("""
            insert into vehicle_route(vehicle_id,revision,width_m,points,on_route,candidate_ms,hits,last_ms)
            values(?,?,?,?,true,0,0,?)
            """,vehicle,current+1,plan.widthM(),json.writeValueAsString(plan.path()),v.watermarkMs());
        return get(vehicle).orElseThrow();
    }

    Route observe(String vehicle,Route route,Fix point,List<Event> events) {
        double offset=nearest(new Point(point.lat(),point.lon()),route.path());
        var step=Fence.observe(route.rule(),route.state(),point.timeMs(),offset,point.accuracyM());
        if (step.event()!=null) {
            String kind = step.state().inside() ? "BACK_ON_ROUTE" : "OFF_ROUTE";
            events.add(new Event(0,vehicle,"route:"+route.revision(),kind,
                    step.firstEvidenceMs(),point.timeMs(),point.messageId()));
        }
        return route.next(step.state());
    }

    void save(String vehicle, Route route) {
        var state=route.state();
        db.update("""
                update vehicle_route set on_route=?,candidate_ms=?,hits=?,last_ms=?
                where vehicle_id=? and revision=?
                """,state.inside(),state.since(),state.hits(),state.lastTime(),vehicle,route.revision());
    }
}
