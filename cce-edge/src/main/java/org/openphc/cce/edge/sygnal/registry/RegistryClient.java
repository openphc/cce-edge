package org.openphc.cce.edge.sygnal.registry;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.sygnal.SygnalMetrics;
import org.openphc.cce.edge.util.ExceptionMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds where to send a flag: the receiver's record in the network's registry (D-24, D-36,
 * sygnal-exchange.md section 5). DeDi finds a record by its key id, which the edge does not know, so
 * the client reads every record of the network's registry, {@code <registry.url>/query/<network.id>},
 * and takes the one whose {@code details.subscriber_id} is the receiver. A record there is the
 * receiver's membership of the network.
 *
 * <p>The answer is kept for {@code cce.edge.registry.cacheTtl}. An answer that could not be read is not
 * kept, so the next lookup asks again.
 */
@Component
public class RegistryClient {

    private static final Logger log = LoggerFactory.getLogger(RegistryClient.class);

    /** How a lookup ended, and its metric's tag. */
    public enum Result {
        FOUND("found"), NOT_REGISTERED("not_registered"), UNAVAILABLE("unavailable");

        private final String tag;

        Result(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    /**
     * A lookup's answer. {@code record} is set when found. {@code detail} says why it was not, for the
     * log.
     */
    public record Lookup(Result result, RegistryRecord record, String detail) {

        static Lookup found(RegistryRecord record) {
            return new Lookup(Result.FOUND, record, null);
        }

        static Lookup notRegistered(String detail) {
            return new Lookup(Result.NOT_REGISTERED, null, detail);
        }

        static Lookup unavailable(String detail) {
            return new Lookup(Result.UNAVAILABLE, null, detail);
        }
    }

    /** The registry's answer, by subscriber id, and when it was read. */
    private record Snapshot(Map<String, List<RegistryRecord>> bySubscriber, Instant readAt) {
    }

    /** What reading the registry gave: a snapshot, or why there is none. */
    private record Read(Snapshot snapshot, String failure) {
    }

    private final RestClient client;
    private final String path;
    private final Duration cacheTtl;
    private final JsonMapper mapper;
    private final SygnalMetrics metrics;
    private final Clock clock;
    private Snapshot cached;

    @Autowired
    public RegistryClient(EdgeProperties props, JsonMapper mapper, SygnalMetrics metrics) {
        this(props.registry().url(), props.network().id(), props.registry().timeout(),
                props.registry().cacheTtl(), mapper, metrics, Clock.systemUTC());
    }

    RegistryClient(String registryUrl, String networkId, Duration timeout, Duration cacheTtl,
                   JsonMapper mapper, SygnalMetrics metrics, Clock clock) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        this.client = RestClient.builder()
                .baseUrl(withoutTrailingSlash(registryUrl))
                .requestFactory(factory)
                .build();
        // The network id is <namespace>/<registry>: added to the path as it is, so that its slash is
        // not encoded as %2F.
        this.path = "/query/" + networkId.strip();
        this.cacheTtl = cacheTtl;
        this.mapper = mapper;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * The receiver's record. Not registered: no record has its subscriber id, or none that has is
     * {@code live} with a {@code url}. Unavailable: the registry could not be read, and the flag may be
     * sent later.
     */
    public Lookup find(String subscriberId) {
        Read read = snapshot();
        Lookup lookup = read.snapshot() == null
                ? Lookup.unavailable(read.failure())
                : pick(read.snapshot().bySubscriber().getOrDefault(subscriberId, List.of()));
        metrics.registryLookup(lookup.result());
        return lookup;
    }

    private static Lookup pick(List<RegistryRecord> records) {
        if (records.isEmpty()) {
            return Lookup.notRegistered("no record in the network's registry");
        }
        return records.stream().filter(RegistryRecord::isLive).findFirst()
                .map(Lookup::found)
                .orElseGet(() -> Lookup.notRegistered("no live record with a url, state "
                        + records.stream().map(RegistryRecord::state).toList()));
    }

    private synchronized Read snapshot() {
        Instant now = clock.instant();
        if (cached != null && now.isBefore(cached.readAt().plus(cacheTtl))) {
            return new Read(cached, null);
        }
        Read read = query(now);
        if (read.snapshot() != null) {
            cached = read.snapshot();
        }
        return read;
    }

    private Read query(Instant now) {
        try {
            return client.get()
                    .uri(path)
                    .accept(MediaType.APPLICATION_JSON)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        byte[] body = response.getBody().readAllBytes();
                        if (status < 200 || status >= 300) {
                            return new Read(null, "registry answered HTTP " + status);
                        }
                        return parse(body, now);
                    });
        } catch (RestClientException e) {
            return new Read(null, "registry unreachable: " + ExceptionMessages.rootMessage(e));
        }
    }

    private Read parse(byte[] body, Instant now) {
        JsonNode data;
        try {
            data = mapper.readTree(body).path("data");
        } catch (JacksonException e) {
            return new Read(null, "registry answer is not JSON");
        }
        JsonNode records = data.path("records");
        if (!records.isArray()) {
            return new Read(null, "registry answer has no data.records");
        }
        Map<String, List<RegistryRecord>> bySubscriber = new LinkedHashMap<>();
        for (JsonNode node : records) {
            JsonNode details = node.path("details");
            String subscriberId = details.path("subscriber_id").asString("");
            if (!subscriberId.isBlank()) {
                bySubscriber.computeIfAbsent(subscriberId, id -> new ArrayList<>()).add(new RegistryRecord(
                        subscriberId, details.path("url").asString(null), node.path("state").asString(null)));
            }
        }
        long total = data.path("total_records").asLong(records.size());
        if (total > records.size()) {
            // Paging is recorded for later (decisions.md section 4): a record past the first page
            // would be taken as not registered.
            log.warn("The network's registry has {} records but answered {}: the rest are not read",
                    total, records.size());
        }
        return new Read(new Snapshot(Map.copyOf(bySubscriber), now), null);
    }

    private static String withoutTrailingSlash(String url) {
        String u = url == null ? "" : url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }
}
