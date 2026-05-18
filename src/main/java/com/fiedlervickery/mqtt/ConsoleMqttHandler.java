package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.MqttMessage;

public class ConsoleMqttHandler implements MqttPublisher {

    @Override
    public boolean connect() {
        System.out.println("[ConsoleMqttHandler] Connected (console only - no broker)");
        return true;
    }

    @Override
    public void disconnect() {
        System.out.println("[ConsoleMqttHandler] Disconnected");
    }

    @Override
    public void publish(String topic, MqttMessage message) {

        System.out.printf("[MQTT] %s -> %s%n", topic, message);
    }
}
