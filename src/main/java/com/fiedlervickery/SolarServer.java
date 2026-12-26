package com.fiedlervickery;

import com.fiedlervickery.analyzer.SolarAnalyzer;
import com.fiedlervickery.brultech.BrultechDevice;
import com.fiedlervickery.combox.ComboxDevice;
import com.fiedlervickery.mqtt.ConsoleMqttHandler;
import com.fiedlervickery.mqtt.MqttDataProvider;
import com.fiedlervickery.mqtt.MqttHandler;
import com.fiedlervickery.mqtt.MqttPublisher;

import java.util.ArrayList;
import java.util.List;
import java.util.Timer;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Logger;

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
	 *      Pulls all the data possible (at least that we have set up now)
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
		// The version comes from the jar manifest, so it is missing when run from compiled classes
		String version = SolarServer.class.getPackage().getImplementationVersion();
		Logger.getLogger("com.fiedlervickery.SolarServer").info("SolarServer version " + (version != null ? version : "development"));

		java.util.Map<String, String> envars = System.getenv();
		long comboxPollingFreq = Long.parseLong(envars.getOrDefault("COMBOX_POLLING_FREQ", "2000"));
		long dashboxPollingFreq = Long.parseLong(envars.getOrDefault("DASHBOX_POLLING_FREQ", "2000"));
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

		// Setup Analyzer (created early so it can be included in the MQTT data providers)
		Timer solarAnalyzerTimer = new Timer();
		SolarAnalyzer solarAnalyzer = new SolarAnalyzer();

		// Setup Mqtt
		// Set MQTT_CONSOLE_MODE=true to print all payloads to stdout instead of sending to a broker.
		// Each publisher runs on its own timer at its own frequency (MQTT_PUBLISHING_FREQ,
		// MQTT_PUBLISHING_FREQ_2, MQTT_PUBLISHING_FREQ_3, ... — default 5000ms).
		MqttDataProvider[] dataProviders = {combox, dashbox, solarAnalyzer};
		List<MqttPublisher> mqttPublishers = new ArrayList<>();

		if (Boolean.parseBoolean(envars.getOrDefault("MQTT_CONSOLE_MODE", "false"))) {
			ConsoleMqttHandler consoleHandler = new ConsoleMqttHandler();
			consoleHandler.connect();
			mqttPublishers.add(consoleHandler);
		} else {
			// Primary handler from base env vars; additional handlers from MQTT_BROKER_2, MQTT_BROKER_3, ...
			MqttHandler primaryHandler = new MqttHandler();
			primaryHandler.connect();
			mqttPublishers.add(primaryHandler);

			long defaultFreq = Long.parseLong(envars.getOrDefault("MQTT_PUBLISHING_FREQ", "5000"));
			for (int i = 2; ; i++) {
				String extraBroker = envars.get("MQTT_BROKER_" + i);
				if (extraBroker == null) break;
				String extraBrokerName  = envars.get("MQTT_BROKER_NAME_" + i);
				String extraUsername    = envars.get("MQTT_USERNAME_" + i);
				String extraPassword    = envars.get("MQTT_PASSWORD_" + i);
				long   extraFreq        = Long.parseLong(envars.getOrDefault("MQTT_PUBLISHING_FREQ_" + i, Long.toString(defaultFreq)));
				MqttHandler handler = new MqttHandler(extraBroker, extraBrokerName, extraUsername, extraPassword, extraFreq);
				handler.connect();
				mqttPublishers.add(handler);
			}
		}

		List<Timer> mqttTimers = new ArrayList<>();
		for (MqttPublisher publisher : mqttPublishers) {
			Timer t = new Timer();
			t.scheduleAtFixedRate(publisher.getPollingTask(dataProviders), 1000, publisher.getPublishFrequencyMs());
			mqttTimers.add(t);
		}

		solarAnalyzerTimer.scheduleAtFixedRate(solarAnalyzer.getPollingTask(dataProviders), 1000, solarAnalyzerCalculationFreq);

		CountDownLatch shutdown = new CountDownLatch(1);

		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			comboxTimer.cancel();
			combox.disconnect();
			dashboxTimer.cancel();
			mqttTimers.forEach(Timer::cancel);
			mqttPublishers.forEach(MqttPublisher::disconnect);
			solarAnalyzerTimer.cancel();
			shutdown.countDown();
		}));

		try {
			shutdown.await();
		} catch (InterruptedException _) {
			Thread.currentThread().interrupt();
		}
	}
}
