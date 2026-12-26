import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import static java.nio.file.StandardOpenOption.*;

/** Version 1. The only persistent representation is the authenticated, encrypted file. */
final class Vault {
    static final int ROUNDS = 600_000;
    private static final byte[] MAGIC = {'L','2','F','A','V','L','T',1};
    private static final int HEADER = MAGIC.length+16+12;
    private static final int MAX_SIZE = 16*1024*1024;
    private static final SecureRandom RNG = new SecureRandom();
    private static final String BAD = "无法解锁。请检查主密码是否正确、账号库或备份是否完整。";
    static final class Problem extends IOException {
        Problem(String message) { super(message); }
    }
    record Entry(String name, String account, String password, String secret, String link) {
        Entry {
            name = name.strip();
            account = account.strip();
            secret = secret.strip();
            link = link.strip().replace("\\:",":");
            if (account.isEmpty()) throw new IllegalArgumentException("请输入账号。");
            if (account.contains("----") || name.contains("----")) throw new IllegalArgumentException("请分栏填写，避免把密码或密钥显示在账号列表。");
            if (password.isEmpty() && secret.isEmpty() && link.isEmpty()) throw new IllegalArgumentException("请至少填写密码、2FA 密钥或邮箱链接中的一项。");
            if (name.length()>256 || account.length()>1024 || password.length()>16384 || secret.length()>65536 || link.length()>16384)
                throw new IllegalArgumentException("输入内容过长，请检查各字段。");
            for (String s: List.of(name, account, password, secret, link))
                if (s.contains("\n") || s.contains("\r") || s.indexOf(0)>=0) throw new IllegalArgumentException("每个字段只支持单行文本。");
            if (!secret.isEmpty() && new Totp(secret).mismatch) throw new IllegalArgumentException("账号库仅支持 SHA-1、6 位、30 秒的 TOTP。");
            if (!link.isEmpty() && !link.toLowerCase(Locale.ROOT).matches("https?://\\S+"))
                throw new IllegalArgumentException("请填写完整的 http 或 https 邮箱链接。");
        }
        @Override public String toString() { return "[账号记录]"; }
    }

    private final Path path;
    private final SecretKey key;
    private final byte[] salt;
    private final byte[] encrypted;
    final List<Entry> rows;

    private Vault(Path path, SecretKey key, byte[] salt, byte[] encrypted, List<Entry> rows) {
        this.path=path;
        this.key=key;
        this.salt=salt;
        this.encrypted=encrypted;
        this.rows=List.copyOf(rows);
    }
    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }
    private static SecretKey derive(char[] password, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, ROUNDS, 256);
        try {
            byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            try { return new SecretKeySpec(raw, "AES"); }
            finally { Arrays.fill(raw,(byte)0); }
        } finally { spec.clearPassword(); }
    }
    private static byte[] read(Path file) throws IOException {
        try (InputStream in=Files.newInputStream(file)) {
            byte[] data=in.readNBytes(MAX_SIZE+1);
            if (data.length>MAX_SIZE || data.length<HEADER+16) throw new Problem("不是有效的账号库或加密备份。");
            return data;
        }
    }
    private static String field(DataInputStream in) throws IOException {
        int len=in.readInt();
        if (len<0 || len>262144 || len>in.available()) throw new Problem(BAD);
        byte[] b=in.readNBytes(len);
        try { return new String(b,StandardCharsets.UTF_8); }
        finally { Arrays.fill(b,(byte)0); }
    }
    private static byte[] encrypt(SecretKey key, byte[] salt, List<Entry> rows)
            throws GeneralSecurityException, IOException {
        if (rows.size()>10000) throw new Problem("账号库最多保存 10000 条记录。");
        byte[] nonce = random(12);
        byte[] header=ByteBuffer.allocate(HEADER).put(MAGIC).put(salt).put(nonce).array();
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128,nonce));
        aes.updateAAD(header);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(header);
        try (DataOutputStream out = new DataOutputStream(new CipherOutputStream(bytes,aes))) {
            out.writeInt(rows.size());
            for (Entry row: rows) {
                for (String value: List.of(row.account(),row.password(),row.secret(),row.link(),row.name())) {
                    byte[] b=value.getBytes(StandardCharsets.UTF_8);
                    try { out.writeInt(b.length); out.write(b); }
                    finally { Arrays.fill(b,(byte)0); }
                }
                if (bytes.size()>MAX_SIZE) throw new Problem("账号库容量已满。");
            }
        }
        if (bytes.size()>MAX_SIZE) throw new Problem("账号库容量已满。");
        return bytes.toByteArray();
    }
    static Vault open(Path file, char[] password) throws IOException, GeneralSecurityException {
        byte[] blob=read(file);
        ByteBuffer h=ByteBuffer.wrap(blob);
        for (byte b:MAGIC) if (h.get()!=b) throw new Problem("无法识别账号库或备份版本。");
        byte[] salt=new byte[16], nonce=new byte[12];
        h.get(salt).get(nonce);
        SecretKey key=derive(password,salt);
        Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,nonce));
        aes.updateAAD(blob,0,HEADER);
        byte[] plain;
        try { plain=aes.doFinal(blob,HEADER,blob.length-HEADER); }
        catch (BadPaddingException | IllegalBlockSizeException e) { throw new Problem(BAD); }
        try (DataInputStream in=new DataInputStream(new ByteArrayInputStream(plain))) {
            int count=in.readInt();
            if (count<0 || count>10000) throw new Problem(BAD);
            List<Entry> entries=new ArrayList<>();
            for (int i=0;i<count;i++) {
                String account=field(in), loginPassword=field(in), secret=field(in), link=field(in);
                entries.add(new Entry(field(in),account,loginPassword,secret,link));
            }
            if (in.available()!=0) throw new Problem(BAD);
            return new Vault(file,key,salt,blob,entries);
        } catch (IllegalArgumentException | EOFException e) { throw new Problem(BAD); }
        finally { Arrays.fill(plain,(byte)0); }
    }
    static Vault create(Path file, char[] password) throws IOException, GeneralSecurityException {
        checkNewPassword(password);
        byte[] salt=random(16);
        return save(file,null,derive(password,salt),salt,List.of());
    }
    private static void checkNewPassword(char[] password) throws Problem {
        if (Character.codePointCount(password,0,password.length)<12 || java.nio.CharBuffer.wrap(password).chars().allMatch(Character::isWhitespace))
            throw new Problem("请使用至少 12 个字符的独立主密码。");
    }
    Vault change(char[] old, char[] next) throws IOException, GeneralSecurityException {
        checkNewPassword(next);
        if (!key.equals(derive(old,salt))) throw new Problem("当前主密码不正确。");
        if (Arrays.equals(old,next)) throw new Problem("请使用与当前主密码不同的新密码。");
        byte[] nextSalt=random(16);
        return save(path,encrypted,derive(next,nextSalt),nextSalt,rows);
    }
    Vault update(List<Entry> next) throws IOException, GeneralSecurityException {
        return save(path,encrypted,key,salt,List.copyOf(next));
    }
    static Vault restore(Path to, Path backup, char[] password) throws IOException, GeneralSecurityException {
        Vault other=open(backup,password);
        return save(to,null,other.key,other.salt,other.rows);
    }
    Vault merge(Path backup, char[] password) throws IOException, GeneralSecurityException {
        Vault other=open(backup,password);
        Set<Entry> seen = new HashSet<>(rows);
        List<Entry> next=new ArrayList<>(rows);
        for (Entry e:other.rows) if (seen.add(e)) next.add(e);
        return next.size()==rows.size() ? this : update(next);
    }
    void export(Path out) throws IOException {
        if (Files.exists(out, LinkOption.NOFOLLOW_LINKS)) throw new Problem("文件已存在，请换一个文件名。");
        try (FileChannel ch=FileChannel.open(out, CREATE_NEW, WRITE)) {
            writeFully(ch,encrypted);
        }
    }
    private static void writeFully(FileChannel ch, byte[] b) throws IOException {
        ByteBuffer buffer=ByteBuffer.wrap(b);
        while (buffer.hasRemaining()) ch.write(buffer);
        ch.force(true);
    }
    private static Vault save(Path target, byte[] previous, SecretKey key, byte[] salt, List<Entry> rows)
            throws IOException, GeneralSecurityException {
        byte[] next=encrypt(key,salt,rows);
        Path dir=target.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        // Lock and compare before atomic replacement to prevent stale instances clobbering changes.
        try (FileChannel channel=FileChannel.open(dir.resolve("vault.lock"),CREATE,WRITE);
             var lock=channel.lock()) {
            boolean exists=Files.exists(target,LinkOption.NOFOLLOW_LINKS);
            if ((previous==null && exists) || (previous!=null && (!exists || !Arrays.equals(read(target),previous))))
                throw new Problem("账号库已在其他窗口更改。请重新锁定并解锁，避免覆盖记录。");
            Path tmp=Files.createTempFile(dir,"vault-",".tmp");
            try {
                try (FileChannel ch=FileChannel.open(tmp, WRITE)) { writeFully(ch,next); }
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(tmp); }
        }
        return new Vault(target,key,salt,next,rows);
    }
}
