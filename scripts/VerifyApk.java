import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Read typed verification results instead of parsing the SDK's translated console output. */
final class VerifyApk {
    public static void main(String[] args) throws Exception {
        var result = new ApkVerifier.Builder(new File(args[0])).build().verify();
        if (!result.isVerified() || !(result.isVerifiedUsingV2Scheme() || result.isVerifiedUsingV3Scheme())) {
            throw new SecurityException("APK signature check failed (v2/v3 required)");
        }
        var signers = result.getSignerCertificates();
        if (signers.size() != 1) throw new SecurityException("Unexpected APK signer count");
        var cert = signers.get(0);
        cert.checkValidity();
        var digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
        if (!MessageDigest.isEqual(digest, HexFormat.of().parseHex(args[1]))) {
            throw new SecurityException("Unexpected APK signer");
        }
        System.out.println("PASS: APK verification with v2=" + result.isVerifiedUsingV2Scheme()
            + ", v3=" + result.isVerifiedUsingV3Scheme());
    }
}
