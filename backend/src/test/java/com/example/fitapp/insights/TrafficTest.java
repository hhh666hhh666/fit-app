package com.example.fitapp.insights;

import com.example.fitapp.common.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.*;

class TrafficTest {
    @Test
    void forwardingRequiresConfiguredPeerAndSingleAddress() {
        var req = new MockHttpServletRequest();
        req.setRemoteAddr("192.0.2.5");
        req.addHeader("X-Real-IP", "203.0.113.7");
        req.addHeader("X-Forwarded-For", "198.51.100.9");
        assertThat(new ClientAddress("").get(req)).isEqualTo("192.0.2.5");
        var trusted = new ClientAddress("192.0.2.5");
        assertThat(trusted.get(req)).isEqualTo("203.0.113.7");
        req.addHeader("X-Real-IP", "203.0.113.8");
        assertThat(trusted.get(req)).isEmpty();
    }

    @Test
    void exactIpKeysAndInvalidInput() {
        assertThat(ClientAddress.require("2001:db8::1")).isEqualTo(ClientAddress.require("2001:db8:0:0:0:0:0:1"));
        assertThat(ClientAddress.require("::ffff:192.0.2.12")).isEqualTo("192.0.2.12");
        for (String bad : new String[]{"localhost", "127.1", "300.2.3.4", "::1%en1", "0.0.0.0/0", ""}) {
            assertThatThrownBy(() -> ClientAddress.require(bad)).isInstanceOf(BusinessException.class);
        }
    }

    @Test
    void offlineIndexUsesInclusiveRangesAndHandlesGaps() throws Exception {
        var index = new CountryIndex();
        assertThat(index.region("1.0.0.0")).isEqualTo(index.region("1.0.0.255"));
        assertThat(index.region("8.8.8.8")).isEqualTo("美国");
        assertThat(index.region("2001:4860:4860::8888")).isNotIn("未知", "未匹配");
        assertThat(index.region("127.0.0.1")).isEqualTo("本地网络");
        assertThat(index.region("192.0.2.1")).isEqualTo("未匹配");
    }

    @Test
    void windowsIncludeTodayAndDeviceCategoriesStayBounded() {
        var today = LocalDate.of(2026, 1, 1);
        assertThat(AnalyticsController.start(today, 7)).isEqualTo("2025-12-26");
        assertThat(AnalyticsController.start(today, 30)).isEqualTo("2025-12-03");
        assertThatThrownBy(() -> AnalyticsController.start(today, 0)).isInstanceOf(BusinessException.class);
        assertThat(Views.device("Linux Android")).isEqualTo("Android");
        assertThat(Views.device(null)).isEqualTo("未知");
    }
}
