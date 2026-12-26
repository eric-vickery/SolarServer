package com.fiedlervickery.combox;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fiedlervickery.mqtt.MqttPayload;
import org.eclipse.paho.client.mqttv3.MqttMessage;

public class Register implements MqttPayload {
    // Charger Status
    private static final int CHARGER_NOT_CHARGING = 768;
    private static final int CHARGER_BULK = 769;
    private static final int CHARGER_ABSORB = 770;
    private static final int CHARGER_OVERCHARGE = 771;
    private static final int CHARGER_EQUALIZE = 772;
    private static final int CHARGER_FLOAT = 773;
    private static final int CHARGER_NO_FLOAT = 774;
    private static final int CHARGER_ABSORB_EXIT_PENDING = 786;

    private final int address;
    private final String name;
    private final String type;
    private final int length;
    private final boolean readOnly;
    private final String units;
    private final Float scale;
    private final Float offset;
    private final byte deviceID;
    private final String mqttTopic;
    private final boolean retainMqttMessage;
    private Object data;
    private boolean duplicate;

    @JsonCreator
    public Register(@JsonProperty("address") String address, @JsonProperty("name") String name,
                    @JsonProperty("type") String type, @JsonProperty("length") int length,
                    @JsonProperty("readOnly") boolean readOnly, @JsonProperty("units") String units,
                    @JsonProperty("scale") Float scale, @JsonProperty("offset") Float offset,
                    @JsonProperty("deviceId") String deviceID, @JsonProperty("mqttTopic") String mqttTopic, @JsonProperty("retainMqttMessage") boolean retainMqttMessage) {
        this.address = Integer.parseInt(address, 16);
        this.name = name;
        this.type = type;
        this.length = length;
        this.readOnly = readOnly;
        this.units = units;
        this.scale = scale;
        this.offset = offset;
        this.deviceID = (byte)Integer.parseInt(deviceID, 16);
        this.mqttTopic = mqttTopic;
        this.retainMqttMessage = retainMqttMessage;
    }

    public int getAddress() {
        return address;
    }

    public String getType() {
        return type;
    }

    public int getLength() {
        return length;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public String getUnits() {
        return units;
    }

    public Float getScale() {
        return scale;
    }

    public Float getOffset() {
        return offset;
    }

    public byte getDeviceID() {
        return deviceID;
    }

    public Object getData() {
        return this.data;
    }

    public void setData(Object data) {
        if (data instanceof Float) {
            if (this.data == null || ((Float)data).floatValue() != ((Float)this.data).floatValue()) {
                this.data = data;
                this.duplicate = false;
            }
            else {
                this.duplicate = true;
            }
        }
        else if (data instanceof Integer) {
            if (this.data == null || ((Integer)data).intValue() != ((Integer)this.data).intValue()) {
                this.data = data;
                this.duplicate = false;
            }
            else {
                this.duplicate = true;
            }
        } else if (data instanceof String) {
            if (this.data == null || !((String)data).equals(((String)this.data))) {
                this.data = data;
                this.duplicate = false;
            }
            else {
                this.duplicate = true;
            }
        }
    }

    // Special case for turning the charging status int into a string representation
    public String getChargerStatusString(int chargeStatus) {
        switch (chargeStatus) {
            case CHARGER_NOT_CHARGING:
                return "Not Charging";
            case CHARGER_BULK:
                return "Bulk";
            case CHARGER_ABSORB:
                return "Absorb";
            case CHARGER_OVERCHARGE:
                return "Overcharge";
            case CHARGER_FLOAT:
                return "Float";
            case CHARGER_ABSORB_EXIT_PENDING:
                return "Absorb Exit Pending";
            default:
                return "Unknown";
        }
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
        MqttMessage mqttMessage = new MqttMessage("".getBytes());

        if (data instanceof Float) {
            mqttMessage = new MqttMessage(String.format("%.2f", (Float)data).getBytes());
        }
        else if (data instanceof Integer) {
            // Special case for "Charger Status"
            if (name.compareTo("Charger Status") == 0) {
                mqttMessage = new MqttMessage(getChargerStatusString((Integer) data).getBytes());
            } else {
                mqttMessage = new MqttMessage(String.format("%d", (Integer) data).getBytes());
            }
        } else if (data instanceof String) {
            mqttMessage = new MqttMessage(((String) data).getBytes());
        }

        mqttMessage.setRetained(retainMqttMessage);
        return mqttMessage;
    }

    @Override
    public String getRawMessageAsString() {
        String dataAsString = "";

        if (data instanceof Float) {
            dataAsString = String.format("%.2f", (Float)data);
        }
        else if (data instanceof Integer) {
            // Special case for "Charger Status"
            if (name.compareTo("Charger Status") == 0) {
                dataAsString = getChargerStatusString((Integer) data);
            } else {
                dataAsString = String.format("%d", (Integer) data);
            }
        } else if (data instanceof String) {
            dataAsString = String.format("%s", data);
        }
        return dataAsString;
    }

    @Override
    public int getRawMessageAsInt() {
        int dataAsInt = 0;

        if (data instanceof Float) {
            dataAsInt = ((Float) data).intValue();
        }
        else if (data instanceof Integer) {
            dataAsInt = ((Integer) data);
        }

        return dataAsInt;
    }

    @Override
    public double getRawMessageAsDouble() {
        double dataAsDouble = 0.0f;

        if (data instanceof Float) {
            dataAsDouble = ((Float) data).doubleValue();
        }
        else if (data instanceof Integer) {
            dataAsDouble = ((Integer) data).doubleValue();
        }

        return dataAsDouble;
    }
}
