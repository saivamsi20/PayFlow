package com.payflow.outbox;

import okhttp3.Dns;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookPinnedDnsTest {

    @Test
    void resolverReturnsOnlyTheAddressesValidatedForTheEndpointHost() throws Exception {
        InetAddress approved = InetAddress.getByName("8.8.8.8");
        Dns dns = WebhookAttemptExecutor.pinnedDns(
                "merchant.example", List.of(approved));

        assertThat(dns.lookup("merchant.example")).containsExactly(approved);
        assertThatThrownBy(() -> dns.lookup("other.example"))
                .isInstanceOf(UnknownHostException.class);
    }
}
