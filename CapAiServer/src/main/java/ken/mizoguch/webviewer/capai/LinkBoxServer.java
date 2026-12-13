package ken.mizoguch.webviewer.capai;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import javax.swing.event.EventListenerList;
import ken.mizoguch.webviewer.capai.common.LinkBoxEnums;

/**
 *
 * @author mizoguch-ken
 */
public final class LinkBoxServer extends Service<Void> {

    private static final int WORKER_THREADS = 2;

    private final LinkBoxServer self_;
    private final EventListenerList eventListenerList_;

    private volatile EventLoopGroup bossGroup_;
    private volatile EventLoopGroup workerGroup_;
    private volatile Channel serverChannel_;

    private volatile int serverPort_;
    private volatile boolean running_;

    /**
     *
     */
    public LinkBoxServer() {
        self_ = this;
        eventListenerList_ = new EventListenerList();
        setListenPort(50021);
    }

    /**
     *
     * @param listener
     */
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

    /**
     *
     * @param listener
     */
    public void removeLinkBoxServerListener(LinkBoxServerListener listener) {
        eventListenerList_.remove(LinkBoxServerListener.class, listener);
    }

    /**
     *
     * @return configured TCP listen port
     */
    public int getListenPort() {
        return serverPort_;
    }

    /**
     *
     * @param port TCP listen port (50001..65535)
     * @return true if valid and updated, false if out of range
     */
    public boolean setListenPort(int port) {
        if ((port <= 50000) || (port > 65535)) {
            return false;
        }
        serverPort_ = port;
        return true;
    }

    boolean isServerRunning() {
        return running_ || (Platform.isFxApplicationThread() && isRunning());
    }

    @Override
    protected Task<Void> createTask() {
        return new Task<Void>() {
            @Override
            protected Void call() {
                running_ = true;
                for (LinkBoxServerListener listener : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
                    listener.startLinkBoxServer();
                }
                try {
                    if (!isCancelled() && (serverPort_ > 50000)) {
                        bossGroup_ = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
                        workerGroup_ = new MultiThreadIoEventLoopGroup(WORKER_THREADS, NioIoHandler.newFactory());
                        ServerBootstrap b = new ServerBootstrap();
                        b.group(bossGroup_, workerGroup_)
                                .channel(NioServerSocketChannel.class)
                                .childHandler(new ChannelInitializer<SocketChannel>() {
                                    @Override
                                    public void initChannel(SocketChannel ch) throws Exception {
                                        ch.pipeline().addLast(new LinkBoxServerHandler(self_));
                                    }
                                });
                        ChannelFuture f = b.bind(serverPort_).sync();
                        serverChannel_ = f.channel();
                        if (isCancelled()) {
                            serverChannel_.close();
                        }
                        try {
                            serverChannel_.closeFuture().sync();
                        } finally {
                            serverChannel_ = null;
                        }
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    exceptionCaught(ex);
                } catch (Exception ex) {
                    exceptionCaught(ex);
                } finally {
                    running_ = false;
                    shutdownGroups();
                    for (LinkBoxServerListener listener : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
                        listener.stopLinkBoxServer();
                    }
                }
                return null;
            }
        };
    }

    /**
     *
     */
    public void stop() {
        Channel channel = serverChannel_;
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
        shutdownGroups();
    }

    /**
     * shutdown the event loop groups of the current listening session : the groups are created again
     * at the next start
     */
    private void shutdownGroups() {
        EventLoopGroup workerGroup = workerGroup_;
        EventLoopGroup bossGroup = bossGroup_;

        workerGroup_ = null;
        bossGroup_ = null;
        if (workerGroup != null) {
            workerGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly(2, TimeUnit.SECONDS);
        }
        if (bossGroup != null) {
            bossGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly(2, TimeUnit.SECONDS);
        }
    }

    /**
     *
     * @param cause
     */
    public void exceptionCaught(Throwable cause) {
        String message = (cause == null) ? "" : ((cause.getMessage() != null) ? cause.getMessage() : cause.toString());
        for (LinkBoxServerListener listener : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
            listener.errorLinkBoxServer(LinkBoxEnums.ERROR_EXCEPTION.getNumber(), message);
        }
    }

    /**
     *
     * @param request
     * @return
     */
    synchronized public String createResponse(String request) {
        StringBuilder buf = new StringBuilder();
        Integer errorCode = null;
        Integer unitNumber = null;
        Integer status = null;
        String view = null;

        if ((request != null) && request.startsWith("AKATT")) {
            switch (request.length()) {
                case 13:
                    buf.append("O");
                    try {
                        errorCode = Integer.parseInt(request.substring(5, 7), 16);
                        unitNumber = Integer.parseInt(request.substring(7, 11), 10);
                        status = Integer.parseInt(request.substring(11, 13), 16);
                    } catch (NumberFormatException ex) {
                        buf.setLength(0);
                        buf.append("N");
                    }
                    break;
                case 20:
                    buf.append("O");
                    try {
                        errorCode = Integer.parseInt(request.substring(5, 7), 16);
                        unitNumber = Integer.parseInt(request.substring(7, 11), 10);
                        status = Integer.parseInt(request.substring(11, 13), 16);
                        view = request.substring(14, 19);
                    } catch (NumberFormatException ex) {
                        buf.setLength(0);
                        buf.append("N");
                    }
                    break;
                default:
                    buf.append("N");
                    break;
            }
            for (LinkBoxServerListener listener : eventListenerList_.getListeners(LinkBoxServerListener.class)) {
                listener.requestLinkBoxServer("AKATT", request, errorCode, unitNumber, status, view);
                listener.responseLinkBoxServer("AKATT", buf.toString());
            }
            buf.append("\n");
            return buf.toString();
        }
        return null;
    }
}
