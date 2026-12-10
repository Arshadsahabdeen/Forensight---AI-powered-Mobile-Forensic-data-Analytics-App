package com.forensics.platform.ufdr;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Compares attachment bytes without extracting archives onto disk. */
public final class MediaFingerprints {
    private static final long MAX_MEMBER_BYTES = 100L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 256L * 1024 * 1024;
    private final Map<String, Fingerprint> verified;

    public record Fingerprint(String sha256, boolean verified) {}

    private MediaFingerprints(Map<String, Fingerprint> verified) {
        this.verified = verified;
    }

    static MediaFingerprints reportedOnly() {
        return new MediaFingerprints(Map.of());
    }

    public Fingerprint get(EvidenceExtractor.ExtractedRecord record) {
        var fingerprint = verified.get(record.sourceRecordRef());
        if (fingerprint != null) return fingerprint;
        String reported = reportedHash(record.mediaSha256());
        return reported == null ? null : new Fingerprint(reported, false);
    }

    static MediaFingerprints readArchive(ZipFile zip, String reportPath,
                                         List<EvidenceExtractor.ExtractedRecord> records, List<String> notes) {
        Map<String, ZipEntry> entries = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        zip.stream().filter(entry -> !entry.isDirectory()).forEach(entry -> {
            if (entries.putIfAbsent(entry.getName(), entry) != null) ambiguous.add(entry.getName());
        });
        Map<String, Fingerprint> verified = new HashMap<>();
        Map<String, Optional<Fingerprint>> cache = new HashMap<>();
        String reportDirectory = reportPath.substring(0, reportPath.lastIndexOf('/') + 1);
        long remaining = MAX_TOTAL_BYTES;
        int unavailable = 0;
        int mismatches = 0;
        for (var record : records) {
            if (!EvidenceExtractor.isMedia(record.artifactType())) continue;
            String path = relativePath(record.mediaPath());
            ZipEntry entry = path == null ? null : locate(entries, ambiguous, reportDirectory, path);
            Fingerprint fingerprint = null;
            if (entry != null && !entry.getName().equals(reportPath)) {
                String name = entry.getName();
                if (!cache.containsKey(name)) {
                    long size = entry.getSize();
                    if (size > 0 && size <= MAX_MEMBER_BYTES && size <= remaining) {
                        remaining -= size;
                        cache.put(name, fingerprint(zip, entry));
                    } else {
                        cache.put(name, Optional.empty());
                    }
                }
                fingerprint = cache.get(name).orElse(null);
            }
            if (fingerprint == null) {
                unavailable++;
                continue;
            }
            String reported = reportedHash(record.mediaSha256());
            if (reported != null && !reported.equals(fingerprint.sha256())) mismatches++;
            verified.put(record.sourceRecordRef(), fingerprint);
        }
        if (unavailable > 0) notes.add(unavailable + " media record(s) had no readable attachment within archive verification limits.");
        if (mismatches > 0) notes.add(mismatches + " reported media SHA-256 value(s) differed from the archive bytes. Computed values were used.");
        return new MediaFingerprints(verified);
    }

    private static ZipEntry locate(Map<String, ZipEntry> entries, Set<String> ambiguous, String directory, String path) {
        // A root-relative or report-relative reference must resolve unambiguously.
        Set<String> paths = new LinkedHashSet<>();
        paths.add(path);
        paths.add(directory + path);
        if (!path.contains("/")) {
            paths.add("media/" + path);
            paths.add(directory + "media/" + path);
        }
        List<String> found = paths.stream().filter(entries::containsKey).toList();
        return found.size() == 1 && !ambiguous.contains(found.getFirst()) ? entries.get(found.getFirst()) : null;
    }

    private static String relativePath(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String path = raw.strip().replace('\\', '/');
        if (path.startsWith("./")) path = path.substring(2);
        if (path.startsWith("/") || path.contains(":") || path.contains("\0")
                || Arrays.asList(path.split("/")).contains("..")) return null;
        return path;
    }

    private static Optional<Fingerprint> fingerprint(ZipFile zip, ZipEntry entry) {
        try (var input = new UFDRParser.LimitedInputStream(zip.getInputStream(entry), entry.getSize())) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[32 * 1024];
            long count = 0;
            int length;
            while ((length = input.read(buffer)) != -1) {
                digest.update(buffer, 0, length);
                count += length;
            }
            return count == entry.getSize()
                    ? Optional.of(new Fingerprint(HexFormat.of().formatHex(digest.digest()), true)) : Optional.empty();
        } catch (IOException ex) {
            return Optional.empty();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private static String reportedHash(String hash) {
        if (hash == null) return null;
        String candidate = hash.trim().toLowerCase(Locale.ROOT);
        return candidate.matches("[a-f0-9]{64}") ? candidate : null;
    }
}
