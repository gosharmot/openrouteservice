package org.heigit.ors.api.servlet;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.heigit.ors.isochrones.IsochroneTracing;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Correlate synchronous isochrone requests with the caller's Jaeger HTTP span. */
@Component
@ConditionalOnProperty(name = "ors.request-log.trace-header")
public class IsochroneRequestLogFilter extends OncePerRequestFilter {
    private static final Logger LOG = LogManager.getLogger(IsochroneRequestLogFilter.class);
    private static final Pattern CONTEXT = Pattern.compile(
            "(?!0+:)([0-9a-f]{16}(?:[0-9a-f]{16})?):(?!0+:)([0-9a-f]{16}):[0-9a-f]{1,16}:([0-9a-f]{1,2})");
    private static final String OPERATION = "POST /v2/isochrones";
    private static final TextMapGetter<HttpServletRequest> HEADERS = new TextMapGetter<>() {
        public Iterable<String> keys(HttpServletRequest request) {
            return Collections.list(request.getHeaderNames());
        }

        public String get(HttpServletRequest request, String key) {
            return request.getHeader(key);
        }
    };
    private final String traceHeader;
    private final Tracer tracer;

    public IsochroneRequestLogFilter(@Value("${ors.request-log.trace-header}") String traceHeader,
                                     Optional<TracerProvider> provider) {
        this.traceHeader = traceHeader;
        this.tracer = provider.orElseGet(TracerProvider::noop).get("ors.isochrones");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod()))
            return true;
        String path = request.getRequestURI();
        String endpoint = request.getContextPath() + "/v2/isochrones";
        return !path.equals(endpoint) && !path.startsWith(endpoint + "/");
    }

    private record Caller(String traceId, String spanId, boolean sampled) {
        private static final Caller NONE = new Caller("", "", false);

        Map<String, String> fields(Span server) {
            if (this == NONE)
                return Map.of();
            if (!server.isRecording())
                return Map.of("trace_id", traceId, "span_id", spanId);
            return Map.of("trace_id", traceId, "span_id", server.getSpanContext().getSpanId(), "parent_span_id", spanId);
        }

        Context parent(HttpServletRequest request) {
            // Some Jaeger bridges forward only the low 64 bits. Accept the full W3C ID
            // only when both headers identify the same sampled HTTP client span.
            if (traceId.length() == 16 && request.getHeader("traceparent") != null) {
                Context w3c = W3CTraceContextPropagator.getInstance().extract(Context.root(), request, HEADERS);
                SpanContext sc = Span.fromContext(w3c).getSpanContext();
                if (sc.isSampled() && sc.getTraceId().endsWith(traceId) && sc.getSpanId().equals(spanId))
                    return w3c;
            }
            String fullId = traceId.length() == 16 ? "0000000000000000" + traceId : traceId;
            SpanContext parent = SpanContext.createFromRemoteParent(fullId, spanId, TraceFlags.getSampled(), TraceState.getDefault());
            return Context.root().with(Span.wrap(parent));
        }
    }

    private Caller caller(HttpServletRequest request) {
        var values = request.getHeaders(traceHeader);
        if (!values.hasMoreElements())
            return Caller.NONE;
        var match = CONTEXT.matcher(values.nextElement());
        if (values.hasMoreElements() || !match.matches())
            return Caller.NONE;
        return new Caller(match.group(1), match.group(2), (Integer.parseInt(match.group(3), 16) & 1) != 0);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Instant startedAt = Instant.now();
        long started = System.nanoTime();
        Caller caller = caller(request);
        Span server = caller.sampled() ? tracer.spanBuilder(OPERATION)
                .setStartTimestamp(startedAt)
                .setSpanKind(SpanKind.SERVER)
                .setParent(caller.parent(request))
                .setAttribute("http.request.method", "POST")
                .setAttribute("http.route", "/v2/isochrones")
                .startSpan() : Span.getInvalid();
        try (var scope = IsochroneTracing.activate(tracer, server);
             var fields = CloseableThreadContext.putAll(caller.fields(server))) {
            boolean completed = false;
            try {
                chain.doFilter(request, response);
                completed = true;
            } finally {
                int status = completed || response.isCommitted() ? response.getStatus() : 500;
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                fields.put("http_status", Integer.toString(status)).put("duration_ms", Long.toString(elapsed));
                if (server.isRecording()) {
                    server.setAttribute("http.response.status_code", status);
                    if (!completed || status >= 500)
                        server.setStatus(StatusCode.ERROR);
                    server.addEvent(OPERATION, Attributes.builder()
                            .put("http_status", status).put("duration_ms", elapsed).build());
                }
                LOG.log(status >= 500 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO, OPERATION);
            }
        } finally {
            server.end();
        }
    }
}
