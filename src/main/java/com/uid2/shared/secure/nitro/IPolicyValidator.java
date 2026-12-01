package com.uid2.shared.secure.nitro;

import com.uid2.shared.secure.AttestationException;
import com.uid2.shared.secure.NitroEnclaveIdentifier;

public interface IPolicyValidator {
    /**
     * Validate a signature-verified attestation document against defined policies.
     *
     * @param attestationDocument The parsed attestation document.
     * @param publicKey           The public key the operator sent with the request, if any.
     * @return The enclave id.
     * @throws AttestationException
     */
    NitroEnclaveIdentifier validate(AttestationDocument attestationDocument, byte[] publicKey) throws AttestationException;
}
