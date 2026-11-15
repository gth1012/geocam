package com.arteon.geocam;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Transport only. Sends original JPEG bytes; never interprets a verdict. */
final class NativeCaptureUpload {
    static final String VERSION = "LT_ORIGINAL_STREAM_POC_20261115_V1";
    static final String ENDPOINT = "https://neo-api.artionchain.com/api/geocode-block/detect";
    private static final int BUFFER = 65536;
    private static final long MAX_IMAGE = 30L * 1024 * 1024;
    interface Factory { HttpURLConnection open(URL url) throws IOException; }
    interface Listener { void ready(String readHash, long hashMs); }
    static final class Failure extends IOException {
        final String code;
        Failure(String code, String message) { super(message); this.code = code; }
    }
    static final class Call {
        private HttpURLConnection connection;
        private volatile boolean cancelled;
        synchronized void attach(HttpURLConnection value) throws Failure {
            if (cancelled) throw new Failure("NETWORK", "UPLOAD_CANCELLED");
            connection = value;
        }
        void cancel() {
            HttpURLConnection value;
            synchronized (this) { cancelled = true; value = connection; }
            if (value != null) value.disconnect();
        }
        void check() throws Failure {
            if (cancelled || Thread.currentThread().isInterrupted())
                throw new Failure("NETWORK", "UPLOAD_CANCELLED");
        }
        synchronized void detach() { connection = null; }
    }
    static final class Result {
        int httpStatus;
        String responseText, readHash, sentHash;
        long imageBytes, connectMs, bodyWrittenMs, responseHeadersMs, totalMs;
    }
    static String sha(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[BUFFER]; int n;
            while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        return hex(digest.digest());
    }
    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(64);
        for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b & 255));
        return s.toString();
    }
    static File validate(File cache, String path, String captureId) throws Exception {
        if (path == null || captureId == null || !captureId.matches("geo_capture_[0-9]+\\.jpg"))
            throw new Failure("CAPTURE", "INVALID_CAPTURE_FILE");
        File file = new File(path).getCanonicalFile();
        if (!file.getName().equals(captureId) || !cache.getCanonicalFile().equals(file.getParentFile())
                || !file.isFile() || file.length() <= 0 || file.length() > MAX_IMAGE)
            throw new Failure("CAPTURE", "CAPTURE_FILE_NOT_IN_APP_CACHE");
        return file;
    }
    static Result upload(File file, String expectedHash, long expectedSize,
            LinkedHashMap<String, String> metadata, Call task, Listener listener) throws Exception {
        return upload(file, expectedHash, expectedSize, metadata, task, listener,
            url -> (HttpURLConnection) url.openConnection());
    }
    static Result upload(File file, String expectedHash, long expectedSize,
            LinkedHashMap<String, String> metadata, Call task, Listener listener, Factory factory) throws Exception {
        if (expectedHash == null || !expectedHash.matches("[0-9a-f]{64}") || expectedSize <= 0
                || expectedSize > MAX_IMAGE || !file.isFile() || file.length() != expectedSize)
            throw new Failure("INTEGRITY", "CAPTURE_FILE_SIZE_CHANGED");
        final long started = System.nanoTime();
        HttpURLConnection connection = null;
        ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "LtUploadDeadline"); t.setDaemon(true); return t;
        });
        ScheduledFuture<?> deadline = deadlines.schedule(task::cancel, 60, TimeUnit.SECONDS);
        try {
            task.check();
            String readHash = sha(file);
            if (!expectedHash.equals(readHash)) throw new Failure("INTEGRITY", "CAPTURE_BYTES_CHANGED_BEFORE_UPLOAD");
            task.check();
            listener.ready(readHash, elapsed(started));
            String boundary = "LtOriginal" + UUID.randomUUID().toString().replace("-", "");
            LinkedHashMap<String, String> fields = new LinkedHashMap<>();
            fields.put("client_sha256", readHash);
            fields.put("client_file_size", Long.toString(expectedSize));
            String[] names = {"preview_w", "preview_h", "guide_x", "guide_y", "guide_w", "guide_h",
                    "image_w", "image_h", "exif_rotation", "tilt_deg", "preview_scale_type"};
            for (String name : names) {
                String value = metadata.get(name);
                if (value == null || value.length() > 80 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0)
                    throw new Failure("CAPTURE", "INVALID_UPLOAD_METADATA");
                fields.put(name, value);
            }
            StringBuilder form = new StringBuilder();
            for (Map.Entry<String, String> entry : fields.entrySet()) form.append("--").append(boundary)
                .append("\r\nContent-Disposition: form-data; name=\"").append(entry.getKey())
                .append("\"\r\n\r\n").append(entry.getValue()).append("\r\n");
            form.append("--").append(boundary)
                .append("\r\nContent-Disposition: form-data; name=\"image\"; filename=\"geo_capture.jpg\"\r\n")
                .append("Content-Type: image/jpeg\r\n\r\n");
            byte[] head = form.toString().getBytes(StandardCharsets.UTF_8);
            byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
            connection = factory.open(new URL(ENDPOINT));
            task.attach(connection);
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(20000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            connection.setRequestProperty("User-Agent", "LegitTag-OriginalStream/20261115");
            connection.setChunkedStreamingMode(BUFFER);
            connection.connect();
            Result result = new Result(); result.readHash = readHash;
            result.connectMs = elapsed(started);
            MessageDigest sent = MessageDigest.getInstance("SHA-256"); long sentBytes = 0;
            try (OutputStream out = connection.getOutputStream(); InputStream in = new FileInputStream(file)) {
                task.check(); out.write(head);
                byte[] buffer = new byte[BUFFER]; int n;
                while ((n = in.read(buffer)) != -1) {
                    task.check(); sentBytes += n;
                    if (sentBytes > expectedSize) throw new Failure("INTEGRITY", "CAPTURE_FILE_GREW_DURING_UPLOAD");
                    sent.update(buffer, 0, n); out.write(buffer, 0, n);
                }
                String sentHash = hex(sent.digest());
                if (sentBytes != expectedSize || file.length() != expectedSize || !expectedHash.equals(sentHash))
                    throw new Failure("INTEGRITY", "CAPTURE_BYTES_CHANGED_DURING_UPLOAD");
                result.sentHash = sentHash; result.imageBytes = sentBytes;
                out.write(tail); out.flush();
            }
            result.bodyWrittenMs = elapsed(started);
            task.check(); result.httpStatus = connection.getResponseCode();
            result.responseHeadersMs = elapsed(started);
            InputStream stream = result.httpStatus < 400 ? connection.getInputStream() : connection.getErrorStream();
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            if (stream != null) try (InputStream in = stream) {
                byte[] buffer = new byte[8192]; int n;
                while ((n = in.read(buffer)) != -1) {
                    task.check(); body.write(buffer, 0, n);
                    if (body.size() > 1024 * 1024) throw new Failure("NETWORK", "UPLOAD_RESPONSE_TOO_LARGE");
                }
            }
            task.check(); result.responseText = new String(body.toByteArray(), StandardCharsets.UTF_8);
            result.totalMs = elapsed(started); return result;
        } finally {
            deadline.cancel(false); deadlines.shutdownNow();
            task.detach(); if (connection != null) connection.disconnect();
        }
    }
    private static long elapsed(long start) { return (System.nanoTime() - start) / 1000000L; }
}
