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

    /** Existing v1 account peers offer the signed EXE identity plus a transfer hint.
     * Never install based on a peer's block index alone. */
    static UpdateFeed.Asset peerIndex(DeviceUpdates.Release release,List<String> peers,Fetch fetch)throws IOException{
        if(peers.isEmpty())throw new IOException("No update peers");
        var pool=Executors.newFixedThreadPool(Math.min(4,peers.size()),WorkerBridge.daemon("update-index"));
        try{
            List<Callable<UpdateFeed.Asset>> requests=new ArrayList<>();
            for(String peer:peers)requests.add(()->{
                byte[] data=fetch.read(peer,release.digest(),-1);
                return new UpdateFeed.Asset(release.length(),release.digest(),parse(data,release.length()));
            });
            return pool.invokeAny(requests,12,TimeUnit.SECONDS);
        }catch(InterruptedException stopped){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }catch(ExecutionException|TimeoutException unavailable){
            throw new IOException("Missing peer block index",unavailable);
        }finally{pool.shutdownNow();}
    }
}
