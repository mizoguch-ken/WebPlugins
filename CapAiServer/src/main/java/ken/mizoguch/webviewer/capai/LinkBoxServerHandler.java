package ken.mizoguch.webviewer.capai;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.ReferenceCountUtil;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import ken.mizoguch.webviewer.capai.common.LinkBoxProtocol;
import ken.mizoguch.webviewer.plugin.kit.PluginI18n;

/**
 * Netty inbound handler framing CR-delimited Link Box III push messages ({@code AKATT}, {@code t}, {@code SCANAK})
 * as raw bytes so MS932 / binary payloads are preserved intact.
 *
 * @author mizoguch-ken
 */
public final class LinkBoxServerHandler extends ChannelInboundHandlerAdapter {

    private static final int MAX_BUFFER_LENGTH = 4096;
    private static final PluginI18n.Bundle I18N = PluginI18n.bundle(LinkBoxServerHandler.class);

    private final LinkBoxServer linkBoxServer_;
    private final ByteArrayOutputStream buffer_ = new ByteArrayOutputStream(128);

    public LinkBoxServerHandler(LinkBoxServer linkBoxServer) {
        linkBoxServer_ = linkBoxServer;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        linkBoxServer_.onChannelActive(ctx.channel(), remoteIp(ctx));
        super.channelActive(ctx);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        linkBoxServer_.onChannelInactive(ctx.channel(), remoteIp(ctx));
        super.channelInactive(ctx);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof ByteBuf)) {
            ReferenceCountUtil.release(msg);
            return;
        }

        ByteBuf in = (ByteBuf) msg;
        String remoteAddress = remoteIp(ctx);

        try {
            while (in.isReadable()) {
                byte data = in.readByte();
                if (data == LinkBoxProtocol.CR) {
                    byte[] frame = buffer_.toByteArray();
                    buffer_.reset();
                    if (frame.length > 0) {
                        String response = linkBoxServer_.handleFrame(remoteAddress, frame);
                        if (response != null) {
                            ByteBuf out = ctx.alloc().buffer(response.length());
                            out.writeBytes(response.getBytes(StandardCharsets.US_ASCII));
                            ctx.writeAndFlush(out).addListener((ChannelFuture future) -> {
                                if (!future.isSuccess()) {
                                    linkBoxServer_.exceptionCaught(future.cause());
                                    future.channel().close();
                                }
                            });
                        }
                    }
                } else if ((data == LinkBoxProtocol.LF) && (buffer_.size() == 0)) {
                    // Strip trailing LF only between frames (CRLF tolerance without corrupting embedded 0x0A)
                } else {
                    if (buffer_.size() >= MAX_BUFFER_LENGTH) {
                        buffer_.reset();
                        linkBoxServer_.exceptionCaught(
                                new IllegalStateException(I18N.get("capai.server.frameTooLarge")));
                        ctx.close();
                        return;
                    }
                    buffer_.write(data);
                }
            }
        } finally {
            ReferenceCountUtil.release(msg);
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        linkBoxServer_.exceptionCaught(cause);
        ctx.close();
    }

    private static String remoteIp(ChannelHandlerContext ctx) {
        SocketAddress addr = ctx.channel().remoteAddress();
        if (addr instanceof InetSocketAddress inet) {
            return (inet.getAddress() != null) ? inet.getAddress().getHostAddress() : inet.getHostString();
        }
        return (addr != null) ? addr.toString() : null;
    }
}
