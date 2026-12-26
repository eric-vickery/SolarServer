package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.MqttMessage;

import java.nio.charset.StandardCharsets;

/** Text counterpart of {@link MqttField}. An empty retained message would delete the topic, so always set a value. */
public class MqttTextField implements MqttPayload {
    private final String name;
    private final String mqttTopic;
    private final boolean retainMqttMessage;
    private String data = "";
    private boolean duplicate;

    public MqttTextField(String name, String mqttTopic, boolean retainMqttMessage) {
        this.name = name;
        this.mqttTopic = mqttTopic;
        this.retainMqttMessage = retainMqttMessage;
    }

    public void setData(String data) {
        duplicate = this.data.equals(data);
        this.data = data;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public boolean isDuplicate() {
        return duplicate;
    }

    @Override
    public String getMqttTopic() {
        return mqttTopic;
    }

    @Override
    public MqttMessage getMqttMessage() {
        MqttMessage mqttMessage = new MqttMessage(data.getBytes(StandardCharsets.UTF_8));
        mqttMessage.setRetained(retainMqttMessage);
        return mqttMessage;
    }

    @Override
    public String getRawMessageAsString() {
        return data;
    }

    @Override
    public int getRawMessageAsInt() {
        return 0;
    }

    @Override
    public double getRawMessageAsDouble() {
        return 0.0;
    }
}
