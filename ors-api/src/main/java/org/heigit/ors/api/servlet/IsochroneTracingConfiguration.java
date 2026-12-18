package org.heigit.ors.api.servlet;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"ors.request-log.trace-header", "ors.tracing.endpoint"})
class IsochroneTracingConfiguration {
    @Bean(destroyMethod = "close")
    SdkTracerProvider isochroneTracerProvider(@Value("${ors.tracing.endpoint}") String endpoint,
                                              @Value("${ors.tracing.service-name:openrouteservice}") String serviceName) {
        var exporter = OtlpGrpcSpanExporter.builder()
                .setEndpoint(endpoint)
                .setTimeout(Duration.ofSeconds(5))
                .build();
        var processor = BatchSpanProcessor.builder(exporter)
                .setMaxQueueSize(2048)
                .setScheduleDelay(Duration.ofSeconds(1))
                .build();
        return SdkTracerProvider.builder()
                .setResource(Resource.getDefault().merge(Resource.create(
                        Attributes.builder().put("service.name", serviceName).build())))
                .setSampler(Sampler.parentBased(Sampler.alwaysOff()))
                .addSpanProcessor(processor)
                .build();
    }
}
