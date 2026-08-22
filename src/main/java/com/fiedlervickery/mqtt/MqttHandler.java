package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.util.Map;
import java.util.TimerTask;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MqttHandler implements MqttPublisher {
    private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.MQTT");
    private MqttClient client;
    private static final String mqttClientID = "solar_server";
    // ssl://he3d52df.ala.us-east-1.emqxsl.com:8883
    private final String broker;
    private final String brokerName;
    private final String username;
    private final String password;
    private final long publishFrequencyMs;
    private final int qos = 2;

    public MqttHandler() {
        Map<String, String> envars = System.getenv();
        broker             = envars.get("MQTT_BROKER");
        brokerName         = envars.get("MQTT_BROKER_NAME");
        username           = envars.get("MQTT_USERNAME");
        password           = envars.get("MQTT_PASSWORD");
        publishFrequencyMs = Long.parseLong(envars.getOrDefault("MQTT_PUBLISHING_FREQ", "5000"));
        logger.info("MQTT Broker Name: " + brokerName + " | Publish frequency: " + publishFrequencyMs + "ms");
    }

    public MqttHandler(String broker, String brokerName, String username, String password, long publishFrequencyMs) {
        this.broker             = broker;
        this.brokerName         = brokerName;
        this.username           = username;
        this.password           = password;
        this.publishFrequencyMs = publishFrequencyMs;
        logger.info("MQTT Broker Name: " + brokerName + " | Publish frequency: " + publishFrequencyMs + "ms");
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
            logger.log(Level.SEVERE, me.getMessage(), me);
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

    @Override
    public void publish(String topic, MqttMessage message) {
        if (!client.isConnected()) {
            connect();
        }
        message.setQos(qos);
        try {
            client.publish(topic, message);
        } catch (MqttException e) {
            logger.log(Level.SEVERE, "Failed to publish message", e);
        }
    }

    @Override
    public long getPublishFrequencyMs() {
        return publishFrequencyMs;
    }

    @Override
    public TimerTask getPollingTask(MqttDataProvider[] dataProviders) {
        return new TimerTask() {
            public void run() {
                for (MqttDataProvider dataProvider : dataProviders) {
                    for (MqttPayload data : dataProvider.getPayloads()) {
//                        if (data.isDuplicate()) continue;
                        publish(data.getMqttTopic(), data.getMqttMessage());
                    }
                }
            }
        };
    }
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
