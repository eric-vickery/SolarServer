package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.MqttMessage;

import java.util.TimerTask;

public class ConsoleMqttHandler implements MqttPublisher {

    private final long publishFrequencyMs;

    public ConsoleMqttHandler() {
        this.publishFrequencyMs = Long.parseLong(
                System.getenv().getOrDefault("MQTT_PUBLISHING_FREQ", "5000"));
    }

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
                        if (data.isDuplicate()) continue;
                        publish(data.getMqttTopic(), data.getMqttMessage());
                    }
                }
            }
        };
    }
}
