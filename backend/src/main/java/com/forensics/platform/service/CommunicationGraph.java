package com.forensics.platform.service;

import com.forensics.platform.dto.CommunicationDtos.Edge;
import com.forensics.platform.dto.CommunicationDtos.Graph;
import com.forensics.platform.dto.CommunicationDtos.Node;
import com.forensics.platform.dto.CommunicationDtos.SharedContact;
import com.forensics.platform.repository.CommunicationRepository.GraphRecord;
import com.forensics.platform.service.CorrelationEngine.Identifier;

import java.time.Instant;
import java.util.*;

/** Case correlation graph projected onto communication evidence. */
final class CommunicationGraph {
    private static final int EVIDENCE_LIMIT = 100;

    private CommunicationGraph() {}

    static Graph build(List<GraphRecord> records, int limit, boolean truncated) {
        Map<String, Vertex> nodes = new TreeMap<>();
        Map<EdgeKey, Link> edges = new LinkedHashMap<>();
        for (GraphRecord record : records) {
            String deviceKey = "device:" + record.deviceId();
            nodes.computeIfAbsent(deviceKey, id -> new Vertex(id, deviceLabel(record), "DEVICE")).add(record);
            Identifier sender = CorrelationEngine.communicationIdentifier(record.sender(), true);
            Identifier receiver = CorrelationEngine.communicationIdentifier(record.receiver(), true);
            Identifier contact = CorrelationEngine.communicationIdentifier(record.contact(), true);
            Set<String> observed = new LinkedHashSet<>();
            for (Identifier id : new Identifier[]{sender, receiver, contact}) {
                if (id == null || !observed.add(id.key())) {
                    continue;
                }
                nodes.computeIfAbsent(id.key(), key -> new Vertex(key, id.raw(), id.type())).add(record);
                edge(edges, deviceKey, id.key(), "OBSERVED_ON_DEVICE", record);
            }
            if (sender != null && receiver != null && !sender.key().equals(receiver.key())) {
                edge(edges, sender.key(), receiver.key(), "COMMUNICATION_RECORD", record);
            }
        }

        List<Vertex> selected = nodes.values().stream()
                .sorted(Comparator.comparing((Vertex n) -> !"DEVICE".equals(n.type))
                        .thenComparingInt(n -> -n.count).thenComparing(n -> n.id))
                .limit(limit).toList();
        Map<String, Integer> positions = new HashMap<>();
        List<Map<Integer, Integer>> adjacent = new ArrayList<>();
        for (Vertex node : selected) {
            positions.put(node.id, positions.size());
            adjacent.add(new TreeMap<>());
        }
        List<Edge> resultEdges = new ArrayList<>();
        for (var entry : edges.entrySet()) {
            EdgeKey key = entry.getKey();
            Integer source = positions.get(key.source());
            Integer target = positions.get(key.target());
            if (source == null || target == null) {
                continue;
            }
            Link link = entry.getValue();
            adjacent.get(source).merge(target, link.count, Integer::sum);
            adjacent.get(target).merge(source, link.count, Integer::sum);
            resultEdges.add(new Edge("edge:" + source + ":" + target, key.source(), key.target(), link.count,
                    key.type(), List.copyOf(link.types), link.duration, link.first, link.last, List.copyOf(link.evidenceIds)));
        }

        int[] groups = communities(adjacent);
        double[] centrality = betweenness(adjacent);
        var output = new ArrayList<Node>();
        for (int i = 0; i < selected.size(); i++) {
            Vertex node = selected.get(i);
            double degree = selected.size() <= 1 ? 0 : (double) adjacent.get(i).size() / (selected.size() - 1);
            output.add(new Node(node.id, node.label, node.type, degree, centrality[i], groups[i],
                    List.copyOf(node.evidenceIds)));
        }
        List<SharedContact> shared = selected.stream().filter(node -> !node.type.equals("DEVICE") && node.devices.size() > 1)
                .map(node -> new SharedContact(node.label, List.copyOf(node.devices), List.copyOf(node.evidenceIds))).toList();
        return new Graph(output, resultEdges, truncated || selected.size() < nodes.size(), shared,
                "The graph summarizes recorded participants and identifiers observed on each device. "
                        + "Shared identifiers and centrality provide investigative leads. Verify interpretations against the cited records.");
    }

    private static void edge(Map<EdgeKey, Link> edges, String a, String b, String type, GraphRecord record) {
        EdgeKey key = a.compareTo(b) < 0 ? new EdgeKey(a, b, type) : new EdgeKey(b, a, type);
        edges.computeIfAbsent(key, ignored -> new Link()).add(record);
    }

    private static String deviceLabel(GraphRecord record) {
        return record.deviceName() == null || record.deviceName().isBlank()
                ? "Device #" + record.deviceId() : record.deviceName();
    }

    private record EdgeKey(String source, String target, String type) {}

    private static final class Vertex {
        private final String id;
        private final String label;
        private final String type;
        private final Set<Long> devices = new TreeSet<>();
        private final Set<Long> evidenceIds = new LinkedHashSet<>();
        private int count;

        private Vertex(String id, String label, String type) {
            this.id = id;
            this.label = label;
            this.type = type;
        }

        private void add(GraphRecord record) {
            count++;
            devices.add(record.deviceId());
            if (evidenceIds.size() < EVIDENCE_LIMIT) {
                evidenceIds.add(record.evidenceId());
            }
        }
    }

    private static final class Link {
        private final Set<Long> evidenceIds = new LinkedHashSet<>();
        private final Set<String> types = new TreeSet<>();
        private int count;
        private long duration;
        private Instant first;
        private Instant last;

        private void add(GraphRecord record) {
            count++;
            types.add(record.type());
            if (evidenceIds.size() < EVIDENCE_LIMIT) {
                evidenceIds.add(record.evidenceId());
            }
            if (record.durationSeconds() != null) {
                duration += record.durationSeconds();
            }
            Instant timestamp = record.timestamp();
            if (timestamp != null) {
                first = first == null || timestamp.isBefore(first) ? timestamp : first;
                last = last == null || timestamp.isAfter(last) ? timestamp : last;
            }
        }
    }

    /** Weighted label propagation in stable vertex order. Keep the current label on ties where possible. */
    private static int[] communities(List<Map<Integer, Integer>> graph) {
        int[] community = new int[graph.size()];
        Arrays.setAll(community, i -> i);
        for (int pass = 0; pass < 30; pass++) {
            boolean changed = false;
            for (int i = 0; i < graph.size(); i++) {
                Map<Integer, Integer> weights = new TreeMap<>();
                for (var neighbor : graph.get(i).entrySet()) {
                    weights.merge(community[neighbor.getKey()], neighbor.getValue(), Integer::sum);
                }
                int best = community[i];
                int weight = weights.getOrDefault(best, 0);
                for (var candidate : weights.entrySet()) {
                    if (candidate.getValue() > weight) {
                        best = candidate.getKey();
                        weight = candidate.getValue();
                    }
                }
                if (best != community[i]) {
                    community[i] = best;
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        return community;
    }

    /** Brandes all-sources betweenness for an undirected graph with unweighted shortest paths. */
    private static double[] betweenness(List<Map<Integer, Integer>> graph) {
        int size = graph.size();
        double[] scores = new double[size];
        if (size < 3) {
            return scores;
        }
        for (int source = 0; source < size; source++) {
            List<List<Integer>> predecessors = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                predecessors.add(new ArrayList<>());
            }
            int[] depth = new int[size];
            Arrays.fill(depth, -1);
            depth[source] = 0;
            double[] paths = new double[size];
            paths[source] = 1;
            int[] visit = new int[size];
            visit[0] = source;
            int count = 1;
            for (int index = 0; index < count; index++) {
                int from = visit[index];
                for (int to : graph.get(from).keySet()) {
                    if (depth[to] < 0) {
                        depth[to] = depth[from] + 1;
                        visit[count++] = to;
                    }
                    if (depth[to] == depth[from] + 1) {
                        paths[to] += paths[from];
                        predecessors.get(to).add(from);
                    }
                }
            }
            double[] dependency = new double[size];
            for (int index = count - 1; index >= 0; index--) {
                int current = visit[index];
                for (int prior : predecessors.get(current)) {
                    dependency[prior] += paths[prior] / paths[current] * (1 + dependency[current]);
                }
                if (current != source) {
                    scores[current] += dependency[current];
                }
            }
        }
        double denominator = (size - 1.0) * (size - 2.0);
        return Arrays.stream(scores).map(score -> score / denominator).toArray();
    }
}

