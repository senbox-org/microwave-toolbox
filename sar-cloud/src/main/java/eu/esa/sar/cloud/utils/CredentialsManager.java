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
import org.esa.snap.runtime.Config;
import org.esa.snap.runtime.EngineConfig;
import org.jasypt.encryption.pbe.StandardPBEStringEncryptor;
import org.jasypt.exceptions.EncryptionOperationNotPossibleException;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Properties;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Access to stored credentials.
 * <p>
 * Two stores are supported:
 * <ul>
 * <li>{@link #put}/{@link #get}: a host-keyed store in the SNAP "Credentials" preferences.</li>
 * <li>{@link #getProductLibraryCredentials}: read-only access to the credentials the SNAP Product
 * Library stores per remote repository in {@code <userDir>/config/Preferences/product-library.properties}.</li>
 * </ul>
 * <b>Security note:</b> both stores only <em>obfuscate</em> passwords. The keys are fixed in
 * source (jasypt password below; for the Product Library, AES keyed on the public repository
 * name, matching snap-engine's {@code RepositoriesCredentialsPersistence}), so anybody who can read
 * the files can recover the passwords. Protection relies on the file permissions of the user's
 * SNAP directory. The scheme cannot be changed here without breaking already-stored credentials.
 */
public class CredentialsManager {

    private static final String PREFIX = "credential.";
    private static final String USER = ".user";
    private static final String PASSWORD = ".password";

    private final StandardPBEStringEncryptor encryptor;
    /** Loaded on first use (guarded by this), so a configuration problem never breaks {@link #instance()}. */
    private Preferences credentialsPreferences;

    private static final class Holder {
        static final CredentialsManager INSTANCE = new CredentialsManager();
    }

    private CredentialsManager() {
        encryptor = new StandardPBEStringEncryptor();
        encryptor.setPassword("Mzg1YWFkNjY0MjA2MGY1ZTIyMThjYjFj");
    }

    /** A manager on the given preferences instead of SNAP's "Credentials" store (tests). */
    CredentialsManager(final Preferences preferences) {
        this();
        this.credentialsPreferences = preferences;
    }

    private synchronized Preferences preferences() {
        if (credentialsPreferences == null) {
            credentialsPreferences = Config.instance("Credentials").load().preferences();
        }
        return credentialsPreferences;
    }

    /** Thread-safe lazy singleton. */
    public static CredentialsManager instance() {
        return Holder.INSTANCE;
    }

    public synchronized void put(final String host, final String user, final String password) throws Exception {
        if (host == null || user == null || password == null) {
            throw new IllegalArgumentException("host, user and password must not be null");
        }
        final Preferences prefs = preferences();
        prefs.put(PREFIX + host + USER, user);
        prefs.put(PREFIX + host + PASSWORD, encryptor.encrypt(password));
        prefs.flush();
    }

    /**
     * @return the stored credentials, or {@code null} if none are stored for {@code host}
     * @throws IllegalStateException if an entry exists but cannot be decrypted (corrupt store)
     */
    public synchronized UsernamePasswordCredentials get(final String host) {
        requireHost(host);
        final Preferences prefs = preferences();
        final String user = prefs.get(PREFIX + host + USER, null);
        final String encryptedPassword = prefs.get(PREFIX + host + PASSWORD, null);
        if (user == null || encryptedPassword == null) {
            return null;
        }
        try {
            return new UsernamePasswordCredentials(user, encryptor.decrypt(encryptedPassword));
        } catch (EncryptionOperationNotPossibleException e) {
            throw new IllegalStateException("Stored password for " + host + " cannot be decrypted; re-enter it", e);
        }
    }

    /** Remove the credentials stored for {@code host}, if any. */
    public synchronized void remove(final String host) throws BackingStoreException {
        requireHost(host);
        final Preferences prefs = preferences();
        prefs.remove(PREFIX + host + USER);
        prefs.remove(PREFIX + host + PASSWORD);
        prefs.flush();
    }

    private static void requireHost(final String host) {
        if (host == null) {
            throw new IllegalArgumentException("host must not be null");
        }
    }

    static Path getProductLibraryConfigFilePath() {
        return EngineConfig.instance().userDir()
                .resolve("config").resolve("Preferences").resolve("product-library.properties");
    }

    /**
     * Credentials stored by the SNAP Product Library for the remote repository named {@code repo}
     * (e.g. "Copernicus DataSpace"). If several credentials exist for the repository, the one with
     * the lowest id ({@code credential_1}) is used.
     *
     * @return the credentials, or {@code null} if none are configured for {@code repo}
     * @throws IOException if credentials are configured but cannot be read or decrypted
     */
    public UsernamePasswordCredentials getProductLibraryCredentials(final String repo) throws IOException {
        return productLibraryCredentials(repo);
    }

    /** As {@link #getProductLibraryCredentials(String)}, without needing the {@link #instance()} singleton. */
    public static UsernamePasswordCredentials productLibraryCredentials(final String repo) throws IOException {
        return getProductLibraryCredentials(getProductLibraryConfigFilePath(), repo);
    }

    static UsernamePasswordCredentials getProductLibraryCredentials(final Path file, final String repo)
            throws IOException {
        if (repo == null || repo.isEmpty()) {
            throw new IllegalArgumentException("repo must be given");
        }
        final Properties properties = new Properties();
        try (InputStream inputStream = Files.newInputStream(file)) {
            properties.load(inputStream);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IllegalArgumentException e) {
            throw new IOException("Malformed " + file + ": " + e.getMessage(), e);  // e.g. a malformed unicode escape
        }

        final String key = findCredentialKey(properties, repo);
        if (key == null) {
            return null;
        }
        final String username = properties.getProperty(key + ".username");
        final String encryptedPassword = properties.getProperty(key + ".password");
        if (username == null || username.isEmpty() || encryptedPassword == null || encryptedPassword.isEmpty()) {
            throw new IOException("Product Library credentials for \"" + repo + "\" in " + file
                    + " are incomplete (user name or password missing)");
        }
        final String password;
        try {
            // The Product Library encrypts each password with its own repository name as the key.
            password = decrypt(encryptedPassword, repo);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("Product Library password for \"" + repo + "\" in " + file
                    + " cannot be decrypted; re-enter it in the Product Library", e);
        }
        return new UsernamePasswordCredentials(username, password);
    }

    /**
     * Key prefix {@code repository_<repo>.credential_<n>} of the credential with the lowest
     * {@code n}, matching the exact layout written by snap-engine's
     * {@code RepositoriesCredentialsPersistence}; {@code null} if there is none. Collection search
     * credentials ({@code repository_<repo>.collection_<c>.search_credential}) and repositories
     * whose name merely contains {@code repo} are not matched.
     */
    static String findCredentialKey(final Properties properties, final String repo) {
        final Pattern pattern = Pattern.compile("repository_" + Pattern.quote(repo) + "\\.credential_(\\d+)\\.username");
        String best = null;
        long bestId = Long.MAX_VALUE;
        for (Map.Entry<Object, Object> e : properties.entrySet()) {
            final Matcher m = pattern.matcher(e.getKey().toString());
            if (m.matches()) {
                final long id;
                try {
                    id = Long.parseLong(m.group(1));
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (id < bestId) {
                    bestId = id;
                    best = "repository_" + repo + ".credential_" + m.group(1);
                }
            }
        }
        return best;
    }

    /**
     * Decrypt a Product Library password (AES/ECB, key = first 16 bytes of SHA-1 of {@code secretKey}).
     *
     * @return the plain text, or {@code null} if either argument is {@code null}
     */
    public static String decrypt(final String textToDecrypt, final String secretKey) throws GeneralSecurityException {
        if (textToDecrypt == null || secretKey == null) {
            return null;
        }
        final Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5PADDING");
        cipher.init(Cipher.DECRYPT_MODE, createKey(secretKey));
        return new String(cipher.doFinal(Base64.getDecoder().decode(textToDecrypt)), StandardCharsets.UTF_8);
    }

    /** Inverse of {@link #decrypt}; byte-compatible with snap-engine's {@code CryptoUtils.encrypt}. */
    public static String encrypt(final String textToEncrypt, final String secretKey) throws GeneralSecurityException {
        if (textToEncrypt == null || secretKey == null) {
            return null;
        }
        final Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5PADDING");
        cipher.init(Cipher.ENCRYPT_MODE, createKey(secretKey));
        return Base64.getEncoder().encodeToString(cipher.doFinal(textToEncrypt.getBytes(StandardCharsets.UTF_8)));
    }

    private static SecretKeySpec createKey(final String secretKey) throws GeneralSecurityException {
        final MessageDigest sha = MessageDigest.getInstance("SHA-1");
        final byte[] key = Arrays.copyOf(sha.digest(secretKey.getBytes(StandardCharsets.UTF_8)), 16);
        return new SecretKeySpec(key, "AES");
    }
}
