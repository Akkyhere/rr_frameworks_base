package android.security.trickystore;

import android.app.ActivityThread;
import android.os.Build;
import android.security.pif.PlayIntegritySpoofService;
import android.text.TextUtils;
import android.util.Log;

import com.android.internal.util.rr.PixelPropsUtils;

import com.android.internal.org.bouncycastle.asn1.ASN1Boolean;
import com.android.internal.org.bouncycastle.asn1.ASN1InputStream;
import com.android.internal.org.bouncycastle.asn1.ASN1Encodable;
import com.android.internal.org.bouncycastle.asn1.ASN1EncodableVector;
import com.android.internal.org.bouncycastle.asn1.ASN1Enumerated;
import com.android.internal.org.bouncycastle.asn1.ASN1Integer;
import com.android.internal.org.bouncycastle.asn1.ASN1ObjectIdentifier;
import com.android.internal.org.bouncycastle.asn1.ASN1OctetString;
import com.android.internal.org.bouncycastle.asn1.ASN1Sequence;
import com.android.internal.org.bouncycastle.asn1.ASN1TaggedObject;
import com.android.internal.org.bouncycastle.asn1.DEROctetString;
import com.android.internal.org.bouncycastle.asn1.DERSequence;
import com.android.internal.org.bouncycastle.asn1.DERTaggedObject;
import com.android.internal.org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import com.android.internal.org.bouncycastle.asn1.x509.AuthorityKeyIdentifier;
import com.android.internal.org.bouncycastle.asn1.x509.Extension;
import com.android.internal.org.bouncycastle.asn1.x509.SubjectKeyIdentifier;
import com.android.internal.org.bouncycastle.cert.X509CertificateHolder;
import com.android.internal.org.bouncycastle.cert.X509v3CertificateBuilder;
import com.android.internal.org.bouncycastle.crypto.digests.SHA256Digest;
import com.android.internal.org.bouncycastle.crypto.params.ECDomainParameters;
import com.android.internal.org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import com.android.internal.org.bouncycastle.crypto.params.RSAKeyParameters;
import com.android.internal.org.bouncycastle.crypto.params.RSAPrivateCrtKeyParameters;
import com.android.internal.org.bouncycastle.crypto.signers.ECDSASigner;
import com.android.internal.org.bouncycastle.crypto.signers.RSADigestSigner;
import com.android.internal.org.bouncycastle.jcajce.provider.asymmetric.ec.BCECPrivateKey;
import com.android.internal.org.bouncycastle.jcajce.provider.asymmetric.util.ECUtil;
import com.android.internal.org.bouncycastle.jce.ECNamedCurveTable;
import com.android.internal.org.bouncycastle.jce.spec.ECNamedCurveParameterSpec;
import com.android.internal.org.bouncycastle.jce.spec.ECParameterSpec;
import com.android.internal.org.bouncycastle.operator.ContentSigner;
import com.android.internal.org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @hide
 */
public final class CertificateHacker {
    private static final String TAG = "CertificateHacker";

    private static final Map<String, String> sLeafAlgorithms = new ConcurrentHashMap<>();

    private CertificateHacker() {}

    public static void clearLeafAlgorithms() {
        sLeafAlgorithms.clear();
    }

    /**
     * A real Pixel's TEE leaf can still say the bootloader is unlocked, verified
     * boot is not Verified, or the boot patch is the year-2000 sentinel. That
     * chain only passes basic integrity. Qualcomm returns false here.
     */
    public static boolean pixelBootStateNeedsHack(Certificate[] chain) {
        if (!PixelPropsUtils.isMainlinePixelDevice()) return false;
        if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate)) {
            return false;
        }
        byte[] ext = ((X509Certificate) chain[0]).getExtensionValue(
                CertificateGenerator.ATTESTATION_OID.getId());
        if (ext == null) return false;
        try (ASN1InputStream outer = new ASN1InputStream(ext)) {
            ASN1OctetString wrapped = ASN1OctetString.getInstance(outer.readObject());
            try (ASN1InputStream descriptionStream = new ASN1InputStream(wrapped.getOctets())) {
                ASN1Sequence description = ASN1Sequence.getInstance(descriptionStream.readObject());
                if (description.size() < 8) return false;
                ASN1Sequence tee = ASN1Sequence.getInstance(description.getObjectAt(7));
                for (int i = 0; i < tee.size(); i++) {
                    ASN1TaggedObject tagged = ASN1TaggedObject.getInstance(tee.getObjectAt(i));
                    if (tagged.getTagNo() == 719) {
                        int patch = ASN1Integer.getInstance(tagged.getBaseObject())
                                .getValue().intValue();
                        if (patch < 20100101) return true;
                    } else if (tagged.getTagNo() == 704) {
                        ASN1Sequence root = ASN1Sequence.getInstance(tagged.getBaseObject());
                        if (root.size() >= 2
                                && !ASN1Boolean.getInstance(root.getObjectAt(1)).isTrue()) {
                            return true;
                        }
                        if (root.size() >= 3
                                && ASN1Enumerated.getInstance(root.getObjectAt(2))
                                        .getValue().intValue() != 0) {
                            return true;
                        }
                    }
                }
                return false;
            }
        } catch (Exception e) {
            return false;
        }
    }

    public static Certificate[] hackCertificateChain(Certificate[] chain) {
        return hackCertificateChain(chain, null);
    }

    public static Certificate[] hackCertificateChain(Certificate[] chain, String[] packages) {
        if (chain == null || chain.length <= 1) {
            // An attest-key-signed entry stores only its leaf in Keystore
            // (certificateChain is null), and the caller appends the attest
            // key's own chain separately. Re-signing that leaf with the keybox
            // and appending the keybox chain breaks the attest-key issuer link
            // and duplicates the CA path.
            return chain;
        }

        try {
            if (!(chain[0] instanceof X509Certificate)) return chain;
            X509Certificate leaf = (X509Certificate) chain[0];

            byte[] extensionBytes = leaf.getExtensionValue(
                CertificateGenerator.ATTESTATION_OID.getId());
            if (extensionBytes == null) {
                return chain;
            }

            X509CertificateHolder leafHolder = new X509CertificateHolder(leaf.getEncoded());
            Extension extension = leafHolder.getExtension(CertificateGenerator.ATTESTATION_OID);
            ASN1Sequence sequence = ASN1Sequence.getInstance(extension.getExtnValue().getOctets());
            ASN1Encodable[] encodables = sequence.toArray();
            if (encodables.length < 8 || !(encodables[7] instanceof ASN1Sequence)) {
                Log.w(TAG, "Invalid attestation KeyDescription structure");
                return chain;
            }
            ASN1Sequence teeEnforced = (ASN1Sequence) encodables[7];

            Map<Integer, byte[]> configuredOverrides = getAttestationIdOverrides(packages);
            Map<Integer, byte[]> attestationIdOverrides = configuredOverrides.isEmpty()
                    ? java.util.Collections.emptyMap()
                    : new java.util.HashMap<>();

            ASN1EncodableVector vector = new ASN1EncodableVector();
            ASN1Encodable originalRootOfTrust = null;

            for (ASN1Encodable element : teeEnforced) {
                ASN1TaggedObject taggedObject = (ASN1TaggedObject) element;
                int tagNo = taggedObject.getTagNo();
                if (tagNo == 704) {
                    originalRootOfTrust = taggedObject.getBaseObject().toASN1Primitive();
                } else if (tagNo == 705 || tagNo == 706 || tagNo == 718 || tagNo == 719) {
                    // Real KeyMint already reports these; hackAttestExtension() re-adds
                    // them with the configured values, so keeping the originals would
                    // emit each tag twice.
                } else if (configuredOverrides.containsKey(tagNo)) {
                    // Dropped here; the spoofed replacement is added back in
                    // hackAttestExtension() so the certified identity and the
                    // GMS-visible Build fields can't disagree.
                    attestationIdOverrides.put(tagNo, configuredOverrides.get(tagNo));
                } else {
                    vector.add(taggedObject);
                }
            }

            String algorithm = leaf.getPublicKey().getAlgorithm();
            KeyBoxManager keyboxManager = TrickyStoreService.getInstance().getKeyBoxManager();
            KeyBoxManager.KeyBox keybox = keyboxManager.getKeyboxForLeaf(algorithm);

            if (keybox == null) {
                Log.e(TAG, "No keybox for algorithm: " + algorithm);
                return chain;
            }

            // A certificate already signed by the active keybox should not be
            // signed again on each retrieval. Re-signing ECDSA produces new
            // bytes and makes getCertificate()/getCertificateChain() diverge.
            if (chain.length > 1 && chain[1] instanceof X509Certificate
                    && keybox.certificates.get(0) instanceof X509Certificate) {
                X509Certificate storedIssuer = (X509Certificate) keybox.certificates.get(0);
                if (java.util.Arrays.equals(chain[1].getEncoded(), storedIssuer.getEncoded())) {
                    try {
                        leaf.verify(storedIssuer.getPublicKey());
                        return chain;
                    } catch (Exception ignored) {
                        // Issuer appears to match but signature does not.
                    }
                }
            }
            List<Certificate> certificates = new ArrayList<>(keybox.certificates);
            X509v3CertificateBuilder builder = new X509v3CertificateBuilder(
                keybox.getIssuerSubject(),
                leafHolder.getSerialNumber(),
                leafHolder.getNotBefore(),
                leafHolder.getNotAfter(),
                leafHolder.getSubject(),
                leafHolder.getSubjectPublicKeyInfo()
            );

            ContentSigner signer = createBCSigner(
                signatureAlgorithm(leaf.getSigAlgName(), keybox.algorithm),
                keybox.keyPair.getPrivate());

            Extension hackedExtension = hackAttestExtension(
                originalRootOfTrust, vector, encodables, attestationIdOverrides, packages,
                keybox.isStrongBox() ? 2 : 1);

            // Keep the leaf's original extension order (KeyUsage, then attestation)
            // instead of moving the attestation extension to the front.
            for (Object oid : leafHolder.getExtensions().getExtensionOIDs()) {
                String oidString = oid.toString();
                if (oidString.equals(CertificateGenerator.ATTESTATION_OID.getId())) {
                    builder.addExtension(hackedExtension);
                } else if (oidString.equals(Extension.authorityKeyIdentifier.getId())) {
                    // The leaf is re-signed by the keybox issuer, so its AKI has to
                    // name that issuer's SKI. Copying the old AKI breaks the chain.
                    X509CertificateHolder issuerHolder = new X509CertificateHolder(
                            keybox.certificates.get(0).getEncoded());
                    Extension subjectKeyId =
                            issuerHolder.getExtension(Extension.subjectKeyIdentifier);
                    byte[] issuerKeyId = subjectKeyId != null
                            ? SubjectKeyIdentifier.getInstance(
                                    subjectKeyId.getParsedValue()).getKeyIdentifier()
                            : MessageDigest.getInstance("SHA-1").digest(
                                    issuerHolder.getSubjectPublicKeyInfo()
                                            .getPublicKeyData().getBytes());
                    builder.addExtension(Extension.authorityKeyIdentifier,
                            leafHolder.getExtension(
                                    Extension.authorityKeyIdentifier).isCritical(),
                            new AuthorityKeyIdentifier(issuerKeyId));
                } else {
                    builder.addExtension(leafHolder.getExtension(
                        new ASN1ObjectIdentifier(oidString)));
                }
            }

            X509CertificateHolder builtHolder = builder.build(signer);
            CertificateFactory certFactory = CertificateFactory.getInstance("X.509");
            X509Certificate hackedLeaf = (X509Certificate) certFactory.generateCertificate(
                new ByteArrayInputStream(builtHolder.getEncoded()));

            // Confirm that the issuer material actually verifies the new certificate.
            hackedLeaf.verify(((X509Certificate) keybox.certificates.get(0)).getPublicKey());
            List<Certificate> result = new ArrayList<>();
            result.add(hackedLeaf);
            result.addAll(certificates);
            return result.toArray(new Certificate[0]);
        } catch (Exception e) {
            Log.e(TAG, "Failed to hack certificate chain", e);
            return chain;
        }
    }

    /**
     * The leaf's own signature algorithm when it fits the keybox key, otherwise the
     * default for that key. They differ when an EC-only or RSA-only keybox signs the
     * other algorithm's leaf, and an EC key can't produce an RSA signature.
     */
    private static String signatureAlgorithm(String leafSigAlg, String keyboxAlgorithm) {
        final boolean ec = "EC".equals(keyboxAlgorithm);
        if (leafSigAlg != null) {
            final String upper = leafSigAlg.toUpperCase(java.util.Locale.ROOT);
            if (ec ? upper.contains("ECDSA") : upper.contains("RSA")) return leafSigAlg;
        }
        return ec ? "SHA256withECDSA" : "SHA256withRSA";
    }

    static ContentSigner createBCSigner(String algorithm, PrivateKey privateKey) throws Exception {
        AlgorithmIdentifier sigAlgId = new DefaultSignatureAlgorithmIdentifierFinder().find(algorithm);
        
        if (privateKey instanceof BCECPrivateKey) {
            BCECPrivateKey bcKey = (BCECPrivateKey) privateKey;
            ECParameterSpec ecSpec = bcKey.getParameters();
            if (ecSpec != null) {
                ECDomainParameters domainParams = new ECDomainParameters(
                    ecSpec.getCurve(), ecSpec.getG(), ecSpec.getN(), ecSpec.getH());
                ECPrivateKeyParameters keyParam = new ECPrivateKeyParameters(bcKey.getD(), domainParams);
                return new ECContentSigner(sigAlgId, keyParam);
            } else {
                ECNamedCurveParameterSpec namedSpec = ECNamedCurveTable.getParameterSpec("secp256r1");
                ECDomainParameters domainParams = new ECDomainParameters(
                    namedSpec.getCurve(), namedSpec.getG(), namedSpec.getN(), namedSpec.getH());
                ECPrivateKeyParameters keyParam = new ECPrivateKeyParameters(bcKey.getD(), domainParams);
                return new ECContentSigner(sigAlgId, keyParam);
            }
        } else if (privateKey instanceof ECPrivateKey) {
            ECPrivateKeyParameters keyParam = (ECPrivateKeyParameters) ECUtil.generatePrivateKeyParameter(privateKey);
            return new ECContentSigner(sigAlgId, keyParam);
        } else if (privateKey instanceof RSAPrivateCrtKey) {
            RSAPrivateCrtKey rsaKey = (RSAPrivateCrtKey) privateKey;
            RSAKeyParameters keyParam = new RSAPrivateCrtKeyParameters(
                    rsaKey.getModulus(), rsaKey.getPublicExponent(),
                    rsaKey.getPrivateExponent(), rsaKey.getPrimeP(),
                    rsaKey.getPrimeQ(), rsaKey.getPrimeExponentP(),
                    rsaKey.getPrimeExponentQ(), rsaKey.getCrtCoefficient());
            return new RSAContentSigner(sigAlgId, keyParam);
        }
        
        throw new IllegalArgumentException("Unsupported key type: " + privateKey.getClass());
    }

    private static class ECContentSigner implements ContentSigner {
        private final AlgorithmIdentifier algId;
        private final ECPrivateKeyParameters keyParam;
        private final ByteArrayOutputStream stream;

        ECContentSigner(AlgorithmIdentifier algId, ECPrivateKeyParameters keyParam) {
            this.algId = algId;
            this.keyParam = keyParam;
            this.stream = new ByteArrayOutputStream();
        }

        @Override
        public AlgorithmIdentifier getAlgorithmIdentifier() {
            return algId;
        }

        @Override
        public OutputStream getOutputStream() {
            return stream;
        }

        @Override
        public byte[] getSignature() {
            try {
                byte[] data = stream.toByteArray();
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] hash = digest.digest(data);
                
                ECDSASigner signer = new ECDSASigner();
                signer.init(true, keyParam);
                BigInteger[] sig = signer.generateSignature(hash);
                BigInteger r = sig[0];
                BigInteger s = sig[1];
                BigInteger n = keyParam.getParameters().getN();
                if (s.compareTo(n.shiftRight(1)) > 0) {
                    s = n.subtract(s);
                }

                ASN1EncodableVector v = new ASN1EncodableVector();
                v.add(new ASN1Integer(r));
                v.add(new ASN1Integer(s));
                return new DERSequence(v).getEncoded();
            } catch (Exception e) {
                throw new RuntimeException("Failed to generate ECDSA signature", e);
            }
        }
    }

    private static class RSAContentSigner implements ContentSigner {
        private final AlgorithmIdentifier algId;
        private final RSAKeyParameters keyParam;
        private final ByteArrayOutputStream stream;

        RSAContentSigner(AlgorithmIdentifier algId, RSAKeyParameters keyParam) {
            this.algId = algId;
            this.keyParam = keyParam;
            this.stream = new ByteArrayOutputStream();
        }

        @Override
        public AlgorithmIdentifier getAlgorithmIdentifier() {
            return algId;
        }

        @Override
        public OutputStream getOutputStream() {
            return stream;
        }

        @Override
        public byte[] getSignature() {
            try {
                byte[] data = stream.toByteArray();
                RSADigestSigner signer = new RSADigestSigner(new SHA256Digest());
                signer.init(true, keyParam);
                signer.update(data, 0, data.length);
                return signer.generateSignature();
            } catch (Exception e) {
                throw new RuntimeException("Failed to generate RSA signature", e);
            }
        }
    }

    // KeyMint attestation extension tag numbers for the hardware identity
    // fields. Kept in one place so the drop-set built in
    // getAttestationIdOverrides() and the re-add loop in
    // hackAttestExtension() can't drift apart.
    private static final int TAG_ATTESTATION_ID_BRAND = 710;
    private static final int TAG_ATTESTATION_ID_DEVICE = 711;
    private static final int TAG_ATTESTATION_ID_PRODUCT = 712;
    private static final int TAG_ATTESTATION_ID_MANUFACTURER = 716;
    private static final int TAG_ATTESTATION_ID_MODEL = 717;

    /**
     * Builds the set of attestation-ID tags that should be overridden from
     * the active PlayIntegritySpoofService profile, so that a Play Integrity
     * check cross-referencing GMS-visible Build fields against the KeyMint
     * hardware attestation certificate can't catch a mismatch between the
     * two. Returns an empty map when build spoofing isn't enabled for this
     * process. {@link #alignProcessIdentity} still rewrites the leaf from
     * this process's Build fields after that, including outside DroidGuard.
     */
    private static Map<Integer, byte[]> getAttestationIdOverrides(String[] packages) {
        Map<Integer, byte[]> overrides = new java.util.HashMap<>();
        try {
            PlayIntegritySpoofService pif = PlayIntegritySpoofService.getInstance();
            final boolean enabled = ActivityThread.isSystem()
                    ? (isGmsPackage(packages) && pif.isSpoofBuildConfigured())
                    : pif.isSpoofBuildEnabled();
            if (!enabled) {
                return overrides;
            }

            Map<String, String> buildFields = pif.getBuildFields();
            putIfPresent(overrides, TAG_ATTESTATION_ID_BRAND, buildFields.get("BRAND"));
            putIfPresent(overrides, TAG_ATTESTATION_ID_DEVICE, buildFields.get("DEVICE"));
            putIfPresent(overrides, TAG_ATTESTATION_ID_PRODUCT, buildFields.get("PRODUCT"));
            putIfPresent(overrides, TAG_ATTESTATION_ID_MANUFACTURER,
                buildFields.get("MANUFACTURER"));
            putIfPresent(overrides, TAG_ATTESTATION_ID_MODEL, buildFields.get("MODEL"));
        } catch (Exception e) {
            Log.w(TAG, "Failed to read PIF build fields for attestation IDs", e);
        }
        return overrides;
    }

    private static boolean isGmsPackage(String[] packages) {
        if (packages == null) {
            return false;
        }
        for (String pkg : packages) {
            if ("com.google.android.gms".equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    private static void putIfPresent(Map<Integer, byte[]> map, int tag, String value) {
        if (value != null && !value.isEmpty()) {
            map.put(tag, value.getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * ASN.1 context tags for the device identity. These are the bare tag
     * numbers. {@code Tag.ATTESTATION_ID_BRAND} and its siblings also carry
     * the keymint bytes type, so they are not the tag numbers in the leaf.
     *
     * A TEE leaf keeps the provisioned identity. That is not {@link Build#BRAND}
     * and the rest on a custom build, and a Play Integrity profile is only
     * written into DroidGuard's {@link Build} fields. The re-signed leaf has
     * to name the device this process reports. An empty field is left as it
     * was, so a missing property does not wipe a value already filled in.
     */
    private static void alignProcessIdentity(java.util.TreeMap<Integer, ASN1Encodable> enforced) {
        // CertProcessorService runs in system_server, whose Build.* fields are the
        // unspoofed device identity rather than the calling app's.
        if (ActivityThread.isSystem()) {
            return;
        }
        boolean changed = putIdentity(enforced, TAG_ATTESTATION_ID_BRAND, Build.BRAND)
                | putIdentity(enforced, TAG_ATTESTATION_ID_DEVICE, Build.DEVICE)
                | putIdentity(enforced, TAG_ATTESTATION_ID_PRODUCT, Build.PRODUCT)
                | putIdentity(enforced, TAG_ATTESTATION_ID_MANUFACTURER, Build.MANUFACTURER)
                | putIdentity(enforced, TAG_ATTESTATION_ID_MODEL, Build.MODEL);
        if (changed) {
            Log.i(TAG, "Aligned hardware attestation identity with this process");
        }
    }

    private static boolean putIdentity(java.util.TreeMap<Integer, ASN1Encodable> enforced, int tag,
            String value) {
        if (!enforced.containsKey(tag) || TextUtils.isEmpty(value)) {
            return false;
        }
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        if (Arrays.equals(encoded, identityOctet(enforced.get(tag)))) {
            return false;
        }
        enforced.put(tag, new DERTaggedObject(true, tag, new DEROctetString(encoded)));
        return true;
    }

    private static byte[] identityOctet(ASN1Encodable tagged) {
        if (tagged == null) {
            return null;
        }
        try {
            return ASN1OctetString.getInstance(
                    ASN1TaggedObject.getInstance(tagged).getBaseObject()).getOctets();
        } catch (Exception e) {
            return null;
        }
    }

    private static Extension hackAttestExtension(
            ASN1Encodable originalRootOfTrust,
            ASN1EncodableVector vector,
            ASN1Encodable[] originalEncodables,
            Map<Integer, byte[]> attestationIdOverrides,
            String[] packages,
            int keyboxSecurityLevel) throws Exception {

        byte[] bootKey = rootOfTrustOctet(originalRootOfTrust, 0);
        if (AttestationUtils.isNullOrZeroBootKey(bootKey)) {
            bootKey = AttestationUtils.getBootKey();
        }

        byte[] bootHash = rootOfTrustOctet(originalRootOfTrust, 3);
        if (AttestationUtils.isNullOrZeroBootHash(bootHash)) {
            bootHash = AttestationUtils.getBootHash();
        }

        // Older Keymaster versions encode RootOfTrust without verifiedBootHash.
        // Keep the original layout instead of unconditionally adding a fourth field.
        boolean hasBootHash = !(originalRootOfTrust instanceof ASN1Sequence)
                || ((ASN1Sequence) originalRootOfTrust).size() >= 4;

        ASN1EncodableVector rot = new ASN1EncodableVector();
        rot.add(new DEROctetString(bootKey));
        rot.add(ASN1Boolean.TRUE);
        rot.add(new ASN1Enumerated(0));
        if (hasBootHash) rot.add(new DEROctetString(bootHash));
        DERSequence hackedRootOfTrust = new DERSequence(rot);

        final int[] patchLevels = AttestationUtils.getPatchLevels(packages);

        // Collect everything by tag so the list is emitted in ascending tag order,
        // like real KeyMint output.
        java.util.TreeMap<Integer, ASN1Encodable> ordered = new java.util.TreeMap<>();
        for (int i = 0; i < vector.size(); i++) {
            ASN1TaggedObject t = (ASN1TaggedObject) vector.get(i);
            ordered.put(t.getTagNo(), t);
        }
        ordered.put(718, new DERTaggedObject(true, 718,
            new ASN1Integer(patchLevels[1])));
        ordered.put(719, new DERTaggedObject(true, 719,
            new ASN1Integer(patchLevels[2])));
        ordered.put(706, new DERTaggedObject(true, 706,
            new ASN1Integer(patchLevels[0])));
        ordered.put(705, new DERTaggedObject(true, 705,
            new ASN1Integer(AttestationUtils.getOsVersion())));
        ordered.put(704, new DERTaggedObject(704, hackedRootOfTrust));

        // Re-add the hardware identity tags dropped in hackCertificateChain(),
        // using the same certified profile PlayIntegritySpoofService serves
        // to GMS/DroidGuard. alignProcessIdentity() then replaces any value
        // that is not what this process's Build fields actually return.
        for (Map.Entry<Integer, byte[]> entry : attestationIdOverrides.entrySet()) {
            ordered.put(entry.getKey(), new DERTaggedObject(true, entry.getKey(),
                new DEROctetString(entry.getValue())));
        }
        alignProcessIdentity(ordered);

        ASN1EncodableVector orderedVector = new ASN1EncodableVector();
        for (ASN1Encodable e : ordered.values()) {
            orderedVector.add(e);
        }

        DERSequence hackedEnforced = new DERSequence(orderedVector);
        originalEncodables[1] = new ASN1Enumerated(keyboxSecurityLevel);
        originalEncodables[3] = new ASN1Enumerated(keyboxSecurityLevel);
        originalEncodables[7] = hackedEnforced;
        // Match CertificateGenerator / AttestationUtils.getAttestVersion(): cap KeyMint
        // v400+ leaves at v300 and strip tag 724 (moduleHash), because a v400+ leaf
        // requires a build-matching module hash that a spoofed profile cannot reproduce.
        capKeyMintVersionTo300(originalEncodables);
        DERSequence hackedSequence = new DERSequence(originalEncodables);
        DEROctetString hackedOctets = new DEROctetString(hackedSequence);

        return new Extension(CertificateGenerator.ATTESTATION_OID, false, hackedOctets);
    }

    private static void capKeyMintVersionTo300(ASN1Encodable[] keyDescription) {
        if (keyDescription.length < 8) {
            return;
        }
        int attestVer = ASN1Integer.getInstance(keyDescription[0]).getValue().intValue();
        int kmVer = ASN1Integer.getInstance(keyDescription[2]).getValue().intValue();
        if (attestVer > 300) {
            keyDescription[0] = new ASN1Integer(300);
        }
        if (kmVer > 300) {
            keyDescription[2] = new ASN1Integer(300);
        }
        if (!(keyDescription[6] instanceof ASN1Sequence)) {
            return;
        }
        ASN1Sequence sw = (ASN1Sequence) keyDescription[6];
        ASN1EncodableVector filtered = new ASN1EncodableVector();
        boolean removed = false;
        for (ASN1Encodable entry : sw) {
            ASN1TaggedObject tagged = ASN1TaggedObject.getInstance(entry);
            if (tagged.getTagNo() == 724) {
                removed = true;
                continue;
            }
            filtered.add(tagged);
        }
        if (removed) {
            keyDescription[6] = new DERSequence(filtered);
        }
    }

    private static byte[] rootOfTrustOctet(ASN1Encodable rootOfTrust, int index) {
        try {
            ASN1Sequence sequence = ASN1Sequence.getInstance(rootOfTrust);
            if (sequence == null || sequence.size() <= index) {
                return null;
            }
            byte[] value = ASN1OctetString.getInstance(sequence.getObjectAt(index)).getOctets();
            return value.length == 0 ? null : value;
        } catch (Exception e) {
            return null;
        }
    }

    public static void storeLeafAlgorithm(String alias, int uid, String algorithm) {
        sLeafAlgorithms.put(alias + "_" + uid, algorithm);
    }

    public static String getLeafAlgorithm(String alias, int uid) {
        return sLeafAlgorithms.remove(alias + "_" + uid);
    }
}
