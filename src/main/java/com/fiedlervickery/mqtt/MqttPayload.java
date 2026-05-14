package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.MqttMessage;

public interface MqttPayload {
	public String getName();
	public boolean isDuplicate();
	public String getMqttTopic();
	public MqttMessage getMqttMessage();
	public String getRawMessageAsString();
	public int getRawMessageAsInt();
	public double getRawMessageAsDouble();
}
