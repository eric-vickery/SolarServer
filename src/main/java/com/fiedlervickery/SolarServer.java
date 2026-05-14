package com.fiedlervickery;

import com.fiedlervickery.analyzer.SolarAnalyzer;
import com.fiedlervickery.brultech.BrultechDevice;
import com.fiedlervickery.combox.ComboxDevice;
import com.fiedlervickery.mqtt.MqttDataProvider;
import com.fiedlervickery.mqtt.MqttHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Timer;

public class SolarServer {

	/** Basic flow
	 *  Connect to the combox
	 *  Connect to the mqtt broker
	 *  Setup timer to pull data from combox
	 *  Setup timer to pull data from dashbox
	 *  Setup timer or lock for processing data
	 *  Setup timer for publishing data to mqtt broker
	 *  Main thread waits on a lock to block forever
	 *
	 *  Timer Function for Combox
	 *      Checks connection to Combox and reconnects if necessary
	 *      Pulls all the data possible (at least that we have setup now)
	 *      Stores the data with a timestamp
	 *          Initially in memory
	 *          Later in a DB for further analysis
	 *
	 *	Timer Function for Dashbox
	 *		Pulls all data possible
	 *		Stored data with a timestamp
	 *			Initially in memory
	 *			Later in a DB for further analysis
	 *
	 *	Processing Data
	 *		Should probably use some sort of lock so that we can process quickly after the data is retrieved
	 *		Looks at not just the most current data	but also some amount of past data
	 *		Make an algorithm to determine if it is cloudy
	 *		Factor in time of day in calculation for available solar
	 *
	 *	Timer Function for Publishing Data to MQTT Broker
	 *		Publish all the data available regardless whether it has changed or not
	 *		Come up with a dictionary that holds the topic and data together
	 */
	public static void main(String[] args) {
		java.util.Map<String, String> envars = System.getenv();
		long comboxPollingFreq = Long.parseLong(envars.getOrDefault("COMBOX_POLLING_FREQ", "2000"));
		long dashboxPollingFreq = Long.parseLong(envars.getOrDefault("DASHBOX_POLLING_FREQ", "2000"));
		long mqttPublishingFreq = Long.parseLong(envars.getOrDefault("MQTT_PUBLISHING_FREQ", "5000"));
		long solarAnalyzerCalculationFreq = Long.parseLong(envars.getOrDefault("ANALYZER_CALCULATION_FREQ", "1500"));

		// Setup Combox
		Timer comboxTimer = new Timer();
		ComboxDevice combox = new ComboxDevice();
		combox.connect();
		comboxTimer.scheduleAtFixedRate(combox.getPollingTask(), 250, comboxPollingFreq);

		// Setup Dashbox
		Timer dashboxTimer = new Timer();
		BrultechDevice dashbox = new BrultechDevice();
		dashboxTimer.scheduleAtFixedRate(dashbox.getPollingTask(), 250, dashboxPollingFreq);

		// Setup Mqtt — primary handler from base env vars, additional handlers from MQTT_BROKER_2, MQTT_BROKER_3, ...
		MqttDataProvider[] dataProviders = {combox, dashbox};
		List<MqttHandler> mqttHandlers = new ArrayList<>();

		MqttHandler primaryHandler = new MqttHandler();
		primaryHandler.connect();
		mqttHandlers.add(primaryHandler);

		for (int i = 2; ; i++) {
			String extraBroker = envars.get("MQTT_BROKER_" + i);
			if (extraBroker == null) break;
			String extraClientId = envars.getOrDefault("MQTT_CLIENT_ID_" + i, "solar_server_" + i);
			String extraUsername = envars.get("MQTT_USERNAME_" + i);
			String extraPassword = envars.get("MQTT_PASSWORD_" + i);
			MqttHandler handler = new MqttHandler(extraBroker, extraClientId, extraUsername, extraPassword);
			handler.connect();
			mqttHandlers.add(handler);
		}

		Timer mqttTimer = new Timer();
		mqttTimer.scheduleAtFixedRate(MqttHandler.getPollingTask(mqttHandlers, dataProviders), 1000, mqttPublishingFreq);

		// Setup Analyzer
		Timer solarAnalyzerTimer = new Timer();
		SolarAnalyzer solarAnalyzer = new SolarAnalyzer();
		solarAnalyzerTimer.scheduleAtFixedRate(solarAnalyzer.getPollingTask(dataProviders), 1000, solarAnalyzerCalculationFreq);

		try {
			Object lock = new Object();
			synchronized (lock) {
				while (true) {
					lock.wait();
				}
			}
		} catch (InterruptedException _) {
		}

		comboxTimer.cancel();
		combox.disconnect();
		dashboxTimer.cancel();
		mqttTimer.cancel();
		mqttHandlers.forEach(MqttHandler::disconnect);
		solarAnalyzerTimer.cancel();
		System.exit(0);
	}
}
