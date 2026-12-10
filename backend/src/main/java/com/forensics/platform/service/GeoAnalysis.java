package com.forensics.platform.service;

import com.forensics.platform.dto.GeoDtos.Cluster;
import com.forensics.platform.dto.GeoDtos.CoOccurrence;
import com.forensics.platform.dto.GeoDtos.DeviceMovement;
import com.forensics.platform.dto.GeoDtos.Point;
import com.forensics.platform.dto.GeoDtos.Segment;
import com.forensics.platform.dto.GeoDtos.Visit;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

final class GeoAnalysis {
    private static final double EARTH_RADIUS_METERS = 6_371_008.8;
    private static final int NOISE = -1;
    private static final long MAX_CORRELATION_COMPARISONS = 4_000_000;
    private static final Comparator<Point> CHRONOLOGICAL =
            Comparator.comparing(Point::timestamp, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparingLong(Point::evidenceId);

    private GeoAnalysis() {}

    static List<DeviceMovement> movement(List<Point> points, int gapMinutes) {
        Duration gapThreshold = Duration.ofMinutes(gapMinutes);
        List<DeviceMovement> result = new ArrayList<>();
        for (List<Point> device : byDevice(points).values()) {
            List<Point> timed = device.stream().filter(GeoAnalysis::hasUsableTime).toList();
            if (timed.isEmpty()) {
                continue;
            }

            List<Segment> segments = new ArrayList<>();
            for (int index = 1; index < timed.size(); index++) {
                Point from = timed.get(index - 1);
                Point to = timed.get(index);
                Duration elapsed = Duration.between(from.timestamp(), to.timestamp());
                segments.add(new Segment(from.evidenceId(), to.evidenceId(), distance(from, to),
                        elapsed.toSeconds(), elapsed.compareTo(gapThreshold) > 0));
            }
            Point first = timed.getFirst();
            result.add(new DeviceMovement(first.deviceId(), first.deviceName(), segments.stream()
                    .mapToDouble(Segment::distanceMeters).sum(), first, timed.getLast(), timed, segments));
        }
        return result;
    }

    static List<Cluster> clusters(List<Point> points, double radiusMeters, int minObservations, int gapMinutes) {
        List<Cluster> result = new ArrayList<>();
        for (List<Point> device : byDevice(points).values()) {
            Map<Coordinates, List<Point>> observations = new LinkedHashMap<>();
            for (Point point : device) {
                observations.computeIfAbsent(Coordinates.of(point), ignored -> new ArrayList<>()).add(point);
            }

            SpatialGrid<List<Coordinates>> grid = new SpatialGrid<>(radiusMeters);
            SpatialGrid<Set<Coordinates>> unassigned = new SpatialGrid<>(radiusMeters);
            for (Coordinates coordinates : observations.keySet()) {
                grid.getOrCreate(coordinates, ArrayList::new).add(coordinates);
                unassigned.getOrCreate(coordinates, HashSet::new).add(coordinates);
            }
            Map<Coordinates, Integer> labels = new HashMap<>();
            List<ClusterVisit> clusters = new ArrayList<>();

            // Weighted DBSCAN: identical coordinates share one neighborhood, while every evidence
            // record still contributes an observation and retains its own evidence ID.
            for (Coordinates coordinates : observations.keySet()) {
                if (labels.containsKey(coordinates)) {
                    continue;
                }
                List<Coordinates> neighbors = neighbors(coordinates, grid, radiusMeters);
                if (countObservations(neighbors, observations) < minObservations) {
                    labels.put(coordinates, NOISE);
                    continue;
                }

                int label = clusters.size();
                clusters.add(new ClusterVisit());
                labels.put(coordinates, label);
                unassign(coordinates, unassigned);
                Deque<Coordinates> pending = new ArrayDeque<>();
                enqueueNeighbors(neighbors, labels, label, pending, unassigned);
                while (!pending.isEmpty()) {
                    Coordinates next = pending.removeFirst();
                    // A core point can only expand its cluster if it can reach an unassigned point.
                    boolean canExpand = unassigned.near(next).stream().flatMap(Set::stream)
                            .anyMatch(candidate -> distance(next, candidate) <= radiusMeters);
                    if (!canExpand) {
                        continue;
                    }
                    List<Coordinates> nearby = neighbors(next, grid, radiusMeters);
                    if (countObservations(nearby, observations) >= minObservations) {
                        enqueueNeighbors(nearby, labels, label, pending, unassigned);
                    }
                }
            }

            Point previous = null;
            Integer previousLabel = null;
            Duration maxGap = Duration.ofMinutes(gapMinutes);
            for (Point point : device) {
                Integer label = labels.get(Coordinates.of(point));
                ClusterVisit cluster = label == null || label == NOISE ? null : clusters.get(label);
                if (cluster != null) {
                    cluster.observations.add(point);
                }
                if (!hasUsableTime(point)) {
                    continue;
                }
                if (cluster != null) {
                    cluster.recordVisit(point, previous, label.equals(previousLabel), maxGap);
                }
                previous = point;
                previousLabel = label;
            }
            clusters.stream().map(ClusterVisit::response).forEach(result::add);
        }
        result.sort(Comparator.comparingInt(Cluster::observationCount).reversed().thenComparing(Cluster::id));
        return result;
    }

    private static void enqueueNeighbors(List<Coordinates> neighbors, Map<Coordinates, Integer> labels,
                                         int label, Deque<Coordinates> pending,
                                         SpatialGrid<Set<Coordinates>> unassigned) {
        for (Coordinates neighbor : neighbors) {
            Integer assigned = labels.putIfAbsent(neighbor, label);
            if (assigned == null || assigned == NOISE) {
                unassign(neighbor, unassigned);
            }
            if (assigned == null) {
                pending.addLast(neighbor);
            } else if (assigned == NOISE) {
                labels.put(neighbor, label);
            }
        }
    }

    private static void unassign(Coordinates coordinates, SpatialGrid<Set<Coordinates>> unassigned) {
        Set<Coordinates> cell = unassigned.get(coordinates);
        cell.remove(coordinates);
        if (cell.isEmpty()) {
            unassigned.remove(coordinates);
        }
    }

    private static List<Coordinates> neighbors(Coordinates anchor, SpatialGrid<List<Coordinates>> grid, double radius) {
        return grid.near(anchor).stream().flatMap(List::stream)
                .filter(neighbor -> distance(anchor, neighbor) <= radius).toList();
    }

    private static long countObservations(List<Coordinates> neighbors, Map<Coordinates, List<Point>> observations) {
        return neighbors.stream().mapToLong(coordinates -> observations.get(coordinates).size()).sum();
    }

    record CorrelationPage(List<CoOccurrence> items, long total, boolean truncated) {}

    static CorrelationPage coOccurrences(List<Point> points, double distanceMeters, int timeMinutes, long offset, int size) {
        List<Point> timed = points.stream().filter(GeoAnalysis::hasUsableTime).sorted(CHRONOLOGICAL).toList();
        List<CoOccurrence> items = new ArrayList<>();
        SpatialGrid<Map<Long, Deque<Point>>> grid = new SpatialGrid<>(distanceMeters);
        Deque<Point> active = new ArrayDeque<>();
        long comparisons = 0;
        long count = 0;

        for (Point point : timed) {
            Instant cutoff = point.timestamp().minus(Duration.ofMinutes(timeMinutes));
            while (!active.isEmpty() && active.getFirst().timestamp().isBefore(cutoff)) {
                Point expired = active.removeFirst();
                var cell = grid.get(Coordinates.of(expired));
                Deque<Point> device = cell.get(expired.deviceId());
                device.removeFirst();
                if (device.isEmpty()) {
                    cell.remove(expired.deviceId());
                }
                if (cell.isEmpty()) {
                    grid.remove(Coordinates.of(expired));
                }
            }

            Coordinates coordinates = Coordinates.of(point);
            for (var nearbyCell : grid.near(coordinates)) {
                for (var candidateDevice : nearbyCell.entrySet()) {
                    if (candidateDevice.getKey() == point.deviceId()) {
                        continue;
                    }
                    for (Point prior : candidateDevice.getValue()) {
                        if (++comparisons > MAX_CORRELATION_COMPARISONS) {
                            return new CorrelationPage(items, count, true);
                        }
                        double distance = distance(prior, point);
                        if (distance <= distanceMeters) {
                            if (count >= offset && items.size() < size) {
                                long elapsedSeconds = Duration.between(prior.timestamp(), point.timestamp()).toSeconds();
                                String explanation = "Observed coordinates fall within " + distanceMeters
                                        + " m and normalized timestamps within " + timeMinutes
                                        + " minutes. Potential investigative lead. "
                                        + "Check timestamp provenance and location accuracy for both observations.";
                                items.add(new CoOccurrence(prior, point, distance, elapsedSeconds, explanation));
                            }
                            count++;
                        }
                    }
                }
            }
            grid.getOrCreate(coordinates, LinkedHashMap::new)
                    .computeIfAbsent(point.deviceId(), ignored -> new ArrayDeque<>()).addLast(point);
            active.addLast(point);
        }
        return new CorrelationPage(items, count, false);
    }

    private static boolean hasUsableTime(Point point) {
        return point.timestamp() != null && !"DATE_ONLY".equals(point.timestampStatus())
                && !"UNPARSEABLE".equals(point.timestampStatus()) && !"MISSING".equals(point.timestampStatus());
    }

    private static Map<Long, List<Point>> byDevice(List<Point> points) {
        Map<Long, List<Point>> devices = new TreeMap<>();
        points.stream().sorted(CHRONOLOGICAL)
                .forEach(point -> devices.computeIfAbsent(point.deviceId(), ignored -> new ArrayList<>()).add(point));
        return devices;
    }

    private static double distance(Point from, Point to) {
        return distance(Coordinates.of(from), Coordinates.of(to));
    }

    private static double distance(Coordinates from, Coordinates to) {
        return distanceMeters(from.latitude(), from.longitude(), to.latitude(), to.longitude());
    }

    static double distanceMeters(double fromLat, double fromLon, double toLat, double toLon) {
        double a = Math.sin(Math.toRadians(toLat - fromLat) / 2);
        double b = Math.sin(Math.toRadians(toLon - fromLon) / 2);
        double haversine = a * a + Math.cos(Math.toRadians(fromLat))
                * Math.cos(Math.toRadians(toLat)) * b * b;
        return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(Math.clamp(haversine, 0, 1)));
    }

    private record Coordinates(double latitude, double longitude) {
        static Coordinates of(Point point) {
            return new Coordinates(point.latitude(), point.longitude());
        }

        Vector unitVector() {
            double lat = Math.toRadians(latitude);
            double lon = Math.toRadians(longitude);
            return new Vector(Math.cos(lat) * Math.cos(lon), Math.cos(lat) * Math.sin(lon), Math.sin(lat));
        }
    }

    private record Vector(double x, double y, double z) {}
    private record Cell(long x, long y, long z) {}

    // A sphere-projected grid has no antimeridian or polar discontinuities. Points within the
    // threshold have a chord distance no larger than the cell width, so only 27 cells can match.
    private static final class SpatialGrid<T> {
        private final double cellWidth;
        private final Map<Cell, T> values = new HashMap<>();

        SpatialGrid(double radiusMeters) {
            cellWidth = 2 * Math.sin(radiusMeters / (2 * EARTH_RADIUS_METERS)) + 1e-15;
        }

        private Cell cell(Coordinates coordinates) {
            Vector vector = coordinates.unitVector();
            return new Cell((long) Math.floor(vector.x() / cellWidth), (long) Math.floor(vector.y() / cellWidth),
                    (long) Math.floor(vector.z() / cellWidth));
        }

        T get(Coordinates coordinates) {
            return values.get(cell(coordinates));
        }

        T getOrCreate(Coordinates coordinates, Supplier<T> create) {
            return values.computeIfAbsent(cell(coordinates), ignored -> create.get());
        }

        void remove(Coordinates coordinates) {
            values.remove(cell(coordinates));
        }

        List<T> near(Coordinates coordinates) {
            Cell origin = cell(coordinates);
            List<T> neighbors = new ArrayList<>();
            for (long x = origin.x() - 1; x <= origin.x() + 1; x++) {
                for (long y = origin.y() - 1; y <= origin.y() + 1; y++) {
                    for (long z = origin.z() - 1; z <= origin.z() + 1; z++) {
                        T value = values.get(new Cell(x, y, z));
                        if (value != null) {
                            neighbors.add(value);
                        }
                    }
                }
            }
            return neighbors;
        }
    }

    private static final class ClusterVisit {
        private final List<Point> observations = new ArrayList<>();
        private final List<Visit> visits = new ArrayList<>();
        private Point visitStart;
        private Point visitEnd;

        void recordVisit(Point current, Point previous, boolean consecutive, Duration maxGap) {
            if (consecutive && previous != null) {
                Duration elapsed = Duration.between(previous.timestamp(), current.timestamp());
                if (elapsed.compareTo(maxGap) <= 0) {
                    visitEnd = current;
                    return;
                }
            }
            appendVisit();
            visitStart = current;
            visitEnd = current;
        }

        private void appendVisit() {
            if (visitStart != null) {
                long seconds = Duration.between(visitStart.timestamp(), visitEnd.timestamp()).toSeconds();
                visits.add(new Visit(visitStart.timestamp(), visitEnd.timestamp(), seconds,
                        visitStart.evidenceId(), visitEnd.evidenceId()));
            }
        }

        Cluster response() {
            appendVisit();
            Point first = observations.getFirst();
            List<Long> ids = observations.stream().map(Point::evidenceId).toList();

            double x = 0;
            double y = 0;
            double z = 0;
            for (Point point : observations) {
                Vector vector = Coordinates.of(point).unitVector();
                x += vector.x();
                y += vector.y();
                z += vector.z();
            }
            double latitude = Math.toDegrees(Math.atan2(z, Math.hypot(x, y)));
            double longitude = Math.toDegrees(Math.atan2(y, x));
            long firstId = ids.stream().mapToLong(v -> v).min().orElseThrow();
            long observedDwellSeconds = visits.stream().mapToLong(Visit::observedDwellSeconds).sum();
            Instant firstTimestamp = visits.isEmpty() ? null : visits.getFirst().firstTimestamp();
            Instant lastTimestamp = visits.isEmpty() ? null : visits.getLast().lastTimestamp();
            return new Cluster(first.deviceId() + "-" + firstId, first.deviceId(), first.deviceName(),
                    latitude, longitude, observations.size(), visits.size(), observedDwellSeconds,
                    firstTimestamp, lastTimestamp, ids, List.copyOf(visits));
        }
    }
}
