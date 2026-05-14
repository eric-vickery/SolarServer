package com.fiedlervickery.combox;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

public class Registers {
    private final Map<String, Register> registers;

    @JsonCreator
    public Registers(@JsonProperty("registers") Map<String, Register> registers) {
        this.registers = registers;
    }

    public Map<String, Register> getRegisters() {
        return registers;
    }
}

