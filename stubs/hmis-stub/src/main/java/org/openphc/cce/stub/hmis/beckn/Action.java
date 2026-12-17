package org.openphc.cce.stub.hmis.beckn;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;
import java.util.Locale;

/**
 * The referral hand-offs the stub sends (converter CR-6), and which side sends each: the seeker
 * through its ONIX's BAP caller, the provider through its BPP caller.
 */
public enum Action {
    CONFIRM(Side.SEEKER),
    CANCEL(Side.SEEKER),
    ON_CONFIRM(Side.PROVIDER),
    ON_STATUS(Side.PROVIDER),
    ON_UPDATE(Side.PROVIDER);

    public enum Side { SEEKER, PROVIDER }

    private final Side side;

    Action(Side side) {
        this.side = side;
    }

    public Side side() {
        return side;
    }

    /** The Beckn action, such as {@code on_status}; also its JSON form. */
    @JsonValue
    public String beckn() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The caller this action is sent through, relative to the ONIX's URL: {@code bap/caller/confirm}. */
    public String callerPath() {
        return (side == Side.SEEKER ? "bap" : "bpp") + "/caller/" + beckn();
    }

    public static Action of(String beckn) {
        return Arrays.stream(values())
                .filter(a -> a.beckn().equals(beckn))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "not an action the stub sends: " + beckn + "; one of " + Arrays.stream(values()).map(Action::beckn).toList()));
    }
}
