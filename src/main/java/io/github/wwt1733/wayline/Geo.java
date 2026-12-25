package io.github.wwt1733.wayline;

/** Distances are in metres. Longitude wraps at the antimeridian. */
public final class Geo {
    private static final double EARTH = 6_371_008.8;

    private Geo() {}

    public static double metres(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = square(Math.sin(dLat / 2))
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * square(Math.sin(dLon / 2));
        return 2 * EARTH * Math.asin(Math.sqrt(Math.min(1, Math.max(0, a))));
    }

    private static double square(double x) {
        return x * x;
    }
}
