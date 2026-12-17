package org.openphc.cce.stub.hmis;

import java.net.URI;
import java.time.Duration;

/** Stub configurations for tests: facility A or B of the contract examples. */
public final class TestProperties {

    public static final String A = "hmis-a.example.org";
    public static final String B = "hmis-b.example.org";
    public static final URI A_PUBLIC = URI.create("https://onix.hmis-a.example.org");
    public static final URI B_PUBLIC = URI.create("https://onix.hmis-b.example.org");

    private TestProperties() {
    }

    /** Facility A, the seeker, with its ONIX and B's stub at these URLs. */
    public static StubProperties a(URI onix, URI peerStub, boolean patient) {
        return new StubProperties(A, onix, A_PUBLIC, new StubProperties.CounterParty(B, B_PUBLIC, peerStub),
                "ROUTINE", null, patient(patient), Duration.ofSeconds(2));
    }

    /** Facility B, the provider. */
    public static StubProperties b(URI onix, URI peerStub) {
        return new StubProperties(B, onix, B_PUBLIC, new StubProperties.CounterParty(A, A_PUBLIC, peerStub),
                "ROUTINE", null, patient(false), Duration.ofSeconds(2));
    }

    private static StubProperties.Patient patient(boolean enabled) {
        return new StubProperties.Patient(enabled, "Zarina Qwertyson", "MRN-7Q4X-0099");
    }
}
