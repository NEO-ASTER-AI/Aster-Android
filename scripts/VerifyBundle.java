import java.io.OutputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.jar.JarFile;

/** The JDK verifies JAR signatures while entries are read. Require complete coverage. */
final class VerifyBundle {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected bundle and certificate SHA-256");
        var fingerprint = HexFormat.of().parseHex(args[1]);
        var required = new HashSet<>(Set.of("BundleConfig.pb", "base/manifest/AndroidManifest.xml",
                                            "base/dex/classes.dex"));
        var seen = new HashSet<String>();
        try (var jar = new JarFile(Path.of(args[0]).toFile(), true)) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var file = entries.nextElement();
                String name = file.getName();
                if (!seen.add(name)) throw new SecurityException("Duplicate bundle entry");
                if (file.isDirectory()) continue;
                try (var input = jar.getInputStream(file)) {
                    input.transferTo(OutputStream.nullOutputStream());
                }
                // Only the JAR signature metadata itself is excluded.
                if (name.toUpperCase(Locale.ROOT).matches("META-INF/(MANIFEST\\.MF|[^/]+\\.(SF|RSA|EC|DSA))"))
                    continue;
                var signers = file.getCodeSigners();
                if (signers == null || signers.length != 1)
                    throw new SecurityException("Expected one signer on each payload entry");
                var cert = (X509Certificate) signers[0].getSignerCertPath().getCertificates().get(0);
                cert.checkValidity();
                var actual = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
                if (!MessageDigest.isEqual(fingerprint, actual)) throw new SecurityException("Wrong bundle signer");
                required.remove(name);
            }
        }
        if (!required.isEmpty()) throw new SecurityException("Incomplete application bundle");
        System.out.println("PASS: JDK verified all AAB payload entry signatures and the upload certificate");
    }
}
