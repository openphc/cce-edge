package org.openphc.cce.stub.hmis.beckn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** The referrals this stub has sent messages on, each with its messages, oldest first. In memory. */
@Component
public class Referrals {

    /** A referral and what was sent on it. */
    public record Entry(Referral referral, List<Sent> messages) {
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public synchronized void record(Referral referral, Sent sent) {
        Entry entry = entries.computeIfAbsent(referral.coordinationId(), id -> new Entry(referral, new ArrayList<>()));
        entry.messages().add(sent);
    }

    public synchronized void add(Referral referral) {
        entries.putIfAbsent(referral.coordinationId(), new Entry(referral, new ArrayList<>()));
    }

    public synchronized Optional<Entry> get(String coordinationId) {
        return Optional.ofNullable(entries.get(coordinationId)).map(Referrals::copy);
    }

    public synchronized List<Entry> all() {
        Collection<Entry> values = entries.values();
        return values.stream().map(Referrals::copy).toList();
    }

    private static Entry copy(Entry entry) {
        return new Entry(entry.referral(), List.copyOf(entry.messages()));
    }
}
