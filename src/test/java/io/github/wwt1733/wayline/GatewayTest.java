package io.github.wwt1733.wayline;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
class GatewayTest {
    @Autowired DeviceGateway gateway;
    @Autowired ApiAccess access;

    @Test void keyCannotGrantBothCapabilities() {
        assertThat(access.operator("test-device-token-only-not-for-production")).isFalse();
        assertThat(access.ingest("test-operator-token-only-not-for-production")).isFalse();
        assertThatThrownBy(()->new ApiAccess("", "", "0.0.0.0")).isInstanceOf(IllegalStateException.class);
    }
    @Test void frameRejectedBeforeDatabaseAccess() {
        assertThat(gateway.decode("bad frame")).contains("invalid");
        assertThat(gateway.decode("{\"key\":\"nope\"}")).contains("unauthorized");
        assertThat(gateway.decode("""
                {"key":"test-device-token-only-not-for-production","batch":{"vehicle":"X","fixes":[]}}
                """)).contains("invalid");
        assertThat(gateway.decode("""
                {"key":"test-device-token-only-not-for-production","batch":{"vehicle":"X",
                "fixes":[{"messageId":"e","lat":222.2,"lon":8,"accuracyM":2,"timeMs":2000000000}]}}
                """)).contains("invalid");
    }
}
