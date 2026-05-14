package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.util.List;
import java.util.Map;
import java.util.TimerTask;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MqttHandler {
    private final Logger logger = Logger.getLogger("com.fiedlervickery.SolarServer.MQTT");
    private MqttClient client;
    private final String mqttClientID;
    private final String broker;
    private final String username;
    private final String password;
    private final int qos = 2;


    public MqttHandler() {
        Map<String, String> envars = System.getenv();
        mqttClientID = envars.getOrDefault("MQTT_CLIENT_ID", "solar_server");
//        broker = envars.getOrDefault("MQTT_BROKER", "ssl://s5f11317.ala.us-east-1.emqxsl.com:8883");
//        username = envars.getOrDefault("MQTT_USERNAME", "home@fiedlervickery.com");
//        password = envars.getOrDefault("MQTT_PASSWORD", "@hcnhY4zEvvGamr");
        broker = envars.getOrDefault("MQTT_BROKER", "tcp://192.168.211.13:1883");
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

    public static TimerTask getPollingTask(List<MqttHandler> handlers, MqttDataProvider[] dataProviders) {
        return new TimerTask() {
            public void run() {
                System.out.println("Started Sending");
                for (MqttDataProvider dataProvider : dataProviders) {
                    MqttPayload[] payloads = dataProvider.getPayloads();
                    for (MqttPayload data : payloads) {
                        if (data.isDuplicate()) continue;
                        MqttMessage message = data.getMqttMessage();
                        for (MqttHandler handler : handlers) {
                            if (!handler.client.isConnected()) {
                                handler.connect();
                            }
                            message.setQos(handler.qos);
                            try {
                                handler.client.publish(data.getMqttTopic(), message);
                            } catch (MqttException e) {
                                handler.logger.log(Level.SEVERE, "Failed to publish message", e);
                            }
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
