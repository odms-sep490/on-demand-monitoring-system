package com.ondemandmonitoring.resourcelifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class PolicyEngineTest {

    @Test
    void noHistoryCannotBeHealthy() {
        MaintenanceRuleEngine.Health health = new MaintenanceRuleEngine()
                .evaluate(null, 0, 0, null, null, null, 60, 80);

        assertEquals("UNKNOWN", health.status());
        assertFalse(health.blocked());
    }

    @Test
    void firstThresholdWinsAndBlocksAt51Of50Hours() {
        MaintenanceRuleEngine.Health health = new MaintenanceRuleEngine()
                .evaluate(51L * 3600L, 2, 10, 50L * 3600L, 100, 90, 60, 80);

        assertEquals("MAINTENANCE_REQUIRED", health.status());
        assertTrue(health.blocked());
        assertTrue(health.reasons().contains("FLIGHT_HOURS_DUE"));
    }

    @Test
    void projectedConsumptionCannotExceedRemainingBudget() {
        MaintenanceRuleEngine.Health health = new MaintenanceRuleEngine()
                .evaluate(48L * 3600L, 2, 10, 50L * 3600L, 100, 90, 60, 80);

        assertEquals("MAINTENANCE_DUE_SOON", health.status());
        assertFalse(health.blocked());
        assertEquals(2L * 3600L, health.remainingSeconds());
        assertTrue(health.exceedsBudget(4L * 3600L, 0, 0));
        assertFalse(health.exceedsBudget(2L * 3600L, 0, 0));
    }

    @Test
    void invalidThresholdsRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new MaintenanceRuleEngine().evaluate(0L, 0, 0, 3600L, 10, 30, 90, 80));
    }

    @Test
    void weeklyOverrunOnlyWarnsSoAnUnworkedDayCanStillBeAssigned() {
        WorkforceRuleEngine.PolicyLimits policy = new WorkforceRuleEngine.PolicyLimits(
                8L * 3600L,
                40L * 3600L,
                160L * 3600L,
                80,
                Set.of("DRONE_PILOT_A2"));

        WorkforceRuleEngine.Evaluation result = new WorkforceRuleEngine().evaluate(
                4L * 3600L,
                42L * 3600L,
                60L * 3600L,
                Set.of("DRONE_PILOT_A2"),
                policy);

        // 4h on the mission's day is within the 8h daily limit, so the assignment is allowed with a warning.
        assertEquals(false, result.blocked());
        assertEquals("WARNING", result.status());
        assertTrue(result.warningReasons().contains("WEEKLY_WORKLOAD_LIMIT_EXCEEDED"));
    }

    @Test
    void dailyOverrunOnTheMissionDayIsBlocked() {
        WorkforceRuleEngine.PolicyLimits policy = new WorkforceRuleEngine.PolicyLimits(
                8L * 3600L, 40L * 3600L, 160L * 3600L, 80, Set.of());

        WorkforceRuleEngine.Evaluation result = new WorkforceRuleEngine().evaluate(
                9L * 3600L, 30L * 3600L, 60L * 3600L, Set.of(), policy);

        assertTrue(result.blocked());
        assertTrue(result.blockingReasons().contains("DAILY_WORKLOAD_LIMIT_EXCEEDED"));
    }
}
