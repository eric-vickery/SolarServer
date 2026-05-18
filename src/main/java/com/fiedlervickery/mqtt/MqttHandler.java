package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.util.List;
import java.util.Map;
import java.util.TimerTask;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MqttHandler implements MqttPublisher {
    private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.MQTT");
    private MqttClient client;
    private final String mqttClientID;
    private final String broker;
    private final String username;
    private final String password;
    private final int qos = 2;


    public MqttHandler() {
        Map<String, String> envars = System.getenv();
        mqttClientID = envars.getOrDefault("MQTT_CLIENT_ID", "combox_server");
//        broker = envars.getOrDefault("MQTT_BROKER", "ssl://s5f11317.ala.us-east-1.emqxsl.com:8883");
//        username = envars.getOrDefault("MQTT_USERNAME", "home@fiedlervickery.com");
//        password = envars.getOrDefault("MQTT_PASSWORD", "@hcnhY4zEvvGamr");
//        broker = envars.getOrDefault("MQTT_BROKER", "tcp://192.168.211.13:1883");
        broker = envars.getOrDefault("MQTT_BROKER", "tcp://192.168.211.3:1883");
        username = envars.get("MQTT_USERNAME");
        password = envars.get("MQTT_PASSWORD");
    }

    public MqttHandler(String broker, String mqttClientID, String username, String password) {
        this.broker = broker;
        this.mqttClientID = mqttClientID;
        this.username = username;
        this.password = password;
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

    public static TimerTask getPollingTask(List<MqttPublisher> publishers, MqttDataProvider[] dataProviders) {
        return new TimerTask() {
            public void run() {
                System.out.println("Started Sending");
                for (MqttDataProvider dataProvider : dataProviders) {
                    for (MqttPayload data : dataProvider.getPayloads()) {
                        if (data.isDuplicate()) continue;
                        MqttMessage message = data.getMqttMessage();
                        for (MqttPublisher publisher : publishers) {
                            publisher.publish(data.getMqttTopic(), message);
                        }
                    }
                }
                System.out.println("Finished Sending");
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
