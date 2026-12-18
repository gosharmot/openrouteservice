package org.heigit.ors.api.servlet;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Correlate synchronous isochrone requests with the caller's Jaeger HTTP span. */
@Component
@ConditionalOnProperty(name = "ors.request-log.trace-header")
public class IsochroneRequestLogFilter extends OncePerRequestFilter {
    private static final Logger LOG = LogManager.getLogger(IsochroneRequestLogFilter.class);
    private static final Pattern CONTEXT = Pattern.compile(
            "(?!0+:)([0-9a-f]{16}(?:[0-9a-f]{16})?):(?!0+:)([0-9a-f]{16}):[0-9a-f]{1,16}:[0-9a-f]{1,2}");
    private final String traceHeader;

    public IsochroneRequestLogFilter(@Value("${ors.request-log.trace-header}") String traceHeader) {
        this.traceHeader = traceHeader;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod()))
            return true;
        String path = request.getRequestURI();
        String endpoint = request.getContextPath() + "/v2/isochrones";
        return !path.equals(endpoint) && !path.startsWith(endpoint + "/");
    }

    private Map<String, String> traceFields(HttpServletRequest request) {
        var values = request.getHeaders(traceHeader);
        if (!values.hasMoreElements())
            return Map.of();
        var match = CONTEXT.matcher(values.nextElement());
        if (values.hasMoreElements() || !match.matches())
            return Map.of();
        return Map.of("trace_id", match.group(1), "span_id", match.group(2));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long started = System.nanoTime();
        try (var fields = CloseableThreadContext.putAll(traceFields(request))) {
            boolean completed = false;
            try {
                chain.doFilter(request, response);
                completed = true;
            } finally {
                int status = completed || response.isCommitted() ? response.getStatus() : 500;
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                fields.put("http_status", Integer.toString(status)).put("duration_ms", Long.toString(elapsed));
                LOG.log(status >= 500 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO, "POST /v2/isochrones");
            }
        }
    }
}
