package dev.limao.cloudvinyl;

import dev.limao.cloudvinyl.music.AudioRef;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** File operations run on the storage workers, never on either game thread. */
final class AudioFiles {
    final Path root;
    // A catalog save can still be refused after the disk worker staged the
    // move. Readers see the last accepted version until the game thread
    // confirms publication. Only file workers enter this lock.
    private final java.util.Map<Path,Upload> publishing=new java.util.HashMap<>();
    AudioFiles(Path root) {this.root=root;}
    private Path file(String digest,boolean direct) {
        if (!AudioRef.validDigest(digest)) throw new IllegalArgumentException("无效音频编号");
        return root.resolve(digest+(direct?".url":".audio"));
    }
    private Path file(AudioRef ref) {return file(ref.sha256(),ref.direct());}
    static MessageDigest sha256() {
        try {return MessageDigest.getInstance("SHA-256");}
        catch (NoSuchAlgorithmException err) {throw new AssertionError(err);}
    }
    private static void publish(Path temp,Path dest) throws IOException {
        try {Files.move(temp,dest,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        catch (AtomicMoveNotSupportedException err) {Files.move(temp,dest,StandardCopyOption.REPLACE_EXISTING);}
    }
    private Path visible(Path file) {
        Upload edit=publishing.get(file);
        return edit==null || edit.confirmed?file:edit.previous;
    }
    boolean exists(AudioRef ref) throws IOException {
        synchronized (publishing) {
            var path=visible(file(ref));
            return path!=null && Files.isRegularFile(path,NOFOLLOW_LINKS) && (ref.direct()?
                Files.size(path)>0 && Files.size(path)<=AudioRef.MAX_URL:Files.size(path)==ref.bytes());
        }
    }
    private java.nio.channels.SeekableByteChannel reader(Path file) throws IOException {
        synchronized (publishing) {
            var path=visible(file);
            if (path==null) throw new NoSuchFileException(file.getFileName().toString());
            return Files.newByteChannel(path,READ,NOFOLLOW_LINKS);
        }
    }
    byte[] read(String digest,boolean direct,int offset) throws IOException {
        if (offset<0 || offset%AudioWire.DOWN!=0 || direct && offset!=0) throw new IllegalArgumentException("音频位置无效");
        try (var channel=reader(file(digest,direct))) {
            long size=channel.size();
            if (size<=offset || size>(direct?AudioRef.MAX_URL:AudioRef.MAX_BYTES)) throw new EOFException();
            var buf=ByteBuffer.allocate((int)Math.min(AudioWire.DOWN,size-offset));
            channel.position(offset);
            while (buf.hasRemaining()) if (channel.read(buf)<0) throw new EOFException();
            return buf.array();
        }
    }
    /** Called serially on startup so orphaned, unpublished parts never eat into the quota. */
    void clean() throws IOException {
        if (!Files.isDirectory(root)) return;
        try (var files=Files.newDirectoryStream(root,"upload-*.part")) {
            for (var path:files) if (Files.isRegularFile(path,NOFOLLOW_LINKS)) Files.deleteIfExists(path);
        }
        // Backup copies outlive an interrupted process only. Keep a valid
        // published file in place, restore the copy if a move was interrupted.
        try (var files=Files.newDirectoryStream(root,"*.previous")) {
            for (var path:files) {
                String name=path.getFileName().toString();
                if (!name.matches("[a-f0-9]{64}\\.(url|audio)\\.previous") || !Files.isRegularFile(path,NOFOLLOW_LINKS)) continue;
                Path original=root.resolve(name.substring(0,name.length()-9));
                if (Files.isRegularFile(original,NOFOLLOW_LINKS)) Files.deleteIfExists(path);
                else if (!Files.exists(original,NOFOLLOW_LINKS)) publish(path,original);
            }
        }
    }
    void checkSpace(long reserved,long quota) throws IOException {
        Files.createDirectories(root);
        long occupied=0;
        try (var files=Files.newDirectoryStream(root,"*.audio")) {
            for (var path:files) if (Files.isRegularFile(path,NOFOLLOW_LINKS)) occupied+=Files.size(path);
        }
        if (reserved+occupied>quota) throw new IllegalArgumentException("服务器音频存储配额不足");
        if (Files.getFileStore(root).getUsableSpace()<reserved+64L*1024*1024)
            throw new IllegalArgumentException("服务器剩余磁盘空间不足");
    }
    final class Upload implements AutoCloseable {
        final AudioRef ref;
        final MessageDigest digest=sha256();
        private Path temp,previous;
        private volatile boolean confirmed;
        private boolean ready,opened,staged,closed;
        private OutputStream out;
        private int written;
        Upload(AudioRef ref) {this.ref=ref;}
        /** True when there are no more bytes to transfer. */
        boolean open(String link,long reserved,long quota) throws IOException {
            if (closed || opened) throw new IllegalStateException("上传已开始或已结束");
            opened=true;
            if (ref.direct()) {
                String url=AudioRef.publicUri(link).toASCIIString();
                Files.createDirectories(root);
                temp=Files.createTempFile(root,"upload-",".part");
                Files.writeString(temp,url,StandardCharsets.US_ASCII);
                return ready=true;
            }
            if (exists(ref)) {
                try (var stream=Files.newInputStream(file(ref),READ,NOFOLLOW_LINKS)) {
                    stream.transferTo(new java.security.DigestOutputStream(OutputStream.nullOutputStream(),digest));
                }
                if (HexFormat.of().formatHex(digest.digest()).equals(ref.sha256())) return ready=true;
            }
            checkSpace(reserved,quota);
            temp=Files.createTempFile(root,"upload-",".part");
            out=new BufferedOutputStream(Files.newOutputStream(temp),65536);
            return false;
        }
        boolean append(int offset,byte[] data) throws IOException {
            if (closed || out==null || offset!=written || data.length!=Math.min(AudioWire.UP,ref.bytes()-written))
                throw new IllegalArgumentException("上传片段不连续，请重试");
            out.write(data);
            digest.update(data);
            written+=data.length;
            if (written!=ref.bytes()) return false;
            out.close();
            out=null;
            if (!HexFormat.of().formatHex(digest.digest()).equals(ref.sha256()))
                throw new IllegalArgumentException("上传校验失败，文件内容已变化");
            return ready=true;
        }
        void commit() throws IOException {
            if (!ready || closed || staged) throw new IllegalStateException("上传尚未完成或已经处理");
            staged=true;
            if (temp==null) return; // verified, identical file
            Path dest=file(ref);
            synchronized (publishing) {
                if (publishing.containsKey(dest)) throw new IllegalArgumentException("该音频正在更新，请稍后重试");
                if (Files.exists(dest,NOFOLLOW_LINKS)) {
                    if (!Files.isRegularFile(dest,NOFOLLOW_LINKS)) throw new IOException("Not a regular audio file");
                    Path backup=root.resolve(dest.getFileName()+".previous");
                    // Preserve the old path up to the atomic replacement.
                    // A valid identical audio file was already deduplicated.
                    try {Files.createLink(backup,dest);}
                    catch (UnsupportedOperationException | IOException ex) {
                        Files.copy(dest,backup,NOFOLLOW_LINKS);
                    }
                    previous=backup;
                }
                publishing.put(dest,this);
                try {
                    publish(temp,dest);
                    temp=null;
                } catch (IOException ex) {
                    publishing.remove(dest,this);
                    if (previous!=null && Files.exists(dest,NOFOLLOW_LINKS)) Files.deleteIfExists(previous);
                    else if (previous!=null) publish(previous,dest);
                    throw ex;
                }
            }
        }
        /** Only a volatile flag changes on the game thread. */
        void confirm() { confirmed=true; }
        @Override public void close() throws IOException {
            if (closed) return;
            closed=true;
            try {
                if (out!=null) out.close();
            } finally {
                try {
                    Path dest=file(ref);
                    synchronized (publishing) {
                        if (publishing.remove(dest,this)) {
                            if (confirmed) {
                                if (previous!=null) Files.deleteIfExists(previous);
                            } else if (previous!=null) publish(previous,dest);
                            else Files.deleteIfExists(dest);
                        }
                    }
                } finally {if (temp!=null) Files.deleteIfExists(temp);}
            }
        }
    }
}
