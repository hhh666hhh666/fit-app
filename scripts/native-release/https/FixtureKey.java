import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Base64;

/** Synthetic H1 server only. The parent captures the leaf keys via a private pipe. */
final class FixtureKey {
    public static void main(String[] args) throws Exception {
        byte[] input = System.in.readNBytes(66);
        if (input.length != 65 || input[64] != '\n') throw new IllegalArgumentException();
        char[] password = new char[64];
        for (int i = 0; i < 64; i++) password[i] = (char) input[i];
        Arrays.fill(input, (byte) 0);
        try {
            for (String path : args) {
                var store = KeyStore.getInstance("PKCS12");
                try (var stream = Files.newInputStream(Path.of(path))) {
                    store.load(stream, password);
                }
                if (store.size() != 1 || !store.isKeyEntry("leaf")) throw new IllegalArgumentException();
                byte[] der = store.getKey("leaf", password).getEncoded();
                System.out.println(Base64.getEncoder().encodeToString(der));
                Arrays.fill(der, (byte) 0);
            }
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
