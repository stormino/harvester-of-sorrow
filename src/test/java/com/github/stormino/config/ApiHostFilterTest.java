package com.github.stormino.config;

import com.github.stormino.service.auth.ApiTokenService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiHostFilterTest {

    ApiHostFilter filter;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.getApi().setHost("download-api.example.org, other-api.example.org");
        ApiTokenService tokens = mock(ApiTokenService.class);
        when(tokens.authenticate(anyString())).thenReturn(Optional.empty());
        when(tokens.authenticate("hos_good")).thenReturn(Optional.of("anna"));
        filter = new ApiHostFilter(props, tokens);
    }

    private MockHttpServletRequest req(String host, String path, String auth) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", path);
        r.setServerName(host);
        if (auth != null) {
            r.addHeader("Authorization", auth);
        }
        r.addHeader("Remote-User", "mallory");
        r.addHeader("Remote-Groups", "admins");
        return r;
    }

    private record Result(MockHttpServletResponse response, HttpServletRequest passed) {
    }

    private Result run(MockHttpServletRequest r) throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(r, res, chain);
        return new Result(res, (HttpServletRequest) chain.getRequest());
    }

    @Test
    void otherHostsPassThroughUntouched() throws Exception {
        MockHttpServletRequest r = req("download.example.org", "/", null);
        Result out = run(r);
        assertSame(r, out.passed());
        assertEquals("mallory", out.passed().getHeader("Remote-User"), "Authelia's headers are trusted there");
    }

    @Test
    void theApiHostNeedsAToken() throws Exception {
        Result none = run(req("download-api.example.org", "/api/v1/uploads", null));
        assertEquals(401, none.response().getStatus());
        assertTrue(none.response().getHeader("WWW-Authenticate").startsWith("Bearer"));
        assertNull(none.passed());

        assertEquals(401, run(req("download-api.example.org", "/api/v1/uploads", "Bearer hos_bad")).response().getStatus());
        assertEquals(401, run(req("Other-API.example.org", "/api/v1/uploads", "Basic xyz")).response().getStatus());
    }

    @Test
    void aTokenActsAsItsUserAndForgedIdentityIsDropped() throws Exception {
        Result ok = run(req("download-api.example.org", "/api/v1/uploads", "bearer hos_good"));
        assertEquals(200, ok.response().getStatus());
        HttpServletRequest p = ok.passed();
        assertEquals("anna", p.getHeader("Remote-User"));
        assertEquals("anna", p.getHeader("remote-user"));
        assertEquals(List.of("anna"), Collections.list(p.getHeaders("Remote-User")));
        assertNull(p.getHeader("Remote-Groups"));
        assertFalse(p.getHeaders("Remote-Groups").hasMoreElements());
        List<String> names = Collections.list(p.getHeaderNames());
        assertEquals(1, names.stream().filter(n -> n.equalsIgnoreCase("remote-user")).count());
        assertFalse(names.stream().anyMatch(n -> n.equalsIgnoreCase("remote-groups")));
    }

    @Test
    void onlyTheApiAndNotTokenManagement() throws Exception {
        assertEquals(404, run(req("download-api.example.org", "/", "Bearer hos_good")).response().getStatus());
        assertEquals(404, run(req("download-api.example.org", "/swagger-ui.html", "Bearer hos_good")).response().getStatus());
        assertEquals(403, run(req("download-api.example.org", "/api/v1/tokens", "Bearer hos_good")).response().getStatus());
        assertEquals(403, run(req("download-api.example.org", "/api/v1/tokens/x", "Bearer hos_good")).response().getStatus());
    }
}
