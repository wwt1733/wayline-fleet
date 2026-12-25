package io.github.wwt1733.wayline;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.util.Random;

class FenceTest {
    final Fence.Rule rule = new Fence.Rule(100, 20, 30_000, 10_000, 3, 20_000, 30);
    Fence.State state = Fence.State.outside();

    Fence.Step feed(long sec, double metres, double accuracy) {
        var step = Fence.observe(rule, state, sec * 1000, metres, accuracy);
        state = step.state();
        return step;
    }

    @Test void driveByIsNotADelivery() {
        for (int i = 0; i < 40; i++) {
            assertThat(feed(i, Math.abs(20 - i) * 12, 4).event()).isNull();
        }
        assertThat(state.inside()).isFalse();
    }

    @Test void noisyBoundaryDoesNotFlap() {
        feed(1, 50, 5);
        feed(16, 35, 5);
        var enter = feed(31, 40, 5);
        assertThat(enter.event()).isEqualTo(Fence.Transition.ARRIVAL);
        assertThat(enter.firstEvidenceMs()).isEqualTo(1000);
        Random noise = new Random(1733);
        for (int i = 32; i < 300; i++) assertThat(feed(i, 87 + noise.nextInt(39), 5).event()).isNull();
        feed(300, 130, 4);
        feed(305, 190, 4);
        assertThat(feed(310, 220, 3).event()).isEqualTo(Fence.Transition.DEPARTURE);
        assertThat(feed(315, 220, 3).event()).isNull();
    }

    @Test void missingAndInaccurateSamplesRestartDwell() {
        feed(1, 30, 2);
        feed(16, 30, 2);
        feed(31, 10, 60);
        assertThat(state.hits()).isZero();
        feed(32, 50, 2);
        feed(48, 75, 28);
        assertThat(state.hits()).isZero();
        feed(49, 30, 3);
        feed(64, 30, 3);
        assertThat(feed(100, 30, 3).event()).isNull();
        assertThat(state.hits()).isEqualTo(1);
    }

    @Test void oldAndEqualTimestampsNeverAdvance() {
        feed(60, 30, 2);
        Fence.State before = state;
        feed(50, 305, 1);
        feed(60, 40, 5);
        assertThat(state).isEqualTo(before);
    }

    @Test void handlesDateLineAndPoles() {
        assertThat(Geo.metres(0,179.999,0,-179.999)).isBetween(222.0, 223.0);
        assertThat(Geo.metres(90,0,90,45)).isLessThan(1e-6);
        assertThat(Geo.metres(0,0,0,180)).isFinite();
    }

    @Test void rejectsInvalidRulesAndMeasurements() {
        assertThatThrownBy(() -> new Fence.Rule(50, 60, 0, 0, 2, 10, 2))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> feed(10, Double.NaN, 4)).isInstanceOf(IllegalArgumentException.class);
    }
}
