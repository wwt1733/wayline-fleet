package io.github.wwt1733.wayline;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.*;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.LineBasedFrameDecoder;
import io.netty.handler.codec.string.StringDecoder;
import io.netty.handler.codec.string.StringEncoder;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import static io.github.wwt1733.wayline.Protocol.*;

/** LF framed TCP for upstream gateways on a trusted private link. End TLS at the ingress. */
@Component
public class DeviceGateway {
    public record Frame(String key, @NotNull @Valid Batch batch) {}
    private final TelemetryService service;
    private final ApiAccess access;
    private final ObjectMapper json;
    private final Validator validator;
    private final MeterRegistry meters;
    private final String bind;
    private final int port;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 8, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), new ThreadPoolExecutor.AbortPolicy());
    private EventLoopGroup group;
    private Channel listener;

    public DeviceGateway(TelemetryService service, ApiAccess access, ObjectMapper json, Validator validator,
                         MeterRegistry meters, @Value("${server.address}") String bind,
                         @Value("${TCP_PORT:-1}") int port) {
        this.service = service;
        this.access = access;
        this.json = json;
        this.validator = validator;
        this.meters = meters;
        this.bind = bind;
        this.port = port;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() throws InterruptedException {
        if (port < 0) return;
        if (!access.hasFeedKey()) throw new IllegalStateException("TCP needs FEED_KEY");
        group = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        listener = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.SO_KEEPALIVE, true)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override protected void initChannel(SocketChannel socket) {
                        socket.pipeline().addLast(new ReadTimeoutHandler(60),
                                new LineBasedFrameDecoder(131072, true, true),
                                new StringDecoder(StandardCharsets.UTF_8),
                                new StringEncoder(StandardCharsets.UTF_8), new Receiver());
                    }
                }).bind(bind, port).sync().channel();
    }

    String decode(String line) {
        Frame frame;
        try {
            frame = json.readValue(line,Frame.class);
            if (frame==null || !access.ingest(frame.key())) return error("unauthorized");
            if (!validator.validate(frame).isEmpty()) return error("invalid");
        } catch (RuntimeException bad) { return error("invalid"); }
        try {
            var result = service.ingest(frame.batch());
            return json.writeValueAsString(result);
        } catch (Conflict e) { return error("conflicting_id"); }
          catch (Missing e) { return error("vehicle_not_found"); }
          catch (IllegalArgumentException e) { return error("invalid"); }
          catch (RuntimeException unavailable) { return error("retry"); }
    }

    private String error(String code) {
        meters.counter("wayline.tcp.rejected","reason",code).increment();
        return "{\"error\":\""+code+"\"}";
    }

    // Only the channel event loop touches the deque. Keep pipelined frames ordered.
    final class Receiver extends SimpleChannelInboundHandler<String> {
        private final ArrayDeque<String> pending = new ArrayDeque<>();
        private boolean busy;

        @Override protected void channelRead0(ChannelHandlerContext ctx, String line) {
            if (pending.size() >= 8) {
                meters.counter("wayline.tcp.rejected","reason","pipeline").increment();
                ctx.close();
                return;
            }
            pending.addLast(line);
            if (!busy) next(ctx);
        }

        private void next(ChannelHandlerContext ctx) {
            if (!ctx.channel().isActive()) return;
            String line = pending.pollFirst();
            busy = line != null;
            ctx.channel().config().setAutoRead(!busy);
            if (!busy) return;
            try {
                workers.execute(() -> {
                    String reply = decode(line);
                    ctx.executor().execute(() -> {
                        if (!ctx.channel().isActive()) return;
                        ctx.writeAndFlush(reply+"\n").addListener(f -> {
                            if (!f.isSuccess() || reply.contains("\"unauthorized\"")) ctx.close();
                            else next(ctx);
                        });
                    });
                });
            } catch (RejectedExecutionException e) {
                ctx.writeAndFlush(error("busy")+"\n").addListener(ChannelFutureListener.CLOSE);
            }
        }
        @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) { ctx.close(); }
    }

    @PreDestroy void stop() {
        if (listener != null) listener.close().awaitUninterruptibly();
        workers.shutdown();
        if (group != null) group.shutdownGracefully();
    }
}
