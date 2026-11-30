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
import static java.util.Collections.singletonList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.net.httpserver.HttpServer;

import io.github.bonigarcia.wdm.config.Architecture;
import io.github.bonigarcia.wdm.config.Config;
import io.github.bonigarcia.wdm.config.DriverManagerType;
import io.github.bonigarcia.wdm.config.WebDriverManagerException;
import io.github.bonigarcia.wdm.online.Downloader;
import io.github.bonigarcia.wdm.online.HttpClient;

/**
 * Extraction of archives with entries outside the target folder (zip slip).
 *
 * @author Boni Garcia
 * @since 6.4.1
 */
class DownloaderExtractionTest {

    static final byte[] CONTENT = "content".getBytes(UTF_8);

    @TempDir
    Path tmp;

    HttpServer server;

    @AfterEach
    void teardown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void zipEntryInsideTargetIsExtracted() throws Exception {
        downloadZip("folder/chromedriver");

        assertThat(target().resolve("folder/chromedriver")).hasBinaryContent(
                CONTENT);
    }

    @ParameterizedTest
    @ValueSource(strings = { "../evil", "folder/../../evil",
            "../1.0-sibling/evil" })
    void zipEntryOutsideTargetIsRejected(String entry) throws Exception {
        assertThatThrownBy(() -> downloadZip(entry))
                .isInstanceOf(WebDriverManagerException.class)
                .hasMessageContaining(entry);
        assertThat(target().resolve(entry).normalize()).doesNotExist();
    }

    @Test
    void tarEntryInsideTargetIsExtracted() throws Exception {
        extractTarGz("geckodriver", false);

        assertThat(target().resolve("geckodriver")).hasBinaryContent(CONTENT);
    }

    @ParameterizedTest
    @ValueSource(strings = { "../evil", "folder/../../evil" })
    void tarEntryOutsideTargetIsRejected(String entry) throws Exception {
        assertThatThrownBy(() -> extractTarGz(entry, false))
                .isInstanceOf(WebDriverManagerException.class)
                .hasMessageContaining(entry);
        assertThat(target().resolve(entry).normalize()).doesNotExist();
    }

    @Test
    void tarDirectoryOutsideTargetIsRejected() throws Exception {
        assertThatThrownBy(() -> extractTarGz("../evil/", true))
                .isInstanceOf(WebDriverManagerException.class)
                .hasMessageContaining("../evil");
        assertThat(target().resolveSibling("evil")).doesNotExist();
    }

    private Path target() {
        return tmp.resolve("chromedriver/linux64/1.0");
    }

    private void downloadZip(String entry) throws Exception {
        Path zip = tmp.resolve("driver.zip");
        try (ZipOutputStream out = new ZipOutputStream(
                Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry(entry));
            out.write(CONTENT);
            out.closeEntry();
        }
        server = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0),
                0);
        server.createContext("/", exchange -> {
            byte[] body = Files.readAllBytes(zip);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        // The archive is extracted directly in the target folder
        Config config = new Config();
        config.setCachePath(tmp.toString());
        config.setAvoidTmpFolder(true);
        config.setOs("LINUX");
        config.setArchitecture(Architecture.X64);
        URL url = new URL("http://127.0.0.1:" + server.getAddress().getPort()
                + "/driver.zip");
        try (HttpClient client = new HttpClient(config)) {
            new Downloader(client, config,
                    archive -> singletonList(new File(archive.getParentFile(),
                            "folder/chromedriver"))).download(url, "1.0",
                                    "chromedriver", DriverManagerType.CHROME);
        }
    }

    private void extractTarGz(String entry, boolean directory)
            throws Exception {
        Files.createDirectories(target());
        Path tarGz = target().resolve("driver.tar.gz");
        try (OutputStream out = Files.newOutputStream(tarGz);
                GZIPOutputStream gzip = new GZIPOutputStream(out);
                TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            TarArchiveEntry tarEntry = new TarArchiveEntry(entry);
            if (!directory) {
                tarEntry.setSize(CONTENT.length);
            }
            tar.putArchiveEntry(tarEntry);
            if (!directory) {
                tar.write(CONTENT);
            }
            tar.closeArchiveEntry();
        }
        new Downloader(null, new Config(), archive -> null)
                .unTarGz(tarGz.toFile());
    }

}
