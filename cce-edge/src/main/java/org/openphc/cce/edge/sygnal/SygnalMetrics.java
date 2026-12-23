package org.openphc.cce.edge.sygnal;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.openphc.cce.edge.sygnal.outbox.OutboxRow.FailureReason;
import org.openphc.cce.edge.sygnal.registry.RegistryClient;
import org.springframework.stereotype.Component;

/**
 * The Sygnal exchange's metrics (cce-edge-service.md section 9). Prometheus adds {@code _total} to
 * each counter's name.
 */
@Component
public class SygnalMetrics {

    static final String OUTBOX_PENDING = "cce.edge.outbox.pending";
    static final String OUTBOX_FAILED = "cce.edge.outbox.failed";
    static final String REGISTRY_LOOKUPS = "cce.edge.registry.lookups";

    private final AtomicLong pending = new AtomicLong();
    private final Map<FailureReason, Counter> failed = new EnumMap<>(FailureReason.class);
    private final Map<RegistryClient.Result, Counter> lookups = new EnumMap<>(RegistryClient.Result.class);

    public SygnalMetrics(MeterRegistry registry) {
        Gauge.builder(OUTBOX_PENDING, pending, AtomicLong::get)
                .description("Flags waiting to be sent, as the outbox sender last counted them")
                .register(registry);
        for (FailureReason reason : FailureReason.values()) {
            failed.put(reason, Counter.builder(OUTBOX_FAILED).tag("reason", reason.name())
                    .description("Flags that will not be sent").register(registry));
        }
        for (RegistryClient.Result result : RegistryClient.Result.values()) {
            lookups.put(result, Counter.builder(REGISTRY_LOOKUPS).tag("result", result.tag())
                    .description("Receivers looked up in the network's registry").register(registry));
        }
    }

    public void outboxPending(long rows) {
        pending.set(rows);
    }

    public void outboxFailed(FailureReason reason) {
        failed.get(reason).increment();
    }

    public void registryLookup(RegistryClient.Result result) {
        lookups.get(result).increment();
    }
}
