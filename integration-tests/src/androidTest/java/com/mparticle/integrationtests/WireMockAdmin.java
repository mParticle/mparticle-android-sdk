package com.mparticle.integrationtests;

import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** WireMock's admin API, reached over the same HTTPS port the SDK uses. */
final class WireMockAdmin {
    private WireMockAdmin() {
    }

    static String hostAndPort() {
        return host() + ":" + port();
    }

    static boolean isJvmMode() {
        String caCert = System.getProperty("wireMockCaCert");
        return caCert != null && !caCert.isEmpty();
    }

    static String arg(String key) {
        String value = InstrumentationRegistry.getArguments().getString(key);
        if (value == null || value.isEmpty()) {
            value = System.getProperty(key);
        }
        return (value == null || value.isEmpty()) ? null : value;
    }

    private static String host() {
        String host = arg("wireMockHost");
        return host == null ? "10.0.2.2" : host;
    }

    private static String port() {
        String port = arg("wireMockHttpsPort");
        return port == null ? "18443" : port;
    }

    /**
     * On the JVM (Robolectric), Android's network_security_config.xml is not applied to
     * HttpsURLConnection. Install a test-local SSLContext that trusts the build-generated
     * WireMock CA alongside the JVM's default trust anchors, returning the previous factory
     * so the caller can restore it in teardown. Returns null on device/emulator runs.
     */
    static SSLSocketFactory installTestLocalTlsIfConfigured() throws IOException, GeneralSecurityException {
        String caCertPath = System.getProperty("wireMockCaCert");
        if (caCertPath == null || caCertPath.isEmpty()) {
            return null;
        }
        X509TrustManager defaultTm = firstX509TrustManager(null);
        KeyStore caStore = KeyStore.getInstance(KeyStore.getDefaultType());
        caStore.load(null, null);
        try (InputStream in = new FileInputStream(caCertPath)) {
            Certificate cert = CertificateFactory.getInstance("X.509").generateCertificate(in);
            caStore.setCertificateEntry("wiremock-ca", cert);
        }
        X509TrustManager wireMockTm = firstX509TrustManager(caStore);
        X509TrustManager composite = new CompositeTrustManager(defaultTm, wireMockTm);

        SSLContext sslContext = SSLContext.getInstance("TLSv1.3");
        sslContext.init(null, new TrustManager[]{composite}, null);
        SSLSocketFactory previous = HttpsURLConnection.getDefaultSSLSocketFactory();
        HttpsURLConnection.setDefaultSSLSocketFactory(sslContext.getSocketFactory());
        return previous;
    }

    static void restoreDefaultTls(SSLSocketFactory previous) {
        if (previous != null) {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous);
        }
    }

    private static X509TrustManager firstX509TrustManager(KeyStore keyStore) throws GeneralSecurityException {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(keyStore);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) {
                return (X509TrustManager) tm;
            }
        }
        throw new GeneralSecurityException("No X509TrustManager available");
    }

    private static final class CompositeTrustManager implements X509TrustManager {
        private final X509TrustManager primary;
        private final X509TrustManager secondary;

        CompositeTrustManager(X509TrustManager primary, X509TrustManager secondary) {
            this.primary = primary;
            this.secondary = secondary;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkClientTrusted(chain, authType);
            } catch (CertificateException primaryFailure) {
                secondary.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkServerTrusted(chain, authType);
            } catch (CertificateException primaryFailure) {
                secondary.checkServerTrusted(chain, authType);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> issuers = new ArrayList<>();
            issuers.addAll(Arrays.asList(primary.getAcceptedIssuers()));
            issuers.addAll(Arrays.asList(secondary.getAcceptedIssuers()));
            return issuers.toArray(new X509Certificate[0]);
        }
    }

    static void resetRequests() throws IOException {
        call("DELETE", "/__admin/requests", null);
    }

    /** Drops stubs added by {@link #stub} and reloads the ones in wiremock/mappings. */
    static void resetMappings() throws IOException {
        call("POST", "/__admin/mappings/reset", null);
    }

    /** Adds a stub for the current test only; see {@link #resetMappings}. */
    static void stub(JSONObject mapping) throws IOException {
        call("POST", "/__admin/mappings", mapping.toString());
    }

    /** Every request WireMock has received since the last reset, oldest first. */
    static JSONArray requests() throws IOException, JSONException {
        JSONArray newestFirst = new JSONObject(call("GET", "/__admin/requests", null)).getJSONArray("requests");
        JSONArray oldestFirst = new JSONArray();
        for (int i = newestFirst.length() - 1; i >= 0; i--) {
            oldestFirst.put(newestFirst.getJSONObject(i).getJSONObject("request"));
        }
        return oldestFirst;
    }

    private static String call(String method, String path, String body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL("https://" + hostAndPort() + path).openConnection();
        try {
            connection.setRequestMethod(method);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(10000);
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                try (java.io.OutputStream out = connection.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = connection.getResponseCode();
            if (status / 100 != 2) {
                throw new IOException(method + " " + path + " returned " + status);
            }
            try (InputStream in = connection.getInputStream()) {
                return new String(RequestNormalizer.readAll(in), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }
}
