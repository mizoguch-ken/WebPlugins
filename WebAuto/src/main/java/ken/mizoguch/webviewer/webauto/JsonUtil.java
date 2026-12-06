package ken.mizoguch.webviewer.webauto;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared JSON parsing, validation, and safe field extraction helpers for {@code webauto}.
 */
final class JsonUtil {

    static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    static final Gson GSON_COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    private JsonUtil() {
    }

    static JsonObject parseObject(String json, String context) {
        if ((json == null) || json.trim().isEmpty()) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.nonEmptyObject", context));
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if ((parsed == null) || !parsed.isJsonObject()) {
                throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.mustBeObject", context));
            }
            return parsed.getAsJsonObject();
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException(
                    WebAutoI18n.get("webauto.json.invalidJson", context, ex.getMessage()), ex);
        }
    }

    static JsonObject tryParseObject(String json) {
        if ((json == null) || json.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            return ((parsed != null) && parsed.isJsonObject()) ? parsed.getAsJsonObject() : null;
        } catch (JsonSyntaxException ex) {
            return null;
        }
    }

    static JsonArray parseArray(String json, String context) {
        if ((json == null) || json.trim().isEmpty()) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.nonEmptyArray", context));
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if ((parsed == null) || !parsed.isJsonArray()) {
                throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.mustBeArray", context));
            }
            return parsed.getAsJsonArray();
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException(
                    WebAutoI18n.get("webauto.json.invalidJson", context, ex.getMessage()), ex);
        }
    }

    static JsonElement parseElementQuietly(String json) {
        if ((json == null) || json.trim().isEmpty()) {
            return JsonNull.INSTANCE;
        }
        try {
            JsonElement el = JsonParser.parseString(json);
            return (el != null) ? el : JsonNull.INSTANCE;
        } catch (JsonSyntaxException ex) {
            return JsonNull.INSTANCE;
        }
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
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldString", key));
        }
        return el.getAsString();
    }

    static Integer optInt(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldInt", key));
        }
        try {
            double val = el.getAsDouble();
            if (!Double.isFinite(val) || (val != Math.rint(val))
                    || (val < Integer.MIN_VALUE) || (val > Integer.MAX_VALUE)) {
                throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldInt", key));
            }
            return Integer.valueOf((int) val);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldInt", key), ex);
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
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldInt", key));
        }
        try {
            BigDecimal bd = el.getAsBigDecimal();
            return Long.valueOf(bd.longValueExact());
        } catch (ArithmeticException | NumberFormatException ex) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldInt", key), ex);
        }
    }

    static long optLong(JsonObject obj, String key, long defaultValue) {
        Long value = optLong(obj, key);
        return (value != null) ? value.longValue() : defaultValue;
    }

    static Double optDouble(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldFiniteNumber", key));
        }
        try {
            double val = el.getAsDouble();
            if (!Double.isFinite(val)) {
                throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldFiniteNumber", key));
            }
            return Double.valueOf(val);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldFiniteNumber", key), ex);
        }
    }

    static Boolean optBoolean(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldBoolean", key));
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
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldObject", key));
        }
        return el.getAsJsonObject();
    }

    static JsonArray optArray(JsonObject obj, String key) {
        JsonElement el = (obj == null) ? null : obj.get(key);
        if ((el == null) || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonArray()) {
            throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldArray", key));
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
                throw new IllegalArgumentException(WebAutoI18n.get("webauto.json.fieldString", key + "[" + i + "]"));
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
