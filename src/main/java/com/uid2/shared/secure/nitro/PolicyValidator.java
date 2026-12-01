package com.uid2.shared.secure.nitro;

import com.uid2.shared.secure.AttestationClientException;
import com.uid2.shared.secure.AttestationFailure;
import com.uid2.shared.secure.NitroEnclaveIdentifier;
import com.uid2.shared.secure.gcpoidc.Environment;
import com.uid2.shared.util.UrlEquivalenceValidator;

import java.util.Arrays;

public class PolicyValidator implements IPolicyValidator {
    private final String attestationUrl;
    private final Environment coreEnvironment;

    /**
     * @param coreEnvironment Core's own environment. Debug-mode enclaves are rejected only when this is
     *                        {@link Environment#Production}; null (not configured) accepts them.
     */
    public PolicyValidator(String attestationUrl, Environment coreEnvironment) {
        this.attestationUrl = attestationUrl;
        this.coreEnvironment = coreEnvironment;
    }

    @Override
    public NitroEnclaveIdentifier validate(AttestationDocument attestationDocument, byte[] publicKey) throws AttestationClientException {
        verifyPublicKey(attestationDocument, publicKey);
        verifyAttestationUrl(attestationDocument);
        byte[] pcr0 = attestationDocument.getPcr(0);
        verifyNotDebug(pcr0);
        return NitroEnclaveIdentifier.fromRaw(pcr0);
    }

    private static void verifyPublicKey(AttestationDocument attestationDocument, byte[] publicKey) throws AttestationClientException {
        if (publicKey != null && publicKey.length > 0 && !Arrays.equals(publicKey, attestationDocument.getPublicKey())) {
            throw new AttestationClientException("Public key in attestation document does not match the request", AttestationFailure.BAD_PAYLOAD);
        }
    }

    private void verifyAttestationUrl(AttestationDocument attestationDocument) throws AttestationClientException {
        String givenAttestationUrl = attestationDocument.getUserDataString();
        if (givenAttestationUrl != null && !givenAttestationUrl.isEmpty()
                && !UrlEquivalenceValidator.areUrlsEquivalent(this.attestationUrl, givenAttestationUrl)) {
            throw new AttestationClientException("The given attestation URL is unknown. Given URL: " + givenAttestationUrl, AttestationFailure.UNKNOWN_ATTESTATION_URL);
        }
    }

    // Nitro zeroes all PCRs for enclaves started with --debug-mode
    private void verifyNotDebug(byte[] pcr0) throws AttestationClientException {
        if (coreEnvironment == Environment.Production && isAllZero(pcr0)) {
            throw new AttestationClientException("Debug-mode enclave is not allowed in production", AttestationFailure.BAD_FORMAT);
        }
    }

    private static boolean isAllZero(byte[] bytes) {
        if (bytes == null) {
            return false;
        }
        for (byte b : bytes) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }
}
