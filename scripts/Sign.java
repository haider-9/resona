import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.List;

// Keep signing material on the publisher's machine, outside the repository.
class Sign {
    public static void main(String[] args) throws Exception {
        char[] password = System.getenv("RESONA_PASSWORD").toCharArray();
        KeyStore store = KeyStore.getInstance(new File(args[0]), password);
        PrivateKey key = (PrivateKey) store.getKey("resona", password);
        X509Certificate certificate = (X509Certificate) store.getCertificate("resona");
        var config = new ApkSigner.SignerConfig.Builder("Resona", key, List.of(certificate)).build();
        File apk = new File(args[2]);
        new ApkSigner.Builder(List.of(config)).setInputApk(new File(args[1])).setOutputApk(apk)
            .setDebuggableApkPermitted(false).setV4SigningEnabled(false).build().sign();
        var result = new ApkVerifier.Builder(apk).build().verify();
        if (!result.isVerified() || !result.getSignerCertificates().contains(certificate))
            throw new IllegalStateException("APK signature check failed: " + result.getErrors());
    }
}
