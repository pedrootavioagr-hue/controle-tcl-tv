package com.pedro.tclremote;

import android.content.Context;
import android.util.Log;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.util.Date;

/**
 * Generates and persists a self-signed RSA keypair + certificate used to
 * identify this app to the TV during pairing (Android TV Remote protocol v2).
 * The same cert must be reused for every later connection, or the TV will
 * ask to pair again.
 */
public class CertStore {

    private static final String ALIAS = "tclremote-client";
    private static final char[] PASSWORD = "tclremote".toCharArray();
    private static final String FILE_NAME = "client_identity.p12";

    static {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new org.bouncycastle.jce.provider.BouncyCastleProvider());
        }
    }

    private final PrivateKey privateKey;
    private final X509Certificate certificate;

    private CertStore(PrivateKey privateKey, X509Certificate certificate) {
        this.privateKey = privateKey;
        this.certificate = certificate;
    }

    public PrivateKey getPrivateKey() {
        return privateKey;
    }

    public X509Certificate getCertificate() {
        return certificate;
    }

    public static synchronized CertStore getOrCreate(Context context) throws Exception {
        File file = new File(context.getFilesDir(), FILE_NAME);
        KeyStore ks = KeyStore.getInstance("PKCS12");

        if (file.exists()) {
            try (FileInputStream in = new FileInputStream(file)) {
                ks.load(in, PASSWORD);
            }
            PrivateKey pk = (PrivateKey) ks.getKey(ALIAS, PASSWORD);
            X509Certificate cert = (X509Certificate) ks.getCertificate(ALIAS);
            if (pk != null && cert != null) {
                return new CertStore(pk, cert);
            }
        }

        Log.i("CertStore", "Generating new client identity");
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair keyPair = gen.generateKeyPair();

        long now = System.currentTimeMillis();
        X500Name subject = new X500Name("CN=tclremote");
        X509v3CertificateBuilder builder = new X509v3CertificateBuilder(
                subject,
                BigInteger.valueOf(now),
                new Date(now - 24L * 60 * 60 * 1000),
                new Date(now + 10L * 365 * 24 * 60 * 60 * 1000),
                subject,
                org.bouncycastle.asn1.x509.SubjectPublicKeyInfo.getInstance(keyPair.getPublic().getEncoded())
        );
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
                .build(keyPair.getPrivate());
        X509Certificate cert = new JcaX509CertificateConverter()
                .getCertificate(builder.build(signer));

        ks.load(null, null);
        ks.setKeyEntry(ALIAS, keyPair.getPrivate(), PASSWORD, new java.security.cert.Certificate[]{cert});
        try (FileOutputStream out = new FileOutputStream(file)) {
            ks.store(out, PASSWORD);
        }

        return new CertStore(keyPair.getPrivate(), cert);
    }

    public KeyStore toKeyStore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(ALIAS, privateKey, PASSWORD, new java.security.cert.Certificate[]{certificate});
        return ks;
    }

    public static char[] password() {
        return PASSWORD;
    }
}
