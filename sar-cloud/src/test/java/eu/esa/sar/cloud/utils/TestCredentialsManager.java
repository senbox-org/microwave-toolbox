/*
 * Copyright (C) 2021 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package eu.esa.sar.cloud.utils;

import org.apache.http.auth.UsernamePasswordCredentials;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.Assert.*;

public class TestCredentialsManager {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /** A manager on in-memory preferences: tests never read or write the real SNAP configuration. */
    private final MemoryPreferences prefs = new MemoryPreferences();
    private final CredentialsManager manager = new CredentialsManager(prefs);

    private void put(String host, String user, String pass) throws Exception {
        manager.put(host, user, pass);
    }

    /** Write a product-library.properties the way snap-engine's RepositoriesCredentialsPersistence does. */
    private Path productLibraryFile(String... repoUserPassTriples) throws Exception {
        final Properties p = new Properties();
        for (int i = 0; i < repoUserPassTriples.length; i += 3) {
            addCredential(p, repoUserPassTriples[i], "1", repoUserPassTriples[i + 1], repoUserPassTriples[i + 2]);
        }
        return store(p);
    }

    private static void addCredential(Properties p, String repo, String id, String user, String pass) throws Exception {
        p.setProperty("repository_" + repo + ".credential_" + id + ".username", user);
        p.setProperty("repository_" + repo + ".credential_" + id + ".password", CredentialsManager.encrypt(pass, repo));
    }

    private Path store(Properties p) throws IOException {
        final Path file = tmp.newFile("product-library.properties").toPath();
        try (OutputStream os = Files.newOutputStream(file)) {
            p.store(os, null);
        }
        return file;
    }

    // ------------------------------------------------------------------ Product Library

    @Test
    public void testEachRepositoryDecryptsWithItsOwnKey() throws Exception {
        // Regression: the password was always decrypted with the "Copernicus DataSpace" key, so
        // every other repository (e.g. "ESA MAAP") silently came back as "not configured".
        final Path file = productLibraryFile(
                "Copernicus DataSpace", "cdse-user", "cdse-pass",
                "ESA MAAP", "maap-user", "eyJhbGciOi.offline.token");
        final UsernamePasswordCredentials cdse = CredentialsManager.getProductLibraryCredentials(file, "Copernicus DataSpace");
        assertEquals("cdse-user", cdse.getUserName());
        assertEquals("cdse-pass", cdse.getPassword());
        final UsernamePasswordCredentials maap = CredentialsManager.getProductLibraryCredentials(file, "ESA MAAP");
        assertEquals("maap-user", maap.getUserName());
        assertEquals("eyJhbGciOi.offline.token", maap.getPassword());
    }

    @Test
    public void testRepositoryMatchIsExact() throws Exception {
        final Properties p = new Properties();
        addCredential(p, "ESA MAAP Test", "1", "wrong-repo", "x");                 // name contains "ESA MAAP"
        p.setProperty("repository_ESA MAAP.collection_C1.search_credential.username", "search-user");
        p.setProperty("repository_ESA MAAP.collection_C1.search_credential.password", CredentialsManager.encrypt("s", "ESA MAAP"));
        addCredential(p, "ESA MAAP", "2", "second", "pw2");
        addCredential(p, "ESA MAAP", "1", "first", "pw1");
        final Path file = store(p);

        for (int i = 0; i < 5; i++) {     // independent of hash iteration order
            final UsernamePasswordCredentials c = CredentialsManager.getProductLibraryCredentials(file, "ESA MAAP");
            assertEquals("lowest credential id wins", "first", c.getUserName());
            assertEquals("pw1", c.getPassword());
        }
    }

    @Test
    public void testNotConfiguredReturnsNull() throws Exception {
        final Path file = productLibraryFile("Copernicus DataSpace", "u", "p");
        assertNull(CredentialsManager.getProductLibraryCredentials(file, "Non Existent Repo"));
        assertNull(CredentialsManager.getProductLibraryCredentials(tmp.getRoot().toPath().resolve("missing.properties"),
                "Copernicus DataSpace"));
    }

    @Test
    public void testUndecryptablePasswordRaises() throws Exception {
        final Properties p = new Properties();
        p.setProperty("repository_ESA MAAP.credential_1.username", "u");
        // encrypted with another repository's key, as the old code assumed
        p.setProperty("repository_ESA MAAP.credential_1.password", CredentialsManager.encrypt("secret", "Copernicus DataSpace"));
        try {
            CredentialsManager.getProductLibraryCredentials(store(p), "ESA MAAP");
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("cannot be decrypted"));
            assertFalse(e.getMessage().contains("secret"));
        }
    }

    @Test
    public void testCorruptCiphertextRaises() throws Exception {
        final Properties p = new Properties();
        p.setProperty("repository_R.credential_1.username", "u");
        p.setProperty("repository_R.credential_1.password", "not base64 !!");
        try {
            CredentialsManager.getProductLibraryCredentials(store(p), "R");
            fail("expected IOException");
        } catch (IOException expected) {
            // ok
        }
    }

    @Test
    public void testIncompleteEntryRaises() throws Exception {
        final Properties p = new Properties();
        p.setProperty("repository_R.credential_1.username", "u");
        try {
            CredentialsManager.getProductLibraryCredentials(store(p), "R");
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("incomplete"));
        }
    }

    @Test
    public void testEncryptDecryptRoundTripIsUtf8() throws Exception {
        final String pass = "pässwörd-密码-p@$$&+%=";
        final String enc = CredentialsManager.encrypt(pass, "Copernicus DataSpace");
        assertEquals(pass, CredentialsManager.decrypt(enc, "Copernicus DataSpace"));
    }

    @Test
    public void testDecryptWithNullInputs() throws Exception {
        assertNull(CredentialsManager.decrypt(null, null));
        assertNull(CredentialsManager.decrypt(null, "someKey"));
        assertNull(CredentialsManager.decrypt("someText", null));
    }

    // ------------------------------------------------------------------ host store

    @Test
    public void testSingletonInstance() {
        assertSame(CredentialsManager.instance(), CredentialsManager.instance());
    }

    @Test
    public void testPutGetRemove() throws Exception {
        final String host = "https://test-put-retrieve.example.com";
        put(host, "myuser", "mypassword123");
        final UsernamePasswordCredentials c = manager.get(host);
        assertEquals("myuser", c.getUserName());
        assertEquals("mypassword123", c.getPassword());

        manager.remove(host);
        assertNull(manager.get(host));
    }

    @Test
    public void testPutOverwritesExisting() throws Exception {
        final String host = "https://test-overwrite.example.com";
        put(host, "user1", "pass1");
        put(host, "user2", "pass2");
        final UsernamePasswordCredentials c = manager.get(host);
        assertEquals("user2", c.getUserName());
        assertEquals("pass2", c.getPassword());
    }

    @Test
    public void testGetNonExistentHostReturnsNull() {
        assertNull(manager.get("https://nonexistent-host-" + System.nanoTime() + ".example.com"));
    }

    @Test
    public void testPutSpecialEmptyLongAndUnicode() throws Exception {
        final String[][] cases = {
                {"https://special-chars.example.com", "user@domain.com", "p@$$w0rd!#%&"},
                {"https://empty-pass.example.com", "user", ""},
                {"https://long-pass.example.com", "user", "a".repeat(256)},
                {"https://unicode-test.example.com", "用户名", "密码123"},
        };
        for (String[] c : cases) {
            put(c[0], c[1], c[2]);
            final UsernamePasswordCredentials got = manager.get(c[0]);
            assertEquals(c[1], got.getUserName());
            assertEquals(c[2], got.getPassword());
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void testPutNullPasswordIsRejected() throws Exception {
        manager.put("https://null-pass.example.com", "user", null);
    }

    // ------------------------------------------------------------------ round 2

    @Test
    public void testMalformedPropertiesFileRaisesIOException() throws Exception {
        final Path file = tmp.newFile("product-library.properties").toPath();
        Files.write(file, "repository_R.credential_1.username=\\uZZZZ\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        try {
            CredentialsManager.getProductLibraryCredentials(file, "R");
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Malformed"));
        }
    }

    @Test
    public void testRepositoryNameWithRegexAndPropertiesMetacharacters() throws Exception {
        final String repo = "Repo+(x)=a:b [1]";
        final Path file = productLibraryFile(repo, "u", "p", "Repo", "other", "q");
        final UsernamePasswordCredentials c = CredentialsManager.getProductLibraryCredentials(file, repo);
        assertEquals("u", c.getUserName());
        assertEquals("p", c.getPassword());
    }

    // ------------------------------------------------------------------ round 3

    @Test
    public void testNullHostIsRejectedEverywhere() throws Exception {
        for (ThrowingRunnable r : new ThrowingRunnable[]{() -> manager.get(null), () -> manager.remove(null),
                () -> manager.put(null, "u", "p")}) {
            try {
                r.run();
                fail("null host must be rejected");
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Test
    public void testCorruptStoredPasswordRaisesIllegalState() {
        prefs.put("credential.https://corrupt.example.com.user", "u");
        prefs.put("credential.https://corrupt.example.com.password", "not-a-jasypt-ciphertext");
        try {
            manager.get("https://corrupt.example.com");
            fail("expected IllegalStateException");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("cannot be decrypted"));
        }
    }

    @Test
    public void testPasswordIsNotStoredInClear() throws Exception {
        put("https://h.example.com", "u", "secret-password");
        final String stored = prefs.get("credential.https://h.example.com.password", null);
        assertNotNull(stored);
        assertFalse(stored.contains("secret-password"));
    }

    @Test
    public void testConcurrentPutAndGet() throws Exception {
        final int threads = 8;
        final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            final List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int id = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 50; i++) {
                        final String host = "https://h" + id + ".example.com";
                        manager.put(host, "u" + i, "p" + i);
                        final UsernamePasswordCredentials c = manager.get(host);
                        assertEquals("u" + i, c.getUserName());
                        assertEquals("p" + i, c.getPassword());
                    }
                    return null;
                }));
            }
            for (java.util.concurrent.Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
