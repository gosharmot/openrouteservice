package org.heigit.ors.isochrones;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;

/** Make the request's tracer available only to synchronous isochrone calculations. */
public final class IsochroneTracing {
    private static final ContextKey<Tracer> TRACER = ContextKey.named("ors.isochrones.tracer");

    private IsochroneTracing() {}

    public static Scope activate(Tracer tracer, Span server) {
        return Context.root().with(TRACER, tracer).with(server).makeCurrent();
    }

    public static Scope phase(String name) {
        Tracer tracer = Context.current().get(TRACER);
        if (tracer == null || !Span.current().isRecording())
            return Scope.noop();
        Span span = tracer.spanBuilder(name).startSpan();
        Scope scope = span.makeCurrent();
        return () -> {
            try {
                scope.close();
            } finally {
                span.end();
            }
        };
    }
}
