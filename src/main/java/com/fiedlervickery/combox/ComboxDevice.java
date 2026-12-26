package com.fiedlervickery.combox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fiedlervickery.mqtt.MqttPayload;
import com.fiedlervickery.mqtt.MqttDataProvider;
import de.re.easymodbus.exceptions.ModbusException;
import de.re.easymodbus.modbusclient.ModbusClient;

import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TimerTask;
import java.util.logging.Level;
import java.util.logging.Logger;

public class ComboxDevice implements MqttDataProvider {
	private Registers registers;
	private boolean connected = false;
	private ModbusClient modbusClient;
	private volatile Instant lastGoodRead = Instant.MIN;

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
				try {
					pollRegisters();
				} catch (IOException | ModbusException e) {
					// Already logged by getInt. Keep the last good values and try again next poll
				} catch (RuntimeException e) {
					// Letting this escape would end the timer and stop all further polling
					connected = false;
					logger.log(Level.SEVERE, "Combox poll failed - keeping the last good values", e);
				}
			}
		};
	}

	/** Applies a poll only if every register was read, so a failure never publishes zeros. */
	private void pollRegisters() throws IOException, ModbusException {
		if (!connected) {
			closeConnection();
			if (!connect()) {
				return;
			}
		}

		Map<Register, Object> values = new LinkedHashMap<>();
		for (Register register : registers.getRegisters().values()) {
			// Special case for last update time
			if (register.getName().compareTo("Last Published Time") == 0) {
				SimpleDateFormat formatter = new SimpleDateFormat("MM/dd/yy hh:mm:ssa");
				values.put(register, formatter.format(new Date()));
			}
			else if (register.getName().compareTo("Battery Temperature Fahrenheit") == 0) {
				values.put(register, convertToFahrenheit(getFloat(register.getName())));
			}
			else {
				switch (register.getType()) {
					case "Int":
						values.put(register, getInt(register.getName()));
						break;
					case "Float":
						values.put(register, getFloat(register.getName()));
						break;
				}
			}
		}
		values.forEach(Register::setData);

		// Special case to fix the battery power that doesn't seem to be reported correctly from the combox
		Map<String, Register> tempRegisters = registers.getRegisters();
		Register batteryPowerRegister = tempRegisters.get("Battery Bank 1 Power");
		Register batteryVoltageRegister = tempRegisters.get("Output DC Voltage");
		Register batteryCurrentRegister = tempRegisters.get("Battery Bank 1 Current");
		batteryPowerRegister.setData((float)(batteryVoltageRegister.getData()) * (float)(batteryCurrentRegister.getData()));

		lastGoodRead = Instant.now();
	}

	/** Seconds since every register was last read successfully; huge if that has never happened. */
	public double secondsSinceLastGoodRead() {
		return Duration.between(lastGoodRead, Instant.now()).toSeconds();
	}

	private void closeConnection() {
		if (modbusClient == null) return;
		try {
			modbusClient.Disconnect();
		} catch (Exception e) {
			logger.fine("Error closing the old Combox connection " + e);
		}
	}

	float getFloat(String registerName) throws IOException, ModbusException {
		Register register = registers.getRegisters().get(registerName);
		if (register != null) {
			int data = getInt(registerName);
			return ((float)data * register.getScale()) + register.getOffset();
		}
		return 0.0F;
	}

	int getInt(String registerName) throws IOException, ModbusException {
		int[] data;
		try {
			data = readRegisters(registerName);
		} catch (IOException | ModbusException e) {
			connected = false;
			logger.log(Level.SEVERE, String.format("Error reading register '%s' - marking disconnected", registerName), e);
			throw e;
		}

		if (data == null) {
			return 0;
		}
		if (data.length == 2) {
			int high = data[0] & 0xFFFF; // Ensure positive value
			int low = data[1] & 0xFFFF;

			return (high << 16) | low;
		}
		return data[0];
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
		// A register with no value yet would publish an empty message, which deletes the retained one
		return registers.getRegisters().values().stream()
				.filter(register -> register.getData() != null)
				.toArray(MqttPayload[]::new);
	}
}