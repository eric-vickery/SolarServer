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

    // Spare the EV charger's contactor. A run that ends on the battery sooner than this is a failed try.
    // One failure waits the normal restart delay, more wait longer, and late in the day they end it
    private static final double SHORT_RUN_SECONDS           = 30 * 60.0;
    private static final double FAILED_RETRY_WAIT_SECONDS   = 30 * 60.0;
    private static final double RETRY_CONFIRM_SECONDS       = 5 * 60.0;
    private static final int    MAX_FAILED_TRIES_WHEN_LATE  = 3;
    private static final int    MAX_STARTS_PER_DAY          = 8;
    private static final Duration LATE_BEFORE_SUNSET        = Duration.ofHours(2);
    // How long the battery may run short at the minimum output before turning off
    private static final double MIN_OUTPUT_SHORT_SECONDS    = 60.0;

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
    // Fast ramp-down used when blocked, given up or persistently discharging
    private static final double RAMP_DOWN_WATTS             = 500.0;
    private static final double RAMP_DOWN_INTERVAL_SECONDS  = 2.0;

    // OpenEVSE behavior. It needs about 6 A to start, so offer at least this much or nothing
    private static final double MIN_OUTPUT_WATTS            = 2000.0;
    private static final double EV_DRAWING_WATTS            = 500.0;
    // The EV has caught up once it draws within this much of what is offered
    private static final double EV_CAUGHT_UP_MARGIN_WATTS   = 750.0;
    // and stays there this long
    private static final double EV_CAUGHT_UP_SECONDS        = 3.0;
    // After turning off, stay off this long so the charger isn't cycled
    private static final double RESTART_DELAY_SECONDS       = 5 * 60.0;
    // How long a surplus must last before starting, or before raising again after equilibrium
    private static final double SURPLUS_CONFIRM_SECONDS     = 30.0;

    // Outside Float the EV must not pull the battery below BATTERY_VOLTAGE_HIGH. Ignore dips shorter
    // than the delay, turn off only if still low at the minimum output, and after cutting back don't
    // raise until the voltage has stayed up for the recovery time
    private static final double VOLTAGE_LOW_DELAY_SECONDS   = 20.0;
    private static final double VOLTAGE_LOW_OFF_SECONDS     = 3 * 60.0;
    private static final double VOLTAGE_RECOVERY_SECONDS    = 90.0;
    private static final double VOLTAGE_STEP_DOWN_WATTS     = 500.0;

    // A raise that pulls the voltage under the floor has found the ceiling. Near that level use
    // smaller steps, and once the smallest has failed too, wait longer before each further try.
    // The smallest step is about 1 A at the EV, the finest change the charger can make
    private static final double FIRST_RETRY_STEP_WATTS      = 500.0;
    private static final double SMALL_RETRY_STEP_WATTS      = 250.0;
    private static final double NEAR_CEILING_WATTS          = 1000.0;
    private static final double RAISE_BLAME_SECONDS         = 2 * 60.0;
    private static final double MAX_RECOVERY_SECONDS        = 10 * 60.0;
    private static final double FORGET_CEILING_SECONDS      = 20 * 60.0;

    // A full Combox poll takes several seconds. Hold the output once the data is older than the
    // first limit, and stop offering anything once it is older than the second
    private static final double COMBOX_STALE_SECONDS        = 20.0;
    private static final double COMBOX_LOST_SECONDS         = 60.0;

    private static final DateTimeFormatter ZERO_REASON_TIME = DateTimeFormatter.ofPattern("MM/dd HH:mm");
    private static final String            NO_ZERO_REASON   = "none";

    // What the analyzer is doing, published as solarAnalyzer/state
    private enum State {
        RAMPING_UP,
        RAMPING_DOWN,
        AT_MAXIMUM,
        HOLDING,
        WAITING_FOR_SURPLUS,
        WAITING_FOR_EV,
        LIMITED_BY_BATTERY_VOLTAGE,
        CONFIRMING_SURPLUS,
        RESTART_DELAY,
        STALE_COMBOX_DATA,
        NO_COMBOX_DATA,
        BLOCKED_CHARGER_STATUS,
        BLOCKED_BATTERY_VOLTAGE_LOW,
        DISCHARGE_DELAY,
        GIVEN_UP_SOC,
        GIVEN_UP_RETRIES,
        GIVEN_UP_MAX_STARTS
    }

    private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.analyzer");

    // Published output
    private double currentAvailableSolar = 0.0;

    // Why the published output has its current value
    private State  state          = State.WAITING_FOR_SURPLUS;
    private String stateDetail    = "starting up";
    private String lastZeroReason = NO_ZERO_REASON;

    // State machine flags
    private boolean inDischargeDelay    = false;
    private boolean givenUpForDay       = false;
    private boolean houseBatteryHitFullCharge = false;
    private int     failedTries         = 0;
    private int     startsToday         = 0;

    // Timing
    private Instant   dischargeDelayStart = Instant.MIN;
    private Instant   runStarted          = Instant.MIN;
    private Instant   shortAtMinSince     = Instant.MIN;
    private Instant   lastRampStepUp      = Instant.MIN;
    private Instant   lastRampStepDown    = Instant.MIN;
    private Instant   lastPeriodicLog     = Instant.MIN;
    private LocalDate lastResetDate       = LocalDate.now();
    private Instant   lastTurnedOff       = Instant.MIN;
    private Instant   surplusSince        = Instant.MIN;
    private Instant   evCaughtUpSince     = Instant.MIN;
    private Instant   belowFloorSince     = Instant.MIN;
    private Instant   lastVoltageLimited  = Instant.MIN;

    // Raises that dragged the voltage under the floor, and the offer that last did so
    private int       raiseFailures       = 0;
    private double    failedOffer         = 0.0;
    private Instant   lastRaiseFailure    = Instant.MIN;
    private Instant   lastBlamedRaise     = Instant.MIN;

    private double    comboxDataAge       = 0.0;

    // Previous state tracked for transition logging
    private boolean lastBlocked           = true;
    private boolean holdingAtEquilibrium  = false;

    // Set once the output has found its ceiling; further raises then need a lasting surplus
    private boolean reachedEquilibrium    = false;

    private Map<String, MqttField>     fields;
    private Map<String, MqttTextField> textFields;
    private Map<String, MqttPayload>   comboxFields  = new HashMap<>();
    private Map<String, MqttPayload>   dashboxFields = new HashMap<>();

    private final SunsetCalculator sunsetCalculator = SunsetCalculator.fromEnvironment();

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
                trackEVCharger();
                trackVoltageFloor();
                trackBatteryShort();
                double previousAvailableSolar = currentAvailableSolar;
                calculateAvailableSolarPower();
                applyMinimumOutput(previousAvailableSolar);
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

        if (comboxDataAge >= COMBOX_LOST_SECONDS) {
            if (state != State.NO_COMBOX_DATA) {
                logger.warning("No current Combox data - not offering any solar");
            }
            currentAvailableSolar = 0.0;
            inDischargeDelay      = false;
            surplusSince          = Instant.MIN;
            setState(State.NO_COMBOX_DATA, String.format("no good Combox read for %.0f s or more", COMBOX_LOST_SECONDS));
            return;
        }
        if (comboxDataAge >= COMBOX_STALE_SECONDS) {
            // Don't keep stepping on readings that aren't changing
            surplusSince = Instant.MIN;
            setState(State.STALE_COMBOX_DATA, String.format("Combox data is %.0f s old", comboxDataAge));
            return;
        }

        if (currentAvailableSolar <= 0.0 && isOutOfTries()) {
            givenUpForDay = true;
            return;
        }

        // Block unless the charger is in an active charging state and the battery voltage is high enough
        boolean chargerOk  = chargerAllowsEVCharging();
        boolean voltageOk  = getCurrentBatteryVoltage() >= voltageThreshold();
        if (!chargerOk || !voltageOk) {
            surplusSince = Instant.MIN;
            if (!chargerOk) {
                setState(State.BLOCKED_CHARGER_STATUS, String.format("charger is %2$s (%1$d), needs to be Bulk, Absorb, Float or Equalize",
                        getChargerStatus(), chargerStatusName(getChargerStatus())));
            } else {
                setState(State.BLOCKED_BATTERY_VOLTAGE_LOW, String.format("battery %.2f V is below the %.2f V minimum",
                        getCurrentBatteryVoltage(), voltageThreshold()));
            }
            if (!lastBlocked) {
                lastBlocked = true;
                if (!chargerOk) {
                    logger.info(String.format("Solar to EV blocked - charger is %s, not in a charging state", chargerStatusName(getChargerStatus())));
                } else {
                    logger.info(String.format("Solar to EV blocked - battery voltage %.2f V is below the %.2f V minimum",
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
        if (lastBlocked) {
            lastBlocked = false;
            holdingAtEquilibrium = false;
            logger.info(String.format("Solar to EV no longer blocked - charger is %s, battery %.2f V",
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

        if (currentAvailableSolar > 0.0 && getCurrentBatteryPower() < BATTERY_DISCHARGE_LIMIT) {
            handleDischarging();
        } else {
            handleCharging();
        }
    }

    private void handleDischarging() {
        surplusSince = Instant.MIN;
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
            // short transient; the window only delays the full ramp to 0.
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
    }

    private void handleCharging() {
        // Not discharging with the output on — if we were in a transient discharge event, cancel the delay
        if (inDischargeDelay) {
            logger.info("Battery amps recovered during discharge delay - cancelling delay");
            inDischargeDelay = false;
        }

        double batteryPower   = getCurrentBatteryPower();
        double holdThreshold  = getChargerStatus() == CHARGER_FLOAT
                                    ? BATTERY_HOLD_THRESHOLD_FLOAT_WATTS
                                    : BATTERY_HOLD_THRESHOLD_WATTS;

        if (currentAvailableSolar <= 0.0) {
            considerStarting(batteryPower, holdThreshold);
        } else if (batteryPower < minBatteryPower()) {
            // Battery is not charging enough (but above BATTERY_DISCHARGE_LIMIT) — correct down
            surplusSince = Instant.MIN;
            setState(State.RAMPING_DOWN, String.format("battery low (%.0f W)", batteryPower));
            if (isSettled() && stepDown(batteryPower)) {
                holdingAtEquilibrium = false;
                logger.info(String.format("Battery low (%.0f W) - stepping down to %.0f W", batteryPower, currentAvailableSolar));
            }
        } else if (!belowFloorSince.equals(Instant.MIN)) {
            limitForVoltage();
        } else if (secondsSince(lastVoltageLimited) < voltageRecoverySeconds()) {
            surplusSince = Instant.MIN;
            setState(State.LIMITED_BY_BATTERY_VOLTAGE, String.format("battery voltage recovered, waiting %.0f s before raising",
                    voltageRecoverySeconds() - secondsSince(lastVoltageLimited)));
        } else if (batteryPower >= holdThreshold) {
            // Battery is charging strongly — there is headroom to offer more to the EV
            if (holdingAtEquilibrium) {
                logger.info(String.format("Battery surplus restored (%.0f W) - resuming ramp up", batteryPower));
                holdingAtEquilibrium = false;
            }
            raiseIfReady(batteryPower);
        } else {
            // Battery is barely positive — hold current value, we are at equilibrium
            surplusSince       = Instant.MIN;
            reachedEquilibrium = true;
            setState(State.HOLDING, holdDetail(batteryPower, holdThreshold));
            if (!holdingAtEquilibrium) {
                logger.info(String.format("Holding at equilibrium: %.0f W (battery only %.0f W surplus)", currentAvailableSolar, batteryPower));
                holdingAtEquilibrium = true;
            }
        }
    }

    /** Output is off: offer the minimum once there has been enough surplus for long enough. */
    private void considerStarting(double batteryPower, double holdThreshold) {
        double offFor = secondsSince(lastTurnedOff);
        if (offFor < restartWaitSeconds()) {
            surplusSince = Instant.MIN;
            setState(State.RESTART_DELAY, String.format("%.0f s left, %d failed tries in a row",
                    restartWaitSeconds() - offFor, failedTries));
            return;
        }

        // In bulk the battery takes all the surplus, so it has to cover the whole minimum. Otherwise
        // PV is throttled and the surplus can't be measured, so any real charging is worth a try.
        double needed = getChargerStatus() == CHARGER_BULK
                            ? MIN_OUTPUT_WATTS + BATTERY_SETPOINT_WATTS
                            : holdThreshold;
        // The block allows a lower voltage while the EV is drawing, but don't start below the floor
        if (isBelowVoltageFloor()) {
            surplusSince = Instant.MIN;
            setState(State.WAITING_FOR_SURPLUS, String.format("off: battery %.2f V is below the %.2f V needed to start",
                    getCurrentBatteryVoltage(), BATTERY_VOLTAGE_HIGH));
        } else if (batteryPower < needed) {
            surplusSince = Instant.MIN;
            setState(State.WAITING_FOR_SURPLUS, String.format("off: battery %.0f W (needs %.0f W)", batteryPower, needed));
        } else if (!isSurplusConfirmed(failedTries > 0 ? RETRY_CONFIRM_SECONDS : SURPLUS_CONFIRM_SECONDS)) {
            setState(State.CONFIRMING_SURPLUS, String.format("battery %.0f W, starting if it lasts", batteryPower));
        } else {
            currentAvailableSolar = MIN_OUTPUT_WATTS;
            lastRampStepUp        = Instant.now();
            surplusSince          = Instant.MIN;
            runStarted            = Instant.now();
            startsToday++;
            setState(State.RAMPING_UP, String.format("starting at %.0f W", MIN_OUTPUT_WATTS));
            logger.info(String.format("Starting available solar at %.0f W (battery %.0f W), start %d of %d today",
                    currentAvailableSolar, batteryPower, startsToday, MAX_STARTS_PER_DAY));
        }
    }

    /** The voltage is under the floor: hold through short dips, then cut back toward the minimum and off. */
    private void limitForVoltage() {
        surplusSince = Instant.MIN;
        setState(State.LIMITED_BY_BATTERY_VOLTAGE, String.format("battery %.2f V is below %.2f V, not raising",
                getCurrentBatteryVoltage(), BATTERY_VOLTAGE_HIGH));
        double lowFor = secondsSince(belowFloorSince);
        if (lowFor < VOLTAGE_LOW_DELAY_SECONDS) return;

        lastVoltageLimited = Instant.now();
        reachedEquilibrium = true;
        if (!isSettled()) return;

        // If a raise caused this, take back only about that much. Any further cut is full size
        double cut = blameRecentRaise() ? retryStep() : VOLTAGE_STEP_DOWN_WATTS;

        if (currentAvailableSolar > MIN_OUTPUT_WATTS) {
            currentAvailableSolar = Math.max(MIN_OUTPUT_WATTS, stepDownBase() - cut);
        } else if (lowFor >= VOLTAGE_LOW_OFF_SECONDS) {
            currentAvailableSolar = 0.0;
        } else {
            return;
        }
        lastRampStepDown     = Instant.now();
        holdingAtEquilibrium = false;
        logger.info(String.format("Battery voltage %.2f V is below %.2f V - reducing available solar to %.0f W",
                getCurrentBatteryVoltage(), BATTERY_VOLTAGE_HIGH, currentAvailableSolar));
    }

    /** Counts a raise against the ceiling, once, if the voltage fell soon after it. */
    private boolean blameRecentRaise() {
        if (lastRampStepUp.equals(lastBlamedRaise) || secondsSince(lastRampStepUp) >= RAISE_BLAME_SECONDS) {
            return false;
        }
        lastBlamedRaise  = lastRampStepUp;
        lastRaiseFailure = Instant.now();
        failedOffer      = currentAvailableSolar;
        raiseFailures++;
        return true;
    }

    private double retryStep() {
        return raiseFailures <= 1 ? FIRST_RETRY_STEP_WATTS : SMALL_RETRY_STEP_WATTS;
    }

    /** Largest raise to try: full size unless close to an offer that recently failed. */
    private double maxStepUp() {
        boolean nearCeiling = raiseFailures > 0 && currentAvailableSolar >= failedOffer - NEAR_CEILING_WATTS;
        return nearCeiling ? retryStep() : MAX_STEP_UP_WATTS;
    }

    /** Doubles with each failure after the second. */
    private double voltageRecoverySeconds() {
        double wait = VOLTAGE_RECOVERY_SECONDS * Math.pow(2, Math.max(0, raiseFailures - 2));
        return Math.min(MAX_RECOVERY_SECONDS, wait);
    }

    private boolean isBelowVoltageFloor() {
        return getChargerStatus() != CHARGER_FLOAT && getCurrentBatteryVoltage() < BATTERY_VOLTAGE_HIGH;
    }

    private void trackVoltageFloor() {
        // The floor doesn't apply in Float, so don't carry a recovery wait into it
        if (getChargerStatus() == CHARGER_FLOAT) {
            lastVoltageLimited = Instant.MIN;
            raiseFailures      = 0;
        }
        // Sun and load change, so an old ceiling says nothing about now
        if (raiseFailures > 0 && secondsSince(lastRaiseFailure) >= FORGET_CEILING_SECONDS) {
            raiseFailures = 0;
        }
        if (currentAvailableSolar <= 0.0 || !isBelowVoltageFloor()) {
            belowFloorSince = Instant.MIN;
        } else if (belowFloorSince.equals(Instant.MIN)) {
            belowFloorSince = Instant.now();
        }
    }

    /** There is surplus: raise the output, but only once the EV has caught up with the last offer. */
    private void raiseIfReady(double batteryPower) {
        if (currentAvailableSolar >= MAX_EV_CHARGER_WATTS) {
            setState(State.AT_MAXIMUM, String.format("EV charger maximum of %.0f W", MAX_EV_CHARGER_WATTS));
        } else if (evCaughtUpSince.equals(Instant.MIN) || secondsSince(evCaughtUpSince) < EV_CAUGHT_UP_SECONDS) {
            surplusSince = Instant.MIN;
            setState(State.WAITING_FOR_EV, String.format("EV drawing %.0f W of %.0f W", getEVChargerPower(), currentAvailableSolar));
        } else if (reachedEquilibrium && !isSurplusConfirmed(SURPLUS_CONFIRM_SECONDS)) {
            setState(State.CONFIRMING_SURPLUS, String.format("battery %.0f W, raising if it lasts", batteryPower));
        } else {
            setState(State.RAMPING_UP, String.format("battery %.0f W", batteryPower));
            if (isSettled()) {
                stepUp(batteryPower);
                surplusSince = Instant.MIN;
                logger.info(String.format("Ramping up available solar to %.0f W (battery %.0f W)", currentAvailableSolar, batteryPower));
            }
        }
    }

    /** Call only while the surplus is present; anything that interrupts it resets surplusSince. */
    private boolean isSurplusConfirmed(double seconds) {
        if (surplusSince.equals(Instant.MIN)) surplusSince = Instant.now();
        return secondsSince(surplusSince) >= seconds;
    }

    private void trackEVCharger() {
        double evPower = getEVChargerPower();

        if (evPower < EV_DRAWING_WATTS || evPower < currentAvailableSolar - EV_CAUGHT_UP_MARGIN_WATTS) {
            evCaughtUpSince = Instant.MIN;
        } else if (evCaughtUpSince.equals(Instant.MIN)) {
            evCaughtUpSince = Instant.now();
        }
    }

    /** Turns the output off if it has fallen below what the charger can use. */
    private void applyMinimumOutput(double previousAvailableSolar) {
        if (currentAvailableSolar > 0.0 && currentAvailableSolar < MIN_OUTPUT_WATTS) {
            logger.info(String.format("Available solar below %.0f W - turning off", MIN_OUTPUT_WATTS));
            currentAvailableSolar = 0.0;
        }
        // A run that has lasted clears the earlier failures
        if (previousAvailableSolar > 0.0 && secondsSince(runStarted) >= SHORT_RUN_SECONDS) {
            failedTries = 0;
        }
        if (previousAvailableSolar > 0.0 && currentAvailableSolar <= 0.0) {
            lastTurnedOff      = Instant.now();
            reachedEquilibrium = false;
            inDischargeDelay   = false;
            if (endedOnBattery() && secondsSince(runStarted) < SHORT_RUN_SECONDS) {
                failedTries++;
                logger.info(String.format("Turned off after a short run - %d failed tries in a row", failedTries));
            }
        }
    }

    /** True if the state that turned the output off was a shortage of battery power or voltage. */
    private boolean endedOnBattery() {
        return state == State.DISCHARGE_DELAY
            || state == State.RAMPING_DOWN
            || state == State.LIMITED_BY_BATTERY_VOLTAGE
            || state == State.BLOCKED_BATTERY_VOLTAGE_LOW;
    }

    private double restartWaitSeconds() {
        return failedTries >= 2 ? FAILED_RETRY_WAIT_SECONDS : RESTART_DELAY_SECONDS;
    }

    private boolean isLateInDay() {
        return sunsetCalculator.sunset(LocalDate.now())
                .map(sunset -> Instant.now().isAfter(sunset.minus(LATE_BEFORE_SUNSET)))
                .orElse(false);
    }

    /** Call only while off. Says so, and why, once there is to be no further start today. */
    private boolean isOutOfTries() {
        if (startsToday >= MAX_STARTS_PER_DAY) {
            logger.info(String.format("%d starts today - giving up for the day", startsToday));
            setState(State.GIVEN_UP_MAX_STARTS, String.format("started %d times today", startsToday));
            return true;
        }
        if (failedTries >= MAX_FAILED_TRIES_WHEN_LATE && isLateInDay()) {
            logger.info(String.format("%d failed tries late in the day - giving up for the day", failedTries));
            setState(State.GIVEN_UP_RETRIES, String.format("%d failed tries in a row, late in the day", failedTries));
            return true;
        }
        return false;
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

    /** Steps toward the EV charger maximum by about the battery's surplus over the setpoint. */
    private void stepUp(double batteryPower) {
        double minStep = getChargerStatus() == CHARGER_FLOAT ? MIN_STEP_UP_FLOAT_WATTS : MIN_STEP_WATTS;
        double step    = Math.max(minStep, Math.min(maxStepUp(), batteryPower - BATTERY_SETPOINT_WATTS));
        currentAvailableSolar = Math.min(MAX_EV_CHARGER_WATTS, currentAvailableSolar + step);
        lastRampStepUp = Instant.now();
    }

    private void trackBatteryShort() {
        boolean shortAtMin = currentAvailableSolar > 0.0 && currentAvailableSolar <= MIN_OUTPUT_WATTS
                && getCurrentBatteryPower() < minBatteryPower();
        if (!shortAtMin) {
            shortAtMinSince = Instant.MIN;
        } else if (shortAtMinSince.equals(Instant.MIN)) {
            shortAtMinSince = Instant.now();
        }
    }

    /** Steps down by about the battery's shortfall from the setpoint. */
    private boolean stepDown(double batteryPower) {
        if (currentAvailableSolar <= 0.0) return false;
        double step = Math.max(MIN_STEP_WATTS, Math.min(MAX_STEP_DOWN_WATTS, BATTERY_SETPOINT_WATTS - batteryPower));
        double next = Math.max(0.0, stepDownBase() - step);
        // Don't go below the minimum, which turns the charger off, until the shortfall has lasted
        if (next < MIN_OUTPUT_WATTS
                && (shortAtMinSince.equals(Instant.MIN) || secondsSince(shortAtMinSince) < MIN_OUTPUT_SHORT_SECONDS)) {
            next = MIN_OUTPUT_WATTS;
        }
        currentAvailableSolar = next;
        lastRampStepDown   = Instant.now();
        reachedEquilibrium = true;
        return true;
    }

    /** If the EV is drawing less than offered, cut from what it draws or the step has no effect. */
    private double stepDownBase() {
        double evPower = getEVChargerPower();
        return evPower >= MIN_OUTPUT_WATTS - EV_CAUGHT_UP_MARGIN_WATTS ? Math.min(currentAvailableSolar, evPower) : currentAvailableSolar;
    }

    /** Steps down by RAMP_DOWN_WATTS toward 0, rate-limited to RAMP_DOWN_INTERVAL_SECONDS. */
    private boolean rampDown() {
        if (currentAvailableSolar <= 0.0) return false;
        if (secondsSince(lastRampStepDown) < RAMP_DOWN_INTERVAL_SECONDS) return false;
        currentAvailableSolar = Math.max(0.0, currentAvailableSolar - RAMP_DOWN_WATTS);
        lastRampStepDown = Instant.now();
        return true;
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
        givenUpForDay             = false;
        houseBatteryHitFullCharge = false;
        failedTries               = 0;
        startsToday               = 0;
        runStarted                = Instant.MIN;
        shortAtMinSince           = Instant.MIN;
        dischargeDelayStart       = Instant.MIN;
        lastRampStepUp            = Instant.MIN;
        lastRampStepDown          = Instant.MIN;
        lastPeriodicLog           = Instant.MIN;
        lastBlocked               = true;
        holdingAtEquilibrium      = false;
        reachedEquilibrium        = false;
        lastTurnedOff             = Instant.MIN;
        surplusSince              = Instant.MIN;
        belowFloorSince           = Instant.MIN;
        lastVoltageLimited        = Instant.MIN;
        raiseFailures             = 0;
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
            "Status: PV={0}W | Battery={1}V / {2}A / {3}% SOC | EV={4}W | Available={5}W | Charger={6} | {7}",
            new Object[]{
                String.format("%.0f", getCurrentTotalPowerFromSolar()),
                String.format("%.1f", getCurrentBatteryVoltage()),
                String.format("%.1f", getCurrentBatteryCurrent()),
                String.format("%.1f", getCurrentBatteryStateOfCharge()),
                String.format("%.0f", getEVChargerPower()),
                String.format("%.0f", currentAvailableSolar),
                chargerStatusName(getChargerStatus()),
                givenUpForDay       ? "GIVEN_UP"
                    : isWaitingToRetry() ? "RETRY_WAIT_" + failedTries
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
    // Blocking conditions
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
        if (getEVChargerPower() >= EV_DRAWING_WATTS) {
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
        setField("waitingToRetry",               isWaitingToRetry()         ? 1.0 : 0.0);
        setField("failedTries",                  failedTries);
        setField("houseBatteryHitFullCharge",    houseBatteryHitFullCharge  ? 1.0 : 0.0);
        setField("givenUpForDay",                givenUpForDay              ? 1.0 : 0.0);
        setTextField("state",                    state.name());
        setTextField("stateDetail",              stateDetail);
        setTextField("lastZeroReason",           lastZeroReason);
    }

    private boolean isWaitingToRetry() {
        return failedTries > 0 && currentAvailableSolar <= 0.0 && secondsSince(lastTurnedOff) < restartWaitSeconds();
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
        addField("waitingToRetry",            "solarAnalyzer/waitingToRetry");
        addField("failedTries",               "solarAnalyzer/failedTries");
        addField("houseBatteryHitFullCharge", "solarAnalyzer/houseBatteryHitFullCharge");
        addField("givenUpForDay",             "solarAnalyzer/givenUpForDay");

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
        if (provider instanceof ComboxDevice combox) {
            comboxFields  = map;
            comboxDataAge = combox.secondsSinceLastGoodRead();
        }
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
