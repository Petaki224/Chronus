package chronus.network;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;
import io.netty.handler.codec.MessageToMessageDecoder;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import java.security.GeneralSecurityException;
import java.util.List;

/**
 * The stream encryption of 1.3 - 1.6.4: AES in CFB8 mode, with the 16-byte shared secret
 * the client chose as both key and IV. Once switched on it covers every byte in both
 * directions, so its handlers sit at the very front of the client's pipeline.
 */
final class Encryption {

    static final String DECRYPT_NAME = "chronus-decrypt";
    static final String ENCRYPT_NAME = "chronus-encrypt";

    private Encryption() {
    }

    /** Switches encryption on for everything read and written from now on. */
    static void enable(Channel channel, SecretKey secret) throws GeneralSecurityException {
        channel.pipeline()
                .addFirst(ENCRYPT_NAME, new Encoder(cipher(Cipher.ENCRYPT_MODE, secret)))
                .addFirst(DECRYPT_NAME, new Decoder(cipher(Cipher.DECRYPT_MODE, secret)));
    }

    private static Cipher cipher(int mode, SecretKey secret) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/CFB8/NoPadding");
        cipher.init(mode, secret, new IvParameterSpec(secret.getEncoded()));
        return cipher;
    }

    /** Copies {@code in} through the cipher into {@code out}. CFB8 is a stream cipher: same length out. */
    private static void apply(Cipher cipher, ByteBuf in, ByteBuf out) {
        int length = in.readableBytes();
        if (length == 0) {
            return; // e.g. the empty buffer the relay writes to flush
        }
        byte[] input = new byte[length];
        in.readBytes(input);
        byte[] output = cipher.update(input);
        if (output != null) {
            out.writeBytes(output);
        }
    }

    private static final class Decoder extends MessageToMessageDecoder<ByteBuf> {
        private final Cipher cipher;

        Decoder(Cipher cipher) {
            this.cipher = cipher;
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
            ByteBuf plain = ctx.alloc().buffer(in.readableBytes());
            apply(cipher, in, plain);
            out.add(plain);
        }
    }

    private static final class Encoder extends MessageToByteEncoder<ByteBuf> {
        private final Cipher cipher;

        Encoder(Cipher cipher) {
            this.cipher = cipher;
        }

        @Override
        protected void encode(ChannelHandlerContext ctx, ByteBuf in, ByteBuf out) {
            apply(cipher, in, out);
        }
    }
}
