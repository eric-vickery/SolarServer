package com.fiedlervickery;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

public class ModBus {

    private final byte READ_REGISTER_COMMAND = 0x03;
    private final byte[] HEADER_DATA = {0x01, 0x15, 0x00, 0x00, 0x00, 0x06};

    private Socket client;
    private String address = "";
    private int port = 0;
    private Logger logger = Logger.getLogger(ModBus.class.getName());

    public boolean connect(String address, int port) {
        this.address = address;
        this.port = port;

        try {
            client = new Socket(address, port);
            logger.info("COMBOX - Connected");
            return true;
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Connection failed", e);
            return false;
        }
    }

    public boolean reconnect() {
        try {
            client = new Socket(address, port);
            logger.warning("COMBOX - Reconnected");
            return true;
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Reconnection failed", e);
            return false;
        }
    }

    public List<Byte> readRegisters(byte slaveID, short startingRegister, int numRegistersToRead) {
        List<Byte> receivedData = new ArrayList<>();

        if (client != null && client.isConnected()) {
            byte[] dataToSend = buildPacketToSend(HEADER_DATA, slaveID, startingRegister, numRegistersToRead);

            try {
                OutputStream outputStream = client.getOutputStream();
                outputStream.write(dataToSend);
                outputStream.flush();

                InputStream inputStream = client.getInputStream();
                byte[] header = new byte[9];
                int bytesRead = inputStream.read(header);

                if (bytesRead == -1 || header[7] > (byte) 0x80) {
                    return receivedData;
                }

                int dataLength = header[8];
                byte[] data = new byte[dataLength];
                bytesRead = inputStream.read(data);

                if (bytesRead != -1) {
                    for (byte b : data) {
                        receivedData.add(b);
                    }
                }
            } catch (IOException e) {
                logger.warning("COMBOX - Received the following error in the call readRegisters - " + e.getMessage());
                reconnect();
            }
        }
        return receivedData;
    }

    public byte[] buildPacketToSend(byte[] headerData, byte slaveID, short startingRegister, int numRegistersToRead) {
        List<Byte> combinedData = new ArrayList<>();

        for (byte b : headerData) {
            combinedData.add(b);
        }
        combinedData.add(slaveID);
        combinedData.add(READ_REGISTER_COMMAND);
        combinedData.add((byte) (startingRegister >> 8));
        combinedData.add((byte) (startingRegister & 0x00FF));
        combinedData.add((byte) 0x00);
        combinedData.add((byte) numRegistersToRead);

        byte[] result = new byte[combinedData.size()];
        for (int i = 0; i < combinedData.size(); i++) {
            result[i] = combinedData.get(i);
        }

        return result;
    }

    public String getString(byte slaveID, short startingRegister, int numRegistersToRead) {
        List<Byte> data = readRegisters(slaveID, startingRegister, numRegistersToRead);

        List<Byte> strippedData = stripTrailingCrud(data);

        byte[] byteArray = new byte[strippedData.size()];
        for (int i = 0; i < strippedData.size(); i++) {
            byteArray[i] = strippedData.get(i);
        }

        return new String(byteArray);
    }

    public List<Byte> stripTrailingCrud(List<Byte> data) {
        List<Byte> newArray = new ArrayList<>();

        for (byte element : data) {
            if (element != (byte) 255) {
                newArray.add(element);
            }
        }

        return newArray;
    }
}