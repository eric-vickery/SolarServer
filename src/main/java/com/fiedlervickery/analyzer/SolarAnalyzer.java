package com.fiedlervickery.analyzer;

import com.fiedlervickery.brultech.BrultechDevice;
import com.fiedlervickery.combox.ComboxDevice;
import com.fiedlervickery.mqtt.MqttDataProvider;
import com.fiedlervickery.mqtt.MqttField;
import com.fiedlervickery.mqtt.MqttPayload;
import com.fiedlervickery.mqtt.MqttTextField;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimerTask;
import java.util.logging.Level;
import java.util.logging.Logger;

public class SolarAnalyzer implements MqttDataProvider {

    // Charger status codes from Schneider Combox
    private static final int CHARGER_NOT_CHARGING        = 768;
    private static final int CHARGER_BULK                = 769;
    private static final int CHARGER_ABSORB              = 770;
    private static final int CHARGER_EQUALIZE            = 772;
    private static final int CHARGER_FLOAT               = 773;
    private static final int CHARGER_ABSORB_EXIT_PENDING = 786;

    private static final double MAX_SOLAR_WATTS             = 9200.0;
    private static final double MAX_EV_CHARGER_WATTS        = 7200.0;
    private static final double BATTERY_VOLTAGE_HIGH        = 57.2;
    private static final double BATTERY_VOLTAGE_LOW         = 52.0;
    // Watts; a small negative value is tolerated before we treat this as a real discharge
    private static final double BATTERY_DISCHARGE_LIMIT     = -175.0;
    // Watts; battery must be charging above this to justify ramping up further.
    // Below this (but still positive) we hold the current value — equilibrium found.
    private static final double BATTERY_HOLD_THRESHOLD_WATTS       = 200.0;
    // In float the charger only draws a trickle, so use a much smaller threshold.
    private static final double BATTERY_HOLD_THRESHOLD_FLOAT_WATTS = 20.0;
    private static final double MIN_SOC_FOR_EV_CHARGING     = 97.8;

    // How long to wait after first seeing negative amps before reacting (transient guard)
    private static final double DISCHARGE_DELAY_SECONDS     = 3 * 60.0;
    // How long to hold at 0 W after each ramp-to-zero event
    private static final double DISCHARGE_BACKOFF_SECONDS   = 10 * 60.0;
    // After this many backoffs, give up for the rest of the day
    private static final int    MAX_NUM_BACKOFFS             = 3;

    // Equilibrium control: after a change, wait for the EV and system to settle, then correct by
    // roughly the amount the battery is off, aiming to leave it slightly charging.
    private static final double SETTLE_SECONDS              = 10.0;
    private static final double BATTERY_SETPOINT_WATTS      = 125.0;
    // Step down below this. A full battery takes very little, so it only has to stay non-negative.
    private static final double BATTERY_MIN_WATTS           = 50.0;
    private static final double BATTERY_MIN_FULL_WATTS      = 0.0;
    private static final double MIN_STEP_WATTS              = 100.0;
    // In float the surplus can't be measured (PV is throttled), so probe upward in bigger steps
    private static final double MIN_STEP_UP_FLOAT_WATTS     = 250.0;
    private static final double MAX_STEP_UP_WATTS           = 1000.0;
    private static final double MAX_STEP_DOWN_WATTS         = 1500.0;
    // Fast ramp-down used when gated, backed off, above target or persistently discharging
    private static final double RAMP_DOWN_WATTS             = 500.0;
    private static final double RAMP_DOWN_INTERVAL_SECONDS  = 2.0;

    private static final DateTimeFormatter ZERO_REASON_TIME = DateTimeFormatter.ofPattern("MM/dd HH:mm");
    private static final String            NO_ZERO_REASON   = "none";

    // What the analyzer is doing, published as solarAnalyzer/state
    private enum State {
        RAMPING_UP,
        RAMPING_DOWN,
        AT_TARGET,
        HOLDING,
        GATED_CHARGER,
        GATED_VOLTAGE,
        DISCHARGE_DELAY,
        BACKOFF,
        GIVEN_UP_SOC,
        GIVEN_UP_BACKOFFS
    }

    private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.analyzer");

    // Published output
    private double currentAvailableSolar = 0.0;

    // Why the published output has its current value
    private State  state          = State.HOLDING;
    private String stateDetail    = "starting up";
    private String lastZeroReason = NO_ZERO_REASON;

    // State machine flags
    private boolean inDischargeDelay    = false;
    private boolean inDischargeBackoff  = false;
    private boolean givenUpForDay       = false;
    private boolean houseBatteryHitFullCharge = false;
    private int     numBackoffs         = 0;

    // Timing
    private Instant   dischargeDelayStart = Instant.MIN;
    private Instant   backoffStart        = Instant.MIN;
    private Instant   lastRampStepUp      = Instant.MIN;
    private Instant   lastRampStepDown    = Instant.MIN;
    private Instant   lastPeriodicLog     = Instant.MIN;
    private LocalDate lastResetDate       = LocalDate.now();

    // Previous state tracked for transition logging
    private boolean lastGateBlocked       = true;
    private boolean holdingAtEquilibrium  = false;

    private Map<String, MqttField>     fields;
    private Map<String, MqttTextField> textFields;
    private Map<String, MqttPayload>   comboxFields  = new HashMap<>();
    private Map<String, MqttPayload>   dashboxFields = new HashMap<>();

    public SolarAnalyzer() {
        populateFields();
    }

    public TimerTask getPollingTask(MqttDataProvider[] dataProviders) {
        return new TimerTask() {
            public void run() {
                for (MqttDataProvider provider : dataProviders) {
                    pullPayloadsFromProvider(provider);
                }
                checkMidnightReset();
                trackFullCharge();
                double previousAvailableSolar = currentAvailableSolar;
                calculateAvailableSolarPower();
                trackZeroReason(previousAvailableSolar);
                publishState();
                logPeriodicStatus();
            }
        };
    }

    // -------------------------------------------------------------------------
    // Core logic
    // -------------------------------------------------------------------------

    private void calculateAvailableSolarPower() {
        if (givenUpForDay) {
            currentAvailableSolar = 0.0;
            return;
        }

        // Gate: charger must be in an active charging state and battery voltage sufficient
        boolean chargerOk  = chargerAllowsEVCharging();
        boolean voltageOk  = getCurrentBatteryVoltage() >= voltageThreshold();
        if (!chargerOk || !voltageOk) {
            if (!chargerOk) {
                setState(State.GATED_CHARGER, String.format("charger status %d (%s)",
                        getChargerStatus(), chargerStatusName(getChargerStatus())));
            } else {
                setState(State.GATED_VOLTAGE, String.format("%.2f V, needs %.2f V",
                        getCurrentBatteryVoltage(), voltageThreshold()));
            }
            if (!lastGateBlocked) {
                lastGateBlocked = true;
                if (!chargerOk) {
                    logger.info(String.format("EV charging gated off - charger state: %s", chargerStatusName(getChargerStatus())));
                } else {
                    logger.info(String.format("EV charging gated off - battery voltage %.2fV below threshold %.2fV",
                            getCurrentBatteryVoltage(), voltageThreshold()));
                }
            }
            // Only reset the discharge delay when the charger state actually changed.
            // A voltage dip is a symptom of discharging — clearing the flag here would
            // restart the 3-minute transient guard every time the voltage briefly recovers.
            if (!chargerOk) {
                inDischargeDelay = false;
            }
            rampDown();
            return;
        }
        if (lastGateBlocked) {
            lastGateBlocked = false;
            holdingAtEquilibrium = false;
            logger.info(String.format("EV charging gate open - charger: %s, voltage: %.2fV",
                    chargerStatusName(getChargerStatus()), getCurrentBatteryVoltage()));
        }

        // Once the battery has been fully charged and then dropped back below the minimum
        // SOC, stop EV charging for the rest of the day (end-of-day / heavy cloud condition).
        if (houseBatteryHitFullCharge && getCurrentBatteryStateOfCharge() < MIN_SOC_FOR_EV_CHARGING) {
            logger.info("Battery SOC dropped below minimum after reaching full charge - giving up for the day");
            givenUpForDay = true;
            setState(State.GIVEN_UP_SOC, String.format("SOC %.0f%% below %.1f%% after full charge",
                    getCurrentBatteryStateOfCharge(), MIN_SOC_FOR_EV_CHARGING));
            rampDown();
            return;
        }

        // Check whether a previous backoff period has expired before evaluating amp state
        if (inDischargeBackoff) {
            if (secondsSince(backoffStart) >= DISCHARGE_BACKOFF_SECONDS) {
                logger.info("Discharge backoff period elapsed - resuming");
                inDischargeBackoff = false;
            } else {
                setState(State.BACKOFF, String.format("battery was discharging, backoff %d of %d, %.0f s left",
                        numBackoffs, MAX_NUM_BACKOFFS, DISCHARGE_BACKOFF_SECONDS - secondsSince(backoffStart)));
                rampDown();
                return;
            }
        }

        if (getCurrentBatteryPower() < BATTERY_DISCHARGE_LIMIT) {
            handleDischarging();
        } else {
            handleCharging();
        }
    }

    private void handleDischarging() {
        if (!inDischargeDelay) {
            // First time we've seen negative amps — start the transient guard timer
            logger.info("Battery discharging - starting discharge delay");
            inDischargeDelay = true;
            dischargeDelayStart = Instant.now();
            setState(State.DISCHARGE_DELAY, String.format("battery %.0f W", getCurrentBatteryPower()));
            return;
        }

        if (secondsSince(dischargeDelayStart) < DISCHARGE_DELAY_SECONDS) {
            // Still within the guard window. Trim the output once the discharge has outlasted a
            // short transient; the window only delays the full ramp to 0 and the backoff.
            setState(State.DISCHARGE_DELAY, String.format("battery %.0f W", getCurrentBatteryPower()));
            if (secondsSince(dischargeDelayStart) >= SETTLE_SECONDS && isSettled() && stepDown(getCurrentBatteryPower())) {
                logger.info(String.format("Battery discharging - stepping down to %.0f W", currentAvailableSolar));
            }
            return;
        }

        // Guard window elapsed and battery is still discharging — ramp down.
        // Do NOT reset inDischargeDelay here: keeping it true (with an already-elapsed
        // dischargeDelayStart) means subsequent ticks skip the guard window check and
        // keep ramping down every RAMP_DOWN_INTERVAL_SECONDS instead of restarting a
        // fresh 3-minute delay on each 500 W step.
        setState(State.RAMPING_DOWN, String.format("battery still discharging (%.0f W)", getCurrentBatteryPower()));
        if (rampDown()) {
            logger.info(String.format("Battery still discharging - ramping down to %.0f W", currentAvailableSolar));
        }

        if (currentAvailableSolar <= 0.0) {
            inDischargeDelay = false;
            enterBackoff();
        }
    }

    private void handleCharging() {
        // Amps are positive — if we were in a transient discharge event, cancel the delay
        if (inDischargeDelay) {
            logger.info("Battery amps recovered during discharge delay - cancelling delay");
            inDischargeDelay = false;
        }

        double target         = computeTargetSolar();
        double batteryPower   = getCurrentBatteryPower();
        double holdThreshold  = getChargerStatus() == CHARGER_FLOAT
                                    ? BATTERY_HOLD_THRESHOLD_FLOAT_WATTS
                                    : BATTERY_HOLD_THRESHOLD_WATTS;

        if (currentAvailableSolar > target) {
            // We're above the computed target regardless of battery state — ramp down
            setState(State.RAMPING_DOWN, String.format("above target of %.0f W", target));
            if (rampDown()) {
                holdingAtEquilibrium = false;
                logger.info(String.format("Ramping down to match target - %.0f W (target %.0f W)", currentAvailableSolar, target));
            }
        } else if (batteryPower < minBatteryPower()) {
            // Battery is not charging enough (but above BATTERY_DISCHARGE_LIMIT) — correct down
            if (currentAvailableSolar > 0.0) {
                setState(State.RAMPING_DOWN, String.format("battery low (%.0f W)", batteryPower));
            } else {
                setState(State.HOLDING, holdDetail(batteryPower, holdThreshold));
            }
            if (isSettled() && stepDown(batteryPower)) {
                holdingAtEquilibrium = false;
                logger.info(String.format("Battery low (%.0f W) - stepping down to %.0f W", batteryPower, currentAvailableSolar));
            }
        } else if (batteryPower >= holdThreshold) {
            // Battery is charging strongly — there is headroom to offer more to the EV
            if (holdingAtEquilibrium) {
                logger.info(String.format("Battery surplus restored (%.0f W) - resuming ramp up", batteryPower));
                holdingAtEquilibrium = false;
            }
            if (currentAvailableSolar < target) {
                setState(State.RAMPING_UP, String.format("battery %.0f W, target %.0f W", batteryPower, target));
            } else {
                setState(State.AT_TARGET, String.format("target %.0f W", target));
            }
            if (currentAvailableSolar < target && isSettled()) {
                stepUp(target, batteryPower);
                logger.info(String.format("Ramping up available solar to %.0f W (target %.0f W, battery %.0f W)", currentAvailableSolar, target, batteryPower));
            }
        } else {
            // Battery is barely positive — hold current value, we are at equilibrium
            setState(State.HOLDING, holdDetail(batteryPower, holdThreshold));
            if (!holdingAtEquilibrium) {
                logger.info(String.format("Holding at equilibrium: %.0f W (battery only %.0f W surplus)", currentAvailableSolar, batteryPower));
                holdingAtEquilibrium = true;
            }
        }
    }

    /**
     * Target available solar = MAX_SOLAR − houseLoad (excluding EV charger).
     *
     * Energy balance: pvPower = houseLoad(excl EV) + evPower + batteryPower
     *   => houseLoad(excl EV) = pvPower − evPower − batteryPower
     *   => target = MAX_SOLAR − (pvPower − evPower − batteryPower)
     *
     * If the result is more than the system can actually produce, the feedback
     * loop (negative battery amps → ramp down) corrects it automatically.
     */
    private double computeTargetSolar() {
        double houseLoad = getCurrentTotalPowerFromSolar()
                - getEVChargerPower()
                - getCurrentBatteryPower();
        // Take out some or all of the power going to the battery so that if we are in bulk
        // the battery will continue to charge at a decent rate
        double target = MAX_SOLAR_WATTS - houseLoad - getCurrentBatteryPowerBasedOnChargerState();
        return Math.max(0.0, Math.min(MAX_EV_CHARGER_WATTS, target));
    }

    /** True once the last change in either direction has had time to take effect. */
    private boolean isSettled() {
        return secondsSince(lastRampStepUp) >= SETTLE_SECONDS
            && secondsSince(lastRampStepDown) >= SETTLE_SECONDS;
    }

    private double minBatteryPower() {
        boolean full = getChargerStatus() == CHARGER_FLOAT
                || getCurrentBatteryStateOfCharge() >= MIN_SOC_FOR_EV_CHARGING;
        return full ? BATTERY_MIN_FULL_WATTS : BATTERY_MIN_WATTS;
    }

    /** Steps toward {@code target} by about the battery's surplus over the setpoint. */
    private void stepUp(double target, double batteryPower) {
        double minStep = getChargerStatus() == CHARGER_FLOAT ? MIN_STEP_UP_FLOAT_WATTS : MIN_STEP_WATTS;
        double step    = Math.max(minStep, Math.min(MAX_STEP_UP_WATTS, batteryPower - BATTERY_SETPOINT_WATTS));
        currentAvailableSolar = Math.min(target, Math.min(MAX_EV_CHARGER_WATTS, currentAvailableSolar + step));
        lastRampStepUp = Instant.now();
    }

    /** Steps down by about the battery's shortfall from the setpoint. */
    private boolean stepDown(double batteryPower) {
        if (currentAvailableSolar <= 0.0) return false;
        // If the EV is drawing less than offered, cut from what it draws or the step has no effect
        double evPower = getEVChargerPower();
        double base    = evPower >= 500.0 ? Math.min(currentAvailableSolar, evPower) : currentAvailableSolar;
        double step    = Math.max(MIN_STEP_WATTS, Math.min(MAX_STEP_DOWN_WATTS, BATTERY_SETPOINT_WATTS - batteryPower));
        currentAvailableSolar = Math.max(0.0, base - step);
        lastRampStepDown = Instant.now();
        return true;
    }

    /** Steps down by RAMP_DOWN_WATTS toward 0, rate-limited to RAMP_DOWN_INTERVAL_SECONDS. */
    private boolean rampDown() {
        if (currentAvailableSolar <= 0.0) return false;
        if (secondsSince(lastRampStepDown) < RAMP_DOWN_INTERVAL_SECONDS) return false;
        currentAvailableSolar = Math.max(0.0, currentAvailableSolar - RAMP_DOWN_WATTS);
        lastRampStepDown = Instant.now();
        return true;
    }

    private void enterBackoff() {
        numBackoffs++;
        if (numBackoffs >= MAX_NUM_BACKOFFS) {
            logger.info(String.format("Max backoffs (%d) reached - giving up for the day", MAX_NUM_BACKOFFS));
            givenUpForDay = true;
            setState(State.GIVEN_UP_BACKOFFS, String.format("battery discharged %d times today", numBackoffs));
        } else {
            logger.info(String.format("Entering discharge backoff #%d of %d", numBackoffs, MAX_NUM_BACKOFFS));
            inDischargeBackoff = true;
            backoffStart = Instant.now();
            setState(State.BACKOFF, String.format("battery was discharging, backoff %d of %d, %.0f s left",
                    numBackoffs, MAX_NUM_BACKOFFS, DISCHARGE_BACKOFF_SECONDS));
        }
    }

    // -------------------------------------------------------------------------
    // State reporting
    // -------------------------------------------------------------------------

    private void setState(State newState, String detail) {
        state       = newState;
        stateDetail = detail;
    }

    private String holdDetail(double batteryPower, double holdThreshold) {
        return String.format("battery %.0f W, needs %.0f W to ramp up", batteryPower, holdThreshold);
    }

    /** Remembers what took the output to 0, since the state can move on while it stays there. */
    private void trackZeroReason(double previousAvailableSolar) {
        if (previousAvailableSolar <= 0.0 || currentAvailableSolar > 0.0) return;
        lastZeroReason = String.format("%s %s: %s", LocalDateTime.now().format(ZERO_REASON_TIME), state, stateDetail);
    }

    // -------------------------------------------------------------------------
    // Daily reset
    // -------------------------------------------------------------------------

    private void checkMidnightReset() {
        LocalDate today = LocalDate.now();
        if (today.equals(lastResetDate)) return;

        logger.info("Midnight - resetting all solar analyzer state");
        currentAvailableSolar     = 0.0;
        lastZeroReason            = NO_ZERO_REASON;
        inDischargeDelay          = false;
        inDischargeBackoff        = false;
        givenUpForDay             = false;
        houseBatteryHitFullCharge = false;
        numBackoffs               = 0;
        dischargeDelayStart       = Instant.MIN;
        backoffStart              = Instant.MIN;
        lastRampStepUp            = Instant.MIN;
        lastRampStepDown          = Instant.MIN;
        lastPeriodicLog           = Instant.MIN;
        lastGateBlocked           = true;
        holdingAtEquilibrium      = false;
        lastResetDate             = today;
    }

    private void trackFullCharge() {
        if (!houseBatteryHitFullCharge && getCurrentBatteryStateOfCharge() >= MIN_SOC_FOR_EV_CHARGING) {
            logger.info("Battery reached full charge");
            houseBatteryHitFullCharge = true;
        }
    }

    private void logPeriodicStatus() {
        if (secondsSince(lastPeriodicLog) < 60.0) return;
        lastPeriodicLog = Instant.now();
        logger.log(Level.INFO,
            "Status: PV={0}W | Battery={1}V / {2}A / {3}% SOC | EV={4}W | Target={5}W | Available={6}W | Charger={7} | {8}",
            new Object[]{
                String.format("%.0f", getCurrentTotalPowerFromSolar()),
                String.format("%.1f", getCurrentBatteryVoltage()),
                String.format("%.1f", getCurrentBatteryCurrent()),
                String.format("%.1f", getCurrentBatteryStateOfCharge()),
                String.format("%.0f", getEVChargerPower()),
                String.format("%.0f", computeTargetSolar()),
                String.format("%.0f", currentAvailableSolar),
                chargerStatusName(getChargerStatus()),
                givenUpForDay       ? "GIVEN_UP"
                    : inDischargeBackoff ? "BACKOFF_" + numBackoffs
                    : inDischargeDelay   ? "DISCHARGE_DELAY"
                    : "NORMAL"
            });
    }

    private String chargerStatusName(int status) {
        switch (status) {
            case CHARGER_BULK:                return "Bulk";
            case CHARGER_ABSORB:              return "Absorb";
            case CHARGER_FLOAT:               return "Float";
            case CHARGER_ABSORB_EXIT_PENDING: return "Absorb Exit Pending";
            case CHARGER_EQUALIZE:            return "Equalize";
            case CHARGER_NOT_CHARGING:        return "Not Charging";
            default:                          return "Unknown(" + status + ")";
        }
    }

    // -------------------------------------------------------------------------
    // Gate conditions
    // -------------------------------------------------------------------------

    private boolean chargerAllowsEVCharging() {
        int status = getChargerStatus();
        return status == CHARGER_BULK
            || status == CHARGER_ABSORB
            || status == CHARGER_ABSORB_EXIT_PENDING
            || status == CHARGER_FLOAT
            || status == CHARGER_EQUALIZE;
    }

    private double voltageThreshold() {
        int status = getChargerStatus();
        // While the EV charger is already drawing power, accept a lower voltage
        // threshold so we don't cut it off unnecessarily.
        if (getEVChargerPower() >= 500.0) {
            return BATTERY_VOLTAGE_LOW;
        }
        if (status == CHARGER_FLOAT || status == CHARGER_NOT_CHARGING) {
            return BATTERY_VOLTAGE_LOW;
        }
        return BATTERY_VOLTAGE_HIGH;
    }

    // -------------------------------------------------------------------------
    // Device data accessors
    // -------------------------------------------------------------------------

    private int getChargerStatus() {
        MqttPayload f = comboxFields.get("Charger Status");
        return f != null ? f.getRawMessageAsInt() : 0;
    }

    private double getCurrentBatteryVoltage() {
        MqttPayload f = comboxFields.get("Output DC Voltage");
        return f != null ? f.getRawMessageAsDouble() : 0.0;
    }

    private double getCurrentBatteryCurrent() {
        MqttPayload f = comboxFields.get("Battery Bank 1 Current");
        return f != null ? f.getRawMessageAsDouble() : 0.0;
    }

    private double getCurrentBatteryPower() {
        return getCurrentBatteryCurrent() * getCurrentBatteryVoltage();
    }

    private double getCurrentBatteryPowerBasedOnChargerState() {
        double currentBatteryPower = getCurrentBatteryPower();
        int status = getChargerStatus();

        if (status == CHARGER_BULK) {
            return currentBatteryPower/2;
        }
        return currentBatteryPower;
    }

    private double getCurrentBatteryStateOfCharge() {
        MqttPayload f = comboxFields.get("Battery Bank 1 SOC");
        return f != null ? f.getRawMessageAsDouble() : 0.0;
    }

    private double getCurrentTotalPowerFromSolar() {
        MqttPayload f = comboxFields.get("PV Total Power");
        return f != null ? f.getRawMessageAsDouble() : 0.0;
    }

    private double getEVChargerPower() {
        MqttPayload f = dashboxFields.get("evCharger");
        return f != null ? f.getRawMessageAsDouble() : 0.0;
    }

    // -------------------------------------------------------------------------
    // Infrastructure
    // -------------------------------------------------------------------------

    private void publishState() {
        setField("availableSolarPower",          currentAvailableSolar);
        setField("inDischargeDelay",             inDischargeDelay          ? 1.0 : 0.0);
        setField("inDischargeBackoff",           inDischargeBackoff         ? 1.0 : 0.0);
        setField("numberOfBackoffs",             numBackoffs);
        setField("houseBatteryHitFullCharge",    houseBatteryHitFullCharge  ? 1.0 : 0.0);
        setField("givenUpForDay",                givenUpForDay              ? 1.0 : 0.0);
        setField("targetSolar",                  computeTargetSolar());
        setTextField("state",                    state.name());
        setTextField("stateDetail",              stateDetail);
        setTextField("lastZeroReason",           lastZeroReason);
    }

    private void setField(String name, double value) {
        MqttField f = fields.get(name);
        if (f != null) f.setData(value);
    }

    private void setTextField(String name, String value) {
        MqttTextField f = textFields.get(name);
        if (f != null) f.setData(value);
    }

    private void populateFields() {
        fields = new HashMap<>();
        addField("availableSolarPower",       "solarAnalyzer/availableSolarPower");
        addField("inDischargeDelay",          "solarAnalyzer/inDischargeDelay");
        addField("inDischargeBackoff",        "solarAnalyzer/inDischargeBackoff");
        addField("numberOfBackoffs",          "solarAnalyzer/numberOfBackoffs");
        addField("houseBatteryHitFullCharge", "solarAnalyzer/houseBatteryHitFullCharge");
        addField("givenUpForDay",             "solarAnalyzer/givenUpForDay");
        addField("targetSolar",               "solarAnalyzer/targetSolar");

        textFields = new HashMap<>();
        addTextField("state",                 "solarAnalyzer/state",          state.name());
        addTextField("stateDetail",           "solarAnalyzer/stateDetail",    stateDetail);
        addTextField("lastZeroReason",        "solarAnalyzer/lastZeroReason", lastZeroReason);
    }

    private void addField(String name, String topic) {
        fields.put(name, new MqttField(name, topic, true));
    }

    private void addTextField(String name, String topic, String initialValue) {
        MqttTextField f = new MqttTextField(name, topic, true);
        f.setData(initialValue);
        textFields.put(name, f);
    }

    private void pullPayloadsFromProvider(MqttDataProvider provider) {
        Map<String, MqttPayload> map = new HashMap<>();
        for (MqttPayload p : provider.getPayloads()) {
            map.put(p.getName(), p);
        }
        if (provider instanceof ComboxDevice)  comboxFields  = map;
        if (provider instanceof BrultechDevice) dashboxFields = map;
    }

    private static double secondsSince(Instant t) {
        return Duration.between(t, Instant.now()).toSeconds();
    }

    @Override
    public MqttPayload[] getPayloads() {
        List<MqttPayload> payloads = new ArrayList<>(fields.values());
        payloads.addAll(textFields.values());
        return payloads.toArray(new MqttPayload[0]);
    }
}
