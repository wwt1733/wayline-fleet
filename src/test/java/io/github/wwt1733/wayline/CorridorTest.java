package io.github.wwt1733.wayline;

import static io.github.wwt1733.wayline.Corridor.*;
import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.util.List;

class CorridorTest {
    @Test void segmentEndpointsAndTurns() {
        var a = new Point(0.0,0.0);
        var b = new Point(0.0,0.01);
        var c = new Point(0.01,0.01);
        assertThat(segment(new Point(0.0,0.02),a,b)).isBetween(1111.0,1113.0);
        assertThat(segment(new Point(0.001,0.005),a,b)).isBetween(111.0,112.0);
        assertThat(nearest(new Point(0.005,0.01),List.of(a,b,c))).isLessThan(0.01);
        assertThat(segment(new Point(0.0,180.0),new Point(0.0,179.99),new Point(0.0,-179.99))).isLessThan(0.01);
    }
}
