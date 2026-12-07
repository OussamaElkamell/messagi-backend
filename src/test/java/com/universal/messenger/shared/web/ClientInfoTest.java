package com.universal.messenger.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClientInfoTest {

    @Test
    void compactsFullIpv6Literals() {
        assertThat(ClientInfo.compactIpv6("0:0:0:0:0:0:0:1")).isEqualTo("::1");
        assertThat(ClientInfo.compactIpv6("2001:db8:0:0:0:0:2:1")).isEqualTo("2001:db8::2:1");
        assertThat(ClientInfo.compactIpv6("2001:0db8:0:1:0:0:0:1")).isEqualTo("2001:db8:0:1::1");
        assertThat(ClientInfo.compactIpv6("fe80:0:0:0:0:0:0:0")).isEqualTo("fe80::");
        assertThat(ClientInfo.compactIpv6("2001:db8:1:2:3:4:5:6")).isEqualTo("2001:db8:1:2:3:4:5:6");
    }

    @Test
    void leavesOtherAddressesAlone() {
        assertThat(ClientInfo.compactIpv6("127.0.0.1")).isEqualTo("127.0.0.1");
        assertThat(ClientInfo.compactIpv6("::1")).isEqualTo("::1");
        assertThat(ClientInfo.compactIpv6(null)).isNull();
    }
}
