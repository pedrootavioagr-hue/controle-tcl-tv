package com.pedro.tclremote;

import android.content.Context;

import java.security.KeyStore;
import java.security.cert.X509Certificate;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Builds an SSLContext using our self-signed client certificate and a
 * trust manager that accepts the TV's self-signed certificate (the TV
 * has no real CA-signed cert, so this is how every open implementation
 * of this protocol works - trust is established by the pairing code,
 * not by the certificate chain).
 */
public class TvSslContext {

    public static SSLContext build(Context context) throws Exception {
        CertStore store = CertStore.getOrCreate(context);
        KeyStore ks = store.toKeyStore();

        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, CertStore.password());

        TrustManager trustAll = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };

        SSLContext context2 = SSLContext.getInstance("TLS");
        context2.init(kmf.getKeyManagers(), new TrustManager[]{trustAll}, null);
        return context2;
    }
}
