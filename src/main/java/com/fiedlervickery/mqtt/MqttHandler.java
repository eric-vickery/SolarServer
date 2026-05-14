package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.util.Map;
import java.util.TimerTask;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MqttHandler {
    // Combox(Solar) topics
//    static final String lastPublishedTime = "combox/lastPublishedTime";
//    static final String availableSolarPowerTopic = "combox/availableSolar";
//    static final String currentSolarPowerTopic = "combox/currentSolar";
//    static final String currentLoadTopic = "combox/currentLoad";
//    static final String batteryVoltageTopic = "combox/batteryVoltage";
//    static final String batterySOCTopic = "combox/batterySOC";
//    static final String batteryAmpsTopic = "combox/batteryAmps";
//    static final String batteryPowerTopic = "combox/batteryPower";
//    static final String batteryTempFTopic = "combox/batteryTemperature/Fahrenheit";
//    static final String batteryTempCTopic = "combox/batteryTemperature/Celcius";
//    static final String chargerStateTopic = "combox/charger/state";

    //Brultech(House) topics
//    static final String mainTopic = "dashbox/vickeryranch/main";
//    static final String wellPumpTopic = "dashbox/vickeryranch/wellPump";
//    static final String evChargerTopic = "dashbox/vickeryranch/evCharger";
//    static final String southWallPlugTopic = "dashbox/vickeryranch/southWallPlug";
//    static final String airCompressorTopic = "dashbox/vickeryranch/airCompressor";
//    static final String southWest240Topic = "dashbox/vickeryranch/southWest240";
//    static final String welderTopic = "dashbox/vickeryranch/welder";
//    static final String dustCollectorTopic = "dashbox/vickeryranch/dustCollector";
//    static final String wetWallTopic = "dashbox/vickeryranch/wetWall";
//    static final String southWest120Topic = "dashbox/vickeryranch/southWest120";
//    static final String solarRoomTempFTopic = "dashbox/vickeryranch/solarRoomTempF";
//    static final String solarRoomTempCTopic = "dashbox/vickeryranch/solarRoomTempC";
//    static final String entryTopic = "dashbox/vickeryranch/entry";
//    static final String diningRoomHeaterTopic = "dashbox/vickeryranch/diningRoomHeater";
//    static final String hallLightsPlugsTopic = "dashbox/vickeryranch/hallLightsPlugs";
//    static final String kitchenDiningLightsTopic = "dashbox/vickeryranch/kitchenDiningLights";
//    static final String kitchenWestWallPlugsTopic = "dashbox/vickeryranch/kitchenWestWallPlugs";
//    static final String kitchenSouthWallPlugsTopic = "dashbox/vickeryranch/kitchenSouthWallPlugs";
//    static final String washingMachineTopic = "dashbox/vickeryranch/washingMachine";
//    static final String dryerTopic = "dashbox/vickeryranch/dryer";
//    static final String masterBathPelletTopic = "dashbox/vickeryranch/masterBathPellet";
//    static final String masterBedroomTopic = "dashbox/vickeryranch/masterBedroom";
//    static final String kateOfficeTopic = "dashbox/vickeryranch/kateOffice";
//    static final String ericOfficeTopic = "dashbox/vickeryranch/ericOffice";
//    static final String livingroomPelletTVTopic = "dashbox/vickeryranch/livingroomPelletTV";
//    static final String stoveDishwasherTopic = "dashbox/vickeryranch/stoveDishwasher";
//    static final String refrigeratorTopic = "dashbox/vickeryranch/refrigerator";
//    static final String livingroomLightTopic = "dashbox/vickeryranch/livingroomLight";
//    static final String utilityRoomPlugsTopic = "dashbox/vickeryranch/utilityRoomPlugs";
//    static final String utilityRoomTempFTopic = "dashbox/vickeryranch/utilityRoomTempF";
//    static final String utilityRoomTempCTopic = "dashbox/vickeryranch/utilityRoomTempC";
//    static final String houseVoltageTopic = "dashbox/vickeryranch/houseVoltage";

    private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.MQTT");
    private MqttClient client;
    private final String mqttClientID;
    private final String broker;
    private final String username;
    private final String password;
    private final int qos = 2;


    public MqttHandler() {
        java.util.Map<String, String> envars = System.getenv();
        mqttClientID = envars.getOrDefault("MQTT_CLIENT_ID", "solar_server");
//        broker = envars.getOrDefault("MQTT_BROKER", "ssl://s5f11317.ala.us-east-1.emqxsl.com:8883");
//        username = envars.getOrDefault("MQTT_USERNAME", "home@fiedlervickery.com");
//        password = envars.getOrDefault("MQTT_PASSWORD", "@hcnhY4zEvvGamr");
        broker = envars.getOrDefault("MQTT_BROKER", "tcp://192.168.211.13:1883");
        username = envars.get("MQTT_USERNAME");
        password = envars.get("MQTT_PASSWORD");
    }

    public boolean connect() {
        try {
            MemoryPersistence persistence = new MemoryPersistence();
            client = new MqttClient(broker, mqttClientID, persistence);

            // MQTT connection option
            MqttConnectOptions connOpts = new MqttConnectOptions();
            if (username != null && password != null) {
                connOpts.setUserName(username);
                connOpts.setPassword(password.toCharArray());
            }
            // retain session
            connOpts.setCleanSession(true);

            // set callback
            client.setCallback(new PushCallback());

            // establish a connection
            client.connect(connOpts);

            return client.isConnected();
        } catch (MqttException me) {
            System.out.println("reason " + me.getReasonCode());
            System.out.println("msg " + me.getMessage());
            System.out.println("loc " + me.getLocalizedMessage());
            System.out.println("cause " + me.getCause());
            System.out.println("excep " + me);
            me.printStackTrace();
            return false;
        }
    }

    public void disconnect() {
		try {
			client.disconnect();
		} catch (MqttException e) {
			logger.warning("Failed to disconnect from MQTT Broker " + e);
		}
	}

    public TimerTask getPollingTask(MqttDataProvider[] dataProviders) {
        return new TimerTask() {
            public void run() {
                if (!client.isConnected()) {
                    connect();
                }
                System.out.println("Started Sending");
                for (MqttDataProvider dataProvider : dataProviders) {
                    MqttPayload[] payloads = dataProvider.getPayloads();
                    for (MqttPayload data : payloads) {
                        MqttMessage message = data.getMqttMessage();
                        message.setQos(qos);
						try {
                            if (!data.isDuplicate()) {
                                client.publish(data.getMqttTopic(), message);
                            }
						} catch (MqttException e) {
							logger.log(Level.SEVERE, "Failed to publish message", e);
						}
					}
                }
                System.out.println("Finished Sending");
            }
        };
    }

//    public void someFunction() {
//        int qos = 2;
//
//        MemoryPersistence persistence = new MemoryPersistence();
//
//        try {
//            MqttClient client = new MqttClient(broker, mqttClientID, persistence);
//
//            // MQTT connection option
//            MqttConnectOptions connOpts = new MqttConnectOptions();
//            connOpts.setUserName(username);
//            connOpts.setPassword(password.toCharArray());
//            // retain session
//            connOpts.setCleanSession(true);
//
//            // set callback
//            client.setCallback(new PushCallback());
//
//            // establish a connection
//            client.connect(connOpts);
//
////            System.out.println("Publishing message: " + content);
//
//            // Subscribe
//            client.subscribe(currentLoadTopic);
//            client.subscribe(batteryVoltageTopic);
//            client.subscribe("combox/test");
//
//            // Required parameters for message publishing
//            MqttMessage message = new MqttMessage("test_content".getBytes());
//            message.setQos(qos);
//            client.publish("combox/test", message);
//            System.out.println("Message published");
//
//            client.disconnect();
//            System.out.println("Disconnected");
//            client.close();
//
//        } catch (MqttException me) {
//            System.out.println("reason " + me.getReasonCode());
//            System.out.println("msg " + me.getMessage());
//            System.out.println("loc " + me.getLocalizedMessage());
//            System.out.println("cause " + me.getCause());
//            System.out.println("excep " + me);
//            me.printStackTrace();
//        }
//    }
}

class PushCallback implements MqttCallback
{
    private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.MQTT");
    @Override
    public void connectionLost(Throwable throwable) {
        logger.warning("Connection lost");
        // Look at restarting the connection
    }

    @Override
    public void messageArrived(String topic, MqttMessage mqttMessage) throws Exception {
//        System.out.println("Topic arrived: " + topic + " with message: " + mqttMessage.toString());
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken iMqttDeliveryToken) {
//        System.out.println("Delivery Complete");
    }
}
