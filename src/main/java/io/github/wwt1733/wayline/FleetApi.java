package io.github.wwt1733.wayline;

import java.util.List;
import java.util.Map;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import static io.github.wwt1733.wayline.Protocol.*;

@RestController
@RequestMapping("/api")
public class FleetApi {
    private final FleetQueries query;
    private final TelemetryService service;

    public FleetApi(FleetQueries query, TelemetryService service) {
        this.query = query;
        this.service = service;
    }

    @PostMapping("/vehicles") @ResponseStatus(HttpStatus.CREATED)
    public Registration register(@Valid @RequestBody Registration registration) {
        service.register(registration);
        return registration;
    }
    @PostMapping("/sites") @ResponseStatus(HttpStatus.CREATED)
    public Site add(@Valid @RequestBody Site site) {
        service.addSite(site);
        return site;
    }
    @PostMapping("/fixes")
    public Receipt fixes(@Valid @RequestBody Batch batch) { return service.ingest(batch); }

    @GetMapping("/vehicles")
    public List<Vehicle> all(@RequestParam(defaultValue="") @Size(max=48) String after,
                             @RequestParam(defaultValue="300") @Min(1) @Max(1000) int limit) {
        return query.vehicles(after,limit);
    }
    @GetMapping("/sites") public List<Site> sites() { return query.sites(); }
    @GetMapping("/visits") public List<Visit> visits() { return query.visits(); }

    @GetMapping("/vehicles/{id}/track")
    public List<TrackPoint> track(@PathVariable @Pattern(regexp=ID) String id,
            @RequestParam(defaultValue="0") @PositiveOrZero long from,
            @RequestParam(defaultValue="9223372036854775807") @Positive long to,
            @RequestParam(defaultValue="500") @Min(1) @Max(5000) int limit) {
        if (from > to) throw new IllegalArgumentException("Bad range");
        return query.track(id,from,to,limit);
    }

    @GetMapping("/events")
    public List<Event> events(@RequestParam(required=false) @PositiveOrZero Long after,
                               @RequestParam(defaultValue="100") @Min(1) @Max(500) int limit) {
        return after == null ? query.latest(limit) : query.events(after,limit);
    }

}

@RestControllerAdvice
class FleetErrors {
    @ExceptionHandler({Conflict.class,DuplicateKeyException.class})
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String,String> conflict() { return Map.of("error","conflicting_id"); }
    @ExceptionHandler(Missing.class) @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String,String> missing() { return Map.of("error","vehicle_not_found"); }
    @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String,String> invalid() { return Map.of("error","invalid_rule_or_measurement"); }
}
