package com.fiedlervickery;

import org.eclipse.paho.client.mqttv3.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import java.text.SimpleDateFormat;

public class BaseDevice {
    // Constants
    public static final double DASHBOX_TIME_INTERVAL_SECONDS = 2.0;
    public static final String DASHBOX_HOST = "dashbox.vickeryranch.com";
    public static final double MODBUS_TIME_INTERVAL_SECONDS = 2.0;
    public static final double MQTT_TIME_INTERVAL_SECONDS = 5.0;
    public static final String MQTT_CLIENT_ID = "combox_server";
    public static final String MQTT_HOST = "192.168.211.1";
    public static final int MQTT_PORT = 1883;

    public static final float MAX_SOLAR_POWER_AVAILABLE = 9600.0f;
    public static final float MAX_POWER_AVAILABLE_TO_EV_CHARGER = 7200.0f;
    public static final float STATE_OF_CHARGE_THRESHOLD = 90.0f;
    public static final float BATTERY_VOLTAGE_HIGHER_THRESHOLD = 57.2f;
    public static final float BATTERY_VOLTAGE_LOWER_THRESHOLD = 52.0f;
    public static final float BATTERY_DISCHARGE_LIMIT = -175.0f;
    public static final double DISCHARGE_DELAY_INTERVAL_SECONDS = 5 * 60.0;
    public static final double DISCHARGE_BACKOFF_INTERVAL_SECONDS = 15 * 60.0;
    public static final int MAX_NUM_BACKOFFS = 3;
    public static final float MIN_HOUSE_BATTERY_STATE_OF_CHARGE_FOR_EV_CHARGING = 97.5f;

    // MQTT Topics
    public static final String LAST_PUBLISHED_TIME_TOPIC = "combox/lastPublishedTime";
    public static final String AVAILABLE_SOLAR_POWER_TOPIC = "combox/availableSolar";
    public static final String CURRENT_SOLAR_POWER_TOPIC = "combox/currentSolar";
    public static final String CURRENT_LOAD_TOPIC = "combox/currentLoad";
    public static final String BATTERY_VOLTAGE_TOPIC = "combox/batteryVoltage";
    public static final String BATTERY_SOC_TOPIC = "combox/batterySOC";
    public static final String BATTERY_AMPS_TOPIC = "combox/batteryAmps";
    public static final String BATTERY_POWER_TOPIC = "combox/batteryPower";
    public static final String BATTERY_TEMPERATURE_F_TOPIC = "combox/batteryTemperature/Fahrenheit";
    public static final String BATTERY_TEMPERATURE_C_TOPIC = "combox/batteryTemperature/Celcius";
    public static final String CHARGER_STATE_TOPIC = "combox/charger/state";

    // Logger
    private final Logger logger = Logger.getLogger("com.vickeryranch.combox_server");

    // Variables
    private float evChargerPower = 0.0f;
    private float availableSolarPowerFloat = 0.0f;
    private boolean inHouseBatteryDischargingDelay = false;
    private boolean inDischargeBackoff = false;
    private int numBackoffs = 0;
    private boolean houseBatteryHitFullCharge = false;
    private String reasonForLowOrNoSolarAvailable = "";
    private String lastPublishedTime = "";

    // MQTT Client
    private MqttClient mqttClient;

    // Constructor
    public BaseDevice() {
        // Initialization logic
    }

    // MQTT Initialization
    public void initMQTT() {
        try {
            mqttClient = new MqttClient("tcp://" + MQTT_HOST + ":" + MQTT_PORT, MQTT_CLIENT_ID);
            MqttConnectOptions options = new MqttConnectOptions();
            options.setCleanSession(true);
            mqttClient.connect(options);
            logger.info("MQTT Initialized");
        } catch (Exception e) {
            logger.severe("Failed to initialize MQTT: " + e.getMessage());
        }
    }

    // Start data collection and scheduling
    public void startGettingData() {
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);

        // Publish data to MQTT
        scheduler.scheduleAtFixedRate(this::publishToMQTT, 0, (long) MQTT_TIME_INTERVAL_SECONDS, TimeUnit.SECONDS);

        // Update data for UI
        scheduler.scheduleAtFixedRate(() -> {
            // Update logic for solar power, battery, and other metrics
            currentSolarPower = String.format("%.0f", getCurrentTotalPowerFromSolar());
            availableSolarPowerFloat = getAvailableSolarPower();
            availableSolarPower = String.format("%.0f", availableSolarPowerFloat);
            loadPower = String.format("%.0f", getCurrentLoadPower());
            batteryVoltage = String.format("%.02f", getCurrentBatteryVoltage());
            batterySOC = String.format("%.0f", getCurrentBatteryStateOfCharge());
            batteryAmps = String.format("%.02f", getCurrentBatteryCurrent());
            batteryPower = String.format("%.0f", getCurrentBatteryPower());
            batteryTemperatureF = String.format("%.02f", convertToFahrenheit(getCurrentBatteryTemperature()));
            batteryTemperatureC = String.format("%.0f", getCurrentBatteryTemperature());

            // Check if battery is fully charged
            if (getCurrentBatteryStateOfCharge() == 100.0) {
                if (!houseBatteryHitFullCharge) {
                    logger.info("Hit full charge");
                }
                houseBatteryHitFullCharge = true;
            }
        }, 0, (long) MODBUS_TIME_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    // Publish data to MQTT
    public void publishToMQTT() {
        try {
            if (!mqttClient.isConnected()) {
                initMQTT();
                logger.info("Reinitialized MQTT");
            }

            SimpleDateFormat formatter = new SimpleDateFormat("MM/dd/yy hh:mm:ssa");
            lastPublishedTime = formatter.format(new Date());

            mqttClient.publish(LAST_PUBLISHED_TIME_TOPIC, new MqttMessage(lastPublishedTime.getBytes()));
            mqttClient.publish(AVAILABLE_SOLAR_POWER_TOPIC, new MqttMessage(String.valueOf(availableSolarPowerFloat).getBytes()));
            // Publish additional topics as needed
        } catch (Exception e) {
            logger.severe("Failed to publish to MQTT: " + e.getMessage());
        }
    }

    // Utility methods
    public float getAvailableSolarPower() {
        float houseBatteryDischargeAmount = 0.0f;

        checkHouseBatteryStateOfCharge();

        if (inDischargeBackoff) {
            return 0.0f;
        }

        return Math.min(MAX_SOLAR_POWER_AVAILABLE - houseBatteryDischargeAmount, MAX_POWER_AVAILABLE_TO_EV_CHARGER);
    }

    public void checkHouseBatteryStateOfCharge() {
        if (houseBatteryHitFullCharge) {
            logger.info("House battery hit full charge.");
        }
    }

    private float convertToFahrenheit(float temperatureInCelsius) {
        return temperatureInCelsius * 1.8f + 32;
    }

    private float convertToCelsius(float temperatureInFahrenheit) {
        return (temperatureInFahrenheit - 32) * 5 / 9;
    }

    // Placeholder methods for data retrieval
    public float getCurrentBatteryVoltage() {
        return 0.0f; // Placeholder implementation
    }

    public float getCurrentBatteryCurrent() {
        return 0.0f; // Placeholder implementation
    }

    public float getCurrentBatteryPower() {
        return 0.0f; // Placeholder implementation
    }

    public float getCurrentBatteryTemperature() {
        return 0.0f; // Placeholder implementation
    }

    public float getCurrentBatteryStateOfCharge() {
        return 0.0f; // Placeholder implementation
    }

    public float getCurrentLoadPower() {
        return 0.0f; // Placeholder implementation
    }

    public float getCurrentTotalPowerFromSolar() {
        return 0.0f; // Placeholder implementation
    }

    // Additional methods and logic from the original file can be added here
    public String getString(_ registerName: String, offset: UInt16 = 0) {
    {
        if (connected)
        {
            guard let registers = self.registers else {return nil}
            if let register = registers[registerName]
            {
                if register.type == "String"
                {
                    return modbus.getString(slaveID: register.deviceId, startingRegister: register.address + offset, numRegistersToRead: register.length / 2)
                }
				else
                {
                    return nil
                }
            }
        }
        return nil
    }

    func getFloat(_ registerName: String, offset: UInt16 = 0) -> Float?
    {
        if connected, let data = getInt(registerName, offset: offset)
        {
            guard let registers = self.registers else {return nil}
            if let register = registers[registerName]
            {
                return (Float(data) * register.scale) + register.offset
            }
        }
        return nil
    }

    func getInt(_ registerName: String, offset: UInt16 = 0) -> Int32?
    {
        if connected, let data = readRegisters(registerName, offset: offset)
        {
            if data.count > 0
            {
                var intValue: Int32 = 0

                if data.count == 2
                {
                    intValue = Int32(bytesToInt16(msb: data[0], lsb: data[1]))
                }
				else
                {
                    intValue = bytesToInt32(byteArray: data)
                }
                return intValue
            }
        }
        return nil
    }

    func getUInt32(_ registerName: String, offset: UInt16 = 0) -> UInt32?
    {
        if connected, let data = readRegisters(registerName, offset: offset)
        {
            if data.count > 0
            {
                return bytesToUInt32(byteArray: data)
            }
        }
        return nil
    }

    func getUInt16(_ registerName: String, offset: UInt16 = 0) -> UInt16?
    {
        if connected, let data = readRegisters(registerName, offset: offset)
        {
            if data.count > 0
            {
                return bytesToUInt16(msb: data[0], lsb: data[1])
            }
        }
        return nil
    }

    func getBoolean(_ registerName: String, offset: UInt16 = 0) -> Bool?
    {
        if connected, let data = readRegisters(registerName, offset: offset)
        {
            if data.count == 2
            {
                return data[1] != 0
            }
        }
        return nil
    }

    func readRegisters(_ registerName: String, offset: UInt16 = 0) -> [UInt8]?
    {
        if let modbus = self.modbus
        {
            guard let registers = self.registers else {return nil}
            if let register = registers[registerName]
            {
                return modbus.readRegisters(slaveID: register.deviceId, startingRegister: register.address + offset, numRegistersToRead: register.length)
            }
        }
        return nil
    }

    func bytesToUInt16(msb: UInt8, lsb: UInt8) -> UInt16
    {
        return UInt16(UInt16(msb) << 8 | UInt16(lsb))
    }

    func bytesToInt16(msb: UInt8, lsb: UInt8) -> Int16
    {
        return Int16(Int16(msb) << 8 | Int16(lsb))
    }

    func bytesToUInt32(byteArray: [UInt8]) -> UInt32
    {
        return UInt32(bytesToUInt(byteArray: byteArray))
    }

    func bytesToInt32(byteArray: [UInt8]) -> Int32
    {
        return Int32(bitPattern: bytesToUInt(byteArray: byteArray))
    }

    func bytesToUInt(byteArray: [UInt8]) -> UInt32
    {
        assert(byteArray.count <= 4)

        var result: UInt32 = 0

        for idx in 0..<(byteArray.count)
            {
                    let shiftAmount = UInt((byteArray.count) - idx - 1) * 8
                    result += UInt32(byteArray[idx]) << shiftAmount
            }
        return result
    }

    private func convertToFahrenheit(temperatureInCelsius: Float) -> Float
    {
        return temperatureInCelsius * 1.8 + 32
    }

    private func convertToCelcuis(temperatureInFahrenheit: Float) -> Float
    {
        return ((temperatureInFahrenheit - 32) * 5) / 9
    }
}
}