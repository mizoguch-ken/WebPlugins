package ken.mizoguch.webviewer.capai;

import com.google.gson.JsonObject;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.concurrent.GlobalEventExecutor;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javafx.application.Platform;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import javax.swing.event.EventListenerList;
import ken.mizoguch.webviewer.capai.common.LinkBoxEnums;
import ken.mizoguch.webviewer.capai.common.LinkBoxProtocol;

/**
 * Asynchronous Netty TCP server handling Link Box III push frames ({@code AKATT}, {@code t}, and {@code SCANAK}).
 *
 * @author mizoguch-ken
 */
public final class LinkBoxServer extends Service<Void> {

    private static final int WORKER_THREADS = 2;

    private final LinkBoxServer self_;
    private final EventListenerList eventListenerList_;
    private final LinkBoxServerFrameParser frameParser_;
    private final ChannelGroup activeChannels_;

    private final AtomicLong akattCount_ = new AtomicLong();
    private final AtomicLong barcodeSingleCount_ = new AtomicLong();
    private final AtomicLong barcodeMultiCount_ = new AtomicLong();
    private final AtomicLong ackCount_ = new AtomicLong();
    private final AtomicLong nakCount_ = new AtomicLong();
    private final AtomicLong errorCount_ = new AtomicLong();

    private final Object lifecycleLock_ = new Object();
    private final AtomicLong sessionSeq_ = new AtomicLong();
    private long activeSessionId_;
    private CountDownLatch activeStopLatch_;

    private EventLoopGroup bossGroup_;
    private EventLoopGroup workerGroup_;
    private Channel serverChannel_;

    private volatile int serverPort_;
    private volatile String bindAddress_;
    private volatile LinkBoxServerMessage lastMessage_;
    private volatile boolean running_;

    public LinkBoxServer() {
        self_ = this;
        eventListenerList_ = new EventListenerList();
        frameParser_ = new LinkBoxServerFrameParser();
        activeChannels_ = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
        setListenPort(LinkBoxProtocol.DEFAULT_SERVER_PORT);
    }

    public void addLinkBoxServerListener(LinkBoxServerListener listener) {
        boolean isListener = false;
        for (LinkBoxServerListener lbsl : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
            if (lbsl == listener) {
                isListener = true;
                break;
            }
        }
        if (!isListener) {
            eventListenerList_.add(LinkBoxServerListener.class, listener);
        }
    }

    public void removeLinkBoxServerListener(LinkBoxServerListener listener) {
        eventListenerList_.remove(LinkBoxServerListener.class, listener);
    }

    public int getListenPort() {
        return serverPort_;
    }

    public boolean setListenPort(int port) {
        if ((port <= 50000) || (port > 65535)) {
            return false;
        }
        serverPort_ = port;
        return true;
    }

    public String getBindAddress() {
        return bindAddress_;
    }

    /**
     * Configures the local bind address (IP or hostname). {@code null} or blank resets to wildcard.
     *
     * @param address local bind address, or {@code null} for all interfaces
     * @return {@code true} when valid, {@code false} if unresolvable
     */
    public boolean setBindAddress(String address) {
        if ((address == null) || address.isBlank()) {
            bindAddress_ = null;
            return true;
        }
        try {
            InetAddress resolved = InetAddress.getByName(address.trim());
            bindAddress_ = resolved.getHostAddress();
            return true;
        } catch (UnknownHostException ex) {
            exceptionCaught(ex);
            return false;
        }
    }

    public int getMaxNakRetries() {
        return frameParser_.getMaxNakRetries();
    }

    public void setMaxNakRetries(int maxNakRetries) {
        frameParser_.setMaxNakRetries(maxNakRetries);
    }

    public void clearPendingScans() {
        frameParser_.clearPendingScans();
    }

    public LinkBoxServerMessage getLastMessage() {
        return lastMessage_;
    }

    public List<String> getConnectedPeers() {
        Set<String> peers = new LinkedHashSet<>();
        for (Channel ch : activeChannels_) {
            SocketAddress addr = ch.remoteAddress();
            if (addr instanceof InetSocketAddress inet) {
                peers.add((inet.getAddress() != null) ? inet.getAddress().getHostAddress() : inet.getHostString());
            } else if (addr != null) {
                peers.add(addr.toString());
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(peers));
    }

    public JsonObject getStats() {
        JsonObject obj = new JsonObject();
        obj.addProperty("akattCount", akattCount_.get());
        obj.addProperty("barcodeSingleCount", barcodeSingleCount_.get());
        obj.addProperty("barcodeMultiCount", barcodeMultiCount_.get());
        obj.addProperty("ackCount", ackCount_.get());
        obj.addProperty("nakCount", nakCount_.get());
        obj.addProperty("errorCount", errorCount_.get());
        obj.addProperty("pendingScans", frameParser_.pendingScanCount());
        obj.addProperty("connectedPeers", activeChannels_.size());
        return obj;
    }

    public void resetStats() {
        akattCount_.set(0);
        barcodeSingleCount_.set(0);
        barcodeMultiCount_.set(0);
        ackCount_.set(0);
        nakCount_.set(0);
        errorCount_.set(0);
    }

    boolean isServerRunning() {
        return running_ || (Platform.isFxApplicationThread() && isRunning());
    }

    void onChannelActive(Channel channel, String remoteAddress) {
        activeChannels_.add(channel);
        for (LinkBoxServerListener listener : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
            listener.clientConnectedLinkBoxServer(remoteAddress);
        }
    }

    void onChannelInactive(Channel channel, String remoteAddress) {
        activeChannels_.remove(channel);
        frameParser_.onPeerDisconnected(remoteAddress);
        for (LinkBoxServerListener listener : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
            listener.clientDisconnectedLinkBoxServer(remoteAddress);
        }
    }

    @Override
    protected Task<Void> createTask() {
        return new Task<Void>() {
            @Override
            protected Void call() {
                final long mySession = sessionSeq_.incrementAndGet();
                final CountDownLatch stopLatch = new CountDownLatch(1);
                EventLoopGroup bossGroup = null;
                EventLoopGroup workerGroup = null;
                Channel serverChannel = null;
                boolean startedNotified = false;

                synchronized (lifecycleLock_) {
                    activeSessionId_ = mySession;
                    activeStopLatch_ = stopLatch;
                    running_ = true;
                }
                try {
                    if (!isCancelled() && (serverPort_ > 50000)) {
                        bossGroup = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
                        workerGroup = new MultiThreadIoEventLoopGroup(WORKER_THREADS, NioIoHandler.newFactory());
                        synchronized (lifecycleLock_) {
                            if (activeSessionId_ == mySession) {
                                bossGroup_ = bossGroup;
                                workerGroup_ = workerGroup;
                            }
                        }
                        ServerBootstrap b = new ServerBootstrap();
                        b.group(bossGroup, workerGroup)
                                .channel(NioServerSocketChannel.class)
                                .option(ChannelOption.SO_REUSEADDR, true)
                                .childOption(ChannelOption.TCP_NODELAY, true)
                                .childOption(ChannelOption.SO_KEEPALIVE, true)
                                .childHandler(new ChannelInitializer<SocketChannel>() {
                                    @Override
                                    public void initChannel(SocketChannel ch) throws Exception {
                                        ch.pipeline().addLast(new LinkBoxServerHandler(self_));
                                    }
                                });
                        String bind = bindAddress_;
                        ChannelFuture f = (bind != null)
                                ? b.bind(bind, serverPort_).sync()
                                : b.bind(serverPort_).sync();
                        serverChannel = f.channel();
                        boolean cancelledEarly;
                        synchronized (lifecycleLock_) {
                            cancelledEarly = isCancelled() || (activeSessionId_ != mySession);
                            if (!cancelledEarly) {
                                serverChannel_ = serverChannel;
                            }
                        }
                        if (cancelledEarly) {
                            serverChannel.close();
                        } else {
                            startedNotified = true;
                            for (LinkBoxServerListener listener : eventListenerList_
                                    .getListeners(LinkBoxServerListener.class)) {
                                listener.startLinkBoxServer();
                            }
                        }
                        serverChannel.closeFuture().sync();
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    exceptionCaught(ex);
                } catch (Exception ex) {
                    exceptionCaught(ex);
                } finally {
                    try {
                        synchronized (lifecycleLock_) {
                            if (activeSessionId_ == mySession) {
                                running_ = false;
                                serverChannel_ = null;
                                bossGroup_ = null;
                                workerGroup_ = null;
                                activeStopLatch_ = null;
                            }
                        }
                        shutdownGroups(workerGroup, bossGroup);
                        if (startedNotified) {
                            for (LinkBoxServerListener listener : eventListenerList_
                                    .getListeners(LinkBoxServerListener.class)) {
                                listener.stopLinkBoxServer();
                            }
                        }
                    } finally {
                        stopLatch.countDown();
                    }
                }
                return null;
            }
        };
    }

    public void stop() {
        Channel channel;
        EventLoopGroup workerGroup;
        EventLoopGroup bossGroup;
        CountDownLatch stopLatch;
        synchronized (lifecycleLock_) {
            // Bump session id so any in-flight startup sees cancellation instead of overwriting a new session.
            sessionSeq_.incrementAndGet();
            channel = serverChannel_;
            workerGroup = workerGroup_;
            bossGroup = bossGroup_;
            stopLatch = activeStopLatch_;
            running_ = false;
            serverChannel_ = null;
            workerGroup_ = null;
            bossGroup_ = null;
            activeStopLatch_ = null;
        }
        activeChannels_.close().awaitUninterruptibly(2, TimeUnit.SECONDS);
        if (channel != null) {
            channel.close().awaitUninterruptibly(2, TimeUnit.SECONDS);
        }
        if (Platform.isFxApplicationThread()) {
            if (isRunning()) {
                cancel();
            }
        } else {
            try {
                Platform.runLater(() -> {
                    if (isRunning()) {
                        cancel();
                    }
                });
            } catch (IllegalStateException ignored) {
            }
        }
        shutdownGroups(workerGroup, bossGroup);
        if (stopLatch != null) {
            try {
                stopLatch.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void shutdownGroups(EventLoopGroup workerGroup, EventLoopGroup bossGroup) {
        if (workerGroup != null) {
            workerGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly(2, TimeUnit.SECONDS);
        }
        if (bossGroup != null) {
            bossGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly(2, TimeUnit.SECONDS);
        }
    }

    public void exceptionCaught(Throwable cause) {
        errorCount_.incrementAndGet();
        String message = (cause == null) ? "" : ((cause.getMessage() != null) ? cause.getMessage() : cause.toString());
        for (LinkBoxServerListener listener : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
            listener.errorLinkBoxServer(LinkBoxEnums.ERROR_EXCEPTION.getNumber(), message);
        }
    }

    /**
     * Parses a raw CR-terminated push frame from the given remote IP and dispatches listener events.
     *
     * @param remoteAddress sender IP address string (may be {@code null} in unit tests)
     * @param rawBytes frame bytes excluding trailing CR
     * @return CR-terminated reply ({@code "O\r"} or {@code "N\r"}), or {@code null} if unrecognized
     */
    public synchronized String handleFrame(String remoteAddress, byte[] rawBytes) {
        LinkBoxServerMessage message = frameParser_.parse(remoteAddress, rawBytes);
        if (message == null) {
            return null;
        }
        lastMessage_ = message;

        String command = message.getCommand();
        if ("AKATT".equals(command)) {
            akattCount_.incrementAndGet();
        } else if ("t".equals(command)) {
            barcodeSingleCount_.incrementAndGet();
        } else if ("SCANAK".equals(command)) {
            barcodeMultiCount_.incrementAndGet();
        }

        if ("O".equals(message.getReply())) {
            ackCount_.incrementAndGet();
        } else {
            nakCount_.incrementAndGet();
        }
        if (Boolean.TRUE.equals(message.getAbnormal())) {
            errorCount_.incrementAndGet();
        }

        boolean isCompleteBarcode = ("t".equals(command) || "SCANAK".equals(command))
                && message.isValid()
                && Boolean.TRUE.equals(message.getComplete())
                && !Boolean.TRUE.equals(message.getAbnormal());

        for (LinkBoxServerListener listener : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
            if (listener.prefersRichMessage()) {
                listener.messageLinkBoxServer(message);
            } else {
                listener.requestLinkBoxServer(
                        command,
                        message.getRawRequest(),
                        message.getErrorCode(),
                        message.getUnitNumber(),
                        message.getStatus(),
                        message.getView());
            }
            if (isCompleteBarcode) {
                listener.barcodeLinkBoxServer(message);
            }
            listener.responseLinkBoxServer(command, message.getReply());
        }
        return message.getReply() + "\r";
    }

    /**
     * Convenience wrapper parsing a frame string (decoded as ISO-8859-1) without a remote IP.
     *
     * @param request raw frame string excluding trailing CR
     * @return CR-terminated reply ({@code "O\r"} or {@code "N\r"}), or {@code null} if unrecognized
     */
    public synchronized String createResponse(String request) {
        if (request == null) {
            return null;
        }
        return handleFrame(null, request.getBytes(StandardCharsets.ISO_8859_1));
    }
}
