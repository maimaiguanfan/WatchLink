package io.github.watchlink.live;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds minimal in-memory upk packages (config.json + i18n + pages) for parser/scanner tests. */
final class UpkTestFixtures {
    private UpkTestFixtures() {}

    static final String GAME_CONFIG = """
            {"identifier":{"id":"536878737","url":"com.coloros.game.count.down.card","name":"@string:strings.appName"},
             "intent":{"action":["pantanal.intent.game.GAME_COUNTDOWN"],"domain":"game"}}
            """;

    static final String GAME_ZH = """
            {"strings":{"appName":"游戏倒计时"}}
            """;

    static final String GAME_PAGE = """
            {"expandedCard":{"title":{"value":"{{fluidTitle}}"},"subContent":{"value":"{{subContent}}"},
             "progress":{"percent":"{{currentProgress}}"}},
             "compactCard":{"capsuleTitle":{"value":"{{capsuleTitle}}"}}}
            """;

    /** Mirrors the real upk page layout: template -> card-template -> compact/expanded/leading/trailing/widget. */
    static final String REAL_PAGE = """
            {"template":[{"type":"card-template","attr":{},"children":[
              {"type":"compact","attr":{},"children":[
                {"type":"leading","attr":{},"children":[
                  {"type":"image","attr":{"src":"{{capsuleIcon}}"}},
                  {"type":"text","attr":{"value":"{{capsuleTitle}}"}}
                ]},
                {"type":"trailing","attr":{},"children":[
                  {"type":"text","attr":{"value":"{{capsuleStatus}}"}}
                ]}
              ]},
              {"type":"expanded","attr":{},"children":[
                {"type":"center","attr":{},"children":[
                  {"type":"text","attr":{"value":"{{fluidTitle}}"}},
                  {"type":"text","attr":{"value":"{{descriptionB}}"}},
                  {"type":"widget","attr":{"type":"progress","value":"{{progress}}"},"children":[
                    {"type":"text","attr":{"value":"{{percentValue}}"}},
                    {"type":"text","attr":{"value":"{{currentUnit}}"}}
                  ]}
                ]}
              ]}
            ]}],"data":{}}
            """;

    static byte[] realUpk() throws IOException {
        Map<String, String> extras = new LinkedHashMap<>();
        extras.put("i18n/zh-CN.json", GAME_ZH);
        extras.put("pages/index.json", REAL_PAGE);
        return upk(GAME_CONFIG, extras);
    }

    static byte[] upk(String configJson, Map<String, String> extras) throws IOException {
        return upk(configJson, extras, null);
    }

    static byte[] upk(String configJson, Map<String, String> extras, Map<String, byte[]> binaryExtras)
            throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            put(zip, "config.json", configJson);
            if (extras != null) {
                for (Map.Entry<String, String> entry : extras.entrySet()) {
                    put(zip, entry.getKey(), entry.getValue());
                }
            }
            if (binaryExtras != null) {
                for (Map.Entry<String, byte[]> entry : binaryExtras.entrySet()) {
                    zip.putNextEntry(new ZipEntry(entry.getKey()));
                    zip.write(entry.getValue());
                    zip.closeEntry();
                }
            }
        }
        return bytes.toByteArray();
    }

    static byte[] gameUpk() throws IOException {
        Map<String, String> extras = new LinkedHashMap<>();
        extras.put("i18n/zh-CN.json", GAME_ZH);
        extras.put("pages/index.json", GAME_PAGE);
        return upk(GAME_CONFIG, extras);
    }

    static byte[] simpleUpk(String serviceId, String name) throws IOException {
        String config = "{\"identifier\":{\"id\":\"" + serviceId + "\",\"url\":\"com.oplus.demo." + serviceId
                + "\",\"name\":\"" + name + "\"},\"intent\":{\"domain\":\"delivery\"}}";
        return upk(config, null);
    }

    private static void put(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
