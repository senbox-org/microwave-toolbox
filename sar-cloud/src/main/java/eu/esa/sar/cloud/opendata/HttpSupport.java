/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.cloud.opendata;

import com.bc.ceres.core.ProgressMonitor;
import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.NameValuePair;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.conn.EofSensorInputStream;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.apache.http.message.BasicNameValuePair;
import org.esa.snap.core.util.SystemUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared HTTP plumbing for the open-data clients: bounded timeouts, retry with back-off on
 * transient failures, HTTP status checks, manual redirect handling that only sends the
 * {@code Authorization} header to trusted hosts over https, and downloads that stream to a
 * {@code .part} file, resume after a dropped connection, are verified (size, MD5, content check)
 * and only then atomically renamed onto the final name, so a failed download can never be
 * mistaken for a cached product.
 * <p>
 * Time bounds: connect and pool waits are limited by {@link #CONNECT_TIMEOUT_MS}, each read by
 * {@link #SOCKET_TIMEOUT_MS}. On top of that a watchdog aborts a simple request (catalogue, token)
 * after {@link #REQUEST_DEADLINE_MS}, aborts a download whose throughput stays below
 * {@link #STALL_MIN_BYTES} per {@link #STALL_WINDOW_MS} (a server trickling one byte per minute
 * would otherwise never time out), and aborts promptly when the progress monitor is cancelled,
 * also while a read is blocked. Error bodies are read only up to a small excerpt and the
 * connection is then dropped, never drained.
 */
class HttpSupport {

    static final int CONNECT_TIMEOUT_MS = 30_000;
    /** Max inactivity between two reads. */
    static final int SOCKET_TIMEOUT_MS = 120_000;
    /** Max duration of one attempt of a simple (non-download) request, body included. */
    static final long REQUEST_DEADLINE_MS = 5 * 60_000;
    /** A download receiving less than {@link #STALL_MIN_BYTES} within this window is aborted and retried. */
    static final long STALL_WINDOW_MS = 5 * 60_000;
    static final long STALL_MIN_BYTES = 256 * 1024;
    /** Upper bound for a non-download answer kept in memory (catalogue pages, tokens). */
    static final int MAX_BODY_BYTES = 64 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_ERROR_BODY_CHARS = 500;
    private static final long MAX_RETRY_AFTER_MS = 60_000;
    private static final long POLL_MS = 200;
    private static final boolean CASE_INSENSITIVE_FS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    private static final CloseableHttpClient SHARED_CLIENT = createClient(CONNECT_TIMEOUT_MS, SOCKET_TIMEOUT_MS);
    private static final ScheduledThreadPoolExecutor WATCHDOG = createWatchdogExecutor();
    /** In-process download locks by target; an entry lives only while some thread holds or waits for it. */
    private static final Map<Path, LockEntry> IN_PROCESS_LOCKS = new HashMap<>();

    private final CloseableHttpClient client;
    private final int maxAttempts;
    private final long backoffMillis;
    // watchdog limits; instance fields so tests can shorten them
    long requestDeadlineMs = REQUEST_DEADLINE_MS;
    long stallWindowMs = STALL_WINDOW_MS;
    long stallMinBytes = STALL_MIN_BYTES;
    long watchdogPeriodMs = 1_000;

    HttpSupport(final int maxAttempts, final long backoffMillis) {
        this(SHARED_CLIENT, maxAttempts, backoffMillis);
    }

    HttpSupport(final CloseableHttpClient client, final int maxAttempts, final long backoffMillis) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1");
        }
        this.client = client;
        this.maxAttempts = maxAttempts;
        this.backoffMillis = backoffMillis;
    }

    static HttpSupport defaults() {
        return new HttpSupport(4, 2_000);
    }

    static CloseableHttpClient createClient(final int connectTimeoutMs, final int socketTimeoutMs) {
        final RequestConfig config = RequestConfig.custom()
                .setConnectTimeout(connectTimeoutMs)
                .setConnectionRequestTimeout(connectTimeoutMs)
                .setSocketTimeout(socketTimeoutMs)
                .build();
        final PoolingHttpClientConnectionManager cm = new PoolingHttpClientConnectionManager();
        cm.setMaxTotal(64);
        cm.setDefaultMaxPerRoute(16);      // parallel downloads from one host must not starve on the pool
        return HttpClientBuilder.create()
                .useSystemProperties()              // honour http(s).proxyHost etc. like HttpURLConnection did
                .setConnectionManager(cm)
                .setDefaultRequestConfig(config)
                .disableRedirectHandling()          // redirects are followed manually, see execute()
                .disableAutomaticRetries()          // retries are done here, with back-off
                // no transparent gzip: resume offsets and Content-Range count bytes on the wire,
                // which must be the bytes written to the .part file
                .disableContentCompression()
                .build();
    }

    private static ScheduledThreadPoolExecutor createWatchdogExecutor() {
        final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, r -> {
            final Thread t = new Thread(r, "sar-cloud-http-watchdog");
            t.setDaemon(true);
            return t;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /** Non-2xx HTTP answer. The message carries the status and a bounded, redacted excerpt of the body. */
    static class HttpStatusException extends IOException {
        final int statusCode;

        HttpStatusException(final String what, final int statusCode, final String body) {
            super(what + " failed: HTTP " + statusCode + (body == null || body.isEmpty() ? "" : " - " + body));
            this.statusCode = statusCode;
        }

        boolean isRetryable() {
            return isRetryableStatus(statusCode);
        }
    }

    static boolean isRetryableStatus(final int code) {
        return code == 408 || code == 429 || code == 500 || code == 502 || code == 503 || code == 504;
    }

    // ---------------------------------------------------------------- simple requests

    /** GET {@code url} and return the UTF-8 body of a 2xx answer. */
    String getString(final String url, final String accept, final String authorization,
                     final Predicate<String> authHosts) throws IOException {
        final String what = "GET " + describe(url);
        return withRetries(what, () -> watched(deadlineCheck(what), w -> {
            try (CloseableHttpResponse response = execute(url, accept, authorization, authHosts, -1, null, w)) {
                return readBodyOrThrow(what, response);
            }
        }), null);
    }

    /** POST an {@code application/x-www-form-urlencoded} form (UTF-8, properly encoded) and return the 2xx body. */
    String postForm(final String url, final Map<String, String> form) throws IOException {
        final List<NameValuePair> params = new ArrayList<>();
        for (Map.Entry<String, String> e : form.entrySet()) {
            params.add(new BasicNameValuePair(e.getKey(), e.getValue()));
        }
        final String what = "POST " + describe(url);
        return withRetries(what, () -> watched(deadlineCheck(what), w -> {
            final HttpPost post = new HttpPost(toUri(url));
            post.setEntity(new UrlEncodedFormEntity(params, StandardCharsets.UTF_8));
            w.watch(post);
            try (CloseableHttpResponse response = client.execute(post)) {
                return readBodyOrThrow(what, response);
            }
        }), null);
    }

    private Supplier<String> deadlineCheck(final String what) {
        final long deadline = System.currentTimeMillis() + requestDeadlineMs;
        return () -> System.currentTimeMillis() > deadline
                ? what + " timed out after " + requestDeadlineMs / 1000 + " s" : null;
    }

    // ---------------------------------------------------------------- watchdog

    /** Abort reason meaning "the user cancelled". */
    private static final String CANCELLED = "cancelled";

    /**
     * Periodically evaluates {@code check} on a watchdog thread; when it yields a reason the
     * request currently executing is aborted, which also unblocks a thread stuck in a read.
     */
    private final class Watchdog implements AutoCloseable {
        private final Supplier<String> check;
        private final ScheduledFuture<?> task;
        private volatile HttpRequestBase request;
        private volatile String reason;

        Watchdog(final Supplier<String> check) {
            this.check = check;
            this.task = WATCHDOG.scheduleWithFixedDelay(this::tick, watchdogPeriodMs, watchdogPeriodMs,
                    TimeUnit.MILLISECONDS);
        }

        void watch(final HttpRequestBase r) {
            request = r;
            if (reason != null) {
                r.abort();
            }
        }

        private void tick() {
            if (reason != null) {
                return;
            }
            try {
                final String why = check.get();
                if (why != null) {
                    reason = why;
                    final HttpRequestBase r = request;
                    if (r != null) {
                        r.abort();
                    }
                }
            } catch (RuntimeException e) {
                SystemUtils.LOG.log(Level.FINE, "HTTP watchdog check failed", e);
            }
        }

        @Override
        public void close() {
            task.cancel(false);
        }
    }

    private interface WatchedCall<T> {
        T call(Watchdog w) throws IOException;
    }

    /** Run {@code call} under a watchdog; an abort by the watchdog surfaces as its reason. */
    private <T> T watched(final Supplier<String> check, final WatchedCall<T> call) throws IOException {
        final Watchdog w = new Watchdog(check);
        try {
            return call.call(w);
        } catch (IOException | RuntimeException e) {
            final String reason = w.reason;
            if (reason == null || e instanceof CancelledDownloadException || e instanceof NonRetryableException) {
                throw e;
            }
            if (CANCELLED.equals(reason)) {
                throw new CancelledDownloadException();
            }
            throw new IOException(reason, e);    // stall / deadline: retryable
        } finally {
            w.close();
        }
    }

    // ---------------------------------------------------------------- downloads

    /** What a finished download must look like. All fields optional. */
    static final class Expectation {
        long length = -1;
        String md5;
        Predicate<Path> contentCheck;
        String contentDescription = "valid content";
    }

    /**
     * True if {@code file} exists and satisfies {@code expect}. Used to decide whether a cached
     * file can be reused; the MD5 is deliberately not recomputed here (cost), length + content check are.
     */
    static boolean isValidCachedFile(final Path file, final Expectation expect) {
        try {
            if (!Files.isRegularFile(file)) {
                return false;
            }
            final long size = Files.size(file);
            if (size == 0 || (expect.length >= 0 && size != expect.length)) {
                return false;
            }
            return expect.contentCheck == null || expect.contentCheck.test(file);
        } catch (IOException e) {
            return false;
        }
    }

    private static final class LockEntry {
        final ReentrantLock lock = new ReentrantLock();
        int users;
    }

    /**
     * Download {@code url} to {@code target}. {@code authorization} supplies the header value per
     * attempt (may be {@code null}: anonymous); it is only ever sent to hosts accepted by
     * {@code authHosts}, over https. Holds an in-process and (where the file system supports it) a
     * file lock on the target so concurrent callers (threads or gpt processes) do not interleave;
     * a caller that waited on the lock reuses the file the other one produced if it is valid.
     * Waiting for a lock honours cancellation and interruption.
     * <p>
     * The small {@code <name>.lock} file is left in place on purpose: deleting it while another
     * process may have it open would let two processes lock different files.
     */
    Path download(final String url, final IOCall<String> authorization, final Predicate<String> authHosts,
                  final Path target, final Expectation expect, final ProgressMonitor pm) throws IOException {
        final ProgressMonitor monitor = pm == null ? ProgressMonitor.NULL : pm;
        final Path dir = target.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        // real path: case variants / links of the same folder must map to the same lock
        final Path realTarget = dir.toRealPath().resolve(target.getFileName().toString());
        final String name = target.getFileName().toString();
        final Path key = realTarget.resolveSibling(CASE_INSENSITIVE_FS ? name.toLowerCase(Locale.ROOT) : name);
        final LockEntry entry;
        synchronized (IN_PROCESS_LOCKS) {
            entry = IN_PROCESS_LOCKS.computeIfAbsent(key, k -> new LockEntry());
            entry.users++;
        }
        try {
            acquire(entry.lock, monitor, name);
            try {
                FileChannel lockChannel = null;
                FileLock fileLock = null;
                try {
                    try {
                        lockChannel = FileChannel.open(realTarget.resolveSibling(name + ".lock"),
                                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                        fileLock = lockFile(lockChannel, monitor, name);
                    } catch (InterruptedIOException e) {
                        throw e;            // cancelled or interrupted while waiting
                    } catch (IOException | UnsupportedOperationException e) {
                        // e.g. NFS without lock daemon: the in-process lock still serialises this JVM
                        SystemUtils.LOG.warning("Cannot lock " + name + " (" + e.getMessage()
                                + "); continuing without inter-process locking");
                    }
                    return downloadLocked(url, authorization, authHosts, realTarget, expect, monitor);
                } finally {
                    closeQuietly(fileLock);
                    closeQuietly(lockChannel);
                }
            } finally {
                entry.lock.unlock();
            }
        } finally {
            synchronized (IN_PROCESS_LOCKS) {
                if (--entry.users == 0) {
                    IN_PROCESS_LOCKS.remove(key);
                }
            }
        }
    }

    /** Number of targets with an in-process lock entry (for tests: entries must not accumulate). */
    static int inProcessLockCount() {
        synchronized (IN_PROCESS_LOCKS) {
            return IN_PROCESS_LOCKS.size();
        }
    }

    private static void acquire(final ReentrantLock lock, final ProgressMonitor monitor, final String name)
            throws IOException {
        boolean logged = false;
        try {
            while (!lock.tryLock(POLL_MS, TimeUnit.MILLISECONDS)) {
                checkCancelled(monitor);
                if (!logged) {
                    SystemUtils.LOG.info("Waiting for another download of " + name + " in this application");
                    logged = true;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting for the download lock of " + name);
        }
    }

    /**
     * Lock the lock file, polling so that cancellation and interruption are honoured while
     * waiting. Overridable so tests can simulate a file system without locking.
     */
    FileLock lockFile(final FileChannel channel, final ProgressMonitor monitor, final String name) throws IOException {
        boolean logged = false;
        while (true) {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                lock = null;        // held by another thread of this JVM (e.g. a case variant of the name)
            }
            if (lock != null) {
                return lock;
            }
            checkCancelled(monitor);
            if (!logged) {
                SystemUtils.LOG.info("Waiting for another process downloading " + name);
                logged = true;
            }
            sleep(POLL_MS);
        }
    }

    private static void checkCancelled(final ProgressMonitor monitor) throws IOException {
        if (monitor.isCanceled()) {
            throw new CancelledDownloadException();
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Download interrupted");
        }
    }

    private Path downloadLocked(final String url, final IOCall<String> authorization, final Predicate<String> authHosts,
                                final Path target, final Expectation expect, final ProgressMonitor monitor)
            throws IOException {
        if (isValidCachedFile(target, expect)) {
            return target;
        }
        Files.deleteIfExists(target);
        final Path part = target.resolveSibling(target.getFileName() + ".part");
        Files.deleteIfExists(part);
        final int totalKB = expect.length > 0 ? (int) Math.min(Integer.MAX_VALUE, expect.length / 1024) : 0;
        monitor.beginTask("Downloading " + target.getFileName(), Math.max(totalKB, 1));
        final TransferState state = new TransferState(totalKB, monitor, expect.md5 != null && !expect.md5.isEmpty());
        IOException failure = null;
        try {
            withRetries("Download of " + target.getFileName(), () -> {
                final String auth;
                try {
                    // evaluated per attempt: a retry after a long stall gets a fresh (non-expired) token
                    auth = authorization == null ? null : authorization.call();
                } catch (IOException e) {
                    // the token call already retried transient failures itself: do not nest retries
                    throw new NonRetryableException(e);
                }
                transfer(url, auth, authHosts, part, state);
                return null;
            }, monitor::isCanceled);
            verify(part, expect, target.getFileName().toString(), monitor);
            moveIntoPlace(part, target);
            return target;
        } catch (NonRetryableException e) {
            failure = e.getCause() instanceof IOException ? (IOException) e.getCause() : e;
            throw failure;
        } catch (IOException e) {
            failure = e;
            throw e;
        } finally {
            monitor.done();
            if (failure != null) {
                try {
                    Files.deleteIfExists(part);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);     // never mask the real error
                }
            }
        }
    }

    /** Per-download state shared across attempts. */
    private static final class TransferState {
        final int totalKB;
        final ProgressMonitor monitor;
        /** An MD5 will verify the result, so resuming without a validator is safe. */
        final boolean verifiable;
        int reportedKB;
        /** Bytes received in the current attempt; read by the watchdog thread. */
        volatile long received;
        /** ETag or Last-Modified of the last full (200) response, sent as If-Range when resuming. */
        String validator;

        TransferState(final int totalKB, final ProgressMonitor monitor, final boolean verifiable) {
            this.totalKB = totalKB;
            this.monitor = monitor;
            this.verifiable = verifiable;
        }

        void progressTo(final long bytes) {
            if (totalKB <= 0) {
                return;
            }
            final int kb = (int) Math.min(totalKB, bytes / 1024);
            if (kb > reportedKB) {
                monitor.worked(kb - reportedKB);
                reportedKB = kb;
            }
        }
    }

    /** Watchdog check of one download attempt: cancellation, or throughput below the stall limit. */
    private Supplier<String> downloadCheck(final TransferState state, final String name) {
        state.received = 0;
        final long[] mark = {System.currentTimeMillis(), 0};
        return () -> {
            if (state.monitor.isCanceled()) {
                return CANCELLED;
            }
            final long now = System.currentTimeMillis();
            if (now - mark[0] >= stallWindowMs) {
                final long bytes = state.received;
                if (bytes - mark[1] < stallMinBytes) {
                    return "Download of " + name + " stalled: " + (bytes - mark[1]) + " bytes in "
                            + (now - mark[0]) / 1000 + " s";
                }
                mark[0] = now;
                mark[1] = bytes;
            }
            return null;
        };
    }

    private void transfer(final String url, final String authorization, final Predicate<String> authHosts,
                          final Path part, final TransferState state) throws IOException {
        if (Files.exists(part) && state.validator == null && !state.verifiable) {
            // nothing could detect that the object changed between attempts: start over
            Files.delete(part);
        }
        final long have = Files.exists(part) ? Files.size(part) : 0;
        watched(downloadCheck(state, part.getFileName().toString()), w -> {
            final CloseableHttpResponse response = execute(url, null, authorization, authHosts, have,
                    have > 0 ? state.validator : null, w);
            boolean completed = false;
            try {
                final int code = response.getStatusLine().getStatusCode();
                final boolean resumed;
                if (code == 206 && have > 0 && contentRangeStartsAt(response, have)) {
                    resumed = true;
                } else if (code == 200) {
                    resumed = false;            // fresh start, or the object changed (If-Range): truncate
                    state.validator = validatorOf(response);
                } else if (code == 416 && have > 0 && completeLength(response) == have) {
                    // everything had arrived; only the end of the previous response was lost
                    state.progressTo(have);
                    return null;
                } else if (code == 416 || code == 206) {
                    // Range not usable (or inconsistent Content-Range): plain IOException = retryable,
                    // and with the partial file gone the next attempt starts from byte 0.
                    Files.deleteIfExists(part);
                    throw new IOException("Server could not resume " + part.getFileName() + " (HTTP " + code
                            + "); restarting from scratch");
                } else {
                    throw new HttpStatusException("Download of " + describe(url), code, readErrorBody(response));
                }
                final HttpEntity entity = response.getEntity();
                if (entity == null) {
                    throw new IOException("Download of " + describe(url) + " returned no content");
                }
                copy(entity, part, resumed, resumed ? have : 0, state);
                completed = true;
                return null;
            } finally {
                if (!completed) {
                    abort(response);
                }
                response.close();
            }
        });
    }

    /** Strong ETag, else Last-Modified; null if neither. */
    private static String validatorOf(final CloseableHttpResponse response) {
        final Header etag = response.getFirstHeader("ETag");
        if (etag != null && !etag.getValue().startsWith("W/")) {
            return etag.getValue();
        }
        final Header lastModified = response.getFirstHeader("Last-Modified");
        return lastModified == null ? null : lastModified.getValue();
    }

    private static final Pattern UNSATISFIED_RANGE = Pattern.compile("(?i)bytes\\s+\\*/(\\d+)");

    /** The N of a {@code Content-Range: bytes *}{@code /N} header (416 answers), or -1. */
    private static long completeLength(final CloseableHttpResponse response) {
        final Header h = response.getFirstHeader("Content-Range");
        if (h == null) {
            return -1;
        }
        final Matcher m = UNSATISFIED_RANGE.matcher(h.getValue().trim());
        return m.matches() ? Long.parseLong(m.group(1)) : -1;
    }

    /**
     * Drop the connection without reading the rest of the body. Closing the content stream of
     * an unfinished response makes HttpClient drain it to the end (to reuse the connection), which
     * for a multi-GB product (or a huge or trickling error page) means waiting for all of it.
     */
    private static void abort(final CloseableHttpResponse response) {
        try {
            final HttpEntity entity = response.getEntity();
            if (entity != null && entity.isStreaming()) {
                final InputStream in = entity.getContent();
                if (in instanceof EofSensorInputStream) {
                    ((EofSensorInputStream) in).abortConnection();
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // best effort; response.close() follows
        }
    }

    private static void copy(final HttpEntity entity, final Path part, final boolean append, final long start,
                             final TransferState state) throws IOException {
        final OutputStream out;
        try {
            out = Files.newOutputStream(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            throw new NonRetryableException(e);     // local file system problem: retrying cannot help
        }
        boolean ok = false;
        try {
            // never closed here: closing an unfinished entity stream drains it; the response is
            // aborted or closed by the caller
            final InputStream in = entity.getContent();
            final byte[] buffer = new byte[64 * 1024];
            long written = start;
            state.progressTo(written);
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (state.monitor.isCanceled()) {
                    throw new CancelledDownloadException();
                }
                try {
                    out.write(buffer, 0, n);
                } catch (IOException e) {
                    throw new NonRetryableException(e);     // disk full, quota, permissions
                }
                written += n;
                state.received += n;
                state.progressTo(written);
            }
            ok = true;
        } finally {
            try {
                out.close();
            } catch (IOException e) {
                if (ok) {
                    throw new NonRetryableException(e);     // flush on close failed: local problem
                }
            }
        }
    }

    /** Thrown when the user cancels; never retried. */
    static final class CancelledDownloadException extends InterruptedIOException {
        CancelledDownloadException() {
            super("Download cancelled");
        }
    }

    /** Wraps a failure that retrying cannot fix (local I/O, credentials); never retried. */
    static final class NonRetryableException extends IOException {
        NonRetryableException(final IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    private static boolean contentRangeStartsAt(final CloseableHttpResponse response, final long have) {
        final Header h = response.getFirstHeader("Content-Range");
        // e.g. "bytes 1000-1999/2000"
        return h != null && h.getValue().trim().toLowerCase(Locale.ROOT).startsWith("bytes " + have + "-");
    }

    private static void verify(final Path part, final Expectation expect, final String name,
                               final ProgressMonitor monitor) throws IOException {
        final long size = Files.size(part);
        if (size == 0) {
            throw new IOException("Download of " + name + " produced an empty file");
        }
        if (expect.length >= 0 && size != expect.length) {
            throw new IOException("Download of " + name + " is incomplete: " + size + " of " + expect.length + " bytes");
        }
        if (expect.md5 != null && !expect.md5.isEmpty()) {
            final String actual = md5(part, monitor);
            if (!actual.equalsIgnoreCase(expect.md5)) {
                throw new IOException("Download of " + name + " is corrupt: MD5 " + actual + " != expected " + expect.md5);
            }
        }
        if (expect.contentCheck != null && !expect.contentCheck.test(part)) {
            throw new IOException("Download of " + name + " is not " + expect.contentDescription);
        }
    }

    static String md5(final Path file) throws IOException {
        return md5(file, ProgressMonitor.NULL);
    }

    static String md5(final Path file, final ProgressMonitor monitor) throws IOException {
        final MessageDigest md;
        try {
            md = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            final byte[] buffer = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (monitor.isCanceled()) {
                    throw new CancelledDownloadException();
                }
                md.update(buffer, 0, n);
            }
        }
        final StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Move the verified file onto its final name. Retried briefly: on Windows a virus scanner or
     * indexer may hold the just-written file for a moment, and failing here would throw away a
     * complete download.
     */
    static void moveIntoPlace(final Path part, final Path target) throws IOException {
        final int attempts = 5;
        for (int attempt = 1; ; attempt++) {
            try {
                try {
                    Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (IOException e) {
                if (attempt >= attempts) {
                    throw e;
                }
                sleep(200L * attempt);
            }
        }
    }

    private static void closeQuietly(final AutoCloseable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
                // releasing a lock / channel
            }
        }
    }

    // ---------------------------------------------------------------- content checks

    /** First bytes are a ZIP local file header ("PK\3\4"). */
    static boolean looksLikeZip(final Path file) {
        final byte[] head = readHead(file, 4);
        return head.length == 4 && head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4;
    }

    /** Root elements of documents that are error answers, not data. Compared case-insensitively, prefix dropped. */
    private static final List<String> ERROR_ROOTS = List.of("html", "error", "errorresponse", "errors", "exception");

    private static final Pattern DOCTYPE_NAME = Pattern.compile("(?i)<!DOCTYPE\\s+([^\\s>\\[]+)");

    /**
     * XML whose root element is not an HTML page or a typical error document. The prolog (BOM, XML
     * declaration, comments, processing instructions, DOCTYPE) is skipped however long it is, within
     * the first 64 KB. A login, maintenance or object-storage error page served with status 200
     * must never pass as an orbit file.
     */
    static boolean looksLikeXml(final Path file) {
        final String root = xmlRootElement(file);
        return root != null && !ERROR_ROOTS.contains(root.toLowerCase(Locale.ROOT));
    }

    /** Local name of the root element, "html" for an HTML DOCTYPE, or null if this is not XML. */
    static String xmlRootElement(final Path file) {
        final byte[] head = readHead(file, 64 * 1024);
        int start = 0;
        if (head.length >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF) {
            start = 3;
        }
        final String text = new String(head, start, head.length - start, StandardCharsets.UTF_8);
        int i = 0;
        while (true) {
            while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            if (i >= text.length() || text.charAt(i) != '<') {
                return null;
            }
            if (text.startsWith("<?", i)) {
                i = skipPast(text, i, "?>");
            } else if (text.startsWith("<!--", i)) {
                i = skipPast(text, i, "-->");
            } else if (text.regionMatches(true, i, "<!DOCTYPE", 0, 9)) {
                final Matcher m = DOCTYPE_NAME.matcher(text).region(i, text.length());
                if (m.lookingAt() && m.group(1).equalsIgnoreCase("html")) {
                    return "html";
                }
                // skip the declaration, including an internal subset in [...]
                int j = i + 9;
                int depth = 0;
                while (j < text.length() && !(text.charAt(j) == '>' && depth == 0)) {
                    if (text.charAt(j) == '[') {
                        depth++;
                    } else if (text.charAt(j) == ']') {
                        depth--;
                    }
                    j++;
                }
                i = j < text.length() ? j + 1 : -1;
            } else {
                int j = i + 1;
                while (j < text.length() && !Character.isWhitespace(text.charAt(j))
                        && text.charAt(j) != '>' && text.charAt(j) != '/') {
                    j++;
                }
                final String name = text.substring(i + 1, j);
                if (name.isEmpty() || name.startsWith("!")) {
                    return null;
                }
                final int colon = name.indexOf(':');
                return colon >= 0 ? name.substring(colon + 1) : name;
            }
            if (i < 0) {
                return null;        // prolog longer than the inspected head, or unterminated
            }
        }
    }

    private static int skipPast(final String text, final int from, final String end) {
        final int k = text.indexOf(end, from);
        return k < 0 ? -1 : k + end.length();
    }

    private static byte[] readHead(final Path file, final int n) {
        try (InputStream in = Files.newInputStream(file)) {
            return in.readNBytes(n);
        } catch (IOException e) {
            return new byte[0];
        }
    }

    // ---------------------------------------------------------------- internals

    interface IOCall<T> {
        T call() throws IOException;
    }

    <T> T withRetries(final String what, final IOCall<T> call) throws IOException {
        return withRetries(what, call, null);
    }

    /** Retry transient failures with back-off; {@code cancelled} (may be null) is honoured while waiting. */
    <T> T withRetries(final String what, final IOCall<T> call, final BooleanSupplier cancelled) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return call.call();
            } catch (CancelledDownloadException | NonRetryableException
                     | javax.net.ssl.SSLHandshakeException | javax.net.ssl.SSLPeerUnverifiedException e) {
                throw e;    // cancelled, local/credential problem, or certificate failure: retrying cannot help
            } catch (HttpStatusException e) {
                if (!e.isRetryable()) {
                    throw e;
                }
                last = e;
            } catch (IOException e) {
                if (e instanceof InterruptedIOException && Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                last = e;   // connect failure, timeout, connection reset mid-transfer: transient
            }
            if (attempt < maxAttempts) {
                final long delay = retryDelay(last, attempt);
                SystemUtils.LOG.log(Level.WARNING, what + " attempt " + attempt + "/" + maxAttempts
                        + " failed (" + last.getMessage() + "); retrying in " + delay + " ms");
                sleep(delay, cancelled);
            }
        }
        throw last;
    }

    private long retryDelay(final IOException e, final int attempt) {
        if (e instanceof RetryAfterException) {
            return Math.min(((RetryAfterException) e).retryAfterMs, MAX_RETRY_AFTER_MS);
        }
        return backoffMillis * (1L << (attempt - 1));
    }

    private static void sleep(final long ms) throws IOException {
        sleep(ms, null);
    }

    private static void sleep(final long ms, final BooleanSupplier cancelled) throws IOException {
        final long end = System.currentTimeMillis() + ms;
        try {
            for (long left = ms; left > 0; left = end - System.currentTimeMillis()) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new CancelledDownloadException();
                }
                Thread.sleep(Math.min(left, POLL_MS));
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting to retry");
        }
    }

    /** A retryable status that carried a usable {@code Retry-After} (seconds). */
    static final class RetryAfterException extends HttpStatusException {
        final long retryAfterMs;

        RetryAfterException(final String what, final int code, final String body, final long retryAfterMs) {
            super(what, code, body);
            this.retryAfterMs = retryAfterMs;
        }
    }

    /**
     * May {@code uri} receive the {@code Authorization} header? Only hosts accepted by
     * {@code authHosts} - also on the first hop, whose URL may come from a catalogue - only over
     * https (plain http to the loopback interface is allowed, for local test servers), and never
     * after a redirect that downgraded https to http.
     */
    static boolean mayAuthorize(final URI uri, final Predicate<String> authHosts, final boolean startedSecure) {
        if (authHosts == null || !authHosts.test(host(uri))) {
            return false;
        }
        final boolean secure = "https".equalsIgnoreCase(uri.getScheme());
        if (startedSecure && !secure) {
            return false;
        }
        return secure || isLoopback(host(uri));
    }

    private static boolean isLoopback(final String host) {
        return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]") || host.equals("::1");
    }

    /**
     * Execute a GET, following up to {@link #MAX_REDIRECTS} redirects manually; see
     * {@link #mayAuthorize} for when the token is sent. Retryable statuses are turned into
     * exceptions here, after reading at most an excerpt of their body.
     */
    private CloseableHttpResponse execute(final String url, final String accept, final String authorization,
                                          final Predicate<String> authHosts, final long rangeFrom,
                                          final String ifRange, final Watchdog watchdog) throws IOException {
        URI uri = toUri(url);
        final boolean startedSecure = "https".equalsIgnoreCase(uri.getScheme());
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            final HttpRequestBase get = new HttpGet(uri);
            if (accept != null) {
                get.setHeader("Accept", accept);
            }
            if (authorization != null && mayAuthorize(uri, authHosts, startedSecure)) {
                get.setHeader("Authorization", authorization);
            }
            if (rangeFrom > 0) {
                get.setHeader("Range", "bytes=" + rangeFrom + "-");
                if (ifRange != null) {
                    get.setHeader("If-Range", ifRange);
                }
            }
            watchdog.watch(get);
            final CloseableHttpResponse response = client.execute(get);
            final int code = response.getStatusLine().getStatusCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                final Header location = response.getFirstHeader("Location");
                discard(response);
                if (location == null) {
                    throw new HttpStatusException("GET " + describe(uri.toString()), code, "redirect without Location");
                }
                uri = uri.resolve(toUri(location.getValue()));
                continue;
            }
            if (isRetryableStatus(code)) {
                final String body = readErrorBody(response);
                final long retryAfter = parseRetryAfter(response);
                discard(response);
                if (retryAfter >= 0) {
                    throw new RetryAfterException("GET " + describe(url), code, body, retryAfter);
                }
                throw new HttpStatusException("GET " + describe(url), code, body);
            }
            return response;
        }
        throw new IOException("Too many redirects for " + describe(url));
    }

    /** Close a response whose body is not wanted, without reading it. */
    private static void discard(final CloseableHttpResponse response) throws IOException {
        abort(response);
        response.close();
    }

    private static long parseRetryAfter(final CloseableHttpResponse response) {
        final Header h = response.getFirstHeader("Retry-After");
        if (h == null) {
            return -1;
        }
        try {
            return Long.parseLong(h.getValue().trim()) * 1000L;
        } catch (NumberFormatException e) {
            return -1;      // HTTP-date form: fall back to exponential back-off
        }
    }

    private static String readBodyOrThrow(final String what, final CloseableHttpResponse response) throws IOException {
        final int code = response.getStatusLine().getStatusCode();
        if (code < 200 || code >= 300) {
            final String body = readErrorBody(response);
            discard(response);
            throw new HttpStatusException(what, code, body);
        }
        final HttpEntity entity = response.getEntity();
        if (entity == null) {
            return "";
        }
        if (entity.getContentLength() > MAX_BODY_BYTES) {
            discard(response);
            throw new IOException(what + " returned " + entity.getContentLength() + " bytes; more than the "
                    + MAX_BODY_BYTES + " accepted");
        }
        final InputStream in = entity.getContent();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (out.size() + n > MAX_BODY_BYTES) {
                discard(response);
                throw new IOException(what + " returned more than the " + MAX_BODY_BYTES + " bytes accepted");
            }
            out.write(buffer, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /**
     * At most an excerpt of the body, redacted. The stream is never closed here (that would drain
     * it): the caller discards the response.
     */
    private static String readErrorBody(final CloseableHttpResponse response) {
        try {
            final HttpEntity entity = response.getEntity();
            if (entity == null) {
                return "";
            }
            final String body = new String(entity.getContent().readNBytes(MAX_ERROR_BODY_CHARS * 4),
                    StandardCharsets.UTF_8);
            final String flat = redact(body.replaceAll("\\s+", " ").trim());
            return flat.length() > MAX_ERROR_BODY_CHARS ? flat.substring(0, MAX_ERROR_BODY_CHARS) + "..." : flat;
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private static final Pattern SECRET_VALUE = Pattern.compile(
            "(?i)((?:access_token|refresh_token|id_token|client_secret|password|AWSAccessKeyId|Signature"
                    + "|X-Amz-[A-Za-z-]+|Credential|StringToSign|CanonicalRequest)\"?\\s*[:=>]\\s*\"?)[^\"&<\\s,}]+");
    private static final Pattern JWT = Pattern.compile("eyJ[A-Za-z0-9_-]{5,}(?:\\.[A-Za-z0-9_-]*){0,2}");

    /** Mask token-, key- and signature-like values in text that goes into messages or logs. */
    static String redact(final String text) {
        if (text == null) {
            return null;
        }
        return JWT.matcher(SECRET_VALUE.matcher(text).replaceAll("$1***")).replaceAll("***");
    }

    private static URI toUri(final String url) throws IOException {
        try {
            return new URI(url);
        } catch (URISyntaxException e) {
            throw new IOException("Invalid URL: " + describe(url));
        }
    }

    private static String host(final URI uri) {
        return uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    }

    /** URL without its query string, for messages: query strings may hold pre-signed signatures. */
    static String describe(final String url) {
        final int q = url.indexOf('?');
        return q < 0 ? url : url.substring(0, q) + "?...";
    }

    /** Accepts {@code host} if it equals {@code domain} or is a sub-domain of it. */
    static Predicate<String> hostOrSubdomainOf(final String domain) {
        final String d = domain.toLowerCase(Locale.ROOT);
        return h -> h.equals(d) || h.endsWith("." + d);
    }

    /**
     * Reject names that could escape the output folder or are not portable file names.
     * Server-provided product ids become file names, so they must be validated.
     */
    static String safeFileName(final String name) throws IOException {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                || !name.matches("[A-Za-z0-9._-]+")) {
            throw new IOException("Refusing unsafe file name from server: " + name);
        }
        return name;
    }
}
