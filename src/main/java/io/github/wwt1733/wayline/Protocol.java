package io.github.wwt1733.wayline;

import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

public final class Protocol {
    private Protocol() {}
    public static final String ID = "[A-Za-z0-9_-]{1,48}";

    public record Registration(@NotBlank @Pattern(regexp=ID) String id,
                               @NotBlank @Size(max=80) String label) {}

    public record Site(@NotBlank @Pattern(regexp=ID) String id,
                       @NotBlank @Size(max=80) String label,
                       @NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                       @NotNull @DecimalMin("-180") @DecimalMax("180") Double lon,
                       @Min(20) @Max(5000) int radiusM, @Min(0) @Max(1000) int marginM,
                       @Min(1) @Max(1800) int dwellSec, @Min(1) @Max(1800) int exitSec,
                       @Min(2) @Max(100) int minFixes, @Min(1) @Max(3600) int maxGapSec,
                       @Min(1) @Max(100) int maxAccuracyM, @Min(0) @Max(86400) int overstaySec) {
        Fence.Rule rule() {
            return new Fence.Rule(radiusM, marginM, dwellSec * 1000L, exitSec * 1000L,
                    minFixes, maxGapSec * 1000L, maxAccuracyM);
        }
    }

    public record Fix(@NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,64}") String messageId,
                      @Positive long timeMs,
                      @NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                      @NotNull @DecimalMin("-180") @DecimalMax("180") Double lon,
                      @NotNull @DecimalMin("0") @DecimalMax("5000") Double accuracyM) {}

    public record Batch(@NotBlank @Pattern(regexp=ID) String vehicle,
                        @NotEmpty @Size(max=500) List<@NotNull @Valid Fix> fixes) {}
    public record Vehicle(String id, String label, long watermarkMs, long fixMs,
                          Double lat, Double lon, Double accuracyM) {}
    public record Receipt(int accepted, int duplicate, int late, int poorAccuracy,
                          List<Event> events, long watermarkMs) {}
    public record Event(long id, String vehicle, String site, String kind,
                        long evidenceMs, long confirmedMs, String messageId) {}
    public record TrackPoint(Fix fix, String disposition) {}
    public record Visit(String vehicle, String site, boolean inside, long arrivalMs, int pendingHits) {}
    public record PositionChanged(Vehicle value) {}
    public static class Missing extends RuntimeException {}
    public static class Conflict extends RuntimeException {}
}
