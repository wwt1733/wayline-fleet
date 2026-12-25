package io.github.wwt1733.wayline;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import static io.github.wwt1733.wayline.Protocol.*;

@RestController
@RequestMapping("/api/vehicles/{vehicle}/route")
public class RouteApi {
    private final Routes routes;
    public RouteApi(Routes routes) { this.routes=routes; }

    @GetMapping public Map<String,?> get(@PathVariable @Pattern(regexp=ID) String vehicle) {
        return routes.get(vehicle).map(r->Map.of("route",r)).orElseGet(Map::of);
    }
    @PutMapping public Corridor.Route replace(@PathVariable @Pattern(regexp=ID) String vehicle,
                                               @Valid @RequestBody Corridor.Plan plan) {
        return routes.replace(vehicle,plan);
    }
}
