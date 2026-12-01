import com.example.reminders.ApiContract;
import com.example.reminders.ApiContract.Validation;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Host tests for the universal API contract (v0.8, brief §6).
 * Covers: validation (schema version, idempotency key, source,
 * source_ref, known types); capability mapping (create/propose/
 * monitor/context; lifecycle types are never emittable by external
 * producers); external suggestions default to Potential unless the
 * producer holds create AND asks for a mission; token redaction.
 * Usage: javac -d /tmp/apitest <src>/ApiContract.java
 *        ApiContractTest.java && java -cp /tmp/apitest ApiContractTest
 */
public class ApiContractTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // 1. Valid event passes.
        Validation ok = ApiContract.validate(1,
                "00000000-0000-4000-8000-000000000001", "pi", "pi:evt:1",
                "potential_parked");
        check("valid event passes", ok.ok);

        // 2. Validation failures are specific.
        check("bad schema version rejected",
                !ApiContract.validate(2, "e", "pi", "r",
                        "potential_parked").ok);
        check("missing event_id rejected",
                !ApiContract.validate(1, "", "pi", "r",
                        "potential_parked").ok);
        check("missing source rejected",
                !ApiContract.validate(1, "e", "", "r",
                        "potential_parked").ok);
        check("missing source_ref rejected",
                !ApiContract.validate(1, "e", "pi", "",
                        "potential_parked").ok);
        check("unknown type rejected",
                !ApiContract.validate(1, "e", "pi", "r",
                        "mission_exploded").ok);

        // 3. Capability mapping.
        check("mission_created needs create",
                ApiContract.CAP_CREATE.equals(
                        ApiContract.capabilityFor("mission_created")));
        check("potential_parked needs propose",
                ApiContract.CAP_PROPOSE.equals(
                        ApiContract.capabilityFor("potential_parked")));
        check("monitor_updated needs monitor",
                ApiContract.CAP_MONITOR.equals(
                        ApiContract.capabilityFor("monitor_updated")));
        check("context_updated needs context",
                ApiContract.CAP_CONTEXT.equals(
                        ApiContract.capabilityFor("context_updated")));
        check("mission_completed is app-only (no capability)",
                ApiContract.capabilityFor("mission_completed") == null);

        // 4. mayEmit enforces the mapping.
        List<String> proposeOnly = Arrays.asList(ApiContract.CAP_PROPOSE);
        check("propose-only may park a potential",
                ApiContract.mayEmit(proposeOnly, "potential_parked"));
        check("propose-only may NOT create a mission",
                !ApiContract.mayEmit(proposeOnly, "mission_created"));
        check("propose-only may NOT emit lifecycle types",
                !ApiContract.mayEmit(proposeOnly, "mission_completed"));
        List<String> create = Arrays.asList(ApiContract.CAP_CREATE);
        check("create may create a mission",
                ApiContract.mayEmit(create, "mission_created"));
        check("no capabilities may emit nothing",
                !ApiContract.mayEmit(Collections.<String>emptyList(),
                        "mission_created"));

        // 5. External suggestions default to Potential.
        check("propose-only defaults to Potential",
                ApiContract.defaultsToPotential(proposeOnly, true));
        check("create + wants mission does not default to Potential",
                !ApiContract.defaultsToPotential(create, true));
        check("not wanting a mission defaults to Potential",
                ApiContract.defaultsToPotential(create, false));

        // 6. Token redaction never leaks the value.
        check("token redacted to 4 chars",
                "abcd…".equals(ApiContract.redactToken("abcdef1234")));
        check("null token redacted",
                "(none)".equals(ApiContract.redactToken(null)));

        // 7. Known types include the full event set.
        check("13 event types",
                ApiContract.EVENT_TYPES.length == 13);
        check("voice_uploaded is known",
                ApiContract.isKnownType("voice_uploaded"));
        check("anton_processed is known",
                ApiContract.isKnownType("anton_processed"));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
