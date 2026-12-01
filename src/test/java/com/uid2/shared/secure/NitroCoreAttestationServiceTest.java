package com.uid2.shared.secure;

import co.nstant.in.cbor.CborEncoder;
import co.nstant.in.cbor.model.Array;
import co.nstant.in.cbor.model.ByteString;
import co.nstant.in.cbor.model.Map;
import co.nstant.in.cbor.model.NegativeInteger;
import co.nstant.in.cbor.model.UnicodeString;
import co.nstant.in.cbor.model.UnsignedInteger;
import com.uid2.shared.secure.gcpoidc.Environment;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class NitroCoreAttestationServiceTest {
    private static final String ATTESTATION_URL = "https://core.example.com";
    // All zeros, as Nitro reports for a debug-mode enclave
    private static final byte[] PCR0 = new byte[48];
    private static final AtomicLong SERIAL = new AtomicLong(1);

    private static KeyPair rootKey;
    private static KeyPair intermediateKey;
    private static X509Certificate root;
    private static X509Certificate intermediate;

    @BeforeAll
    static void setUpChain() throws Exception {
        rootKey = newKeyPair();
        intermediateKey = newKeyPair();
        root = issue("CN=test-root", rootKey, "CN=test-root", rootKey, true, notExpired());
        intermediate = issue("CN=test-intermediate", intermediateKey, "CN=test-root", rootKey, true, notExpired());
    }

    @Test
    void acceptsLeafIssuedByPinnedRoot() throws Exception {
        KeyPair leafKey = newKeyPair();
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-intermediate", intermediateKey, false, notExpired());

        AttestationResult result = attest(leaf, leafKey, List.of(root, intermediate));

        assertTrue(result.isSuccess(), result.getReason());
    }

    @Test
    void rejectsSelfSignedLeafWithGenuineBundle() throws Exception {
        KeyPair leafKey = newKeyPair();
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-leaf", leafKey, false, notExpired());

        assertEquals(AttestationFailure.BAD_CERTIFICATE, attest(leaf, leafKey, List.of(root, intermediate)).getFailure());
    }

    @Test
    void rejectsEmptyBundle() throws Exception {
        KeyPair leafKey = newKeyPair();
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-leaf", leafKey, false, notExpired());

        assertEquals(AttestationFailure.BAD_CERTIFICATE, attest(leaf, leafKey, List.of()).getFailure());
    }

    @Test
    void rejectsBundleWithOnlyRoot() throws Exception {
        KeyPair leafKey = newKeyPair();
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-intermediate", intermediateKey, false, notExpired());

        assertEquals(AttestationFailure.BAD_CERTIFICATE, attest(leaf, leafKey, List.of(root)).getFailure());
    }

    @Test
    void rejectsExpiredLeaf() throws Exception {
        KeyPair leafKey = newKeyPair();
        Instant now = Instant.now();
        Date[] expired = {Date.from(now.minus(Duration.ofHours(6))), Date.from(now.minus(Duration.ofHours(3)))};
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-intermediate", intermediateKey, false, expired);

        assertEquals(AttestationFailure.BAD_CERTIFICATE, attest(leaf, leafKey, List.of(root, intermediate)).getFailure());
    }

    @Test
    void rejectsLeafThatIsCa() throws Exception {
        KeyPair leafKey = newKeyPair();
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-intermediate", intermediateKey, true,
                KeyUsage.digitalSignature | KeyUsage.keyCertSign, notExpired());

        assertEquals(AttestationFailure.BAD_CERTIFICATE, attest(leaf, leafKey, List.of(root, intermediate)).getFailure());
    }

    @Test
    void rejectsLeafWithoutDigitalSignatureUsage() throws Exception {
        KeyPair leafKey = newKeyPair();
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-intermediate", intermediateKey, false,
                KeyUsage.keyAgreement, notExpired());

        assertEquals(AttestationFailure.BAD_CERTIFICATE, attest(leaf, leafKey, List.of(root, intermediate)).getFailure());
    }

    @Test
    void rejectsRequestThatIsNotCoseSign1() throws Exception {
        assertEquals(AttestationFailure.BAD_FORMAT, attest(cbor(new UnicodeString("not-cose"))).getFailure());
    }

    @Test
    void rejectsDocumentWithWrongFieldType() throws Exception {
        KeyPair leafKey = newKeyPair();
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-intermediate", intermediateKey, false, notExpired());
        Map doc = document(leaf, List.of(root, intermediate));
        doc.put(new UnicodeString("certificate"), new UnicodeString("not-a-certificate"));

        assertEquals(AttestationFailure.BAD_FORMAT, attest(signDocument(doc, leafKey)).getFailure());
    }

    @Test
    void rejectsRegisteredDebugEnclaveOnlyInProd() throws Exception {
        KeyPair leafKey = newKeyPair();
        X509Certificate leaf = issue("CN=test-leaf", leafKey, "CN=test-intermediate", intermediateKey, false, notExpired());
        byte[] request = signDocument(document(leaf, List.of(root, intermediate)), leafKey);

        assertEquals(AttestationFailure.BAD_FORMAT, attest(request, Environment.Production).getFailure());
        assertTrue(attest(request, Environment.Integration).isSuccess());
        assertTrue(attest(request, null).isSuccess());
    }

    private static AttestationResult attest(X509Certificate leaf, KeyPair leafKey, List<X509Certificate> cabundle) throws Exception {
        return attest(signDocument(document(leaf, cabundle), leafKey));
    }

    private static AttestationResult attest(byte[] request) {
        return attest(request, null);
    }

    private static AttestationResult attest(byte[] request, Environment coreEnvironment) {
        NitroCoreAttestationService service = new NitroCoreAttestationService(() -> root, ATTESTATION_URL, coreEnvironment);
        service.addIdentifier(NitroEnclaveIdentifier.fromRaw(PCR0));

        AtomicReference<AttestationResult> result = new AtomicReference<>();
        service.attest(request, null, ar -> {
            assertTrue(ar.succeeded(), () -> String.valueOf(ar.cause()));
            result.set(ar.result());
        });
        return result.get();
    }

    private static Map document(X509Certificate leaf, List<X509Certificate> cabundle) throws Exception {
        Map pcrs = new Map();
        pcrs.put(new UnsignedInteger(0), new ByteString(PCR0));
        Array bundle = new Array();
        for (X509Certificate cert : cabundle) {
            bundle.add(new ByteString(cert.getEncoded()));
        }
        Map doc = new Map();
        doc.put(new UnicodeString("module_id"), new UnicodeString("test-module"));
        doc.put(new UnicodeString("digest"), new UnicodeString("SHA384"));
        doc.put(new UnicodeString("timestamp"), new UnsignedInteger(System.currentTimeMillis()));
        doc.put(new UnicodeString("pcrs"), pcrs);
        doc.put(new UnicodeString("certificate"), new ByteString(leaf.getEncoded()));
        doc.put(new UnicodeString("cabundle"), bundle);
        doc.put(new UnicodeString("public_key"), new ByteString(new byte[]{1}));
        doc.put(new UnicodeString("user_data"), new ByteString(ATTESTATION_URL.getBytes()));
        return doc;
    }

    private static byte[] signDocument(Map doc, KeyPair leafKey) throws Exception {

        Map protectedHeader = new Map();
        protectedHeader.put(new UnsignedInteger(1), new NegativeInteger(-35));
        byte[] protectedBytes = cbor(protectedHeader);
        byte[] payload = cbor(doc);

        Array sigStructure = new Array();
        sigStructure.add(new UnicodeString("Signature1"));
        sigStructure.add(new ByteString(protectedBytes));
        sigStructure.add(new ByteString(new byte[0]));
        sigStructure.add(new ByteString(payload));
        Signature signer = Signature.getInstance("SHA384withECDSA");
        signer.initSign(leafKey.getPrivate());
        signer.update(cbor(sigStructure));

        Array cose = new Array();
        cose.add(new ByteString(protectedBytes));
        cose.add(new Map());
        cose.add(new ByteString(payload));
        cose.add(new ByteString(derToRawSignature(signer.sign())));
        return cbor(cose);
    }

    private static X509Certificate issue(String subject, KeyPair subjectKey, String issuer, KeyPair issuerKey,
                                         boolean isCa, Date[] validity) throws Exception {
        int keyUsage = isCa ? KeyUsage.keyCertSign | KeyUsage.cRLSign : KeyUsage.digitalSignature;
        return issue(subject, subjectKey, issuer, issuerKey, isCa, keyUsage, validity);
    }

    private static X509Certificate issue(String subject, KeyPair subjectKey, String issuer, KeyPair issuerKey,
                                         boolean isCa, int keyUsage, Date[] validity) throws Exception {
        X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                new X500Name(issuer), BigInteger.valueOf(SERIAL.getAndIncrement()), validity[0], validity[1],
                new X500Name(subject), subjectKey.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(isCa));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(keyUsage));
        return new JcaX509CertificateConverter().getCertificate(
                builder.build(new JcaContentSignerBuilder("SHA384withECDSA").build(issuerKey.getPrivate())));
    }

    private static Date[] notExpired() {
        Instant now = Instant.now();
        return new Date[]{Date.from(now.minus(Duration.ofHours(1))), Date.from(now.plus(Duration.ofDays(1)))};
    }

    private static KeyPair newKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp384r1"));
        return generator.generateKeyPair();
    }

    private static byte[] cbor(co.nstant.in.cbor.model.DataItem item) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new CborEncoder(out).encode(item);
        return out.toByteArray();
    }

    // COSE carries ECDSA signatures as fixed-width r||s rather than DER.
    private static byte[] derToRawSignature(byte[] der) {
        ASN1Sequence seq = ASN1Sequence.getInstance(der);
        byte[] raw = new byte[96];
        copyUnsigned(((ASN1Integer) seq.getObjectAt(0)).getValue(), raw, 0);
        copyUnsigned(((ASN1Integer) seq.getObjectAt(1)).getValue(), raw, 48);
        return raw;
    }

    private static void copyUnsigned(BigInteger value, byte[] dest, int offset) {
        byte[] bytes = value.toByteArray();
        int start = bytes.length > 48 ? bytes.length - 48 : 0;
        int len = bytes.length - start;
        System.arraycopy(bytes, start, dest, offset + 48 - len, len);
    }
}
