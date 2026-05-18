package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.MqttMessage;

public interface MqttPublisher {
    boolean connect();
    void disconnect();
    void publish(String topic, MqttMessage message);
}
