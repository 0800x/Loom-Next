package io.loom.next.session;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Optional ciphertext cache, never a source of authenticated media. Callers must
 * authenticate the entire returned ciphertext with the message's verified GCM descriptor.
 * One active controller lease per process. Construct only on authorized activation,
 * never from a delayed transfer job. A cache miss/corruption is recoverable by download. */
public final class PhotoCipherCache implements AutoCloseable {
    public static final long MAX_BYTES = 32L * 1024 * 1024;
    public static final int MAX_ENTRIES = 8;
    private static final int MAX_CIPHER = 8 * 1024 * 1024 + 28;
    private static final int HEADER = 4 + 4 + 32;
    private static final int MAGIC = 0x4c504331; // LPC1
    private static final Object LOCK = new Object();
    private static final Map<File, PhotoCipherCache> ACTIVE = new HashMap<>();
    private final File root;
    private final String scope;
    private boolean closed;

    public PhotoCipherCache(Context context, AccountApi.Session session) throws IOException {
        this(context.getApplicationContext().getNoBackupFilesDir(), session.nodeId,
                session.accountId, session.deviceId, session.identityId);
    }

    // Package only: allows genuine disk regression tests without fabricating a Session.
    PhotoCipherCache(File noBackup, String node, String account, String device, String identity) throws IOException {
        File base = noBackup.getCanonicalFile();
        File requested = new File(base, "loom-photo-cache-v1");
        root = requested.getCanonicalFile();
        if (!requested.equals(root) || !base.equals(root.getParentFile())) throw new SecurityException("Invalid photo cache root");
        scope = hashParts("scope-v1", node, account, device, identity);
        synchronized (LOCK) {
            PhotoCipherCache old = ACTIVE.remove(root);
            if (old != null) old.closed = true;
            if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot create photo cache");
            // Marker contains only SHA-256 scope; malformed/missing markers invalidate all entries.
            if (!scope.equals(readMarker())) {
                eraseAll();
                writeMarker();
            }
            prune(0, 0, null);
            ACTIVE.put(root, this);
        }
    }

    private PhotoCipherCache(File root,String scope){this.root=root;this.scope=scope;this.closed=true;}

    /** Retry cleanup without acquiring a new controller lease. Caller must hold
     * the authorized current enrollment scope before credential mutation.
     * Never delete a different active or valid-marker scope. */
    public static void clearAuthorized(Context context,AccountApi.Session session)throws IOException{
        clearAuthorized(context.getApplicationContext().getNoBackupFilesDir(),session.nodeId,session.accountId,session.deviceId,session.identityId);
    }
    static void clearAuthorized(File noBackup,String node,String account,String device,String identity)throws IOException{
        File base=noBackup.getCanonicalFile(),requested=new File(base,"loom-photo-cache-v1"),root=requested.getCanonicalFile();
        if(!requested.equals(root)||!base.equals(root.getParentFile()))throw new SecurityException("Invalid photo cache root");
        String expected=hashParts("scope-v1",node,account,device,identity);
        synchronized(LOCK){
            PhotoCipherCache active=ACTIVE.get(root);
            if(active!=null){
                if(!expected.equals(active.scope))throw new SecurityException("Different active photo cache scope");
                active.clear();return;
            }
            if(!root.exists())return;
            PhotoCipherCache cleanup=new PhotoCipherCache(root,expected);
            String marker=cleanup.readMarker();
            if(marker!=null&&marker.matches("[a-f0-9]{64}")&&!expected.equals(marker))
                throw new SecurityException("Different stored photo cache scope");
            cleanup.eraseAll();
        }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
    private static String hex(byte[] data) {
        StringBuilder s = new StringBuilder(data.length * 2);
        for (byte b : data) { s.append(Character.forDigit((b >>> 4) & 15, 16)); s.append(Character.forDigit(b & 15, 16)); }
        return s.toString();
    }
    private static String hashParts(String... parts) {
        MessageDigest digest = sha256();
        for (String part : parts) {
            if (part == null || part.isEmpty() || part.length() > 2048) throw new IllegalArgumentException("Invalid photo cache identifier");
            byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
            int n = bytes.length;
            digest.update(new byte[] {(byte)(n>>>24),(byte)(n>>>16),(byte)(n>>>8),(byte)n});
            digest.update(bytes);
        }
        return hex(digest.digest());
    }
    private void requireActive() {
        if (closed || ACTIVE.get(root) != this || !scope.equals(readMarker()))
            throw new SecurityException("Inactive photo cache scope");
    }
    private File safe(String name) throws IOException {
        File f = new File(root, name);
        if (!f.equals(f.getCanonicalFile()) || !root.equals(f.getParentFile())) throw new SecurityException("Invalid photo cache path");
        return f;
    }
    private File entry(String messageId) throws IOException { return safe(hashParts("message-v1", scope, messageId) + ".sealed"); }
    private static void length(int n) { if (n < 29 || n > MAX_CIPHER) throw new IllegalArgumentException("Invalid ciphertext length"); }
    private String readMarker() {
        try {
            File f = safe("scope");
            if (f.length() != 64) return null;
            byte[] bytes = new byte[64];
            try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
                in.readFully(bytes);
                if (in.read() != -1) return null;
            }
            return new String(bytes, StandardCharsets.US_ASCII);
        } catch (IOException | SecurityException e) { return null; }
    }
    private void writeMarker() throws IOException {
        File temp = safe("scope.tmp"), target = safe("scope");
        try {
            try (FileOutputStream stream = new FileOutputStream(temp)) {
                stream.write(scope.getBytes(StandardCharsets.US_ASCII)); stream.getFD().sync();
            }
            if (!temp.renameTo(target) || !scope.equals(readMarker())) throw new IOException("Photo scope commit failed");
        } finally { delete(temp); }
    }
    private static void delete(File f) throws IOException {
        if (!f.delete() && f.exists()) throw new IOException("Cannot remove photo cache entry");
    }
    private File[] children() throws IOException {
        File[] files = root.listFiles();
        if (files == null) throw new IOException("Cannot inspect photo cache");
        return files;
    }
    private void eraseAll() throws IOException {
        for (File f : children()) delete(f); // never follows symlink; never recurses outside private root
    }
    private static boolean namedEntry(File f) { return f.getName().matches("[0-9a-f]{64}\\.sealed"); }
    private boolean boundedFile(File f) throws IOException {
        return namedEntry(f) && f.equals(f.getCanonicalFile()) && f.isFile() && f.length() >= HEADER+29 && f.length() <= HEADER+MAX_CIPHER;
    }
    private void prune(long reserveBytes, int reserveEntries, File replace) throws IOException {
        List<File> files = new ArrayList<>(); long used = 0;
        for (File f : children()) {
            if (f.getName().equals("scope")) continue;
            if (!boundedFile(f) || f.equals(replace)) { delete(f); continue; }
            files.add(f); used += f.length();
        }
        files.sort(Comparator.comparingLong(File::lastModified).thenComparing(File::getName));
        // Count framing and scope marker in the actual on-disk byte budget.
        used += 64;
        int count = files.size();
        for (File f : files) {
            if (used+reserveBytes <= MAX_BYTES && count+reserveEntries <= MAX_ENTRIES) break;
            used -= f.length(); count--; delete(f);
        }
    }
    private void touch(File target) throws IOException {
        long latest = System.currentTimeMillis();
        for (File f : children()) if (namedEntry(f)) latest = Math.max(latest, Math.min(f.lastModified(), Long.MAX_VALUE-1));
        if (!target.setLastModified(latest+1)) throw new IOException("Cannot update photo cache LRU");
    }
    /** Null on missing or corrupted ciphertext; never returns unauthenticated plaintext. */
    public byte[] get(String messageId, int expectedCipherBytes) throws IOException {
        length(expectedCipherBytes);
        synchronized (LOCK) {
            requireActive(); File f = entry(messageId);
            if (!f.exists()) return null;
            byte[] ciphertext = null;
            try {
                if (!boundedFile(f) || f.length() != HEADER+expectedCipherBytes) throw new IOException("Invalid cached length");
                try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
                    if (in.readInt()!=MAGIC || in.readInt()!=expectedCipherBytes) throw new IOException("Invalid cached header");
                    byte[] digest = new byte[32]; in.readFully(digest);
                    ciphertext = new byte[expectedCipherBytes]; in.readFully(ciphertext);
                    if (in.read()!=-1 || !MessageDigest.isEqual(digest,sha256().digest(ciphertext))) throw new IOException("Corrupt cached ciphertext");
                }
                touch(f);
                return ciphertext;
            } catch (IOException corrupt) {
                if (ciphertext != null) Arrays.fill(ciphertext,(byte)0);
                delete(f); return null;
            }
        }
    }
    /** Input must be ciphertext already associated with the authenticated message.
     * Immutable snapshot prevents a concurrent caller mutation during disk write. */
    public void put(String messageId, byte[] ciphertext, int expectedCipherBytes) throws IOException {
        length(expectedCipherBytes);
        if (ciphertext == null || ciphertext.length != expectedCipherBytes) throw new IllegalArgumentException("Invalid ciphertext length");
        synchronized (LOCK) {
            requireActive(); File target=entry(messageId), temp=safe("write.tmp");
            byte[] snapshot=ciphertext.clone();
            try {
                prune(HEADER+(long)expectedCipherBytes,1,target);
                byte[] digest=sha256().digest(snapshot);
                try (FileOutputStream file=new FileOutputStream(temp); DataOutputStream out=new DataOutputStream(new BufferedOutputStream(file))) {
                    out.writeInt(MAGIC); out.writeInt(expectedCipherBytes); out.write(digest); out.write(snapshot); out.flush(); file.getFD().sync();
                }
                if (temp.length()!=HEADER+(long)expectedCipherBytes || !temp.renameTo(target)) throw new IOException("Photo cache commit failed");
                byte[] verify = get(messageId,expectedCipherBytes);
                try {
                    if (verify==null || !MessageDigest.isEqual(digest,sha256().digest(verify))) { delete(target); throw new IOException("Photo cache readback failed"); }
                } finally { if (verify!=null) Arrays.fill(verify,(byte)0); }
            } finally { Arrays.fill(snapshot,(byte)0); delete(temp); }
        }
    }
    public void remove(String messageId) throws IOException { synchronized (LOCK) { requireActive(); delete(entry(messageId)); } }
    /** Signout/recovery invalidates lease before deleting; stale workers cannot resurrect it. */
    public void clear() throws IOException {
        synchronized (LOCK) {
            if (closed || ACTIVE.get(root)!=this) throw new SecurityException("Inactive photo cache scope");
            closed=true; ACTIVE.remove(root); eraseAll();
        }
    }
    /** Activity/controller disposal: preserve same-scope ciphertext, invalidate this lease. */
    @Override public void close() {
        synchronized (LOCK) { closed=true; if (ACTIVE.get(root)==this) ACTIVE.remove(root); }
    }
}
