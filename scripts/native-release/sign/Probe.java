import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.zip.*;

/** Standalone JDK 21 helper. Never load classes from a candidate. */
final class Probe {
    private static final String REPAIR_PLAN = "assets/repair-plan.json";
    private static final String ISOLATED_HTTPS = "assets/isolated-https.json";
    public static void main(String[] args) throws Exception {
        Path path = Path.of(args[1]);
        switch (args[0]) {
            case "challenge" -> challenge(path);
            case "unsigned", "signed" -> inspect(path, args[0].equals("unsigned"));
            default -> throw new IllegalArgumentException();
        }
    }

    private static void challenge(Path path) throws Exception {
        byte[] bytes = System.in.readNBytes(129);
        if (bytes.length > 128) throw new IOException();
        char[] pass = new char[bytes.length];
        for (int i = 0; i < bytes.length; i++) pass[i] = (char) bytes[i];
        Arrays.fill(bytes, (byte) 0);
        KeyStore store = KeyStore.getInstance("PKCS12");
        String alias = "fit-native-update-test";
        try (InputStream in = Files.newInputStream(path)) {
            store.load(in, pass);
        }
        if (store.size() != 1 || !store.isKeyEntry(alias) || store.getCertificateChain(alias).length != 1) {
            throw new KeyStoreException();
        }
        X509Certificate cert = (X509Certificate) store.getCertificate(alias);
        cert.checkValidity();
        cert.verify(cert.getPublicKey());
        Signature proof = Signature.getInstance("SHA256withRSA");
        proof.initSign((PrivateKey) store.getKey(alias, pass));
        Arrays.fill(pass, '\0');
        proof.update("fit-native-restore-v1\0apk".getBytes(StandardCharsets.US_ASCII));
        emit(cert.getEncoded());
        emit(proof.sign());
    }

    private static void emit(byte[] bytes) {
        System.out.println(Base64.getEncoder().encodeToString(bytes));
    }

    private static void inspect(Path path, boolean unsigned) throws Exception {
        try (ZipFile zip = new ZipFile(path.toFile())) {
            HashSet<String> seen = new HashSet<>();
            Map<String, String> config = new TreeMap<>();
            var entries = zip.entries();
            long dexBytes = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                String basename = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
                basename = basename.substring(basename.lastIndexOf('/') + 1);
                if (!seen.add(name) || name.startsWith("/") || name.contains("\\") || name.contains("../")
                        || name.startsWith("./") || name.contains("/./") || name.contains("//") || name.indexOf(0) >= 0
                        || !name.equals(REPAIR_PLAN) && basename.equalsIgnoreCase("repair-plan.json")
                        || !name.equals(ISOLATED_HTTPS) && basename.equalsIgnoreCase("isolated-https.json")
                        || unsigned && name.toUpperCase(Locale.ROOT).matches("META-INF/(SIG-.*|.*\\.(SF|RSA|DSA|EC))")) {
                    throw new ZipException();
                }
                if (name.matches("classes\\d*\\.dex")) {
                    dexBytes += entry.getSize();
                    if (dexBytes > 256L * 1024 * 1024) throw new ZipException();
                    new Dex(read(zip, name, 128 * 1024 * 1024)).config(config);
                }
            }
            emit(read(zip, "assets/native-update.json", 8192));
            emit(read(zip, "assets/CHANGELOG.md", 256 * 1024));
            for (String asset : List.of(REPAIR_PLAN, ISOLATED_HTTPS)) {
                if (seen.contains(asset)) emit(read(zip, asset, 16 * 1024));
                else System.out.println("-");
            }
            config.forEach((k, v) -> System.out.println(k + "=" + v));
        }
    }

    private static byte[] read(ZipFile zip, String name, int limit) throws Exception {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null || entry.getSize() <= 0 || entry.getSize() > limit) throw new ZipException();
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] bytes = in.readNBytes(limit + 1);
            if (bytes.length != entry.getSize()) throw new ZipException();
            return bytes;
        }
    }

    // Only the static fields of this project's generated BuildConfig are accepted.
    // DEX class_def_item -> class_data_item and encoded_array_item in field order.
    private static final class Dex {
        private final ByteBuffer data;

        Dex(byte[] bytes) {
            data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            if (data.getInt(0) != 0x0a786564 || data.getInt(32) != bytes.length) throw new IllegalArgumentException();
        }

        private static int uleb(ByteBuffer b) {
            int n = 0;
            for (int i = 0; i < 5; i++) {
                int v = Byte.toUnsignedInt(b.get());
                n |= (v & 127) << (7 * i);
                if (v < 128 && n >= 0) return n;
            }
            throw new IllegalArgumentException();
        }

        private String ascii(int index) {
            data.position(data.getInt(data.getInt(60) + 4 * index));
            int length = uleb(data);
            if (length > 4096) throw new IllegalArgumentException();
            byte[] chars = new byte[length];
            data.get(chars);
            // A non-ASCII class descriptor may be unrelated to BuildConfig. Never
            // treat a rejected string constant as an allowed empty repair field.
            if (data.get() != 0) return null;
            for (byte c : chars) if (c < 32 || c > 126) return null;
            return new String(chars, StandardCharsets.US_ASCII);
        }

        private String value(ByteBuffer b, String descriptor) {
            int type = Byte.toUnsignedInt(b.get());
            int arg = type >> 5;
            if ((type & 31) == 0x1f && arg < 2 && "Z".equals(descriptor)) return Boolean.toString(arg == 1);
            if (arg > 3) throw new IllegalArgumentException();
            int v = 0;
            for (int j = 0; j <= arg; j++) v |= Byte.toUnsignedInt(b.get()) << (j * 8);
            if ((type & 31) == 0x04 && "I".equals(descriptor)) {
                return Integer.toString((v << (24 - arg * 8)) >> (24 - arg * 8));
            }
            if ((type & 31) == 0x17 && "Ljava/lang/String;".equals(descriptor)) {
                return Objects.requireNonNull(ascii(v));
            }
            throw new IllegalArgumentException();
        }

        void config(Map<String, String> result) {
            int count = data.getInt(96);
            if (count < 0 || count > 65536) throw new IllegalArgumentException();
            for (int i = 0; i < count; i++) {
                int def = data.getInt(100) + 32 * i;
                int cls = data.getInt(def);
                if (!"Lcom/fitapp/nativeapp/BuildConfig;".equals(ascii(data.getInt(data.getInt(68) + 4 * cls)))) continue;
                if (!result.isEmpty()) throw new IllegalArgumentException();
                ByteBuffer fields = data.duplicate().position(data.getInt(def + 24));
                ByteBuffer values = data.duplicate().position(data.getInt(def + 28));
                int size = uleb(fields);
                if (size < 1 || size > 32 || uleb(values) != size || uleb(fields) != 0) throw new IllegalArgumentException();
                uleb(fields); // constructor
                if (uleb(fields) != 0) throw new IllegalArgumentException();
                int index = 0;
                for (int j = 0; j < size; j++) {
                    index += uleb(fields);
                    int field = data.getInt(84) + 8 * index;
                    if ((uleb(fields) & 0x19) != 0x19 || Short.toUnsignedInt(data.getShort(field)) != cls) {
                        throw new IllegalArgumentException();
                    }
                    String name = ascii(data.getInt(field + 4));
                    int type = Short.toUnsignedInt(data.getShort(field + 2));
                    String descriptor = ascii(data.getInt(data.getInt(68) + 4 * type));
                    if (name == null || !name.matches("[A-Z0-9_]+")) throw new IllegalArgumentException();
                    String expected = switch (name) {
                        case "DEBUG", "NATIVE_UPDATES_ENABLED" -> "Z";
                        case "VERSION_CODE", "UPDATE_TRUST_EPOCH" -> "I";
                        default -> "Ljava/lang/String;";
                    };
                    if (!expected.equals(descriptor) ||
                            result.put(name, value(values, descriptor)) != null) throw new IllegalArgumentException();
                }
            }
        }
    }
}
