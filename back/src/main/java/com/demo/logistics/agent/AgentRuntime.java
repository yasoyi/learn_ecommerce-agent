package com.demo.logistics.agent;

import com.demo.logistics.agent.plan.LlmPlanner;
import com.demo.logistics.db.Repo;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class AgentRuntime {

    private final Repo repo;
    private final SessionMemory memory;
    private final LlmPlanner planner;
    private final ObjectMapper mapper = new ObjectMapper();

    public AgentRuntime(Repo repo, SessionMemory memory, LlmPlanner planner) {
        this.repo = repo;
        this.memory = memory;
        this.planner = planner;
    }

    public ChatResponse chat(String sessionId, String actor, String message) {
        SessionMemory.Session session = memory.get(sessionId);
        ChatResponse resp = planner.handle(session, actor, message);

        session.history.add(message);
        session.historyReplies.add(resp.reply());
        session.lastIntent = resp.intent();

        try {
            repo.insertLog(sessionId, actor, message, resp.intent(),
                    mapper.writeValueAsString(resp.steps().stream()
                            .map(s -> Map.of("tool", s.tool(), "ok", s.ok())).toList()),
                    resp.reply(), resp.ok(), resp.latencyMs());
        } catch (Exception ignored) {
        }
        return resp;
    }
}
