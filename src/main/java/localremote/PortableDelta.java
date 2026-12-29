package localremote;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.Inflater;
import java.util.zip.InflaterOutputStream;

/** Optional, exact-byte patch for the Windows launcher. There are no executable instructions,
 * filenames or library paths in a patch. Only the four known ZIP streams are recompressed. */
final class PortableDelta {
    private static final int LIMIT = 256 << 20;
    private static final Set<String> ENTRIES = Set.of("Client/giantsRemoteClient.exe",
            "Sunshine/sunshine.exe", "app/java-remote-desktop.jar", "runtime/lib/modules");
    // Preserve each interleaved run of original bytes, including the final ZIP directory.
    private static final int RECORDS = 2 * ENTRIES.size() + 1;
    private static final String ZSTD = "c9385b280b42360556b7f343be97615f02ab247a13131fbc5010940da1ed5f42";
    private static final String DEFLATE = "ffab5a7f154aba8a57fcc477a645f9a65f010cf305403bacdbbaa31c8665093b";

    interface Zstd extends Library {
        long ZSTD_getFrameContentSize(Pointer patch, long length);
        Pointer ZSTD_createDCtx();
        long ZSTD_freeDCtx(Pointer context);
        long ZSTD_decompress_usingDict(Pointer context, Pointer output, long size,
                                       Pointer patch, long length, Pointer dictionary, long dictionaryLength);
    }
    // The fixed x64 ABI of the bundled .NET compression library (PAL_ZStream).
    @Structure.FieldOrder({"nextIn","nextOut","message","state","availableIn","availableOut"})
    public static final class Stream extends Structure {
        public Pointer nextIn, nextOut, message, state;
        public int availableIn, availableOut;
    }
    interface Deflate extends Library {
        int CompressionNative_DeflateInit2_(Stream s,int level,int method,int bits,int memory,int strategy);
        int CompressionNative_Deflate(Stream s,int flush);
        int CompressionNative_DeflateEnd(Stream s);
    }
    private final Zstd zstd;
    private final Deflate deflate;

    private static Path checked(Path file, String hash) throws IOException {
        Path path = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !path.toRealPath().equals(path)
                || !SunshineManagedProfile.digest(path).equals(hash)) throw new IOException("Update codec mismatch");
        return path;
    }
    PortableDelta(Path directory) throws IOException {
        Path z = checked(directory.resolve("libzstd.dll"), ZSTD);
        Path d = checked(directory.resolve("System.IO.Compression.Native.dll"), DEFLATE);
        zstd = Native.load(z.toString(), Zstd.class);
        deflate = Native.load(d.toString(), Deflate.class);
    }
    static PortableDelta bundled() {
        try {
            var jar = Path.of(PortableDelta.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (!Files.isRegularFile(jar) || Native.POINTER_SIZE != 8) return null;
            return new PortableDelta(jar.getParent().resolve("update-codecs"));
        } catch (Exception | LinkageError missing) { return null; }
    }

    private record Entry(long pos, int compressed, int raw) {}
    // The launcher embeds a length-prefixed ZIP. Walk local headers without extracting any paths.
    private static List<Entry> layout(RandomAccessFile file) throws IOException {
        byte[] head = new byte[(int)Math.min(1024*1024, file.length())];
        file.readFully(head);
        var prefix = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        int start = 4;
        while (start + 4 <= head.length && prefix.getInt(start) != 0x04034b50) start++;
        if (start + 4 > head.length || file.length() > LIMIT) throw new IOException("Unsupported launcher");
        long end = start + (long)prefix.getInt(start-4);
        if (end > file.length()) throw new IOException();
        long pos = start;
        var entries = new ArrayList<Entry>();
        var missing = new HashSet<>(ENTRIES);
        var header = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        for (int count=0; pos+30<=end && count<8192 && !missing.isEmpty(); count++) {
            file.seek(pos);
            file.readFully(header.array());
            if (header.getInt(0)!=0x04034b50 || (header.getShort(6)&9)!=0) throw new IOException();
            int compressed = header.getInt(18), raw = header.getInt(22);
            int nameLength = Short.toUnsignedInt(header.getShort(26));
            if (nameLength>4096 || compressed<0 || raw<0) throw new IOException();
            var name = new byte[nameLength];
            file.readFully(name);
            pos += 30L + nameLength + Short.toUnsignedInt(header.getShort(28));
            if (pos + compressed > end) throw new IOException();
            if (missing.remove(new String(name, StandardCharsets.UTF_8))) {
                if (header.getShort(8)!=8 || raw==0 || raw>LIMIT) throw new IOException();
                entries.add(new Entry(pos, compressed, raw));
            }
            pos += compressed;
        }
        if (!missing.isEmpty()) throw new IOException("Missing compressed stream");
        return entries;
    }
    private static void copy(RandomAccessFile file, long length, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        while (length>0) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int n = (int)Math.min(buffer.length, length);
            file.readFully(buffer,0,n);
            out.write(buffer,0,n);
            length -= n;
        }
    }
    private static void recordLength(OutputStream out,long length) throws IOException {
        if (length<0 || length>LIMIT) throw new IOException();
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((int)length).array());
    }
    private static long expandedSize(RandomAccessFile in,List<Entry> entries)throws IOException{
        long size=in.length()+4L*RECORDS;
        for(var entry:entries)size+=entry.raw()-entry.compressed();
        if(size<1 || size>LIMIT)throw new IOException("Expanded image too large");
        return size;
    }
    private static long expandedSize(Path exe)throws IOException{
        try(var in=new RandomAccessFile(exe.toFile(),"r")){
            return expandedSize(in,layout(in));
        }
    }
    static void expand(Path exe, OutputStream out) throws IOException {
        try (var in = new RandomAccessFile(exe.toFile(),"r")) {
            var entries = layout(in);
            in.seek(0);
            expandedSize(in,entries);
            for (var e : entries) {
                long gap = e.pos()-in.getFilePointer();
                recordLength(out,gap);
                copy(in,gap,out);
                recordLength(out,e.raw());
                var inflater = new Inflater(true);
                try {
                    var stream = new InflaterOutputStream(out,inflater,65536);
                    copy(in,e.compressed(),stream);
                    stream.finish();
                    if (!inflater.finished() || inflater.getBytesWritten()!=e.raw()) throw new IOException();
                } finally { inflater.end(); }
            }
            long tail = in.length()-in.getFilePointer();
            recordLength(out,tail);
            copy(in,tail,out);
        }
    }
    private void compress(Pointer data, int n, OutputStream out) throws IOException {
        var state = new Stream();
        if (deflate.CompressionNative_DeflateInit2_(state,9,8,-15,8,0)!=0) throw new IOException();
        try (var buffer = new Memory(65536)) {
            state.nextIn = data;
            state.availableIn = n;
            for (;;) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                state.nextOut = buffer;
                state.availableOut = (int)buffer.size();
                int rc = deflate.CompressionNative_Deflate(state,4);
                int produced = (int)buffer.size()-state.availableOut;
                if (rc!=0 && rc!=1 || produced<0 || produced>buffer.size() || (rc==0 && produced==0)) throw new IOException();
                out.write(buffer.getByteArray(0,produced));
                if (rc==1) break;
            }
        } finally { deflate.CompressionNative_DeflateEnd(state); }
    }
    private void restore(Memory image, OutputStream out) throws IOException {
        long pos = 0;
        for (int i=0;i<RECORDS;i++) {
            if (pos+4>image.size()) throw new IOException();
            int n = image.getInt(pos);
            pos += 4;
            if (n<=0 || pos+n>image.size()) throw new IOException("Invalid patch record");
            if (i%2==1) compress(image.share(pos,n),n,out);
            else {
                for (int copied=0;copied<n;copied+=65536)
                    out.write(image.getByteArray(pos+copied,Math.min(65536,n-copied)));
            }
            pos += n;
        }
        if (pos!=image.size()) throw new IOException();
    }
    private static final class Buffer extends OutputStream {
        final Memory data;
        int used;
        Buffer(Memory data) { this.data=data; }
        public void write(int b) throws IOException { write(new byte[]{(byte)b},0,1); }
        public void write(byte[] b,int offset,int size)throws IOException {
            if (size>data.size()-used) throw new IOException("Expanded data too large");
            data.write(used,b,offset,size);
            used+=size;
        }
    }
    // The caller checks both the signed base and patch hashes before entering native code,
    // and checks the final EXE against the independent Windows release signature.
    void apply(Path base, Path patch, Path stage) throws IOException {
        long length=Files.size(patch);
        if (length<1 || length>64L*1024*1024) throw new IOException();
        try (var input = new Memory(length); var dictionary = new Memory(expandedSize(base))) {
            try (var in = Files.newInputStream(patch, LinkOption.NOFOLLOW_LINKS)) {
                if (in.transferTo(new Buffer(input))!=length) throw new IOException();
            }
            long size = zstd.ZSTD_getFrameContentSize(input,length);
            if (size<=0 || size>LIMIT) throw new IOException("Invalid Zstandard frame");
            var buf = new Buffer(dictionary);
            expand(base,buf);
            try (var output = new Memory(size)) {
                var ctx=zstd.ZSTD_createDCtx();
                if (ctx==null) throw new IOException();
                try {
                    if (zstd.ZSTD_decompress_usingDict(ctx,output,size,input,length,dictionary,buf.used)!=size)
                        throw new IOException("Invalid release delta");
                } finally { zstd.ZSTD_freeDCtx(ctx); }
                try (var file=Files.newOutputStream(stage,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS)) {
                    restore(output,file);
                }
            }
        }
    }
}
