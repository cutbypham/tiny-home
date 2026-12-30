import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;

/**
 * Minimal, zero-padding APK Signature Scheme v2 signer (RSA-PKCS1-v1_5-SHA256, alg 0x0103).
 * Produces a 100% standards-compliant v2 signature without apksigner's 4 KB verity padding
 * or pre-block page-alignment gaps.
 */
public class TinyV2Sign {
    private static final int CHUNK_SIZE = 1024 * 1024;
    private static final int SIG_ALG_RSA_PKCS1_SHA256 = 0x0103;
    private static final int V2_BLOCK_ID = 0x7109871a;
    private static final byte[] MAGIC = "APK Sig Block 42".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    public static void main(String[] args) throws Exception {
        if (args.length < 5) {
            System.err.println("Usage: TinyV2Sign <in.apk> <out.apk> <keystore> <storepass> <alias> [keypass]");
            System.exit(1);
        }
        Path inPath = Paths.get(args[0]);
        Path outPath = Paths.get(args[1]);
        String ksPath = args[2];
        String storePass = args[3];
        String alias = args[4];
        String keyPass = args.length >= 6 ? args[5] : storePass;

        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        try (InputStream is = Files.newInputStream(Paths.get(ksPath))) {
            ks.load(is, storePass.toCharArray());
        }
        PrivateKey privKey = (PrivateKey) ks.getKey(alias, keyPass.toCharArray());
        X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
        byte[] certDer = cert.getEncoded();
        byte[] pubKeyDer = cert.getPublicKey().getEncoded();

        byte[] apk = Files.readAllBytes(inPath);
        int eocdOff = findEocd(apk);
        if (eocdOff < 0) throw new IllegalArgumentException("EOCD not found");
        byte[] sec4 = Arrays.copyOfRange(apk, eocdOff, apk.length);
        int cdOff = ByteBuffer.wrap(sec4).order(ByteOrder.LITTLE_ENDIAN).getInt(16);

        byte[] sec1 = Arrays.copyOfRange(apk, 0, cdOff);
        byte[] sec3 = Arrays.copyOfRange(apk, cdOff, eocdOff);

        // Compute v2 content digest (sec4 already has original cdOff pointing to end of sec1)
        byte[] digest = computeContentDigest(sec1, sec3, sec4);

        // Build signedData
        byte[] digestEntry = lenPrefixed(concat(le32(SIG_ALG_RSA_PKCS1_SHA256), lenPrefixed(digest)));
        byte[] signedData = concat(
                lenPrefixed(digestEntry),          // digests
                lenPrefixed(lenPrefixed(certDer)), // certificates
                le32(0)                            // additionalAttributes (empty)
        );

        // Sign signedData
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(privKey);
        sig.update(signedData);
        byte[] sigBytes = sig.sign();

        // Build signer -> v2 block value
        byte[] sigEntry = lenPrefixed(concat(le32(SIG_ALG_RSA_PKCS1_SHA256), lenPrefixed(sigBytes)));
        byte[] signer = concat(
                lenPrefixed(signedData),
                lenPrefixed(sigEntry),
                lenPrefixed(pubKeyDer)
        );
        byte[] v2Value = lenPrefixed(lenPrefixed(signer));

        // Build APK Signing Block (NO verity padding!)
        byte[] idValuePair = concat(le64(4L + v2Value.length), le32(V2_BLOCK_ID), v2Value);
        long blockSize = idValuePair.length + 8L + 16L; // trailing uint64 + 16-byte magic
        byte[] sigBlock = concat(le64(blockSize), idValuePair, le64(blockSize), MAGIC);

        // Patch EOCD cdOff to point past the signing block
        byte[] patchedSec4 = sec4.clone();
        ByteBuffer.wrap(patchedSec4).order(ByteOrder.LITTLE_ENDIAN).putInt(16, cdOff + sigBlock.length);

        try (OutputStream os = Files.newOutputStream(outPath)) {
            os.write(sec1);
            os.write(sigBlock);
            os.write(sec3);
            os.write(patchedSec4);
        }
        System.out.println("Signed " + outPath + " (" + Files.size(outPath) + " bytes, sigBlock=" + sigBlock.length + "B)");
    }

    private static int findEocd(byte[] data) {
        for (int i = data.length - 22; i >= Math.max(0, data.length - 65557); i--) {
            if (data[i] == 0x50 && data[i + 1] == 0x4b && data[i + 2] == 0x05 && data[i + 3] == 0x06) {
                return i;
            }
        }
        return -1;
    }

    private static byte[] computeContentDigest(byte[]... sections) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        List<byte[]> chunkDigests = new ArrayList<>();
        for (byte[] sec : sections) {
            int off = 0;
            while (off < sec.length) {
                int len = Math.min(CHUNK_SIZE, sec.length - off);
                sha.reset();
                sha.update((byte) 0xa5);
                sha.update(le32(len));
                sha.update(sec, off, len);
                chunkDigests.add(sha.digest());
                off += len;
            }
        }
        sha.reset();
        sha.update((byte) 0x5a);
        sha.update(le32(chunkDigests.size()));
        for (byte[] d : chunkDigests) sha.update(d);
        return sha.digest();
    }

    private static byte[] le32(int v) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array();
    }

    private static byte[] le64(long v) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array();
    }

    private static byte[] lenPrefixed(byte[] b) {
        return concat(le32(b.length), b);
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }
}
