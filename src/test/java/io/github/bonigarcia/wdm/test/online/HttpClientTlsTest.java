/*
 * (C) Copyright 2026 Boni Garcia (https://bonigarcia.github.io/)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package io.github.bonigarcia.wdm.test.online;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManagerFactory;

import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import io.github.bonigarcia.wdm.config.Config;
import io.github.bonigarcia.wdm.online.HttpClient;

/**
 * TLS certificate and hostname validation (using a local HTTPS server).
 *
 * @author Boni Garcia
 * @since 6.4.1
 */
class HttpClientTlsTest {

    static final char[] PASSWORD = "changeit".toCharArray();
    static final String BODY = "driver";
    // IP literal, to avoid retries on the several addresses of localhost
    static final String HOST = "127.0.0.1";

    @TempDir
    Path tmp;

    SSLContext defaultSslContext;
    HttpsServer server;

    @BeforeEach
    void setup() throws Exception {
        defaultSslContext = SSLContext.getDefault();
    }

    @AfterEach
    void teardown() {
        SSLContext.setDefault(defaultSslContext);
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void trustedCertificateIsAccepted() throws Exception {
        KeyStore keyStore = createKeyStore("ip:" + HOST);
        startServer(keyStore);
        trust(keyStore);

        assertThat(get()).isEqualTo(BODY);
    }

    @Test
    void untrustedCertificateIsRejected() throws Exception {
        startServer(createKeyStore("ip:" + HOST));

        assertThatThrownBy(this::get).isInstanceOf(SSLException.class)
                .hasMessageContaining("PKIX path");
    }

    @Test
    void trustedCertificateForOtherHostIsRejected() throws Exception {
        KeyStore keyStore = createKeyStore("dns:other.example");
        startServer(keyStore);
        trust(keyStore);

        assertThatThrownBy(this::get).isInstanceOf(SSLException.class)
                .hasMessageContaining(HOST);
    }

    private String get() throws Exception {
        URL url = new URL(
                "https://" + HOST + ":" + server.getAddress().getPort() + "/");
        try (HttpClient client = new HttpClient(new Config());
                ClassicHttpResponse response = client
                        .execute(client.createHttpGet(url))) {
            return EntityUtils.toString(response.getEntity());
        }
    }

    private void startServer(KeyStore keyStore) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory
                .getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, PASSWORD);
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(kmf.getKeyManagers(), null, null);

        server = HttpsServer.create(
                new InetSocketAddress(InetAddress.getByName(HOST), 0),
                0);
        server.setHttpsConfigurator(new HttpsConfigurator(sslContext));
        server.createContext("/", exchange -> {
            byte[] body = BODY.getBytes(UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    private void trust(KeyStore keyStore) throws Exception {
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("test", keyStore.getCertificate("test"));
        TrustManagerFactory tmf = TrustManagerFactory
                .getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, tmf.getTrustManagers(), null);
        SSLContext.setDefault(sslContext);
    }

    private KeyStore createKeyStore(String subjectAltName) throws Exception {
        Path file = tmp.resolve("test.p12");
        String keytool = Paths
                .get(System.getProperty("java.home"), "bin", "keytool")
                .toString();
        Process process = new ProcessBuilder(keytool, "-genkeypair", "-alias",
                "test", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                "-dname", "CN=wdm-test", "-ext", "san=" + subjectAltName,
                "-storetype", "PKCS12", "-storepass", new String(PASSWORD),
                "-keystore", file.toString()).redirectErrorStream(true)
                        .redirectOutput(tmp.resolve("keytool.log").toFile())
                        .start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isZero();

        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream is = Files.newInputStream(file)) {
            keyStore.load(is, PASSWORD);
        }
        return keyStore;
    }

}
