package org.heigit.ors.api.servlet;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import jakarta.servlet.ServletException;
import org.apache.logging.log4j.ThreadContext;
import org.heigit.ors.isochrones.IsochroneTracing;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class IsochroneRequestLogFilterTest {
    private static final String HEADER = "X-Trace-Context";
    private static final String SPAN = "1234567890abcdef";
    private final IsochroneRequestLogFilter filter = new IsochroneRequestLogFilter(HEADER, Optional.empty());
    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
    private final SdkTracerProvider provider = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
    private final IsochroneRequestLogFilter traced = new IsochroneRequestLogFilter(HEADER, Optional.of(provider));

    @AfterEach
    void closeProvider() {
        provider.close();
    }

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
            assertNull(ThreadContext.get("parent_span_id"));
        });
        assertNull(ThreadContext.get("trace_id"));
        assertNull(ThreadContext.get("span_id"));
        assertNull(ThreadContext.get("http_status"));
        assertNull(ThreadContext.get("duration_ms"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"00000000000000ab", "0123456789abcdef0123456789abcdef"})
    void exportsServerPhaseAndCompletionEvent(String trace) throws Exception {
        var response = new MockHttpServletResponse();
        traced.doFilter(request(trace + ":" + SPAN + ":0:3"), response, (req, res) -> {
            var server = Span.current();
            assertEquals(server.getSpanContext().getSpanId(), ThreadContext.get("span_id"));
            assertEquals(SPAN, ThreadContext.get("parent_span_id"));
            try (var ignored = IsochroneTracing.phase("Find edges")) {
                assertNotSame(server, Span.current());
            }
            assertSame(server, Span.current());
        });
        var spans = exporter.getFinishedSpanItems();
        assertEquals(2, spans.size());
        var server = spans.get(1);
        assertEquals(SpanKind.SERVER, server.getKind());
        assertEquals("0".repeat(32 - trace.length()) + trace, server.getTraceId());
        assertEquals(SPAN, server.getParentSpanId());
        assertTrue(server.getParentSpanContext().isRemote());
        assertEquals("Find edges", spans.getFirst().getName());
        assertEquals(server.getSpanId(), spans.getFirst().getParentSpanId());
        var event = server.getEvents().getFirst();
        assertEquals("POST /v2/isochrones", event.getName());
        assertEquals(200L, event.getAttributes().get(AttributeKey.longKey("http_status")));
        assertTrue(event.getAttributes().get(AttributeKey.longKey("duration_ms")) >= 0);
        assertNull(ThreadContext.get("span_id"));
        assertNull(ThreadContext.get("parent_span_id"));
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"invalid", "1234567890abcdef:1234567890abcdef:0:0",
            "1234567890abcdef:1234567890abcdef:0:2"})
    void neverStartsIndependentOrUnsampledTraces(String header) throws Exception {
        var req = request(header);
        req.addHeader("traceparent", "00-1234567890abcdef1234567890abcdef-" + SPAN + "-01");
        traced.doFilter(req, new MockHttpServletResponse(), (ignored, res) -> {
            try (var phase = IsochroneTracing.phase("Find edges")) {
                assertFalse(Span.current().isRecording());
            }
        });
        assertTrue(exporter.getFinishedSpanItems().isEmpty());
    }

    @Test
    void onlyRestoresMatchingFullTraceIds() throws Exception {
        String fullId = "abcdefabcdefabcd" + SPAN;
        for (String w3c : new String[]{"00-" + fullId + "-" + SPAN + "-01",
                "00-" + fullId + "-aaaaaaaaaaaaaaaa-01", "00-" + SPAN + "aaaaaaaaaaaaaaaa-" + SPAN + "-01"}) {
            var req = request(SPAN + ":" + SPAN + ":0:1");
            req.addHeader("traceparent", w3c);
            traced.doFilter(req, new MockHttpServletResponse(), (unused, res) -> {});
        }
        var spans = exporter.getFinishedSpanItems();
        assertEquals(fullId, spans.get(0).getTraceId());
        assertEquals("0000000000000000" + SPAN, spans.get(1).getTraceId());
        assertEquals("0000000000000000" + SPAN, spans.get(2).getTraceId());
    }

    @Test
    void recordsFailureWithoutCapturingExceptionTextOrLeakingContext() throws Exception {
        var req = request(SPAN + ":" + SPAN + ":0:1");
        assertThrows(ServletException.class, () -> traced.doFilter(req, new MockHttpServletResponse(), (ignored, res) -> {
            throw new ServletException("sensitive request details");
        }));
        var server = exporter.getFinishedSpanItems().getFirst();
        assertEquals(StatusCode.ERROR, server.getStatus().getStatusCode());
        assertEquals(500L, server.getAttributes().get(AttributeKey.longKey("http.response.status_code")));
        assertFalse(server.toString().contains("sensitive request details"));
        assertNull(ThreadContext.get("span_id"));
        assertNull(ThreadContext.get("parent_span_id"));
        var duplicate = request(SPAN + ":" + SPAN + ":0:1");
        duplicate.addHeader(HEADER, SPAN + ":" + SPAN + ":0:1");
        traced.doFilter(duplicate, new MockHttpServletResponse(), (ignored, res) -> assertFalse(Span.current().isRecording()));
        assertEquals(1, exporter.getFinishedSpanItems().size());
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
