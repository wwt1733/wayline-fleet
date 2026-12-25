package io.github.wwt1733.wayline;

import java.time.Clock;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import static io.github.wwt1733.wayline.Protocol.Event;

/** A short claim transaction, no network I/O under a lock. */
@Repository
public class Outbox {
    public record Claim(String owner, List<Event> events) {}
    private final JdbcTemplate db;
    private final Clock clock;
    public Outbox(JdbcTemplate db, Clock clock) { this.db=db; this.clock=clock; }

    @Transactional
    public Claim claim() {
        String owner=UUID.randomUUID().toString();
        long now=clock.millis();
        if (db.update("""
                update publisher_lease set owner_id=?,expires_ms=? where publisher_id=1 and expires_ms<=?
                """,owner,now+30_000,now)==0) return null;
        var events = db.query("select * from fleet_event where published=false order by event_id limit 100",
                FleetQueries.EVENT);
        if (events.isEmpty()) {
            db.update("update publisher_lease set expires_ms=0,owner_id='' where publisher_id=1");
            return null;
        }
        return new Claim(owner,events);
    }

    @Transactional
    public boolean acknowledge(Claim claim) {
        if (db.update("""
                update publisher_lease set expires_ms=0,owner_id='' where publisher_id=1 and owner_id=? and expires_ms>?
                """,claim.owner(),clock.millis())!=1) return false;
        db.batchUpdate("update fleet_event set published=true where event_id=?",
                claim.events().stream().map(e->new Object[]{e.id()}).toList());
        return true;
    }
}
