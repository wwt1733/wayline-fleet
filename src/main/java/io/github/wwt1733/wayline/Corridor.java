package io.github.wwt1733.wayline;

import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import static java.lang.Math.*;

/** Spherical cross-track distance, with explicit handling of the ends of a segment. */
public final class Corridor {
    private Corridor() {}
    private static final double R = 6371008.8;
    public record Point(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lon) {}
    public record Plan(@NotNull @Min(0) Long expectedRevision, @Min(50) @Max(3000) int widthM,
                       @NotNull @Size(min=2,max=128) List<@Valid @NotNull Point> path) {}
    public record Route(long revision, int widthM, List<Point> path, Fence.State state) {
        Route next(Fence.State updated) { return new Route(revision,widthM,path,updated); }
        Fence.Rule rule() { return new Fence.Rule(widthM,20,10000,20000,3,30_000,30); }
    }

    private static double bearing(Point a, Point b) {
        double phi=toRadians(a.lat), psi=toRadians(b.lat), dl=toRadians(b.lon-a.lon);
        return atan2(sin(dl)*cos(psi),cos(phi)*sin(psi)-sin(phi)*cos(psi)*cos(dl));
    }

    static double distance(Point a,Point b) { return Geo.metres(a.lat,a.lon,b.lat,b.lon); }

    static double segment(Point p, Point a, Point b) {
        double length = distance(a,b);
        double start = distance(p,a);
        if (length<1e-4 || start<1e-4) return start;
        double delta = start/R;
        double angle = bearing(a,p)-bearing(a,b);
        double along = R*atan2(sin(delta)*cos(angle),cos(delta));
        if (along<0 || along>length) return min(start,distance(p,b));
        return R*abs(asin(max(-1,min(1,sin(delta)*sin(angle)))));
    }

    static double nearest(Point p, List<Point> path) {
        double best = Double.POSITIVE_INFINITY;
        for (int i=1;i<path.size();i++) best=min(best,segment(p,path.get(i-1),path.get(i)));
        return best;
    }
}
