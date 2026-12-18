package org.heigit.ors.api.servlet;

import jakarta.servlet.ServletException;
import org.apache.logging.log4j.ThreadContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class IsochroneRequestLogFilterTest {
    private static final String HEADER = "X-Trace-Context";
    private static final String SPAN = "1234567890abcdef";
    private final IsochroneRequestLogFilter filter = new IsochroneRequestLogFilter(HEADER);

    private MockHttpServletRequest request(String context) {
        var request = new MockHttpServletRequest("POST", "/ors/v2/isochrones/cycling-electric/geojson");
        request.setContextPath("/ors");
        if (context != null)
            request.addHeader(HEADER, context);
        return request;
    }

    @ParameterizedTest
    @ValueSource(strings = {"00000000000000ab", "0123456789abcdef0123456789abcdef"})
    void correlatesOnlyDuringRequest(String trace) throws Exception {
        var request = request(trace + ":" + SPAN + ":0:1");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            assertEquals(trace, ThreadContext.get("trace_id"));
            assertEquals(SPAN, ThreadContext.get("span_id"));
        });
        assertNull(ThreadContext.get("trace_id"));
        assertNull(ThreadContext.get("span_id"));
        assertNull(ThreadContext.get("http_status"));
        assertNull(ThreadContext.get("duration_ms"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "malformed", "0000000000000000:1234567890abcdef:0:1",
            "1234567890abcdef:0000000000000000:0:1", "1234567890abcdef:1234567890abcdef:0:1 extra"})
    void ignoresMissingOrInvalidContext(String header) throws Exception {
        var response = new MockHttpServletResponse();
        filter.doFilter(request(header), response, (req, res) -> {
            assertNull(ThreadContext.get("trace_id"));
            assertNull(ThreadContext.get("span_id"));
            response.setStatus(204);
        });
        assertEquals(204, response.getStatus());
    }

    @Test
    void ignoresDuplicateHeaders() throws Exception {
        var request = request(SPAN + ":" + SPAN + ":0:1");
        request.addHeader(HEADER, SPAN + ":" + SPAN + ":0:1");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> assertNull(ThreadContext.get("trace_id")));
    }

    @Test
    void restoresContextOnFailure() throws ServletException, IOException {
        var request = request(SPAN + ":" + SPAN + ":0000000000000000:0");
        assertThrows(ServletException.class, () -> filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            assertEquals(SPAN, ThreadContext.get("span_id"));
            throw new ServletException("test");
        }));
        filter.doFilter(request(null), new MockHttpServletResponse(), (req, res) -> {
            assertNull(ThreadContext.get("trace_id"));
            assertNull(ThreadContext.get("span_id"));
        });
    }

    @Test
    void includesRequestsMissingTheProfile() {
        var request = request(null);
        request.setRequestURI("/ors/v2/isochrones");
        assertFalse(filter.shouldNotFilter(request));
    }

    @Test
    void skipsSimilarPaths() {
        var request = request(null);
        request.setRequestURI("/ors/v2/isochrones-other");
        assertTrue(filter.shouldNotFilter(request));
    }

    @Test
    void skipsHealthChecksAndOtherEndpoints() {
        var request = request(null);
        request.setRequestURI("/ors/v2/health");
        assertTrue(filter.shouldNotFilter(request));
        request.setRequestURI("/ors/v2/isochrones/cycling-electric/geojson");
        request.setMethod("GET");
        assertTrue(filter.shouldNotFilter(request));
    }
}
