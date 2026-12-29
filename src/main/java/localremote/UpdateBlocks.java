package localremote;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongConsumer;

/**
 * Content-defined chunks over the original portable EXE. A changed ZIP entry
 * can move every later byte. Gear boundaries realign independently of offsets.
 * The index is only a transfer hint. The updater still requires the signed
 * length and SHA-256 of the entire reconstructed portable file.
 */
final class UpdateBlocks {
    private static final int MIN = 64 * 1024, MAX = DeviceUpdates.BLOCK;
    private static final int MAGIC = 0x47524431, ENTRY = 4 + 32;
    private static final long MAX_FILE = 512L * 1024 * 1024;
    private static final int[] GEAR = new int[256];
    static {
        // Reproducible non-cryptographic table. SHA-256 identifies each chunk.
        var table = new Random(0x47524431L);
        for (int i = 0; i < GEAR.length; i++) GEAR[i] = table.nextInt();
    }
    record Part(long offset, int length, String hash) {}
    interface Fetch {
        // An offset of -1 requests the block index for this signed digest.
        byte[] read(String address, String digest, long offset) throws IOException;
    }

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    static List<Part> scan(Path path) throws IOException {
        var parts = new ArrayList<Part>();
        try (var f = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long length = f.size();
            if (length == 0 || length > MAX_FILE) throw new IOException("Invalid portable length");
            byte[] buf = new byte[MAX * 2];
            ByteBuffer window = ByteBuffer.wrap(buf);
            var checksum = sha();
            int filled = 0, start = 0;
            long offset = 0;
            while (offset < length) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (filled - start < MAX && f.position() < length) {
                    int tail = filled - start;
                    System.arraycopy(buf, start, buf, 0, tail);
                    start = 0;
                    filled = (int)Math.min(buf.length, length - offset);
                    window.clear().position(tail).limit(filled);
                    while (window.hasRemaining()) if (f.read(window) <= 0) throw new IOException("Short source");
                }
                int end = Math.min(start + MAX, filled);
                int gear = 0;
                for (int i = start + MIN - 32; i < end; i++) {
                    gear = (gear << 1) + GEAR[buf[i] & 255];
                    if (i >= start + MIN - 1 && (gear & 0xffff0000) == 0) {
                        end = i + 1;
                        break;
                    }
                }
                int size = end - start;
                checksum.update(buf, start, size);
                parts.add(new Part(offset, size, HexFormat.of().formatHex(checksum.digest())));
                start = end;
                offset += size;
            }
        }
        return List.copyOf(parts);
    }

    static byte[] encode(List<Part> parts) {
        var buf = ByteBuffer.allocate(4 + parts.size() * ENTRY);
        buf.putInt(MAGIC);
        for (Part part : parts) buf.putInt(part.length()).put(HexFormat.of().parseHex(part.hash()));
        return buf.array();
    }

    static List<Part> parse(byte[] data, long total) throws IOException {
        if (total <= 0 || total > MAX_FILE || data.length < 4 + ENTRY ||
                (data.length - 4) % ENTRY != 0 || (data.length - 4) / ENTRY > (total + MIN - 1) / MIN)
            throw new IOException("Invalid index size");
        var buf = ByteBuffer.wrap(data);
        if (buf.getInt() != MAGIC) throw new IOException("Unknown block index");
        var parts = new ArrayList<Part>();
        long offset = 0;
        byte[] hash = new byte[32];
        while (buf.hasRemaining()) {
            int size = buf.getInt();
            buf.get(hash);
            if (size <= 0 || size > MAX || (buf.hasRemaining() && size < MIN) || offset + size > total)
                throw new IOException("Invalid block size");
            parts.add(new Part(offset, size, HexFormat.of().formatHex(hash)));
            offset += size;
        }
        if (offset != total) throw new IOException("Incomplete block index");
        return parts;
    }

    static byte[] read(Path path, long total, List<Part> parts, long offset) throws IOException {
        int pos = Collections.binarySearch(parts, new Part(offset, 0, ""), Comparator.comparingLong(Part::offset));
        if (pos < 0) throw new IOException("Invalid block offset");
        try (var f = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            if (f.size() != total) throw new IOException("Release changed");
            var buf = ByteBuffer.allocate(parts.get(pos).length());
            f.position(offset);
            while (buf.hasRemaining()) if (f.read(buf) <= 0) throw new IOException("Missing block");
            return buf.array();
        }
    }

    static long assemble(Path base, Path stage, DeviceUpdates.Release release, String peer,
                         Fetch fetch, LongConsumer progress) throws IOException {
        byte[] index = fetch.read(peer, release.digest(), -1);
        var target = parse(index, release.length());
        var local = new HashMap<String,Part>();
        for (Part p : scan(base)) local.putIfAbsent(p.hash(), p);
        var missing = new ArrayList<Part>();
        long copied = 0;
        try (var source = FileChannel.open(base, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
             var out = FileChannel.open(stage, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            var scratch = ByteBuffer.allocate(MAX);
            for (Part dest : target) {
                var previous = local.get(dest.hash());
                if (previous == null || previous.length() != dest.length()) {
                    missing.add(dest);
                    continue;
                }
                scratch.clear().limit(previous.length());
                source.position(previous.offset());
                while (scratch.hasRemaining()) if (source.read(scratch) <= 0) throw new IOException("Base changed");
                write(out, dest.offset(), scratch.flip());
                copied += dest.length();
            }
            progress.accept(copied);
            if (!missing.isEmpty()) fetchRemaining(out, missing, peer, release.digest(), fetch, progress, copied);
        }
        return release.length() - copied + index.length;
    }

    private static void write(FileChannel file, long pos, ByteBuffer bytes) throws IOException {
        while (bytes.hasRemaining()) {
            int written = file.write(bytes, pos);
            if (written <= 0) throw new IOException("No write progress");
            pos += written;
        }
    }

    private record Download(Part part, byte[] bytes) {}

    // At most four outstanding signed requests, including completed responses.
    // Only the calling thread writes the staging file or updates progress.
    private static void fetchRemaining(FileChannel out, List<Part> parts, String peer, String digest,
                                       Fetch fetch, LongConsumer progress, long copied) throws IOException {
        var pool = Executors.newFixedThreadPool(Math.min(4, parts.size()), WorkerBridge.daemon("update-block"));
        var queue = new ExecutorCompletionService<Download>(pool);
        try {
            int sent = 0;
            for (int done = 0; done < parts.size(); done++) {
                while (sent < parts.size() && sent < done + 4) {
                    Part part = parts.get(sent++);
                    queue.submit(() -> {
                        byte[] data;
                        try { data = fetch.read(peer, digest, part.offset()); }
                        catch (IOException transientFailure) {
                            if (Thread.currentThread().isInterrupted()) throw transientFailure;
                            Thread.sleep(200);
                            data = fetch.read(peer, digest, part.offset());
                        }
                        if (data.length != part.length() ||
                                !HexFormat.of().formatHex(sha().digest(data)).equals(part.hash()))
                            throw new IOException("Block verification failed");
                        return new Download(part, data);
                    });
                }
                Download result = queue.take().get();
                write(out, result.part().offset(), ByteBuffer.wrap(result.bytes()));
                copied += result.bytes().length;
                progress.accept(copied);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } catch (ExecutionException failed) {
            throw new IOException("Block transfer failed", failed.getCause());
        } finally {
            pool.shutdownNow();
        }
    }
}
