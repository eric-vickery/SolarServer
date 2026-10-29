package com.fiedlervickery.combox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fiedlervickery.mqtt.MqttPayload;
import com.fiedlervickery.mqtt.MqttDataProvider;
import de.re.easymodbus.exceptions.ModbusException;
import de.re.easymodbus.modbusclient.ModbusClient;

import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Map;
import java.util.TimerTask;
import java.util.logging.Level;
import java.util.logging.Logger;

public class ComboxDevice implements MqttDataProvider {
	private Registers registers;
	private boolean connected = false;
	private ModbusClient modbusClient;

	private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.Combox");

	public ComboxDevice() {
		// Load the registers
		ObjectMapper mapper = new ObjectMapper();
		try {
			registers = mapper.readValue(getRegistersFile(), Registers.class);
		} catch (IOException e) {
			logger.severe("Error reading register file");
		}
	}

	public boolean connect() {
		java.util.Map<String, String> envars = System.getenv();
		String address = envars.get("COMBOX_ADDRESS");
		if (address == null || address.isBlank()) {
			throw new IllegalStateException("COMBOX_ADDRESS environment variable is required");
		}
		int port = Integer.parseInt(envars.getOrDefault("COMBOX_PORT", "502"));

		try {
			modbusClient = new ModbusClient(address, port);
			modbusClient.Connect();
			connected = modbusClient.isConnected();
			if (connected) {
				logger.info(String.format("Connected to Combox at %s:%d", address, port));
			}
			return connected;
		} catch (Exception e) {
			connected = false;
			logger.severe(String.format("Error connecting to Combox at %s:%d - %s", address, port, e.getMessage()));
			return false;
		}
	}

	public void disconnect() {
		try {
			modbusClient.Disconnect();
		} catch (IOException e) {
			logger.warning("Failed to disconnect from combox " + e.toString());
		}
	}

	public boolean isConnected() {
		return connected;
	}

	public TimerTask getPollingTask() {
		return new TimerTask() {
			public void run() {
				if (!connected) {
					connect();
				}

				for (Register register : registers.getRegisters().values()) {
					// Special case for last update time
					if (register.getName().compareTo("Last Published Time") == 0) {
						SimpleDateFormat formatter = new SimpleDateFormat("MM/dd/yy hh:mm:ssa");
						register.setData(formatter.format(new Date()));
					}
					else {
						switch (register.getType()) {
							case "Int":
								register.setData(getInt(register.getName()));
								break;
							case "Float":
								register.setData(getFloat(register.getName()));
								break;
						}
					}
					if (register.getName().compareTo("Battery Temperature Fahrenheit") == 0) {
						register.setData(convertToFahrenheit((Float)(register.getData())));
					}
				}
				// Special case to fix the battery power that doesn't seem to be reported correctly from the combox
				Map<String, Register> tempRegisters = registers.getRegisters();
				Register batteryPowerRegister = tempRegisters.get("Battery Bank 1 Power");
				Register batteryVoltageRegister = tempRegisters.get("Output DC Voltage");
				Register batteryCurrentRegister = tempRegisters.get("Battery Bank 1 Current");
				batteryPowerRegister.setData((float)(batteryVoltageRegister.getData()) * (float)(batteryCurrentRegister.getData()));
			}
		};
	}

	float getFloat(String registerName) {
		if (connected) {
			int data;
			Register register = registers.getRegisters().get(registerName);
			if (register != null) {
				data = getInt(registerName);
				return ((float)data * register.getScale()) + register.getOffset();
			}
		}
		return 0.0F;
	}

	int getInt(String registerName) {
		if (connected) {
			int[] data = null;
			try {
				data = readRegisters(registerName);
			} catch (IOException | ModbusException e) {
				connected = false;
				logger.log(Level.SEVERE, String.format("Error reading register '%s' - marking disconnected", registerName), e);
				return 0;
			}

			if (data != null) {
				int intValue = 0;

				if (data.length == 2) {
					int high = data[0] & 0xFFFF; // Ensure positive value
					int low = data[1] & 0xFFFF;

					intValue = (high << 16) | low;
				} else {
					intValue = data[0];
				}
				return intValue;
			}
		}
		return 0;
	}

	private static Float convertToFahrenheit(Float temperatureInCelsius)
	{
		return (float)(temperatureInCelsius * 1.8 + 32);
	}

	int[] readRegisters(String registerName) throws IOException, ModbusException {
		if (modbusClient != null) {
			Register register = registers.getRegisters().get(registerName);
			if (register != null) {
				modbusClient.setUnitIdentifier(register.getDeviceID());
				return modbusClient.ReadHoldingRegisters(register.getAddress(), register.getLength());
			}
		}
		return null;
	}

	public static InputStream getRegistersFile() {
		String resource = "Combox.json";

		// this is the path within the jar file
		InputStream input = ComboxDevice.class.getResourceAsStream("/resources/" + resource);
		if (input == null) {
			// this is how we load file within editor (eg eclipse)
			input = ComboxDevice.class.getClassLoader().getResourceAsStream(resource);
		}

		return input;
	}

	@Override
	public MqttPayload[] getPayloads() {
		return registers.getRegisters().values().toArray(new MqttPayload[0]);
	}
}