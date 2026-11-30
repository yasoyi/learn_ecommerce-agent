package com.demo.logistics.agent;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SessionMemory {

    public static class Session {
        public String sessionId;
        public String lastOrderNo;
        public String lastIntent;
        /** 用户消息；与 historyReplies 一一对应，用来还给模型真实的对话上下文。 */
        public List<String> history = new ArrayList<>();
        public List<String> historyReplies = new ArrayList<>();
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public Session get(String sessionId) {
        return sessions.computeIfAbsent(sessionId, id -> {
            Session s = new Session();
            s.sessionId = id;
            return s;
        });
    }

    public void clear() {
        sessions.clear();
    }
}
