package android.security.trickystore;

import android.hardware.security.keymint.Tag;
import android.hardware.security.keymint.IKeyMintDevice;
import android.os.IBinder;
import android.os.ServiceManager;
import android.os.VintfObject;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.File;
import java.io.FileInputStream;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.security.KeyStore2;
import android.security.KeyStoreException;
import android.system.keystore2.Domain;
import android.system.keystore2.KeyDescriptor;
import android.system.keystore2.KeyEntryResponse;
import android.os.SystemProperties;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import com.android.internal.util.rr.PixelPropsUtils;

import com.android.internal.org.bouncycastle.asn1.ASN1Enumerated;
import com.android.internal.org.bouncycastle.asn1.ASN1InputStream;
import com.android.internal.org.bouncycastle.asn1.ASN1OctetString;
import com.android.internal.org.bouncycastle.asn1.ASN1Sequence;
import com.android.internal.org.bouncycastle.asn1.ASN1TaggedObject;

import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.*;
import java.security.cert.*;

/**
 * @hide
 */
public final class AttestationUtils {
    private static final String TAG = "AttestationUtils";

    private static final File SYSTEM_DIR = new File("/data/system/trickystore");
    private static final File CONFIG_DIR = new File("/data/adb/tricky_store");
    private static final String BOOT_KEY_FILE_NAME = "boot_key";
    private static final String HBK_FILE_NAME = "hbk";
    private static final String VBMETA_DIGEST_PROP = "ro.boot.vbmeta.digest";
    private static final String VBMETA_PUBLIC_KEY_DIGEST_PROP =
            "ro.boot.vbmeta.public_key_digest";
    // Filled by rr-vbmeta-digest from the vbmeta partition. The bootloader on
    // canoe often leaves the ro.boot copies unset.
    private static final String VENDOR_VBMETA_DIGEST_PROP = "vendor.rr.vbmeta_digest";
    private static final String VENDOR_VBMETA_PUBLIC_KEY_PROP =
            "vendor.rr.vbmeta_public_key_digest";
    private static final int DIGEST_SIZE_BYTES = 32;

    private static volatile byte[] sBootKey;
    private static volatile byte[] sBootHash;
    // Measured by a one-time KeyMint probe. Preferred over a keybox digest.
    private static volatile byte[] sTeeBootKey;
    private static volatile byte[] sTeeBootHash;
    private static volatile boolean sTeeBootProbed;
    private static volatile byte[] sModuleHash;
    private static volatile boolean sTeeBroken = false;
    private static volatile boolean sBootHashExtractionInProgress = false;
    private static boolean sBackgroundProbeStarted;
    // True while the cached boot key/hash was derived from the keybox, so it must be
    // re-derived when the keybox changes. Persisted random values are not affected.
    private static volatile boolean sBootKeyFallback;
    private static volatile boolean sBootHashFallback;
    private static volatile int sKeyMintAidlVersion;
    private static volatile int sKeymasterHidlVersion;

    private AttestationUtils() {}

    public static byte[] getModuleHash() {
        byte[] cached = sModuleHash;
        if (cached != null) {
            return cached.length == 0 ? null : cached;
        }
        synchronized (AttestationUtils.class) {
            cached = sModuleHash;
            if (cached != null) {
                return cached.length == 0 ? null : cached;
            }
            try {
                byte[] modulesDer = KeyStore2.getInstance()
                        .getSupplementaryAttestationInfo(Tag.MODULE_HASH);
                if (modulesDer == null || modulesDer.length == 0) {
                    Log.w(TAG, "MODULE_HASH supplementary data unavailable");
                    sModuleHash = new byte[0];
                    return null;
                }
                cached = MessageDigest.getInstance("SHA-256").digest(modulesDer);
                sModuleHash = cached;
                return cached;
            } catch (KeyStoreException | java.security.NoSuchAlgorithmException e) {
                Log.w(TAG, "Unable to calculate MODULE_HASH from Keystore2", e);
                sModuleHash = new byte[0];
                return null;
            } catch (RuntimeException e) {
                Log.w(TAG, "MODULE_HASH query failed", e);
                sModuleHash = new byte[0];
                return null;
            }
        }
    }

    public static void setTeeBroken(boolean broken) {
        sTeeBroken = broken;
    }

    public static boolean isTeeBroken() {
        return sTeeBroken;
    }

    /**
     * Called after a keybox replacement succeeds, not after a failed fetch. Deliberately not
     * synchronized: the keybox is replaced from inside the service's own locks, and
     * getBootKey()/getBootHash() take this class's lock before calling into the service.
     */
    public static void invalidateFallbackBootState() {
        if (sBootKeyFallback) sBootKey = null;
        if (sBootHashFallback) sBootHash = null;
    }

    public static boolean isNullOrZeroBootKey(byte[] key) {
        if (key == null) return true;
        for (byte value : key) {
            if (value != 0) return false;
        }
        return true;
    }

    public static boolean isNullOrZeroBootHash(byte[] hash) {
        return isNullOrZeroBootKey(hash);
    }

    private static volatile boolean sMeasureCallbackRegistered;

    private static boolean measureVbmetaFromPartition() {
        return SystemProperties.getBoolean("ro.rr.measure_vbmeta", false);
    }

    /**
     * The vbmeta helper runs from init and publishes vendor properties that
     * only system_server may read. Copy them into the boot properties when
     * they appear so app processes do not touch the vendor properties.
     */
    private static void ensureMeasureCallback() {
        if (sMeasureCallbackRegistered || !measureVbmetaFromPartition()) return;
        sMeasureCallbackRegistered = true;
        SystemProperties.addChangeCallback(AttestationUtils::publishMeasuredBootProperties);
    }

    private static void publishMeasuredBootProperties() {
        if (!measureVbmetaFromPartition()) return;
        if (parseDigestProp(VBMETA_DIGEST_PROP) == null
                || parseDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP) == null) {
            initBootHash(true);
            initBootKey();
        }
    }

    public static byte[] getBootKey() {
        if (!measureVbmetaFromPartition()) {
            return getBootKeyLegacy();
        }
        byte[] key = sBootKey;
        if (!isNullOrZeroBootKey(key)) return key;
        synchronized (AttestationUtils.class) {
            key = sBootKey;
            if (isNullOrZeroBootKey(key)) {
                // Apps cannot read the vendor vbmeta properties. Use only the
                // boot property system_server published, never a keybox digest.
                key = parseDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP);
                if (!isNullOrZeroBootKey(key)) {
                    sBootKeyFallback = false;
                    sBootKey = key;
                } else {
                    return new byte[DIGEST_SIZE_BYTES];
                }
            }
        }
        return key;
    }

    /**
     * Derives a fallback verified-boot digest (key when {@code bootHash} is false,
     * domain-separated hash when {@code bootHash} is true) from the active keybox's
     * issuer certificate so RootOfTrust fields remain deterministic for a loaded keybox.
     * Returns null if no keybox is loaded.
     */
    private static byte[] deriveFromKeybox(boolean bootHash) {
        try {
            KeyBoxManager keyBoxManager = TrickyStoreService.getInstance().getKeyBoxManager();
            if (keyBoxManager == null || !keyBoxManager.hasKeyboxes()) {
                return null;
            }
            KeyBoxManager.KeyBox keybox = keyBoxManager.getKeybox("EC");
            if (keybox == null) {
                keybox = keyBoxManager.getKeybox("RSA");
            }
            if (keybox == null || keybox.certificates == null || keybox.certificates.isEmpty()) {
                return null;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            if (bootHash) {
                digest.update("boothash".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            byte[] derived = digest.digest(keybox.certificates.get(0).getEncoded());
            return isNullOrZeroBootKey(derived) ? null : derived;
        } catch (Exception e) {
            Log.w(TAG, "Failed to derive boot " + (bootHash ? "hash" : "key")
                    + " from keybox", e);
            return null;
        }
    }

    private static boolean isValidDigestHex(String value) {
        if (value == null || value.length() != DIGEST_SIZE_BYTES * 2) {
            return false;
        }
        boolean allZero = true;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < '0' || c > '9')
                    && (c < 'a' || c > 'f')
                    && (c < 'A' || c > 'F')) {
                return false;
            }
            if (c != '0') {
                allZero = false;
            }
        }
        return !allZero;
    }

    private static byte[] parseDigestProp(String prop) {
        String digest = SystemProperties.get(prop, "");
        if (!isValidDigestHex(digest)) {
            return null;
        }
        try {
            byte[] bytes = hexStringToByteArray(digest);
            return isNullOrZeroBootKey(bytes) ? null : bytes;
        } catch (Exception e) {
            Log.e(TAG, "Failed to parse " + prop, e);
            return null;
        }
    }

    public static byte[] getBootHash() {
        if (sBootHashExtractionInProgress) {
            byte[] fallback = deriveFromKeybox(true);
            if (fallback != null) return fallback;
            return generateRandomBytes(DIGEST_SIZE_BYTES);
        }
        if (!measureVbmetaFromPartition()) {
            return getBootHashLegacy();
        }
        byte[] hash = sBootHash;
        if (!isNullOrZeroBootHash(hash)) return hash;
        synchronized (AttestationUtils.class) {
            hash = sBootHash;
            if (isNullOrZeroBootHash(hash)) {
                hash = parseDigestProp(VBMETA_DIGEST_PROP);
                if (!isNullOrZeroBootHash(hash)) {
                    sBootHashFallback = false;
                    sBootHash = hash;
                } else {
                    return new byte[DIGEST_SIZE_BYTES];
                }
            }
        }
        return hash;
    }

    public static void initBootHash() {
        initBootHash(false);
    }

    /**
     * Completes boot hash and public-key digest initialization once
     * {@code RrSpoofManager} has loaded the active keybox configuration.
     */
    public static void initBootStateAfterSpoofReady() {
        initBootHash(true);
        initBootKey();
    }

    private static void initBootHash(boolean allowSpoofFallback) {
        if (!measureVbmetaFromPartition()) {
            initBootHashLegacy(allowSpoofFallback);
            return;
        }
        ensureMeasureCallback();
        synchronized (AttestationUtils.class) {
            Log.i(TAG, "initBootHash: Starting boot hash initialization");
            byte[] hash = systemMeasuredBootHash();
            if (hash != null) {
                sBootHashFallback = false;
                sBootHash = hash;
                writePersisted(HBK_FILE_NAME, hash);
                Log.i(TAG, "initBootHash: Using measured boot hash");
                setBootDigestProp(VBMETA_DIGEST_PROP, bytesToHex(hash));
                return;
            }
            if (!allowSpoofFallback) {
                Log.i(TAG, "initBootHash: Measured boot hash is not ready");
                return;
            }
            Log.i(TAG, "initBootHash: No measured boot hash");
        }
    }

    /**
     * Reads the partition measurement from system_server. App processes cannot
     * read {@code vendor.rr.vbmeta_*} and this device has no TEE attestation
     * key, so those are not consulted here.
     */
    private static byte[] systemMeasuredBootHash() {
        byte[] hash = parseDigestProp(VBMETA_DIGEST_PROP);
        if (!isNullOrZeroBootHash(hash)) return hash;
        return parseDigestProp(VENDOR_VBMETA_DIGEST_PROP);
    }

    private static byte[] systemMeasuredBootKey() {
        byte[] key = parseDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP);
        if (!isNullOrZeroBootKey(key)) return key;
        return parseDigestProp(VENDOR_VBMETA_PUBLIC_KEY_PROP);
    }

    /**
     * Publishes the measured AVB public key digest when the bootloader left
     * {@code ro.boot.vbmeta.public_key_digest} unset. A keybox digest is not used.
     */
    public static void initBootKey() {
        if (!measureVbmetaFromPartition()) {
            initBootKeyLegacy();
            return;
        }
        synchronized (AttestationUtils.class) {
            byte[] key = systemMeasuredBootKey();
            if (isNullOrZeroBootKey(key)) {
                Log.i(TAG, "initBootKey: Measured boot key is not ready");
                return;
            }
            sBootKeyFallback = false;
            sBootKey = key;
            setBootDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP, bytesToHex(key));
        }
    }

    private static byte[] getBootKeyLegacy() {
        byte[] key = sBootKey;
        if (!isNullOrZeroBootKey(key)) return key;
        synchronized (AttestationUtils.class) {
            key = sBootKey;
            if (isNullOrZeroBootKey(key)) {
                key = parseDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP);
                boolean fromKeybox = false;
                if (isNullOrZeroBootKey(key)) {
                    key = teeBootKey();
                }
                boolean fromTee = !isNullOrZeroBootKey(key);
                if (isNullOrZeroBootKey(key)) {
                    key = deriveFromKeybox(false);
                    fromKeybox = !isNullOrZeroBootKey(key);
                    fromTee = false;
                }
                if (isNullOrZeroBootKey(key)) key = loadOrCreatePersisted(BOOT_KEY_FILE_NAME);
                if (fromTee) {
                    setBootDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP, bytesToHex(key));
                }
                sBootKeyFallback = fromKeybox;
                sBootKey = key;
            }
        }
        return key;
    }

    private static byte[] getBootHashLegacy() {
        if (sBootHashExtractionInProgress) {
            byte[] fallback = deriveFromKeybox(true);
            if (fallback != null) return fallback;
            return generateRandomBytes(DIGEST_SIZE_BYTES);
        }
        byte[] hash = sBootHash;
        if (!isNullOrZeroBootHash(hash)) return hash;
        synchronized (AttestationUtils.class) {
            hash = sBootHash;
            if (isNullOrZeroBootHash(hash)) {
                hash = parseDigestProp(VBMETA_DIGEST_PROP);
                if (isNullOrZeroBootHash(hash) && !sTeeBroken) {
                    hash = extractBootHashFromTee();
                    if (!isNullOrZeroBootHash(hash)) writePersisted(HBK_FILE_NAME, hash);
                }
                if (isNullOrZeroBootHash(hash) && !sTeeBootProbed && !sTeeBroken) {
                    hash = readPersisted(HBK_FILE_NAME);
                    if (isNullOrZeroBootHash(hash)) hash = deriveFromKeybox(true);
                    if (isNullOrZeroBootHash(hash)) hash = generateRandomBytes(DIGEST_SIZE_BYTES);
                    return hash;
                }
                if (isNullOrZeroBootHash(hash)) hash = readPersisted(HBK_FILE_NAME);
                boolean fromKeybox = false;
                if (isNullOrZeroBootHash(hash)) {
                    hash = deriveFromKeybox(true);
                    fromKeybox = !isNullOrZeroBootHash(hash);
                }
                if (isNullOrZeroBootHash(hash)) {
                    Log.w(TAG, "Failed to get boot hash from prop, TEE, disk, and keybox, using random bytes");
                    hash = generateRandomBytes(DIGEST_SIZE_BYTES);
                    writePersisted(HBK_FILE_NAME, hash);
                }
                sBootHashFallback = fromKeybox;
                sBootHash = hash;
            }
        }
        return hash;
    }

    private static void initBootHashLegacy(boolean allowSpoofFallback) {
        synchronized (AttestationUtils.class) {
            Log.i(TAG, "initBootHash: Starting boot hash initialization");
            byte[] hash = parseDigestProp(VBMETA_DIGEST_PROP);
            if (hash != null) {
                sBootHashFallback = false;
                sBootHash = hash;
                Log.i(TAG, "initBootHash: Boot hash already set from prop: " + bytesToHex(hash));
                return;
            }
            if (!isNullOrZeroBootHash(sBootHash) && !sBootHashFallback) {
                return;
            }
            if (!sTeeBroken) {
                Log.i(TAG, "initBootHash: No prop, attempting TEE extraction");
                hash = extractBootHashFromTee();
            }
            if (!isNullOrZeroBootHash(hash)) {
                sBootHashFallback = false;
                sBootHash = hash;
                writePersisted(HBK_FILE_NAME, hash);
                Log.i(TAG, "initBootHash: TEE extraction successful");
                setBootDigestProp(VBMETA_DIGEST_PROP, bytesToHex(hash));
                return;
            }
            if (!sTeeBootProbed && !sTeeBroken) {
                Log.i(TAG, "initBootHash: TEE was not ready; leaving the digest unset");
                return;
            }
            hash = readPersisted(HBK_FILE_NAME);
            if (!isNullOrZeroBootHash(hash)) {
                sBootHashFallback = false;
                sBootHash = hash;
                Log.i(TAG, "initBootHash: Boot hash loaded from disk: " + bytesToHex(hash));
            } else if (!allowSpoofFallback) {
                Log.i(TAG, "initBootHash: Deferring fallback until spoof manager is ready");
                return;
            } else {
                Log.i(TAG, "initBootHash: TEE extraction failed, attempting keybox");
                hash = deriveFromKeybox(true);
                if (!isNullOrZeroBootHash(hash)) {
                    sBootHashFallback = true;
                    Log.w(TAG, "initBootHash: TEE extraction failed, using keybox-derived boot hash");
                } else {
                    Log.w(TAG, "initBootHash: Keybox derivation failed, using random bytes");
                    hash = generateRandomBytes(DIGEST_SIZE_BYTES);
                    sBootHashFallback = false;
                    writePersisted(HBK_FILE_NAME, hash);
                }
                sBootHash = hash;
            }
            Log.i(TAG, "initBootHash: hash extracted/generated, setting prop");
            setBootDigestProp(VBMETA_DIGEST_PROP, bytesToHex(hash));
        }
    }

    private static void initBootKeyLegacy() {
        synchronized (AttestationUtils.class) {
            byte[] key = parseDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP);
            if (key != null) {
                sBootKeyFallback = false;
                sBootKey = key;
                return;
            }
            if (!isNullOrZeroBootKey(sTeeBootKey)) {
                sBootKeyFallback = false;
                sBootKey = sTeeBootKey;
                setBootDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP, bytesToHex(sTeeBootKey));
                return;
            }
            key = teeBootKey();
            boolean fromKeybox = false;
            if (isNullOrZeroBootKey(key)) {
                key = deriveFromKeybox(false);
                fromKeybox = !isNullOrZeroBootKey(key);
            }
            if (isNullOrZeroBootKey(key)) {
                key = readPersisted(BOOT_KEY_FILE_NAME);
            }
            if (isNullOrZeroBootKey(key)) {
                return;
            }
            sBootKeyFallback = fromKeybox;
            sBootKey = key;
            setBootDigestProp(VBMETA_PUBLIC_KEY_DIGEST_PROP, bytesToHex(key));
        }
    }

    private static void setBootDigestProp(String prop, String digest) {
        if (Process.myUid() != Process.SYSTEM_UID && Process.myUid() != Process.ROOT_UID) {
            return;
        }
        if (!isValidDigestHex(digest)) {
            Log.e(TAG, "Rejecting invalid verified-boot digest format for " + prop);
            return;
        }
        String existing = SystemProperties.get(prop, "");
        if (isValidDigestHex(existing)) {
            Log.w(TAG, prop + " already set (length=" + existing.length()
                    + "); skipping write-once property update");
            return;
        }
        try {
            SystemProperties.set(prop, digest.toLowerCase(java.util.Locale.ROOT));
            String observed = SystemProperties.get(prop, "");
            if (observed.equalsIgnoreCase(digest)) {
                Log.i(TAG, "Verified-boot property update confirmed for " + prop);
            } else {
                Log.e(TAG, "Verified-boot write to " + prop
                        + " returned but read-back did not match; length=" + observed.length());
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "Unable to publish digest to " + prop, e);
        }
    }

    /**
     * Verified boot key measured by KeyMint. An all-zero key from an unlocked
     * TEE is ignored so the keybox fallback still runs.
     */
    private static byte[] teeBootKey() {
        if (!isNullOrZeroBootKey(sTeeBootKey)) return sTeeBootKey;
        if (sTeeBroken) return null;
        extractBootHashFromTee();
        return isNullOrZeroBootKey(sTeeBootKey) ? null : sTeeBootKey;
    }

    private static void rememberTeeBootKey(ASN1Sequence rootOfTrust) {
        if (rootOfTrust == null || rootOfTrust.size() < 1
                || !isNullOrZeroBootKey(sTeeBootKey)) {
            return;
        }
        try {
            byte[] key = ASN1OctetString.getInstance(rootOfTrust.getObjectAt(0)).getOctets();
            if (isNullOrZeroBootKey(key)) {
                Log.i(TAG, "TEE verifiedBootKey is all zeros; leaving it unset");
                return;
            }
            sTeeBootKey = key;
            Log.i(TAG, "TEE probe returned a hardware verifiedBootKey");
        } catch (Exception e) {
            Log.w(TAG, "TEE probe RootOfTrust had no usable verifiedBootKey", e);
        }
    }

    private static void finishTeeProbe() {
        sTeeBootProbed = true;
    }

    /**
     * Qualcomm KeyMint with no RKP attestation key blocks the caller for about
     * 10 seconds inside get_rkpd_attestation_key. Real Pixels keep the
     * synchronous probe. On any other device the system_server main thread
     * only starts one background probe and returns.
     */
    private static boolean deferQualcommMainThreadProbe() {
        if (PixelPropsUtils.isMainlinePixelDevice()) return false;
        if (Process.myUid() != Process.SYSTEM_UID) return false;
        return Looper.myLooper() == Looper.getMainLooper();
    }

    private static void startBackgroundProbe() {
        if (sBackgroundProbeStarted) return;
        sBackgroundProbeStarted = true;
        Thread probe = new Thread(() -> {
            try {
                extractBootHashFromTee();
            } catch (Throwable t) {
                Log.w(TAG, "Background TEE boot-hash probe failed", t);
            }
        }, "tee-boot-probe");
        probe.setDaemon(true);
        probe.start();
    }

    private static synchronized byte[] extractBootHashFromTee() {
        if (sBootHashExtractionInProgress) {
            return null;
        }
        if (sTeeBootProbed) return sTeeBootHash;
        if (sTeeBroken && !PixelPropsUtils.isMainlinePixelDevice()) return null;
        if (deferQualcommMainThreadProbe()) {
            startBackgroundProbe();
            return null;
        }
        sBootHashExtractionInProgress = true;
        final String alias = "trickystore_attestation_key";
        KeyStore ks = null;
        try {
            ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(alias)) ks.deleteEntry(alias);

            byte[] challenge = generateRandomBytes(32);
            KeyPairGenerator kpg = KeyPairGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge(challenge)
                    .build();
            kpg.initialize(spec);
            kpg.generateKeyPair();

            KeyDescriptor descriptor = new KeyDescriptor();
            descriptor.alias = alias;
            descriptor.domain = Domain.APP;
            descriptor.nspace = KeyProperties.NAMESPACE_APPLICATION;
            descriptor.blob = null;
            KeyEntryResponse entry = KeyStore2.getInstance().getKeyEntry(descriptor);
            if (entry == null || entry.metadata == null
                    || entry.metadata.certificate == null) {
                Log.w(TAG, "TEE probe returned no Keystore2 certificate metadata");
                return null;
            }
            X509Certificate leaf = (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(entry.metadata.certificate));
            byte[] extValue = leaf.getExtensionValue("1.3.6.1.4.1.11129.2.1.17");
            if (extValue == null) {
                Log.w(TAG, "TEE probe leaf lacks an attestation extension");
                return null;
            }

            try (ASN1InputStream extStream = new ASN1InputStream(extValue)) {
                ASN1OctetString octet = ASN1OctetString.getInstance(extStream.readObject());
                try (ASN1InputStream descriptionStream =
                        new ASN1InputStream(octet.getOctets())) {
                    ASN1Sequence description = ASN1Sequence.getInstance(
                            descriptionStream.readObject());
                    if (description.size() < 8) {
                        Log.w(TAG, "TEE probe produced an incomplete KeyDescription");
                        return null;
                    }
                    int attestationLevel = ASN1Enumerated.getInstance(
                            description.getObjectAt(1)).getValue().intValue();
                    int keymasterLevel = ASN1Enumerated.getInstance(
                            description.getObjectAt(3)).getValue().intValue();
                    if ((attestationLevel != 1 && attestationLevel != 2)
                            || (keymasterLevel != 1 && keymasterLevel != 2)) {
                        Log.w(TAG, "TEE probe was not hardware attested, attestationLevel="
                                + attestationLevel + ", keymasterLevel=" + keymasterLevel);
                        finishTeeProbe();
                        return null;
                    }
                    byte[] attestedChallenge = ASN1OctetString.getInstance(
                            description.getObjectAt(4)).getOctets();
                    if (!MessageDigest.isEqual(challenge, attestedChallenge)) {
                        Log.w(TAG, "TEE probe attestation challenge mismatch");
                        finishTeeProbe();
                        return null;
                    }
                    ASN1Sequence tee = ASN1Sequence.getInstance(description.getObjectAt(7));
                    for (int i = 0; i < tee.size(); i++) {
                        ASN1TaggedObject tagged = ASN1TaggedObject.getInstance(tee.getObjectAt(i));
                        if (tagged.getTagNo() != 704) continue;
                        ASN1Sequence rootOfTrust = ASN1Sequence.getInstance(
                                tagged.getBaseObject());
                        finishTeeProbe();
                        rememberTeeBootKey(rootOfTrust);
                        if (rootOfTrust.size() < 4) {
                            Log.i(TAG, "TEE reports legacy RootOfTrust without verifiedBootHash");
                            return null;
                        }
                        byte[] hash = ASN1OctetString.getInstance(
                                rootOfTrust.getObjectAt(3)).getOctets();
                        if (hash.length != 32 || isNullOrZeroBootHash(hash)) {
                            Log.w(TAG, "TEE returned no usable verifiedBootHash, length="
                                    + hash.length);
                            return null;
                        }
                        Log.i(TAG, "TEE probe returned a hardware-level verifiedBootHash");
                        sTeeBootHash = hash;
                        return hash;
                    }
                }
            }
            Log.w(TAG, "TEE probe contained no RootOfTrust tag");
            finishTeeProbe();
            return null;
        } catch (Exception e) {
            Log.w(TAG, "TEE boot hash probe failed; RKP provisioning may be unavailable", e);
            // One failed RKP wait is enough. A Pixel keeps the old retry
            // behaviour; Qualcomm must not pay for it again on the next caller.
            if (!PixelPropsUtils.isMainlinePixelDevice()) {
                sTeeBroken = true;
                finishTeeProbe();
            }
            return null;
        } finally {
            sBootHashExtractionInProgress = false;
            if (ks != null) {
                try {
                    if (ks.containsAlias(alias)) ks.deleteEntry(alias);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to remove temporary TEE probe key", e);
                }
            }
        }
    }

    public static byte[] getBootHashFromProp() {
        return parseDigestProp(VBMETA_DIGEST_PROP);
    }

    public static int getOsVersion() {
        // Track the (spoofed) platform release so the attested OS version matches the
        // build the device reports. Prefer the PIF-spoofed field: the post-processor
        // builds this leaf in system_server, where Build.VERSION is unspoofed.
        Integer fromRelease = osVersionFromRelease(
                spoofedBuildField("RELEASE", Build.VERSION.RELEASE));
        if (fromRelease != null) return fromRelease;
        switch (Build.VERSION.SDK_INT) {
            case Build.VERSION_CODES.Q: return 100000;
            case Build.VERSION_CODES.R: return 110000;
            case Build.VERSION_CODES.S: return 120000;
            case Build.VERSION_CODES.S_V2: return 120100;
            case Build.VERSION_CODES.TIRAMISU: return 130000;
            case Build.VERSION_CODES.UPSIDE_DOWN_CAKE: return 140000;
            case Build.VERSION_CODES.VANILLA_ICE_CREAM: return 150000;
            default: return (Build.VERSION.SDK_INT - 20) * 10000;
        }
    }

    private static Integer osVersionFromRelease(String release) {
        if (release == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(\\d{1,2})(?:\\.(\\d{1,2}))?").matcher(release.trim());
        if (!m.find()) return null;
        int major = Integer.parseInt(m.group(1));
        int minor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
        return major < 1 || major > 99 ? null : major * 10000 + minor * 100;
    }

    private static String spoofedBuildField(String key, String fallback) {
        try {
            String spoofed = android.security.pif.PlayIntegritySpoofService
                    .getInstance().getSpoofedBuildField(key);
            if (spoofed != null && !spoofed.isEmpty()) return spoofed;
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    public static int getAttestVersion() {
        final int halVersion = getKeyMintAidlVersion();
        if (halVersion > 0) {
            // KeyMint AIDL backend. Keybox leaves are KeyMint-shaped; cap at 3.0
            // since a v400+ leaf needs a build-matching module hash a spoofed
            // device cannot reproduce.
            return Math.max(100, Math.min(halVersion * 100, 300));
        }
        // Legacy Keymaster HIDL backend (no KeyMint AIDL HAL): report its
        // pre-KeyMint attestation version so the key is read as Keymaster, not a
        // modern KeyMint whose crypto contract (MGF1 digests, etc.) the TEE
        // cannot honour.
        final int hidlKm = getKeymasterHidlVersion();
        if (hidlKm >= 40) return 4;
        if (hidlKm >= 30) return 3;
        return 4;
    }

    public static int getKeymasterVersion() {
        int attestVersion = getAttestVersion();
        if (attestVersion < 100) {
            int hidlKm = getKeymasterHidlVersion();
            if (hidlKm > 0) return hidlKm;
        }
        return attestVersion == 4 ? 41 : attestVersion;
    }

    private static int getKeymasterHidlVersion() {
        int cached = sKeymasterHidlVersion;
        if (cached != 0) return cached;
        synchronized (AttestationUtils.class) {
            cached = sKeymasterHidlVersion;
            if (cached != 0) return cached;
            int detected = findVintfKeymasterHidlVersion();
            if (detected < 1) detected = findDeclaredKeymasterHidlVersion();
            sKeymasterHidlVersion = detected > 0 ? detected : -1;
            return sKeymasterHidlVersion;
        }
    }

    private static int findVintfKeymasterHidlVersion() {
        try {
            String[] entries = VintfObject.getHalNamesAndVersions();
            if (entries == null) return -1;
            int best = -1;
            for (String entry : entries) {
                if (entry == null) continue;
                String prefix = "android.hardware.keymaster@";
                if (!entry.startsWith(prefix)) continue;
                String ver = entry.substring(prefix.length());
                if (ver.startsWith("4.1")) best = Math.max(best, 41);
                else if (ver.startsWith("4.0")) best = Math.max(best, 40);
                else if (ver.startsWith("3.0")) best = Math.max(best, 30);
            }
            return best;
        } catch (RuntimeException | LinkageError e) {
            return -1;
        }
    }

    private static int findDeclaredKeymasterHidlVersion() {
        final String[] dirs = {
                "/vendor/etc/vintf", "/odm/etc/vintf",
                "/system/etc/vintf", "/system_ext/etc/vintf"
        };
        int best = -1;
        for (String dir : dirs) {
            best = Math.max(best,
                    readKeymasterHidlFromManifest(new File(dir, "manifest.xml")));
            File[] fragments = new File(dir, "manifest").listFiles();
            if (fragments == null) continue;
            for (File fragment : fragments) {
                if (fragment.isFile() && fragment.getName().endsWith(".xml")) {
                    best = Math.max(best, readKeymasterHidlFromManifest(fragment));
                }
            }
        }
        return best;
    }

    private static int readKeymasterHidlFromManifest(File file) {
        if (!file.isFile()) return -1;
        int best = -1;
        try (FileInputStream stream = new FileInputStream(file)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(stream, "UTF-8");
            boolean inKmHal = false;
            String halName = null;
            int ver = -1;
            for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT;
                    event = parser.next()) {
                if (event == XmlPullParser.START_TAG) {
                    String tag = parser.getName();
                    if ("hal".equals(tag)) {
                        String format = parser.getAttributeValue(null, "format");
                        inKmHal = format == null || "hidl".equals(format);
                        halName = null;
                        ver = -1;
                    } else if (inKmHal && "name".equals(tag)) {
                        String text = parser.nextText().trim();
                        if (halName == null) halName = text;
                    } else if (inKmHal && "version".equals(tag)) {
                        String v = parser.nextText().trim();
                        if ("4.1".equals(v)) ver = Math.max(ver, 41);
                        else if ("4.0".equals(v)) ver = Math.max(ver, 40);
                        else if ("3.0".equals(v)) ver = Math.max(ver, 30);
                    } else if (inKmHal && "fqname".equals(tag)) {
                        String fq = parser.nextText().trim();
                        if (fq.startsWith("@4.1::")) ver = Math.max(ver, 41);
                        else if (fq.startsWith("@4.0::")) ver = Math.max(ver, 40);
                        else if (fq.startsWith("@3.0::")) ver = Math.max(ver, 30);
                    }
                } else if (event == XmlPullParser.END_TAG && "hal".equals(parser.getName())) {
                    if (inKmHal && "android.hardware.keymaster".equals(halName) && ver > 0) {
                        best = Math.max(best, ver);
                    }
                    inKmHal = false;
                }
            }
        } catch (Exception ignored) {
        }
        return best;
    }

    private static int getKeyMintAidlVersion() {
        int cached = sKeyMintAidlVersion;
        if (cached != 0) return cached;
        synchronized (AttestationUtils.class) {
            cached = sKeyMintAidlVersion;
            if (cached != 0) return cached;

            int declared = findDeclaredKeyMintVersion();
            if (declared < 1) declared = findVintfKeyMintVersion();
            final int running = findRunningKeyMintVersion();
            final int detected = declared > 0
                    ? (running > 0 ? Math.min(declared, running) : declared)
                    : running;
            if (detected > 0) {
                sKeyMintAidlVersion = detected;
                Log.i(TAG, "KeyMint default HAL version: VINTF=" + declared
                        + ", runtime=" + running + ", effective=" + detected);
                return detected;
            }
            sKeyMintAidlVersion = -1;
            Log.w(TAG, "KeyMint HAL version unavailable; using Android SDK fallback");
            return -1;
        }
    }

    private static int findVintfKeyMintVersion() {
        try {
            String[] entries = VintfObject.getHalNamesAndVersions();
            if (entries == null) return -1;
            int version = -1;
            for (String entry : entries) {
                if (entry == null) continue;
                String prefix = "android.hardware.security.keymint@";
                if (!entry.startsWith(prefix)) continue;
                try {
                    int v = Integer.parseInt(entry.substring(prefix.length()));
                    if (v > 0 && v < 100) version = minKnownVersion(version, v);
                } catch (NumberFormatException ignored) {
                    // Unversioned HAL entries are normal on older platforms.
                }
            }
            return version;
        } catch (RuntimeException | LinkageError e) {
            Log.d(TAG, "Unable to query VINTF HAL versions", e);
            return -1;
        }
    }

    private static int findRunningKeyMintVersion() {
        if (Process.myUid() >= Process.FIRST_APPLICATION_UID) {
            return -1;
        }
        try {
            IBinder binder = ServiceManager.checkService(
                    "android.hardware.security.keymint.IKeyMintDevice/default");
            if (binder == null) return -1;
            IKeyMintDevice device = IKeyMintDevice.Stub.asInterface(binder);
            int version = device.getInterfaceVersion();
            return version > 0 && version < 100 ? version : -1;
        } catch (Exception | LinkageError e) {
            Log.d(TAG, "Unable to query runtime KeyMint HAL version", e);
            return -1;
        }
    }

    private static int findDeclaredKeyMintVersion() {
        final String[] dirs = {
                "/vendor/etc/vintf", "/odm/etc/vintf",
                "/system/etc/vintf", "/system_ext/etc/vintf"
        };
        int version = -1;
        for (String dir : dirs) {
            version = minKnownVersion(version,
                    readKeyMintVersionFromManifest(new File(dir, "manifest.xml")));

            String sku = SystemProperties.get("ro.boot.product.hardware.sku", "");
            if (!sku.isEmpty() && sku.matches("[A-Za-z0-9_.-]+")) {
                version = minKnownVersion(version, readKeyMintVersionFromManifest(
                        new File(dir, "manifest_" + sku + ".xml")));
            }
            File[] fragments = new File(dir, "manifest").listFiles();
            if (fragments == null) continue;
            for (File fragment : fragments) {
                if (fragment.isFile() && fragment.getName().endsWith(".xml")) {
                    version = minKnownVersion(version,
                            readKeyMintVersionFromManifest(fragment));
                }
            }
        }
        return version;
    }

    private static int minKnownVersion(int a, int b) {
        return a < 1 ? b : (b < 1 ? a : Math.min(a, b));
    }

    private static int readKeyMintVersionFromManifest(File file) {
        if (!file.isFile()) return -1;
        int found = -1;
        try (FileInputStream stream = new FileInputStream(file)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(stream, "UTF-8");
            int halDepth = -1;
            int interfaceDepth = -1;
            boolean aidl = false;
            String halName = null;
            String versionText = null;
            String interfaceName = null;
            boolean defaultInstance = false;
            boolean matched = false;
            for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT;
                    event = parser.next()) {
                if (event == XmlPullParser.START_TAG) {
                    String tag = parser.getName();
                    if ("hal".equals(tag) && halDepth < 0) {
                        halDepth = parser.getDepth();
                        aidl = "aidl".equals(parser.getAttributeValue(null, "format"));
                        halName = null;
                        versionText = null;
                        matched = false;
                    } else if (aidl && halDepth > 0) {
                        if ("interface".equals(tag)) {
                            interfaceDepth = parser.getDepth();
                            interfaceName = null;
                            defaultInstance = false;
                        } else if ("name".equals(tag)) {
                            String value = parser.nextText().trim();
                            if (interfaceDepth > 0) interfaceName = value;
                            else if (parser.getDepth() == halDepth + 1) halName = value;
                        } else if ("version".equals(tag)
                                && parser.getDepth() == halDepth + 1) {
                            versionText = parser.nextText().trim();
                        } else if ("instance".equals(tag) && interfaceDepth > 0) {
                            defaultInstance |= "default".equals(parser.nextText().trim());
                        } else if ("fqname".equals(tag)) {
                            String value = parser.nextText().trim();
                            if (value.equals("IKeyMintDevice/default")
                                    || value.endsWith("::IKeyMintDevice/default")) {
                                matched = true;
                            }
                        }
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    String tag = parser.getName();
                    if (interfaceDepth > 0 && "interface".equals(tag)
                            && parser.getDepth() == interfaceDepth) {
                        matched |= "IKeyMintDevice".equals(interfaceName) && defaultInstance;
                        interfaceDepth = -1;
                    } else if (halDepth > 0 && "hal".equals(tag)
                            && parser.getDepth() == halDepth) {
                        if (aidl && "android.hardware.security.keymint".equals(halName)
                                && matched) {
                            int parsed = 1; // AIDL VINTF defaults to version 1.
                            if (versionText != null) {
                                try {
                                    parsed = Integer.parseInt(versionText);
                                } catch (NumberFormatException e) {
                                    parsed = -1;
                                }
                            }
                            if (parsed > 0 && parsed < 100) {
                                found = minKnownVersion(found, parsed);
                            }
                        }
                        halDepth = -1;
                        interfaceDepth = -1;
                    }
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "Unable to parse VINTF manifest " + file.getPath(), e);
        }
        return found;
    }

    /**
     * Resolve the three patch levels from a single configuration snapshot.
     * The result is [system (YYYYMM), vendor (YYYYMMDD), boot (YYYYMMDD)].
     */
    public static int[] getPatchLevels(String[] packages) {
        TrickyStoreService.CustomPatchLevel customLevel =
                TrickyStoreService.getInstance().getCustomPatchLevelForPackage(packages);
        int system = getPatchLevelFromConfig(customLevel, false);
        int vendor = getVendorPatchLevelFromConfig(customLevel, true);
        int boot = getBootPatchLevelFromConfig(customLevel, true);
        return new int[] {system, vendor, boot};
    }

    private static int getPatchLevelFromConfig(
            TrickyStoreService.CustomPatchLevel level, boolean isLong) {
        if (level != null && level.system != null) {
            Integer parsed = parsePatchLevel(level.system, isLong);
            if (parsed != null) return parsed;
        }
        return getFallbackPatchLevel(isLong);
    }

    private static int getVendorPatchLevelFromConfig(
            TrickyStoreService.CustomPatchLevel level, boolean isLong) {
        if (level != null && level.vendor != null) {
            Integer parsed = parsePatchLevel(level.vendor, isLong);
            if (parsed != null) return parsed;
        }
        return getFallbackPatchLevel(isLong);
    }

    private static int getBootPatchLevelFromConfig(
            TrickyStoreService.CustomPatchLevel level, boolean isLong) {
        if (level != null && level.boot != null) {
            Integer parsed = parsePatchLevel(level.boot, isLong);
            if (parsed != null) return parsed;
        }
        return getFallbackPatchLevel(isLong);
    }

    public static int getPatchLevel(boolean isLong) {
        return getPatchLevel(isLong, null);
    }

    public static int getPatchLevel(boolean isLong, String[] packages) {
        return getPatchLevelFromConfig(
                TrickyStoreService.getInstance().getCustomPatchLevelForPackage(packages), isLong);
    }

    public static int getVendorPatchLevel(boolean isLong) {
        return getVendorPatchLevel(isLong, null);
    }

    public static int getVendorPatchLevel(boolean isLong, String[] packages) {
        return getVendorPatchLevelFromConfig(
                TrickyStoreService.getInstance().getCustomPatchLevelForPackage(packages), isLong);
    }

    public static int getBootPatchLevel(boolean isLong) {
        return getBootPatchLevel(isLong, null);
    }

    public static int getBootPatchLevel(boolean isLong, String[] packages) {
        return getBootPatchLevelFromConfig(
                TrickyStoreService.getInstance().getCustomPatchLevelForPackage(packages), isLong);
    }

    /** Whether [value] is a YYYYMM or YYYYMMDD date, dashes optional, that exists. */
    public static boolean isValidPatchLevel(String value) {
        return parsePatchDate(value) != null;
    }

    /** {year, month, day} of a YYYYMM or YYYYMMDD value, dashes optional; null if invalid. */
    private static int[] parsePatchDate(String value) {
        if (value == null) return null;
        String normalized = value.trim().replace("-", "");
        if (normalized.length() != 8 && normalized.length() != 6) return null;
        for (int i = 0; i < normalized.length(); i++) {
            if (!Character.isDigit(normalized.charAt(i))) return null;
        }
        int year = Integer.parseInt(normalized.substring(0, 4));
        int month = Integer.parseInt(normalized.substring(4, 6));
        // A month-only value has no day; KeyMint's long form needs a real one.
        int day = normalized.length() == 8 ? Integer.parseInt(normalized.substring(6, 8)) : 1;
        return isValidPatchDate(year, month, day) ? new int[] {year, month, day} : null;
    }

    private static Integer parsePatchLevel(String value, boolean isLong) {
        if (value == null || value.equalsIgnoreCase("no") || value.equalsIgnoreCase("prop")) {
            return null;
        }
        int[] date = parsePatchDate(value);
        if (date == null) {
            Log.e(TAG, "Invalid patch level: " + value);
            return null;
        }
        return isLong ? date[0] * 10000 + date[1] * 100 + date[2] : date[0] * 100 + date[1];
    }

    private static boolean isValidPatchDate(int year, int month, int day) {
        return year >= 1 && month >= 1 && month <= 12 && day >= 1
                && day <= java.time.YearMonth.of(year, month).lengthOfMonth();
    }

    private static int getFallbackPatchLevel(boolean isLong) {
        // Match the (spoofed) build security patch so the attested level agrees with the
        // OS the device reports; the current month is only a last resort. Prefer the PIF
        // field: the post-processor runs in system_server where props are unspoofed.
        String patch = spoofedBuildField("SECURITY_PATCH",
                SystemProperties.get("ro.build.version.security_patch", ""));
        if (patch != null && !patch.isEmpty()) {
            Integer parsed = parsePatchLevel(patch, isLong);
            if (parsed != null) return parsed;
        }
        java.time.YearMonth now = java.time.YearMonth.now(java.time.ZoneOffset.UTC);
        int year = now.getYear();
        int month = now.getMonthValue();
        return isLong ? year * 10000 + month * 100 + 5 : year * 100 + month;
    }

    public static int convertPatchLevel(String patchString, boolean isLong) {
        try {
            String[] parts = patchString.split("-");
            if (parts.length >= 2) {
                int year = Integer.parseInt(parts[0]);
                int month = Integer.parseInt(parts[1]);
                int day = parts.length >= 3 ? Integer.parseInt(parts[2]) : 1;
                if (isValidPatchDate(year, month, day)) {
                    return isLong ? year * 10000 + month * 100 + day : year * 100 + month;
                }
            }
        } catch (Exception e) {
            // Falls through to the current date below.
        }
        // An unparseable patch string must not silently attest a stale 202404 date; fall
        // back to the current month so a blank/absent value still passes STRONG integrity.
        Log.e(TAG, "Invalid patch level format: " + patchString);
        return getFallbackPatchLevel(isLong);
    }

    public static byte[] computeModuleHash() {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(new byte[0]);
        } catch (Exception e) {
            Log.e(TAG, "Failed to compute module hash", e);
            return new byte[32];
        }
    }

    private static byte[] generateRandomBytes(int length) {
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    private static File persistedWriteDir() {
        return Process.myUid() == Process.SYSTEM_UID ? SYSTEM_DIR : CONFIG_DIR;
    }

    /**
     * Loads a persisted value for {@code name}, generating and persisting a fresh
     * 32-byte random value on first run so it stays stable across restarts instead
     * of being re-randomized every time.
     */
    private static byte[] loadOrCreatePersisted(String name) {
        byte[] existing = readPersisted(name);
        if (!isNullOrZeroBootKey(existing)) {
            return existing;
        }
        byte[] fresh = generateRandomBytes(DIGEST_SIZE_BYTES);
        writePersisted(name, fresh);
        return fresh;
    }

    private static byte[] readPersisted(String name) {
        byte[] data = readPersistedFile(new File(SYSTEM_DIR, name));
        if (!isNullOrZeroBootKey(data)) {
            return data;
        }
        data = readPersistedFile(new File(CONFIG_DIR, name));
        return isNullOrZeroBootKey(data) ? null : data;
    }

    private static byte[] readPersistedFile(File file) {
        if (!file.isFile()) {
            return null;
        }
        try {
            byte[] data = Files.readAllBytes(file.toPath());
            if (data.length == DIGEST_SIZE_BYTES) {
                return data;
            }
            Log.w(TAG, "Persisted value at " + file + " has unexpected length "
                    + data.length + ", ignoring");
        } catch (IOException e) {
            Log.w(TAG, "Failed to read persisted value from " + file, e);
        }
        return null;
    }

    private static void writePersisted(String name, byte[] data) {
        if (Process.myUid() != Process.SYSTEM_UID && Process.myUid() != Process.ROOT_UID) {
            return;
        }
        if (isNullOrZeroBootKey(data)) {
            return;
        }
        File dir = persistedWriteDir();
        File file = new File(dir, name);
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                Log.w(TAG, "Failed to create " + dir);
                return;
            }
            File tmp = new File(dir, name + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(data);
            }
            if (!tmp.renameTo(file)) {
                Log.w(TAG, "Failed to rename " + tmp + " to " + file);
            } else {
                file.setReadable(true, true);
                file.setWritable(true, true);
            }
        } catch (IOException e) {
            Log.w(TAG, "Failed to persist value to " + file, e);
        }
    }

    private static byte[] hexStringToByteArray(String hex) {
        int len = hex.length();
        if ((len & 1) != 0) throw new IllegalArgumentException("Odd hexadecimal length");
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hexadecimal character");
            }
            data[i / 2] = (byte) ((hi << 4) | lo);
        }
        return data;
    }

    public static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
