package com.forensics.platform.service;

import com.forensics.platform.dto.CommunicationDtos.AnalysisRecord;
import com.forensics.platform.dto.CommunicationDtos.Behavior;
import com.forensics.platform.dto.CommunicationDtos.BehavioralFinding;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

final class CommunicationBehavior {
    private static final int MAX_EVIDENCE = 20;

    private CommunicationBehavior() {}

    static Behavior compare(List<AnalysisRecord> records, Instant baselineStart, Instant recentStart, Instant end) {
        if (baselineStart == null) {
            return new Behavior(false, null, null, null, List.of());
        }
        double requestedBaselineDays = days(baselineStart, recentStart);
        double recentDays = days(recentStart, end);
        if (requestedBaselineDays < 3 || recentDays < 0.5) {
            return new Behavior(false, baselineStart, recentStart, end, List.of());
        }
        Map<Long, List<AnalysisRecord>> devices = records.stream()
                .collect(Collectors.groupingBy(AnalysisRecord::deviceId, TreeMap::new, Collectors.toList()));
        List<BehavioralFinding> findings = new ArrayList<>();
        boolean sufficientData = false;
        for (var entry : devices.entrySet()) {
            long device = entry.getKey();
            List<AnalysisRecord> baseline = entry.getValue().stream().filter(r -> r.timestamp().isBefore(recentStart)).toList();
            if (baseline.size() < 5 ||
                    baseline.stream().map(r -> r.timestamp().atOffset(ZoneOffset.UTC).toLocalDate()).distinct().count() < 3) {
                continue;
            }
            Instant firstBaselineDay = baseline.stream().map(AnalysisRecord::timestamp).min(Comparator.naturalOrder())
                    .orElseThrow().truncatedTo(ChronoUnit.DAYS);
            double baselineDays = days(firstBaselineDay.isAfter(baselineStart) ? firstBaselineDay : baselineStart, recentStart);
            if (baselineDays < 3) {
                continue;
            }
            sufficientData = true;
            List<AnalysisRecord> recent = entry.getValue().stream().filter(r -> !r.timestamp().isBefore(recentStart)).toList();
            double baselineRate = baseline.size() / baselineDays;
            double recentRate = recent.size() / recentDays;
            if (recentRate >= 2 * baselineRate && recentRate - baselineRate >= 1) {
                add(findings, device, "ACTIVITY_INCREASE", "Communication records per day increased against the baseline.",
                        recentRate, baselineRate, recent);
            }
            if (recentRate <= 0.5 * baselineRate && baselineRate - recentRate >= 0.5) {
                add(findings, device, "ACTIVITY_DECREASE",
                        "Fewer communication records per day appear in the recent evidence. Check device and acquisition coverage.",
                        recentRate, baselineRate, recent.isEmpty() ? baseline : recent);
            }
            compareContacts(findings, device, baseline, recent, recentStart, baselineDays);
            compareMix(findings, device, baseline, recent);
            compareCallDuration(findings, device, baseline, recent);
            analyzeTiming(findings, device, baseline, recent);
            analyzeSequences(findings, device, baseline, recent, baselineDays, recentDays);
        }
        return new Behavior(sufficientData, baselineStart, recentStart, end, List.copyOf(findings));
    }

    private static void compareContacts(List<BehavioralFinding> findings, long device, List<AnalysisRecord> baseline,
                                        List<AnalysisRecord> recent, Instant recentStart, double baselineDays) {
        var baselineContacts = group(baseline, AnalysisRecord::contact);
        Instant inactivityStart = recentStart.minus(Math.min(7, Math.max(1, (long) baselineDays / 2)), ChronoUnit.DAYS);
        int emitted = 0;
        for (var contact : group(recent, AnalysisRecord::contact).entrySet()) {
            List<AnalysisRecord> prior = baselineContacts.get(contact.getKey());
            if (prior == null) {
                add(findings, device, "NEW_CONTACT", "Identifier " + contact.getKey() + " first appears in the recent comparison window.",
                        contact.getValue().size(), 0, contact.getValue());
                emitted++;
            } else if (prior.stream().noneMatch(row -> !row.timestamp().isBefore(inactivityStart))) {
                add(findings, device, "REACTIVATED_CONTACT", "Identifier " + contact.getKey() + " appears again after a period with no sourced activity.",
                        contact.getValue().size(), 0, contact.getValue());
                emitted++;
            }
            if (emitted >= 20) {
                break;
            }
        }
    }

    private static void compareMix(List<BehavioralFinding> findings, long device, List<AnalysisRecord> baseline,
                                   List<AnalysisRecord> recent) {
        var oldKnown = baseline.stream().filter(CommunicationBehavior::hasKnownDirection).toList();
        var newKnown = recent.stream().filter(CommunicationBehavior::hasKnownDirection).toList();
        if (oldKnown.size() >= 5 && newKnown.size() >= 5) {
            double oldShare = incomingShare(oldKnown);
            double newShare = incomingShare(newKnown);
            if (Math.abs(oldShare - newShare) >= 0.25) {
                add(findings, device, "DIRECTION_SHIFT", "The share of incoming communications changed by at least 25 percentage points.",
                        newShare * 100, oldShare * 100, newKnown);
            }
        }
        if (baseline.size() < 10 || recent.size() < 5) {
            return;
        }
        var before = group(baseline, AnalysisRecord::application);
        var after = group(recent, AnalysisRecord::application);
        Set<String> apps = new TreeSet<>(before.keySet());
        apps.addAll(after.keySet());
        apps.remove("UNKNOWN");
        for (String app : apps) {
            var rows = after.getOrDefault(app, List.of());
            var prior = before.getOrDefault(app, List.of());
            double oldShare = (double) prior.size() / baseline.size();
            double newShare = (double) rows.size() / recent.size();
            if (Math.abs(oldShare - newShare) >= 0.25) {
                add(findings, device, "APPLICATION_SHIFT", app + " changed by at least 25 percentage points as a share of communication.",
                        newShare * 100, oldShare * 100, rows.isEmpty() ? prior : rows);
            }
        }
    }

    private static void compareCallDuration(List<BehavioralFinding> findings, long device,
                                            List<AnalysisRecord> baseline, List<AnalysisRecord> recent) {
        var durations = baseline.stream().filter(CommunicationBehavior::hasDuration)
                .mapToDouble(AnalysisRecord::durationSeconds).sorted().toArray();
        if (durations.length < 5) {
            return;
        }
        double center = median(durations);
        double deviation = median(Arrays.stream(durations).map(value -> Math.abs(value - center)).sorted().toArray());
        double threshold = Math.max(30, 3 * 1.4826 * deviation);
        recent.stream().filter(row -> hasDuration(row) && Math.abs(row.durationSeconds() - center) > threshold)
                .sorted(Comparator.comparingDouble((AnalysisRecord row) -> Math.abs(row.durationSeconds() - center)).reversed())
                .limit(10)
                .forEach(row -> add(findings, device, "UNUSUAL_CALL_DURATION",
                        "Call duration in seconds is outside the typical range for this device's baseline.",
                        row.durationSeconds(), center, List.of(row)));
    }

    private static void analyzeTiming(List<BehavioralFinding> findings, long device,
                                      List<AnalysisRecord> baseline, List<AnalysisRecord> recent) {
        if (recent.size() < 5) {
            return;
        }
        analyzePeak(findings, device, baseline, recent, "ACTIVE_HOUR",
                row -> row.timestamp().atOffset(ZoneOffset.UTC).getHour(),
                "Most active UTC hour in the recent period");
        analyzePeak(findings, device, baseline, recent, "ACTIVE_WEEKDAY",
                row -> row.timestamp().atOffset(ZoneOffset.UTC).getDayOfWeek().getValue(),
                "Most active weekday in UTC (1 = Monday)");
    }

    private static void analyzePeak(List<BehavioralFinding> findings, long device, List<AnalysisRecord> baseline,
                                    List<AnalysisRecord> recent, String kind, Function<AnalysisRecord, Integer> grouping,
                                    String description) {
        var groups = recent.stream().collect(Collectors.groupingBy(grouping, TreeMap::new, Collectors.toList()));
        var peak = groups.entrySet().stream().max(Comparator.comparingInt(e -> e.getValue().size())).orElseThrow();
        double recentShare = 100.0 * peak.getValue().size() / recent.size();
        double baselineShare = 100.0 * baseline.stream().filter(row -> grouping.apply(row).equals(peak.getKey())).count()
                / baseline.size();
        add(findings, device, kind, description + " is " + peak.getKey() + ". Values are shares of all records in each period.",
                recentShare, baselineShare, peak.getValue());
    }

    private record Sequence(String first, String next) {}

    private static void analyzeSequences(List<BehavioralFinding> findings, long device, List<AnalysisRecord> baseline,
                                         List<AnalysisRecord> recent, double baselineDays, double recentDays) {
        var prior = sequences(baseline);
        sequences(recent).entrySet().stream().filter(entry -> entry.getValue().size() >= 3)
                .sorted(Comparator.<Map.Entry<Sequence, List<AnalysisRecord>>>comparingInt(entry -> entry.getValue().size()).reversed()
                        .thenComparing(entry -> entry.getKey().first()).thenComparing(entry -> entry.getKey().next()))
                .limit(10).forEach(entry -> {
                    Sequence sequence = entry.getKey();
                    double expected = prior.getOrDefault(sequence, List.of()).size() * recentDays / baselineDays;
                    add(findings, device, "REPEATED_SEQUENCE", "Successive communications with identifiers "
                                    + sequence.first() + " then " + sequence.next() + " recur within one-hour intervals.",
                            entry.getValue().size(), expected, entry.getValue());
                });
    }

    private static Map<Sequence, List<AnalysisRecord>> sequences(List<AnalysisRecord> records) {
        var chronological = records.stream().sorted(Comparator.comparing(AnalysisRecord::timestamp)
                .thenComparingLong(AnalysisRecord::evidenceId)).toList();
        Map<Sequence, List<AnalysisRecord>> sequences = new LinkedHashMap<>();
        for (int i = 1; i < chronological.size(); i++) {
            AnalysisRecord prior = chronological.get(i - 1);
            AnalysisRecord next = chronological.get(i);
            if (prior.contact() != null && next.contact() != null && !prior.timestamp().equals(next.timestamp())
                    && Duration.between(prior.timestamp(), next.timestamp()).compareTo(Duration.ofHours(1)) <= 0) {
                sequences.computeIfAbsent(new Sequence(prior.contact(), next.contact()), ignored -> new ArrayList<>()).add(next);
            }
        }
        return sequences;
    }

    private static void add(List<BehavioralFinding> values, long device, String type, String description,
                            double observed, double expected, List<AnalysisRecord> rows) {
        values.add(new BehavioralFinding(type, device, description, observed, expected,
                rows.stream().map(AnalysisRecord::evidenceId).distinct().limit(MAX_EVIDENCE).toList()));
    }

    private static Map<String, List<AnalysisRecord>> group(List<AnalysisRecord> rows, Function<AnalysisRecord, String> key) {
        return rows.stream().filter(row -> key.apply(row) != null)
                .collect(Collectors.groupingBy(key, TreeMap::new, Collectors.toList()));
    }

    private static boolean hasKnownDirection(AnalysisRecord record) {
        return "INCOMING".equals(record.direction()) || "OUTGOING".equals(record.direction());
    }

    private static double incomingShare(List<AnalysisRecord> records) {
        return (double) records.stream().filter(row -> "INCOMING".equals(row.direction())).count() / records.size();
    }

    private static boolean hasDuration(AnalysisRecord row) {
        return "CALL".equals(row.type()) && row.durationSeconds() != null && !"MISSED".equals(row.direction());
    }

    private static double median(double[] values) {
        int half = values.length / 2;
        return values.length % 2 == 0 ? (values[half - 1] + values[half]) / 2 : values[half];
    }

    private static double days(Instant from, Instant to) {
        return Duration.between(from, to).toSeconds() / 86_400.0;
    }
}

