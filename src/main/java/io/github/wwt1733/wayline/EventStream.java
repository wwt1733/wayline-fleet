package io.github.wwt1733.wayline;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import jakarta.annotation.PreDestroy;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableWebSocket
public class EventStream extends TextWebSocketHandler implements WebSocketConfigurer {
    public record Subscribe(String key, long after) {}
    static final class Client {
        final long connected = System.nanoTime();
        final AtomicBoolean sending = new AtomicBoolean();
        volatile long cursor = -1;
    }

    private final ConcurrentMap<WebSocketSession,Client> clients = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(2,4,20,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(100),new ThreadPoolExecutor.AbortPolicy());
    private final ApiAccess access;
    private final FleetQueries query;
    private final ObjectMapper mapper;
    public EventStream(ApiAccess access, FleetQueries query, ObjectMapper mapper) {
        this.access=access;
        this.query=query;
        this.mapper=mapper;
    }

    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this,"/stream");
    }
    @Override public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        if (clients.size()>=100) { session.close(CloseStatus.SERVICE_OVERLOAD); return; }
        session.setTextMessageSizeLimit(2048);
        clients.put(session,new Client());
    }
    @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        var client = clients.get(session);
        try {
            var s=mapper.readValue(message.getPayload(),Subscribe.class);
            if (client != null && client.cursor<0 && s.after()>=0 && access.operator(s.key())) {
                client.cursor=s.after();
                return;
            }
        } catch (RuntimeException bad) { /* close with no echo of the key */ }
        session.close(CloseStatus.POLICY_VIOLATION);
    }
    @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        clients.remove(session);
    }
    private void drop(WebSocketSession s) {
        clients.remove(s);
        try { s.close(CloseStatus.GOING_AWAY); } catch (IOException ignored) {}
    }

    @Scheduled(fixedDelay=750)
    public void publish() {
        clients.forEach((session,c) -> {
            if (c.cursor<0) {
                if (System.nanoTime()-c.connected>TimeUnit.SECONDS.toNanos(8)) drop(session);
                return;
            }
            if (!c.sending.compareAndSet(false,true)) return;
            try {
                io.execute(() -> {
                    try {
                        var next = query.events(c.cursor,100);
                        if (!next.isEmpty()) {
                            session.sendMessage(new TextMessage(mapper.writeValueAsString(next)));
                            c.cursor=next.get(next.size()-1).id();
                        }
                    } catch (IOException | RuntimeException error) {
                        drop(session);
                    } finally { c.sending.set(false); }
                });
            } catch (RejectedExecutionException busy) {
                c.sending.set(false);
                drop(session);
            }
        });
    }

    @PreDestroy void shutdown() {
        clients.keySet().forEach(this::drop);
        io.shutdown();
    }
}
