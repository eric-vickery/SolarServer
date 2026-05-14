package com.fiedlervickery.mqtt;

import org.eclipse.paho.client.mqttv3.MqttMessage;

public class MqttField implements MqttPayload {
	private final String name;
	private final String mqttTopic;
	private final boolean retainMqttMessage;
	private double data;
	private boolean duplicate;

	public MqttField(String name, String mqttTopic, boolean retainMqttMessage) {
		this.name = name;
		this.mqttTopic = mqttTopic;
		this.retainMqttMessage = retainMqttMessage;
	}

	public void setData(double data) {
		if (this.data != data) {
			this.data = data;
			this.duplicate = false;
		}
		else {
			this.duplicate = true;
		}
	}

	public double getData() {
		return data;
	}

	public boolean isRetainMqttMessage() {
		return retainMqttMessage;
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
		MqttMessage mqttMessage = new MqttMessage(String.format("%.2f", data).getBytes());
		mqttMessage.setRetained(retainMqttMessage);
		return mqttMessage;
	}

	@Override
	public String getRawMessageAsString() {
		return String.format("%.2f", data);
	}

	@Override
	public int getRawMessageAsInt() {
		return ((Double)data).intValue();
	}

	@Override
	public double getRawMessageAsDouble() {
		return data;
	}
}
