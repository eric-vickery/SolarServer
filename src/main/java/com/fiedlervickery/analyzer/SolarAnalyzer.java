package com.fiedlervickery.analyzer;

import com.fiedlervickery.brultech.BrultechDevice;
import com.fiedlervickery.combox.ComboxDevice;
import com.fiedlervickery.mqtt.MqttDataProvider;
import com.fiedlervickery.mqtt.MqttField;
import com.fiedlervickery.mqtt.MqttPayload;

import java.util.HashMap;
import java.util.Map;
import java.util.TimerTask;
import java.util.logging.Logger;

import static java.lang.Math.abs;
import static java.lang.Math.min;

public class SolarAnalyzer implements MqttDataProvider {
	// Charger Status
	private static final int CHARGER_NOT_CHARGING = 768;
	private static final int CHARGER_BULK = 769;
	private static final int CHARGER_ABSORB = 770;
	private static final int CHARGER_OVERCHARGE = 771;
	private static final int CHARGER_EQUALIZE = 772;
	private static final int CHARGER_FLOAT = 773;
	private static final int CHARGER_NO_FLOAT = 774;

	private static final double MAX_SOLAR_POWER_AVAILABLE = 9400.0f;
	private static final double MAX_POWER_AVAILABLE_TO_EV_CHARGER = 7200.0f;
	private static final double STATE_OF_CHARGE_THRESHOLD = 90.0f;
	private static final double BATTERY_VOLTAGE_HIGHER_THRESHOLD = 57.2f;
	private static final double BATTERY_VOLTAGE_LOWER_THRESHOLD = 52.0f;
	private static final double BATTERY_DISCHARGE_LIMIT = -175.0f;
	private static final double DISCHARGE_DELAY_INTERVAL_SECONDS = 5 * 60.0;
	private static final double DISCHARGE_BACKOFF_INTERVAL_SECONDS = 15 * 60.0;
	private static final int MAX_NUM_BACKOFFS = 3;
	private static final float MIN_HOUSE_BATTERY_STATE_OF_CHARGE_FOR_EV_CHARGING = 97.5f;


	private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.analyzer");

	private boolean inDischargeBackoff = false;
	private boolean houseBatteryHitFullCharge = false;
	private boolean inHouseBatteryDischargingDelay = false;

	private Map<String, MqttField> fields;
	private Map<String, MqttPayload> comboxFields;
	private Map<String, MqttPayload> dashboxFields;

	public SolarAnalyzer() {
		populateFields();
	}

	public TimerTask getPollingTask(MqttDataProvider[] dataProviders) {
		return new TimerTask() {
			public void run() {
				for (MqttDataProvider dataProvider : dataProviders) {
					pullPayloadsFromProvider(dataProvider);
				}
				// Calculate the data here
				// Base available solar on
				//	time of day
				//	state of the house charger
				//	voltage of the house battery
				//	load on the system (minus the EV charge) Probably some sort of moving average
				// Determine if we think it may be cloudy
				//	Based on the time of day
				//	state of the house charger
				//	if the incoming solar power is low for the above conditions

				// When calculating the available solar ramp it up slowly so that the solar system can hopefully keep up
				// If the battery current goes negative then stop ramping but do instantly go down
			}
		};
	}

	private void getAvailableSolarPower() {
		double houseBatteryDischargeAmount = 0.0f;

		checkHouseBatteryStateOfCharge();

		// During a discharge backoff return that we have no solar power
		if (inDischargeBackoff)
		{
			setField("availableSolarPower", 0.0f);
			return;
		}

		if (!houseChargerInStateForEVCharging() || !(getCurrentBatteryVoltage() >= getBatteryVoltageThresholdForEVCharging()))
		{
			setField("availableSolarPower", 0.0f);
			return;
		}

		// We are in a charging state and have a high enough voltage
		// Allow a slight discharge
		double currentBatteryPower = getCurrentBatteryPower();
		if (currentBatteryPower < BATTERY_DISCHARGE_LIMIT)
		{
			// Figure out something different
			// We need to start a timer to check if we are still negative at some future time (basically like we are doing now)
			// But instead of just ignoring the discharge we need to remove the amount we are discharging the batteries from the total available
			houseBatteryDischargeAmount = abs(currentBatteryPower);


			// Start a timer and if we are still in discharge more after the timer then return no solar available
			if (!inHouseBatteryDischargingDelay)
			{
				setHouseBatteryDischargeDelay();
			}
		}

		double amountUsedMinusEVCharger = (getCurrentTotalPowerFromSolar() - getEVChargerPower() - houseBatteryDischargeAmount);
		setField("availableSolarPower", min(MAX_SOLAR_POWER_AVAILABLE - amountUsedMinusEVCharger, MAX_POWER_AVAILABLE_TO_EV_CHARGER);
	}

	private void checkHouseBatteryStateOfCharge() {
		// So if we got fully charged and then started down then turn off EV charging. This usually happens at the end of the day or if it is very cloudy
		if (houseBatteryHitFullCharge)
		{
			double stateOfCharge = getCurrentBatteryStateOfCharge();
			{
				if (stateOfCharge < MIN_HOUSE_BATTERY_STATE_OF_CHARGE_FOR_EV_CHARGING)
				{
					if (!inDischargeBackoff)
					{
						logger.info("In permanent discharge backoff due to pulling the battery down");
					}
					inDischargeBackoff = true;
				}
			}
		}
	}

//	func setHouseBatteryDischargeDelay() -> Void
//	{
//		self.reasonForLowOrNoSolarAvailable = "House battery is discharging"
//		self.logger.log("In discharge delay")
//		self.inHouseBatteryDischargingDelay = true
//		let _ = Timer.scheduledTimer(withTimeInterval: BaseDevice.dischargeDelayIntervalSeconds, repeats: true) { timer in
//		// If we are still negative then go into backoff
//		if ((self.getCurrentBatteryPower() ?? 0.0) < BaseDevice.batteryDischargeLimit)
//		{
//			self.setDischargeBackoff()
//			self.inDischargeBackoff = true
//		}
//		self.inHouseBatteryDischargingDelay = false
//		self.reasonForLowOrNoSolarAvailable = ""
//	}
//	}
//
//	// This function is used to set a backoff timer and possibly stay in backoff if the number of times in backoff has been exceeded or the battery is still discharging
//	func setDischargeBackoff() -> Void
//	{
//		self.reasonForLowOrNoSolarAvailable = "House battery is still discharging"
//		self.logger.log("In discharge backoff")
//		self.inDischargeBackoff = true
//		if self.numBackoffs < BaseDevice.maxNumBackoffs
//		{
//			let _ = Timer.scheduledTimer(withTimeInterval: BaseDevice.dischargeBackoffIntervalSeconds, repeats: true) { timer in
//			self.numBackoffs += 1
//			if self.numBackoffs >= BaseDevice.maxNumBackoffs
//			{
//				return
//			}
//			// If we are still negative then stay in backoff for another timer interval or stay in backoff if we have exceeded the number of backoffs
//			if ((self.getCurrentBatteryPower() ?? 0.0) < BaseDevice.batteryDischargeLimit)
//			{
//				self.setDischargeBackoff()
//			}
//			self.inDischargeBackoff = false
//			self.reasonForLowOrNoSolarAvailable = ""
//		}
//		}
//	}

	private boolean houseChargerInStateForEVCharging() {
		int chargerStatus = getChargerStatus();

		return (chargerStatus == CHARGER_BULK ||
				chargerStatus == CHARGER_ABSORB ||
				chargerStatus == CHARGER_FLOAT ||
				chargerStatus == CHARGER_EQUALIZE);
	}

	private double getBatteryVoltageThresholdForEVCharging() {
		int chargerStatus = getChargerStatus();

		// If the EV charger is not on and we are not in float mode or not charging mode
		if (getEVChargerPower() < 500.0f)
		{
			if (chargerStatus == CHARGER_FLOAT || chargerStatus == CHARGER_NOT_CHARGING)
			{
				return BATTERY_VOLTAGE_LOWER_THRESHOLD;
			}
            else
			{
				return BATTERY_VOLTAGE_HIGHER_THRESHOLD;
			}
		}
        else
		{
			return BATTERY_VOLTAGE_LOWER_THRESHOLD;
		}
	}

	private int getChargerStatus() {
		MqttPayload field = comboxFields.get("Charger Status");
		if (field == null) {
			return 0;
		}
		return field.getRawMessageAsInt();
	}

	private double getCurrentBatteryVoltage() {
		MqttPayload field = comboxFields.get("Battery Bank 1 Voltage");
		if (field == null) {
			return 0.0f;
		}
		return field.getRawMessageAsDouble();
	}

	private double getCurrentBatteryCurrent() {
		MqttPayload field = comboxFields.get("Battery Bank 1 Current");
		if (field == null) {
			return 0.0f;
		}
		return field.getRawMessageAsDouble();
	}

	private double getCurrentBatteryPower() {
		return getCurrentBatteryCurrent() * getCurrentBatteryVoltage();
	}

	private double getCurrentBatteryStateOfCharge() {
		MqttPayload field = comboxFields.get("Battery Bank 1 SOC");
		if (field == null) {
			return 0.0f;
		}
		return field.getRawMessageAsDouble();
	}

	private double getCurrentTotalPowerFromSolar() {
		MqttPayload field = comboxFields.get("PV Total Power");
		if (field == null) {
			return 0.0f;
		}
		return field.getRawMessageAsDouble();
	}

	private double getEVChargerPower() {
		MqttPayload field = dashboxFields.get("evCharger");
		if (field == null) {
			return 0.0f;
		}
		return field.getRawMessageAsDouble();
	}

	private void pullPayloadsFromProvider(MqttDataProvider dataProvider) {
		if (dataProvider instanceof ComboxDevice) {
			comboxFields = parsePayloads(dataProvider.getPayloads());
		}
		if (dataProvider instanceof BrultechDevice) {
			dashboxFields = parsePayloads(dataProvider.getPayloads());
		}
	}

	private Map<String, MqttPayload> parsePayloads(MqttPayload[] payloads) {
		Map<String, MqttPayload> payloadsMap = new HashMap<String, MqttPayload>();
		for (MqttPayload payload : payloads) {
			payloadsMap.put(payload.getName(), payload);
		}
		return payloadsMap;
	}

	private void setField(String fieldName, double value) {
		MqttField field = fields.get(fieldName);
		if (field != null) {
			field.setData(value);
		}
	}

	private void populateFields() {
		fields = new HashMap<String, MqttField>();

		MqttField field = new MqttField("availableSolarPower", "solarAnalyzer/availableSolarPower", true);
		fields.put("availableSolarPower", field);
		field = new MqttField("inHouseBatteryDischargingDelay", "solarAnalyzer/inHouseBatteryDischargingDelay", true);
		fields.put("inHouseBatteryDischargingDelay", field);
		field = new MqttField("inDischargeBackoff", "solarAnalyzer/inDischargeBackoff", true);
		fields.put("inDischargeBackoff", field);
		field = new MqttField("numberOfBackoffs", "solarAnalyzer/numberOfBackoffs", true);
		fields.put("numberOfBackoffs", field);
		field = new MqttField("houseBatteryHitFullCharge", "solarAnalyzer/houseBatteryHitFullCharge", true);
		fields.put("houseBatteryHitFullCharge", field);
		field = new MqttField("reasonForLowOrNoSolarAvailable", "solarAnalyzer/reasonForLowOrNoSolarAvailable", true);
		fields.put("reasonForLowOrNoSolarAvailable", field);
	}

	@Override
	public MqttPayload[] getPayloads() {
		return fields.values().toArray(new MqttField[0]);
	}
}
