package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.MqttMessage;

import java.util.TimerTask;

public interface MqttPublisher {
    boolean connect();
    void disconnect();
    void publish(String topic, MqttMessage message);
    long getPublishFrequencyMs();
    TimerTask getPollingTask(MqttDataProvider[] dataProviders);
}
