package com.bs.approval.infrastructure.travel;

import com.bs.approval.domain.travel.PrivateFiles;
import com.bs.approval.domain.travel.StorageFailure;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 私有目录不注册为静态资源；所有读写都经过 UUID 键和应用授权。 */
@Component
@Profile("mysql")
public class LocalPrivateFiles implements PrivateFiles {
    private final Path root;
    private final long maxBytes;

    public LocalPrivateFiles(@Value("${approval.files.root:./data/attachments}") String directory,
            @Value("${approval.files.max-file-bytes:10485760}") long maxBytes) {
        try {
            root = Files.createDirectories(Path.of(directory).toAbsolutePath().normalize()).toRealPath();
            this.maxBytes = maxBytes;
        } catch (IOException failure) { throw new StorageFailure(failure); }
    }

    @Override
    public void write(String key, byte[] content) {
        Path target = path(key);
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(content);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        catch (IOException failure) { throw new StorageFailure(failure); }
    }

    @Override
    public byte[] read(String key) {
        try (SeekableByteChannel channel = Files.newByteChannel(path(key), Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            long length = channel.size();
            if (length < 1 || length > maxBytes || length > Integer.MAX_VALUE) throw new IOException("文件大小无效");
            ByteBuffer buffer = ByteBuffer.allocate((int) length);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) throw new IOException("文件被截断");
            }
            return buffer.array();
        } catch (IOException failure) { throw new StorageFailure(failure); }
    }

    @Override
    public void delete(String key) {
        try { Files.deleteIfExists(path(key)); }
        catch (IOException failure) { throw new StorageFailure(failure); }
    }

    private Path path(String key) {
        if (key == null || !key.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("无效的附件存储键");
        }
        return root.resolve(key);
    }
}
