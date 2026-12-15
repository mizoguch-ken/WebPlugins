package ken.mizoguch.webviewer.office;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared Gson serialization and strict JSON extraction helpers for {@code office}.
 */
final class OfficeJson {

    static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    static final Gson GSON_COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    private OfficeJson() {
    }

    static JsonObject ok() {
        JsonObject obj = new JsonObject();
        obj.addProperty("ok", true);
        return obj;
    }

    static String toJson(JsonElement el) {
        return GSON.toJson(el);
    }

    static String toCompactJson(JsonElement el) {
        return GSON_COMPACT.toJson(el);
    }

    static String errorJson(String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("ok", false);
        obj.addProperty("error", (message != null && !message.isEmpty())
                ? message
                : OfficeI18n.get("office.error.unknown"));
        return GSON_COMPACT.toJson(obj);
    }

    static String errorJson(Throwable ex) {
        String msg = ((ex != null) && (ex.getMessage() != null) && !ex.getMessage().isEmpty())
                ? ex.getMessage()
                : ((ex != null) ? ex.getClass().getSimpleName() : OfficeI18n.get("office.error.unknown"));
        return errorJson(msg);
    }

    static JsonElement parse(String json, String context) {
        if ((json == null) || json.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.nonEmptyObject", context));
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (parsed == null) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.mustBeObject", context));
            }
            return parsed;
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.json.invalidJson", context, ex.getMessage()), ex);
        }
    }

    static JsonObject parseObject(String json, String context) {
        if ((json == null) || json.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.nonEmptyObject", context));
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if ((parsed == null) || !parsed.isJsonObject()) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.mustBeObject", context));
            }
            return parsed.getAsJsonObject();
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.json.invalidJson", context, ex.getMessage()), ex);
        }
    }

    static JsonObject parseOptionalObject(String json, String context) {
        if ((json == null) || json.trim().isEmpty()) {
            return new JsonObject();
        }
        return parseObject(json, context);
    }

    static JsonArray parseArray(String json, String context) {
        if ((json == null) || json.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.nonEmptyArray", context));
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if ((parsed == null) || !parsed.isJsonArray()) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.mustBeArray", context));
            }
            return parsed.getAsJsonArray();
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException(
                    OfficeI18n.get("office.json.invalidJson", context, ex.getMessage()), ex);
        }
    }

    static JsonElement parseCellValueInput(String valueJson, String context) {
        if (valueJson == null) {
            return JsonNull.INSTANCE;
        }
        String trimmed = valueJson.trim();
        if (trimmed.isEmpty()) {
            return new JsonPrimitive("");
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("\"")) {
            try {
                JsonElement parsed = JsonParser.parseString(trimmed);
                return (parsed != null) ? parsed : JsonNull.INSTANCE;
            } catch (JsonSyntaxException ex) {
                throw new IllegalArgumentException(
                        OfficeI18n.get("office.json.invalidJson", context, ex.getMessage()), ex);
            }
        }
        if ("null".equals(trimmed)) {
            return JsonNull.INSTANCE;
        }
        if ("true".equals(trimmed)) {
            return new JsonPrimitive(Boolean.TRUE);
        }
        if ("false".equals(trimmed)) {
            return new JsonPrimitive(Boolean.FALSE);
        }
        try {
            JsonElement parsed = JsonParser.parseString(trimmed);
            if ((parsed != null) && parsed.isJsonPrimitive()) {
                return parsed;
            }
        } catch (JsonSyntaxException ignored) {
            // Fall back to literal string when caller passed plain text (e.g. "Hello World" or "=SUM(A1:A3)").
        }
        return new JsonPrimitive(valueJson);
    }

    static String optString(JsonObject obj, String key) {
        return optString(obj, key, null);
    }

    static String optString(JsonObject obj, String key, String defaultValue) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return defaultValue;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldString", key));
        }
        return el.getAsString();
    }

    static String requireString(JsonObject obj, String key) {
        String val = optString(obj, key);
        if ((val == null) || val.trim().isEmpty()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldRequiredString", key));
        }
        return val;
    }

    static Integer optInt(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldInt", key));
        }
        try {
            double val = el.getAsDouble();
            if (!Double.isFinite(val) || (val != Math.rint(val))
                    || (val < Integer.MIN_VALUE) || (val > Integer.MAX_VALUE)) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldInt", key));
            }
            return Integer.valueOf((int) val);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldInt", key), ex);
        }
    }

    static int optInt(JsonObject obj, String key, int defaultValue) {
        Integer value = optInt(obj, key);
        return (value != null) ? value.intValue() : defaultValue;
    }

    static Long optLong(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldInt", key));
        }
        try {
            BigDecimal bd = el.getAsBigDecimal();
            return Long.valueOf(bd.longValueExact());
        } catch (ArithmeticException | NumberFormatException ex) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldInt", key), ex);
        }
    }

    static Double optDouble(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldFiniteNumber", key));
        }
        try {
            double val = el.getAsDouble();
            if (!Double.isFinite(val)) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldFiniteNumber", key));
            }
            return Double.valueOf(val);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldFiniteNumber", key), ex);
        }
    }

    static double optDouble(JsonObject obj, String key, double defaultValue) {
        Double val = optDouble(obj, key);
        return (val != null) ? val.doubleValue() : defaultValue;
    }

    static Boolean optBoolean(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldBoolean", key));
        }
        return Boolean.valueOf(el.getAsBoolean());
    }

    static boolean optBoolean(JsonObject obj, String key, boolean defaultValue) {
        Boolean value = optBoolean(obj, key);
        return (value != null) ? value.booleanValue() : defaultValue;
    }

    static JsonObject optObject(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonObject()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldObject", key));
        }
        return el.getAsJsonObject();
    }

    static JsonArray optArray(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonArray()) {
            throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldArray", key));
        }
        return el.getAsJsonArray();
    }

    static List<String> optStringList(JsonObject obj, String key) {
        JsonArray arr = optArray(obj, key);
        if (arr == null) {
            return null;
        }
        List<String> list = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if ((item == null) || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(OfficeI18n.get("office.json.fieldString", key + "[" + i + "]"));
            }
            list.add(item.getAsString());
        }
        return list;
    }

    static String truncate(String text, int maxChars) {
        if ((text == null) || (maxChars < 0) || (text.length() <= maxChars)) {
            return text;
        }
        int cut = maxChars;
        if ((cut > 0) && Character.isHighSurrogate(text.charAt(cut - 1))) {
            cut--;
        }
        return text.substring(0, cut);
    }
}
