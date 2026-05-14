package com.fiedlervickery.brultech;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fiedlervickery.mqtt.MqttDataProvider;
import com.fiedlervickery.mqtt.MqttField;
import com.fiedlervickery.mqtt.MqttPayload;

import java.io.IOException;
import java.net.URL;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;

public class BrultechDevice implements MqttDataProvider {
	private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.Brultech");

	private String dashboxHost;

	private Map<String, MqttField> fields;

	public BrultechDevice() {
		java.util.Map<String, String> envars = System.getenv();
		dashboxHost = envars.getOrDefault("DASHBOX_HOST", "dashbox.internal.fiedlervickery.com");

		populateFields();
	}

	public TimerTask getPollingTask() {
		return new TimerTask() {
			public void run() {
				// Pull the data here
				try {
					URL dashboxURL = new URL("http://" + dashboxHost + "/index.php/pages/search/getWattVals");
					ObjectMapper mapper = new ObjectMapper();
					 JsonNode response = mapper.readTree(dashboxURL);

					 JsonNode wattValues = response.get("95").get("watts");
					 if (wattValues != null) {
						 fields.get("main").setData(wattValues.get(0).asDouble());
						 fields.get("wellPump").setData(wattValues.get(1).asDouble());
						 fields.get("evCharger").setData(wattValues.get(3).asDouble());
						 fields.get("southWallPlugs").setData(wattValues.get(5).asDouble());
						 fields.get("airCompressor").setData(wattValues.get(6).asDouble());
						 fields.get("southWest240Plugs").setData(wattValues.get(7).asDouble());
						 fields.get("welder").setData(wattValues.get(8).asDouble());
						 fields.get("dustCollector").setData(wattValues.get(9).asDouble());
						 fields.get("wetWallPlugs").setData(wattValues.get(10).asDouble());
						 fields.get("southWest120Plugs").setData(wattValues.get(11).asDouble());
						 fields.get("solarRoomTempF").setData(wattValues.get(12).asDouble());
						 fields.get("solarRoomTempC").setData(BrultechDevice.convertToCelsius(wattValues.get(12).asDouble()));
					 }

					wattValues = response.get("96").get("watts");
					if (wattValues != null) {
						fields.get("entry").setData(wattValues.get(1).asDouble());
						fields.get("diningRoomHeater").setData(wattValues.get(2).asDouble());
						fields.get("hallLightsAndPlugs").setData(wattValues.get(3).asDouble());
						fields.get("kitchenAndDiningRoomLights").setData(wattValues.get(4).asDouble());
						fields.get("kitchenWestWallPlugs").setData(wattValues.get(6).asDouble());
						fields.get("kitchenSouthWallPlugs").setData(wattValues.get(7).asDouble());
						fields.get("washingMachine").setData(wattValues.get(8).asDouble());
						fields.get("dryer").setData(wattValues.get(9).asDouble());
						fields.get("masterBathAndPelletStove").setData(wattValues.get(10).asDouble());
						fields.get("masterBedroom").setData(wattValues.get(11).asDouble());
						fields.get("katesOffice").setData(wattValues.get(12).asDouble());
						fields.get("ericsOffice").setData(wattValues.get(13).asDouble());
						fields.get("livingRoomPelletStoveAndTV").setData(wattValues.get(14).asDouble());
						fields.get("stoveAndDishwasher").setData(wattValues.get(15).asDouble());
						fields.get("refrigerator").setData(wattValues.get(16).asDouble());
						fields.get("livingRoomLight").setData(wattValues.get(17).asDouble());
						fields.get("utilityRoomPlugs").setData(wattValues.get(18).asDouble());
						fields.get("utilityRoomTempF").setData(wattValues.get(20).asDouble());
						fields.get("utilityRoomTempC").setData(BrultechDevice.convertToCelsius(wattValues.get(20).asDouble()));
						fields.get("houseVoltage").setData(wattValues.get(21).asDouble());
					}
				} catch (IOException e) {
					logger.log(Level.SEVERE, "Error getting data from Dashbox", e);
				}
			}
		};
	}

	private static double convertToFahrenheit(double temperatureInCelsius)
	{
		return temperatureInCelsius * 1.8 + 32;
	}

	private static double convertToCelsius(double temperatureInFahrenheit)
	{
		return ((temperatureInFahrenheit - 32) * 5) / 9;
	}

	private void populateFields() {
		fields = new HashMap<String, MqttField>();

		MqttField field = new MqttField("main", "dashbox/main", true);
		fields.put("main", field);
		field = new MqttField("wellPump", "dashbox/wellPump", true);
		fields.put("wellPump", field);
		field = new MqttField("evCharger", "dashbox/evCharger", true);
		fields.put("evCharger", field);
		field = new MqttField("southWallPlugs", "dashbox/southWallPlugs", true);
		fields.put("southWallPlugs", field);
		field = new MqttField("airCompressor", "dashbox/airCompressor", true);
		fields.put("airCompressor", field);
		field = new MqttField("southWest240Plugs", "dashbox/southWest240Plugs", true);
		fields.put("southWest240Plugs", field);
		field = new MqttField("welder", "dashbox/welder", true);
		fields.put("welder", field);
		field = new MqttField("dustCollector", "dashbox/dustCollector", true);
		fields.put("dustCollector", field);
		field = new MqttField("wetWallPlugs", "dashbox/wetWallPlugs", true);
		fields.put("wetWallPlugs", field);
		field = new MqttField("southWest120Plugs", "dashbox/southWest120Plugs", true);
		fields.put("southWest120Plugs", field);
		field = new MqttField("solarRoomTempF", "dashbox/solarRoomTempF", true);
		fields.put("solarRoomTempF", field);
		field = new MqttField("solarRoomTempC", "dashbox/solarRoomTempC", true);
		fields.put("solarRoomTempC", field);
		field = new MqttField("entry", "dashbox/entry", true);
		fields.put("entry", field);
		field = new MqttField("diningRoomHeater", "dashbox/diningRoomHeater", true);
		fields.put("diningRoomHeater", field);
		field = new MqttField("hallLightsAndPlugs", "dashbox/hallLightsAndPlugs", true);
		fields.put("hallLightsAndPlugs", field);
		field = new MqttField("kitchenAndDiningRoomLights", "dashbox/kitchenAndDiningRoomLights", true);
		fields.put("kitchenAndDiningRoomLights", field);
		field = new MqttField("kitchenWestWallPlugs", "dashbox/kitchenWestWallPlugs", true);
		fields.put("kitchenWestWallPlugs", field);
		field = new MqttField("kitchenSouthWallPlugs", "dashbox/kitchenSouthWallPlugs", true);
		fields.put("kitchenSouthWallPlugs", field);
		field = new MqttField("washingMachine", "dashbox/washingMachine", true);
		fields.put("washingMachine", field);
		field = new MqttField("dryer", "dashbox/dryer", true);
		fields.put("dryer", field);
		field = new MqttField("masterBathAndPelletStove", "dashbox/masterBathAndPelletStove", true);
		fields.put("masterBathAndPelletStove", field);
		field = new MqttField("masterBedroom", "dashbox/masterBedroom", true);
		fields.put("masterBedroom", field);
		field = new MqttField("katesOffice", "dashbox/katesOffice", true);
		fields.put("katesOffice", field);
		field = new MqttField("ericsOffice", "dashbox/ericsOffice", true);
		fields.put("ericsOffice", field);
		field = new MqttField("livingRoomPelletStoveAndTV", "dashbox/livingRoomPelletStoveAndTV", true);
		fields.put("livingRoomPelletStoveAndTV", field);
		field = new MqttField("stoveAndDishwasher", "dashbox/stoveAndDishwasher", true);
		fields.put("stoveAndDishwasher", field);
		field = new MqttField("refrigerator", "dashbox/refrigerator", true);
		fields.put("refrigerator", field);
		field = new MqttField("livingRoomLight", "dashbox/livingRoomLight", true);
		fields.put("livingRoomLight", field);
		field = new MqttField("utilityRoomPlugs", "dashbox/utilityRoomPlugs", true);
		fields.put("utilityRoomPlugs", field);
		field = new MqttField("utilityRoomTempF", "dashbox/utilityRoomTempF", true);
		fields.put("utilityRoomTempF", field);
		field = new MqttField("utilityRoomTempC", "dashbox/utilityRoomTempC", true);
		fields.put("utilityRoomTempC", field);
		field = new MqttField("houseVoltage", "dashbox/houseVoltage", true);
		fields.put("houseVoltage", field);
	}

	@Override
	public MqttPayload[] getPayloads() {
		return fields.values().toArray(new MqttField[0]);
	}
}
