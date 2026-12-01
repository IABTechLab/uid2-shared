package com.uid2.shared.secure;

import com.uid2.shared.secure.gcpoidc.Environment;
import com.uid2.shared.secure.nitro.AttestationDocument;
import com.uid2.shared.secure.nitro.AttestationRequest;
import com.uid2.shared.secure.nitro.IPolicyValidator;
import com.uid2.shared.secure.nitro.PolicyValidator;

import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class NitroCoreAttestationService implements ICoreAttestationService {

    private final Set<NitroEnclaveIdentifier> allowedEnclaveIds;
    private final ICertificateProvider certificateProvider;
    private final IPolicyValidator policyValidator;

    private static final Logger LOGGER = LoggerFactory.getLogger(NitroCoreAttestationService.class);

    public NitroCoreAttestationService(ICertificateProvider certificateProvider, String attestationUrl, Environment coreEnvironment) {
        this.allowedEnclaveIds = new HashSet<>();
        this.certificateProvider = certificateProvider;
        this.policyValidator = new PolicyValidator(attestationUrl, coreEnvironment);
    }

    @Override
    public void attest(byte[] attestationRequest, byte[] publicKey, Handler<AsyncResult<AttestationResult>> handler) {
        try {
            AttestationRequest aReq = AttestationRequest.createFrom(attestationRequest);
            AttestationDocument aDoc = aReq.getAttestationDocument();
            handler.handle(Future.succeededFuture(attestInternal(publicKey, aReq, aDoc)));
        } catch (AttestationClientException ace) {
            handler.handle(Future.succeededFuture(new AttestationResult(ace)));
        } catch (Exception e) {
            handler.handle(Future.failedFuture(new AttestationException(e)));
        }
    }

    private AttestationResult attestInternal(byte[] publicKey, AttestationRequest aReq, AttestationDocument aDoc) throws Exception {
        if (!aReq.verifyData()) {
            return new AttestationResult(AttestationFailure.BAD_PAYLOAD);
        }

        if (!aReq.verifyCertChain(certificateProvider.getRootCertificate())) {
            return new AttestationResult(AttestationFailure.BAD_CERTIFICATE);
        }

        NitroEnclaveIdentifier id = policyValidator.validate(aDoc, publicKey);
        if (!allowedEnclaveIds.contains(id)) {
            return new AttestationResult(AttestationFailure.FORBIDDEN_ENCLAVE);
        }

        LOGGER.info("Successfully attested aws-nitro against registered enclaves, enclave id: " + id.toString());
        return new AttestationResult(aDoc.getPublicKey(), id.toString());
    }

    @Override
    public void registerEnclave(String encodedIdentifier) throws AttestationException {
        try {
            // we don't use raw bytes, just checking if it's valid b64
            Base64.getDecoder().decode(encodedIdentifier);
            this.addIdentifier(NitroEnclaveIdentifier.fromBase64(encodedIdentifier));
        } catch (Exception e) {
            throw new AttestationException(e);
        }
    }

    @Override
    public void unregisterEnclave(String encodedIdentifier) throws AttestationException {
        try {
            // we don't use raw bytes, just checking if it's valid b64
            Base64.getDecoder().decode(encodedIdentifier);
            this.removeIdentifier(NitroEnclaveIdentifier.fromBase64(encodedIdentifier));
        } catch (Exception e) {
            throw new AttestationException(e);
        }
    }

    @Override
    public Collection<String> getEnclaveAllowlist() {
        return this.allowedEnclaveIds.stream().map(id -> id.toString()).collect(Collectors.toList());
    }

    public void addIdentifier(NitroEnclaveIdentifier id) {
        this.allowedEnclaveIds.add(id);
    }

    public void removeIdentifier(NitroEnclaveIdentifier id) {
        this.allowedEnclaveIds.remove(id);
    }
}
