package com.forensics.platform.ufdr;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Extracts evidence records from the platform's supported XML schema (see datasets/samples/README.md).
 *
 * <p>A record is an element whose name is a known record tag (sms, call, contact, ...), that has
 * child elements, and that is not nested inside another record. This prevents body-text elements
 * such as {@code <sms><message>text</message></sms>} from being mistaken for records, and keeps
 * nested fields (for example a photo's {@code <location>}) attached to their parent record.</p>
 *
 * <p>Field values are read only from leaf elements so container text is never concatenated.</p>
 */
public final class EvidenceExtractor {

    public record DeviceInfo(String manufacturer, String brand, String model, String imei,
                             String serialNumber, String operatingSystem, String osVersion, String deviceName) {
        public boolean isEmpty() {
            return manufacturer == null && brand == null && model == null && imei == null
                    && serialNumber == null && operatingSystem == null && osVersion == null && deviceName == null;
        }
    }

    public record ExtractedRecord(
            String artifactType,
            String title,
            String content,
            String source,
            String target,
            String phoneNumber,
            String contactName,
            String location,
            Double latitude,
            Double longitude,
            TimestampParser.ParsedTimestamp timestamp,
            String sourceRecordRef,
            String locationSource,
            Double locationAccuracyMeters,
            TimestampParser.ParsedTimestamp locationTimestamp,
            String applicationSource,
            String communicationDirection,
            Long callDurationSeconds,
            String communicationGroup,
            String mediaPath,
            String mediaSha256
    ) {}

    public record ExtractionResult(String rootElement, DeviceInfo device, List<ExtractedRecord> records, List<String> warnings) {}

    private static final Map<String, String> RECORD_TAGS = Map.ofEntries(
            Map.entry("sms", "SMS"),
            Map.entry("message", "SMS"),
            Map.entry("chat", "CHAT"),
            Map.entry("email", "EMAIL"),
            Map.entry("call", "CALL"),
            Map.entry("contact", "CONTACT"),
            Map.entry("location", "LOCATION"),
            Map.entry("wifi", "WIFI_LOCATION"),
            Map.entry("wifinetwork", "WIFI_LOCATION"),
            Map.entry("account", "ACCOUNT"),
            Map.entry("photo", "PHOTO"),
            Map.entry("video", "VIDEO"),
            Map.entry("browser", "BROWSER"),
            Map.entry("browserhistory", "BROWSER_HISTORY"),
            Map.entry("calllog", "CALL"),
            Map.entry("callrecord", "CALL"),
            Map.entry("smsmessage", "SMS"),
            Map.entry("instantmessage", "CHAT"),
            Map.entry("whatsappmessage", "CHAT"),
            Map.entry("telegrammessage", "CHAT"),
            Map.entry("emailmessage", "EMAIL"),
            Map.entry("navigation", "LOCATION"),
            Map.entry("navigationentry", "LOCATION"),
            Map.entry("maplocation", "LOCATION"),
            Map.entry("gpspoint", "LOCATION"),
            Map.entry("geotag", "LOCATION"),
            Map.entry("applicationlocation", "LOCATION")
    );

    public static final int MAX_FIELD_LENGTH = 20_000;

    private EvidenceExtractor() {
    }

    public static ExtractionResult extract(Document document) {
        Element root = document.getDocumentElement();
        List<ExtractedRecord> records = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        DeviceInfo device = extractDevice(root);
        if (CellebriteReport.isReport(root)) {
            return CellebriteReport.extract(root);
        }
        collect(root, "/" + root.getNodeName(), null, records);
        if (records.isEmpty()) {
            warnings.add("No supported evidence records were found in the XML document.");
        }
        return new ExtractionResult(root.getNodeName(), device, records, warnings);
    }

    private static DeviceInfo extractDevice(Element root) {
        Element device = firstChildElement(root, "device");
        if (device == null) {
            device = firstDescendant(root, "device");
        }
        if (device == null) {
            return new DeviceInfo(null, null, null, null, null, null, null, null);
        }
        return new DeviceInfo(
                leaf(device, "manufacturer"),
                leaf(device, "brand"),
                leaf(device, "model"),
                leaf(device, "imei"),
                leaf(device, "serialNumber", "serial"),
                leaf(device, "operatingSystem", "os", "platform"),
                leaf(device, "osVersion", "version"),
                leaf(device, "deviceName", "phoneName", "name")
        );
    }

    record Conversation(String application, String group) {}

    private static void collect(Element element, String path, Conversation conversation, List<ExtractedRecord> records) {
        Map<String, Integer> siblingCounts = new HashMap<>();
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (!(children.item(i) instanceof Element child)) continue;
            int index = siblingCounts.merge(child.getNodeName(), 1, Integer::sum);
            String reference = path + "/" + child.getNodeName() + "[" + index + "]";
            String tag = localName(child);
            String type = RECORD_TAGS.get(tag);
            boolean container = type != null && isRecordContainer(child, type);
            if (type != null && (hasChildElements(child) || child.hasAttributes()) && !container) {
                if (conversation != null && "message".equals(tag)) type = "CHAT";
                records.add(toRecord(child, type, reference, conversation));
            } else if (!"device".equals(tag)) {
                Conversation childConversation = conversation;
                if (container && "CHAT".equals(type)) {
                    childConversation = new Conversation(direct(child, "app", "application", "service"),
                            direct(child, "groupId", "groupIdentifier", "conversationId", "threadId", "chatId"));
                }
                collect(child, reference, childConversation, records);
            }
        }
    }

    static ExtractedRecord toRecord(Element element, String type, String reference, Conversation conversation) {
        String timestampText = field(element, "timestamp", "datetime", "eventTime", "time", "date", "sent", "created");
        String zone = field(element, "timezone", "tz", "utcOffset");
        TimestampParser.ParsedTimestamp timestamp = TimestampParser.parse(timestampText, zone);

        String sender = field(element, "sender", "from", "source", "senderId", "authorId");
        String receiver = field(element, "receiver", "recipient", "to", "target", "receiverId", "recipientId");
        String phone = field(element, "phone", "phoneNumber", "number", "telephone", "mobile", "contactNumber");
        String location = leaf(element, "address", "location", "place");
        Coordinates coords = coordinates(element);
        Double latitude = coords == null ? null : coords.latitude();
        Double longitude = coords == null ? null : coords.longitude();

        String gpsTime = coords == null ? null : coords.timestamp();
        if (coords != null && gpsTime == null) gpsTime = field(element, "locationTimestamp", "gpsTimestamp");
        TimestampParser.ParsedTimestamp locationTimestamp = gpsTime == null ? null
                : TimestampParser.parse(gpsTime, coords.timezone() == null ? zone : coords.timezone());

        String app = field(element, "app", "application", "service", "applicationSource", "packageName");
        if (app == null && conversation != null) app = conversation.application();
        if (app == null && "whatsappmessage".equals(localName(element))) {
            app = "WhatsApp";
        }
        if (app == null && "telegrammessage".equals(localName(element))) {
            app = "Telegram";
        }
        String direction = null;
        String group = null;
        Long durationSeconds = null;
        if ("CALL".equals(type) || "SMS".equals(type) || "CHAT".equals(type) || "EMAIL".equals(type)) {
            direction = field(element, "direction", "callDirection", "messageDirection");
            group = field(element, "groupId", "groupIdentifier", "conversationId", "threadId", "chatId");
            if (group == null && conversation != null) group = conversation.group();
        }

        String title;
        String content;
        String contactName;

        switch (type) {
            case "WIFI_LOCATION" -> {
                contactName = null;
                title = leaf(element, "ssid", "name");
                sender = leaf(element, "bssid", "macAddress");
                content = null;
            }
            case "ACCOUNT" -> {
                contactName = leaf(element, "displayName", "name");
                title = leaf(element, "service", "app", "platform");
                sender = leaf(element, "username", "accountId", "messagingId");
                receiver = leaf(element, "email");
                content = null;
            }
            case "CONTACT" -> {
                contactName = leaf(element, "name", "contactName", "displayName");
                title = contactName;
                content = leaf(element, "email", "note", "organization");
            }
            case "CALL" -> {
                contactName = leaf(element, "contactName", "contact");
                if (direction == null) {
                    direction = field(element, "type", "callType");
                }
                String duration = field(element, "duration", "durationSeconds", "callDuration");
                durationSeconds = durationSeconds(duration);
                title = callTitle(direction, duration);
                content = leaf(element, "note", "content");
            }
            case "PHOTO", "VIDEO" -> {
                contactName = null;
                title = leaf(element, "fileName", "filename", "name", "title", "path");
                content = leaf(element, "caption", "description", "content");
            }
            case "BROWSER", "BROWSER_HISTORY" -> {
                contactName = null;
                title = leaf(element, "title", "name");
                content = leaf(element, "url", "content", "value");
            }
            case "EMAIL" -> {
                contactName = leaf(element, "contactName", "contact");
                title = leaf(element, "subject", "title");
                content = leaf(element, "body", "message", "text", "content");
            }
            case "CHAT" -> {
                contactName = leaf(element, "contactName", "contact");
                title = app == null ? leaf(element, "title", "subject") : app + " message";
                content = leaf(element, "message", "text", "body", "content");
            }
            default -> {
                contactName = leaf(element, "contactName", "contact");
                title = leaf(element, "title", "subject");
                content = leaf(element, "message", "text", "body", "content", "value");
            }
        }

        return new ExtractedRecord(
                type,
                limit(title, 4000),
                limit(content, MAX_FIELD_LENGTH),
                limit(sender, 255),
                limit(receiver, 255),
                limit(phone, 255),
                limit(contactName, 255),
                limit(location, 255),
                latitude,
                longitude,
                timestamp,
                limit(reference, 255),
                coords == null ? null : limit(coords.source(), 120),
                coords == null ? null : coords.accuracy(),
                locationTimestamp,
                limit(app, 120),
                limit(direction, 40),
                durationSeconds,
                limit(group, 255),
                isMedia(type) ? field(element, "archivePath", "localPath", "path", "fileName", "name") : null,
                isMedia(type) ? field(element, "sha256", "hashSha256") : null
        );
    }

    static boolean isMedia(String type) {
        return "PHOTO".equals(type) || "VIDEO".equals(type);
    }

    static String localName(Element element) {
        String name = element.getLocalName() == null ? element.getNodeName() : element.getLocalName();
        return name.substring(name.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean isRecordContainer(Element element, String type) {
        if (!"CHAT".equals(type) && !"CALL".equals(type) && !"LOCATION".equals(type)) return false;
        String typeOfChild;
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element child) {
                typeOfChild = RECORD_TAGS.get(localName(child));
                if ((child.hasChildNodes() || child.hasAttributes()) && (type.equals(typeOfChild)
                        || ("CHAT".equals(type) && "SMS".equals(typeOfChild) && hasChildElements(child)))) {
                    // A simple location containing a GPS point is an artifact, not a record container.
                    if (!"LOCATION".equals(type) || "navigation".equals(localName(element))) return true;
                }
            }
        }
        return false;
    }

    private record Coordinates(double latitude, double longitude, String source, Double accuracy,
                               String timestamp, String timezone) {}

    private static Coordinates coordinates(Element parent) {
        Double latitude = parseDouble(direct(parent, "latitude", "lat", "gpsLatitude"));
        Double longitude = parseDouble(direct(parent, "longitude", "lon", "lng", "long", "gpsLongitude"));
        if (latitude != null && longitude != null && Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180) {
            String source = direct(parent, "locationSource", "coordinateSource", "provider", "gpsSource");
            Double accuracy = parseDouble(direct(parent, "accuracyMeters", "horizontalAccuracy", "positionAccuracy", "accuracy"));
            return new Coordinates(latitude, longitude, source, accuracy != null && accuracy >= 0 ? accuracy : null,
                    direct(parent, "locationTimestamp", "gpsTimestamp"), direct(parent, "locationTimezone", "gpsTimezone"));
        }
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element child) {
                Coordinates found = coordinates(child);
                if (found != null) {
                    String source = found.source() == null
                            ? direct(parent, "locationSource", "coordinateSource", "provider", "gpsSource") : found.source();
                    return new Coordinates(found.latitude(), found.longitude(), source, found.accuracy(),
                            found.timestamp() == null ? direct(child, "timestamp", "datetime", "time") : found.timestamp(),
                            found.timezone() == null ? direct(child, "timezone", "tz", "utcOffset") : found.timezone());
                }
            }
        }
        return null;
    }

    private static String field(Element element, String... names) {
        String value = leaf(element, names);
        return value == null ? direct(element, names) : value;
    }

    private static String direct(Element element, String... names) {
        for (String name : names) {
            for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element child && name.equalsIgnoreCase(localName(child)) && !hasChildElements(child)
                        && !child.getTextContent().isBlank()) return child.getTextContent().trim();
            }
            for (int i = 0; i < element.getAttributes().getLength(); i++) {
                Node attribute = element.getAttributes().item(i);
                if (name.equalsIgnoreCase(attribute.getNodeName()) && !attribute.getNodeValue().isBlank()) {
                    return attribute.getNodeValue().trim();
                }
            }
        }
        return null;
    }

    private static Long durationSeconds(String value) {
        if (value == null) return null;
        try {
            if (value.matches("[0-9]+")) return boundedDuration(Long.parseLong(value));
            if (value.matches("[0-9]{1,6}:[0-5][0-9](:[0-5][0-9])?")) {
                long seconds = 0;
                for (String part : value.split(":")) seconds = seconds * 60 + Long.parseLong(part);
                return boundedDuration(seconds);
            }
            if (value.startsWith("PT")) {
                java.time.Duration duration = java.time.Duration.parse(value);
                return duration.isNegative() ? null : boundedDuration(duration.getSeconds());
            }
        } catch (IllegalArgumentException | java.time.DateTimeException | ArithmeticException invalid) {
            return null;
        }
        return null;
    }

    private static Long boundedDuration(long seconds) {
        return seconds <= Integer.MAX_VALUE ? seconds : null;
    }

    private static String callTitle(String direction, String duration) {
        String label = direction == null ? "Call" : capitalize(direction) + " call";
        if (duration != null && duration.matches("\\d+")) {
            label += " (" + duration + " s)";
        }
        return label;
    }

    /**
     * First non-blank text of a leaf descendant whose name matches one of {@code names} (case-insensitive),
     * checking names in priority order.
     */
    private static String leaf(Element parent, String... names) {
        for (String name : names) {
            String value = findLeaf(parent, name.toLowerCase(Locale.ROOT));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String findLeaf(Element parent, String lowerName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (!(children.item(i) instanceof Element child)) {
                continue;
            }
            if (localName(child).equals(lowerName) && !hasChildElements(child)) {
                String text = child.getTextContent();
                if (text != null && !text.isBlank()) {
                    return text.trim().replaceAll("\\s+", " ");
                }
            }
        }
        // Nested fields (e.g. <photo><location><latitude>) are read after direct children.
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child && hasChildElements(child)) {
                String value = findLeaf(child, lowerName);
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    private static boolean hasChildElements(Element element) {
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element) {
                return true;
            }
        }
        return false;
    }

    private static Element firstChildElement(Element parent, String name) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child && child.getNodeName().equalsIgnoreCase(name)) {
                return child;
            }
        }
        return null;
    }

    private static Element firstDescendant(Element parent, String name) {
        NodeList nodes = parent.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element el && el.getNodeName().equalsIgnoreCase(name)) {
                return el;
            }
        }
        return null;
    }

    private static Double parseDouble(String value) {
        if (value == null) {
            return null;
        }
        try {
            double parsed = Double.parseDouble(value.trim());
            return Double.isFinite(parsed) ? parsed : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String capitalize(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    private static String limit(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
