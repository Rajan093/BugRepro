package io.bugrepro.core;

import java.util.LinkedHashMap;
import java.util.Map;

/** Receives live progress events (shown in the UI over server-sent events, or printed by the CLI). */
public interface EventSink {

    void event(Map<String, Object> e);

    default void step(String name, String status, String detail) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("type", "step");
        e.put("name", name);
        e.put("status", status);
        e.put("detail", detail);
        event(e);
    }

    default void log(String msg) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("type", "log");
        e.put("message", msg);
        event(e);
    }

    EventSink NONE = e -> { };
}
