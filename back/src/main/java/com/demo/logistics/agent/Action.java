package com.demo.logistics.agent;

import java.util.Map;

/** 一次工具调用的意图单元。 */
public record Action(String tool, Map<String, Object> args) {

    public static Action of(String tool, Map<String, Object> args) {
        return new Action(tool, args);
    }
}
