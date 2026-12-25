package com.vekalet;

import com.vekalet.config.ClientIpResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    private final ClientIpResolver resolver = new ClientIpResolver("127.0.0.1,::1,10.0.0.0/8,172.16.0.0/12");

    @Test
    @DisplayName("Guvenilmeyen dis IP'den gelen sahte X-Forwarded-For yoksayilir")
    void ignoresSpoofedXffFromUntrustedRemoteAddr() {
        var req = new MockHttpServletRequest();
        req.setRemoteAddr("203.0.113.42");
        req.addHeader("X-Forwarded-For", "198.51.100.7");
        req.addHeader("X-Real-IP", "198.51.100.8");

        assertThat(resolver.resolve(req)).isEqualTo("203.0.113.42");
    }

    @Test
    @DisplayName("Guvenilen proxy zincirinde en sagdaki guvenilmeyen istemci IP'si secilir")
    void resolvesRightmostUntrustedIpInMultiProxyChain() {
        var req = new MockHttpServletRequest();
        req.setRemoteAddr("172.18.0.5");
        req.addHeader("X-Forwarded-For", "1.1.1.1, 198.51.100.25, 10.0.1.9");

        assertThat(resolver.resolve(req)).isEqualTo("198.51.100.25");
    }

    @Test
    @DisplayName("IPv6 loopback proxy uzerinden gelen X-Real-IP ve bos header durumlari dogru islenir")
    void handlesIpv6XRealIpAndMissingHeaders() {
        var reqWithRealIp = new MockHttpServletRequest();
        reqWithRealIp.setRemoteAddr("::1");
        reqWithRealIp.addHeader("X-Real-IP", "2001:db8::99");
        assertThat(resolver.resolve(reqWithRealIp)).isEqualTo("2001:db8::99");

        var reqNoHeader = new MockHttpServletRequest();
        reqNoHeader.setRemoteAddr("127.0.0.1");
        assertThat(resolver.resolve(reqNoHeader)).isEqualTo("127.0.0.1");
    }

    @Test
    @DisplayName("Guvenilen proxy listesi bossa hicbir forwarding basligina guvenilmez")
    void emptyTrustedProxyListNeverTrustsHeaders() {
        var strictResolver = new ClientIpResolver("");
        var req = new MockHttpServletRequest();
        req.setRemoteAddr("127.0.0.1");
        req.addHeader("X-Forwarded-For", "198.51.100.1");

        assertThat(strictResolver.resolve(req)).isEqualTo("127.0.0.1");
    }
}
