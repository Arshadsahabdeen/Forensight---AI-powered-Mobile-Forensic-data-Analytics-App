package com.forensics.platform.ufdr;

import org.w3c.dom.Element;

import java.util.*;

import static com.forensics.platform.ufdr.EvidenceExtractor.localName;

/** Reads common Physical Analyzer report.xml structures into the standard evidence pipeline. */
final class CellebriteReport {
    private static final Map<String, String> MODEL_TYPES = Map.ofEntries(
            Map.entry("sms", "SMS"), Map.entry("instantmessage", "CHAT"), Map.entry("call", "CALL"),
            Map.entry("email", "EMAIL"), Map.entry("useraccount", "ACCOUNT"), Map.entry("location", "LOCATION"),
            Map.entry("wificonnection", "WIFI_LOCATION"), Map.entry("urlhistory", "BROWSER_HISTORY"));
    private static final Set<String> IMAGES = Set.of("jpg", "jpeg", "png", "heic", "heif", "gif", "webp", "bmp", "tif", "tiff");
    private static final Set<String> VIDEOS = Set.of("mp4", "mov", "m4v", "avi", "3gp", "mkv", "webm", "mpeg", "mpg");

    private CellebriteReport() {}

    static boolean isReport(Element root) {
        return "project".equals(localName(root)) && (root.getAttribute("xmlns").toLowerCase(Locale.ROOT).contains("cellebrite")
                || children(root).stream().anyMatch(child -> Set.of("decodeddata", "extractiondata").contains(localName(child))));
    }

    static EvidenceExtractor.ExtractionResult extract(Element root) {
        List<EvidenceExtractor.ExtractedRecord> records = new ArrayList<>();
        Map<String, String> device = new HashMap<>();
        walk(root, "/" + root.getNodeName(), null, records, device);
        var info = new EvidenceExtractor.DeviceInfo(value(device, "manufacturer", "devicemanufacturer", "vendor"),
                value(device, "brand", "manufacturer", "devicemanufacturer", "vendor"),
                value(device, "model", "devicemodel", "modelname", "producttype"), value(device, "imei", "imei1"),
                value(device, "serialnumber", "serial"), value(device, "operatingsystem", "os", "platform"),
                value(device, "osversion", "operatingsystemversion", "softwareversion"),
                value(device, "devicename", "phonename", "friendlyname"));
        List<String> warnings = records.isEmpty()
                ? List.of("No supported Physical Analyzer artifact records were found. Check the source report and export selection.")
                : List.of();
        return new EvidenceExtractor.ExtractionResult(root.getNodeName(), info, records, warnings);
    }

    private static void walk(Element parent, String path, EvidenceExtractor.Conversation chat,
                             List<EvidenceExtractor.ExtractedRecord> records, Map<String, String> device) {
        if ("metadata".equals(localName(parent)) && "deviceinfo".equals(key(parent.getAttribute("section")))) {
            for (Element item : children(parent)) {
                String data = text(item);
                if (data != null) device.putIfAbsent(key(item.getAttribute("name")), data);
            }
            return;
        }
        Map<String, Integer> siblings = new HashMap<>();
        for (Element node : children(parent)) {
            String tag = localName(node);
            String ref = path + "/" + node.getNodeName() + "[" + siblings.merge(node.getNodeName(), 1, Integer::sum) + "]";
            var conversation = chat;
            if ("model".equals(tag)) {
                String type = key(node.getAttribute("type"));
                Map<String, Element> fields = fields(node);
                if ("chat".equals(type)) {
                    conversation = new EvidenceExtractor.Conversation(field(fields, "source", "sourceapplication", "platform"),
                            field(fields, "serviceidentifier"));
                } else if ("contact".equals(type)) {
                    addContacts(node, fields, ref, records);
                } else if (MODEL_TYPES.containsKey(type)) {
                    addModel(node, fields, MODEL_TYPES.get(type), ref, chat, records);
                }
            } else if ("file".equals(tag)) {
                addMedia(node, ref, records);
            }
            walk(node, ref, conversation, records, device);
        }
    }

    private static void addModel(Element source, Map<String, Element> fields, String type, String ref,
                                 EvidenceExtractor.Conversation chat, List<EvidenceExtractor.ExtractedRecord> records) {
        Element record = source.getOwnerDocument().createElement("artifact");
        set(record, "sender", first(party(fields.get("from")), field(fields, "sender", "from", "username", "bssid")));
        set(record, "receiver", first(party(fields.get("to")), field(fields, "to", "recipient")));
        set(record, "timestamp", field(fields, "timestamp", "datetime", "time", "starttime"));
        set(record, "application", field(fields, "sourceapplication", "source", "platform", "service"));
        set(record, "groupId", field(fields, "groupidentifier", "serviceidentifier", "conversationid"));
        set(record, "body", field(fields, "body", "text", "message"));
        set(record, "title", field(fields, "subject", "title"));
        set(record, "direction", field(fields, "direction", "type"));
        set(record, "duration", field(fields, "duration"));
        set(record, "phone", field(fields, "phonenumber", "number"));
        if ("ACCOUNT".equals(type)) {
            set(record, "service", field(fields, "service", "source", "platform"));
            set(record, "username", field(fields, "username", "identifier", "useridentifier"));
            set(record, "email", field(fields, "email", "emailaddress"));
        }
        if ("WIFI_LOCATION".equals(type)) {
            set(record, "ssid", field(fields, "ssid", "name"));
            set(record, "bssid", field(fields, "bssid", "macaddress"));
        }
        if ("BROWSER_HISTORY".equals(type)) set(record, "url", field(fields, "url"));
        Map<String, Element> position = nestedFields(fields.get("position"));
        set(record, "latitude", first(field(fields, "latitude"), field(position, "latitude")));
        set(record, "longitude", first(field(fields, "longitude"), field(position, "longitude")));
        records.add(EvidenceExtractor.toRecord(record, type, ref, chat));
    }

    private static void addContacts(Element source, Map<String, Element> fields, String ref,
                                    List<EvidenceExtractor.ExtractedRecord> records) {
        String name = field(fields, "name", "displayname");
        Element entries = fields.get("entries");
        Set<String> phones = new LinkedHashSet<>();
        Set<String> emails = new LinkedHashSet<>();
        String phone = field(fields, "phonenumber", "number");
        String email = field(fields, "email", "emailaddress");
        if (phone != null) phones.add(phone);
        if (email != null) emails.add(email);
        if (entries != null) for (Element item : children(entries)) {
            String type = key(item.getAttribute("type"));
            String identifier = field(fields(item), "value", "number", "address");
            if (identifier == null) continue;
            if ("phonenumber".equals(type)) phones.add(identifier);
            if ("emailaddress".equals(type) || "email".equals(type)) emails.add(identifier);
        }
        int index = 0;
        for (String value : phones) addContact(source, ref + "/phone[" + ++index + "]", name, "phone", value, records);
        index = 0;
        for (String value : emails) addContact(source, ref + "/email[" + ++index + "]", name, "email", value, records);
        if (phones.isEmpty() && emails.isEmpty() && name != null) addContact(source, ref, name, "name", name, records);
    }

    private static void addContact(Element source, String ref, String name, String field, String value,
                                   List<EvidenceExtractor.ExtractedRecord> records) {
        Element record = source.getOwnerDocument().createElement("artifact");
        set(record, "name", name);
        set(record, field, value);
        records.add(EvidenceExtractor.toRecord(record, "CONTACT", ref, null));
    }

    private static void addMedia(Element source, String ref, List<EvidenceExtractor.ExtractedRecord> records) {
        String name = first(source.getAttribute("name"), source.getAttribute("path"));
        if (name == null) return;
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String type = IMAGES.contains(extension) ? "PHOTO" : VIDEOS.contains(extension) ? "VIDEO" : null;
        if (type == null) return;
        Element record = source.getOwnerDocument().createElement("artifact");
        set(record, "fileName", name);
        // Filesystem path and the archived copy's local path have different meanings.
        for (Element group : children(source)) {
            if (!"metadata".equals(localName(group))) continue;
            for (Element item : children(group)) {
                switch (key(item.getAttribute("name"))) {
                    case "localpath" -> set(record, "archivePath", text(item));
                    case "sha256", "sha256hash" -> set(record, "sha256", text(item));
                    default -> { }
                }
            }
        }
        records.add(EvidenceExtractor.toRecord(record, type, ref, null));
    }

    private static String party(Element field) {
        if (field == null) return null;
        List<Element> parties = children(field).stream().filter(child -> "model".equals(localName(child))).toList();
        return parties.size() == 1 ? field(fields(parties.getFirst()), "identifier", "phonenumber", "address") : null;
    }

    private static Map<String, Element> nestedFields(Element container) {
        if (container == null) return Map.of();
        for (Element child : children(container)) if ("model".equals(localName(child))) return fields(child);
        return Map.of();
    }

    private static Map<String, Element> fields(Element model) {
        Map<String, Element> result = new HashMap<>();
        for (Element child : children(model)) {
            if (child.hasAttribute("name")) result.putIfAbsent(key(child.getAttribute("name")), child);
        }
        return result;
    }

    private static String field(Map<String, Element> fields, String... names) {
        for (String name : names) {
            Element node = fields.get(name);
            if (node == null) continue;
            List<Element> children = children(node);
            if (children.isEmpty()) {
                String result = text(node);
                if (result != null) return result;
            }
            for (Element child : children) if ("value".equals(localName(child))) {
                String result = first(text(child), child.getAttribute("formattedTimestamp"));
                if (result != null) return result;
            }
        }
        return null;
    }

    private static String value(Map<String, String> map, String... names) {
        for (String name : names) if (map.containsKey(name)) return map.get(name);
        return null;
    }

    private static List<Element> children(Element node) {
        List<Element> result = new ArrayList<>();
        for (var child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) result.add(element);
        }
        return result;
    }

    private static String text(Element element) {
        String value = element.getTextContent().strip();
        return value.isBlank() ? null : value;
    }

    private static String first(String left, String right) {
        if (left != null && !left.isBlank()) return left;
        return right == null || right.isBlank() ? null : right;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static void set(Element record, String name, String value) {
        if (value != null && !value.isBlank()) {
            Element child = record.getOwnerDocument().createElement(name);
            child.setTextContent(value);
            record.appendChild(child);
        }
    }
}
