package com.mixpanel.android.util; // Or com.mixpanel.android.mpmetrics if preferred

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mixpanel.android.mpmetrics.MixpanelFlagVariant;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Utility class for JSON operations, particularly for handling arbitrary value types
 * encountered in feature flags.
 */
public class JsonUtils {

    private static final String LOGTAG = "MixpanelAPI.JsonUtils";

    /**
     * Maximum nesting depth (objects and arrays, root counted as 1) accepted for server-supplied
     * flags JSON. Real variant values are a handful of levels deep; org.json and the converters
     * below recurse once per level, so the cap keeps the stack use bounded on a 1 MB thread stack.
     */
    public static final int MAX_NESTING_DEPTH = 64;

    /**
     * Checks, without recursion, that a JSON document nests at most {@code maxDepth} levels of
     * objects and arrays (the root counts as 1). Run this before handing untrusted text to
     * org.json, whose parser recurses once per level.
     *
     * <p>This is not a JSON validator: malformed input such as a bare word or an empty array
     * element is left for org.json to reject, since it cannot hide a bracket from this scan.
     * Outside of double-quoted strings, the lenient syntax org.json accepts that could hide
     * brackets (single quotes, {@code #} and {@code /} comments, {@code ;}, {@code =}) makes this
     * return false.
     *
     * @param json The raw JSON text.
     * @param maxDepth The deepest nesting to accept.
     * @return true if the text nests within the depth limit and uses no lenient syntax that could
     *     hide brackets, false otherwise.
     */
    public static boolean isWithinNestingLimit(@NonNull String json, int maxDepth) {
        int depth = 0;
        boolean insideString = false;
        boolean escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (insideString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    insideString = false;
                }
                continue;
            }
            switch (c) {
                case '"':
                    insideString = true;
                    break;
                case '{':
                case '[':
                    depth++;
                    if (depth > maxDepth) {
                        return false;
                    }
                    break;
                case '}':
                case ']':
                    if (depth > 0) {
                        depth--;
                    }
                    break;
                case ':':
                case ',':
                case ' ':
                case '\t':
                case '\n':
                case '\r':
                case '+':
                case '-':
                case '.':
                    break;
                default:
                    // org.json skips a leading byte order mark
                    boolean leadingByteOrderMark = i == 0 && c == '\uFEFF';
                    if (!leadingByteOrderMark && !Character.isLetterOrDigit(c)) {
                        return false;
                    }
            }
        }
        return true;
    }

    /**
     * Parses a JSON value obtained from org.json (like JSONObject.get() or JSONArray.get())
     * into a standard Java Object (String, Boolean, Number, {@code List<Object>}, {@code Map<String, Object>}, or null).
     * Handles JSONObject.NULL correctly.
     *
     * @param jsonValue The object retrieved from org.json library.
     * @return The corresponding standard Java object, or null if the input was JSONObject.NULL.
     * @throws JSONException if the input is an unsupported type, is nested deeper than
     *     {@link #MAX_NESTING_DEPTH}, or if nested parsing fails.
     */
    @Nullable
    public static Object parseJsonValue(@Nullable Object jsonValue) throws JSONException {
        return parseJsonValue(jsonValue, 0);
    }

    @Nullable
    private static Object parseJsonValue(@Nullable Object jsonValue, int depth) throws JSONException {
        if (jsonValue == null || jsonValue == JSONObject.NULL) {
            return null;
        }

        if (jsonValue instanceof Boolean ||
                jsonValue instanceof String ||
                jsonValue instanceof Integer ||
                jsonValue instanceof Long ||
                jsonValue instanceof Double ||
                jsonValue instanceof Float) {
            // Primitives (including Numbers) are returned directly
            return jsonValue;
        }
        // Handle numbers that might not be boxed primitives? (Shouldn't happen with org.json?)
        if (jsonValue instanceof Number) {
            return jsonValue;
        }


        if (jsonValue instanceof JSONObject) {
            return jsonObjectToMap((JSONObject) jsonValue, depth + 1);
        }

        if (jsonValue instanceof JSONArray) {
            return jsonArrayToList((JSONArray) jsonValue, depth + 1);
        }

        // If we got here, the type is unexpected
        MPLog.w(LOGTAG, "Could not parse JSON value of type: " + jsonValue.getClass().getSimpleName());
        throw new JSONException("Unsupported JSON type encountered: " + jsonValue.getClass().getSimpleName());
    }

    /**
     * Converts a JSONObject to a Map<String, Object>, recursively parsing nested values.
     *
     * @param jsonObject The JSONObject to convert.
     * @param depth The nesting depth of {@code jsonObject}, counting it as 1 at the top level.
     * @return A Map representing the JSONObject.
     * @throws JSONException if parsing fails or the nesting depth exceeds {@link #MAX_NESTING_DEPTH}.
     */
    @NonNull
    private static Map<String, Object> jsonObjectToMap(@NonNull JSONObject jsonObject, int depth) throws JSONException {
        requireWithinNestingDepth(depth);
        Map<String, Object> map = new HashMap<>();
        Iterator<String> keys = jsonObject.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = jsonObject.get(key);
            map.put(key, parseJsonValue(value, depth)); // Recursively parse nested values
        }
        return map;
    }

    /**
     * Converts a JSONArray to a List<Object>, recursively parsing nested values.
     *
     * @param jsonArray The JSONArray to convert.
     * @param depth The nesting depth of {@code jsonArray}, counting it as 1 at the top level.
     * @return A List representing the JSONArray.
     * @throws JSONException if parsing fails or the nesting depth exceeds {@link #MAX_NESTING_DEPTH}.
     */
    @NonNull
    private static List<Object> jsonArrayToList(@NonNull JSONArray jsonArray, int depth) throws JSONException {
        requireWithinNestingDepth(depth);
        List<Object> list = new ArrayList<>(jsonArray.length());
        for (int i = 0; i < jsonArray.length(); i++) {
            Object value = jsonArray.get(i);
            list.add(parseJsonValue(value, depth)); // Recursively parse nested values
        }
        return list;
    }

    private static void requireWithinNestingDepth(int depth) throws JSONException {
        if (depth > MAX_NESTING_DEPTH) {
            throw new JSONException("JSON nested deeper than " + MAX_NESTING_DEPTH + " levels");
        }
    }

    /**
     * Parses a single flag variant from a JSONObject.
     *
     * @param flagDefinition The JSONObject containing the flag variant definition.
     * @return A MixpanelFlagVariant object.
     * @throws JSONException if parsing fails or required fields are missing.
     */
    @NonNull
    public static MixpanelFlagVariant parseFlagVariant(@Nullable JSONObject flagDefinition) throws JSONException {
        if (flagDefinition == null) {
            MPLog.e(LOGTAG, "Cannot parse null flag definition");
            throw new JSONException("Cannot parse null flag definition");
        }

        try {
            String variantKey = null;
            if (flagDefinition.has(MPConstants.Flags.VARIANT_KEY) && !flagDefinition.isNull(MPConstants.Flags.VARIANT_KEY)) {
                variantKey = flagDefinition.getString(MPConstants.Flags.VARIANT_KEY);
            } else {
                MPLog.w(LOGTAG, "Flag definition missing required 'variant_key' field");
                throw new JSONException("Flag variant missing required 'variant_key' field");
            }

            Object variantValue = null;
            if (flagDefinition.has(MPConstants.Flags.VARIANT_VALUE)) {
                Object rawValue = flagDefinition.get(MPConstants.Flags.VARIANT_VALUE);
                variantValue = parseJsonValue(rawValue);
            } else {
                MPLog.w(LOGTAG, "Flag definition missing 'variant_value'. Assuming null value.");
            }

            // Parse optional experiment tracking fields
            String experimentID = null;
            if (flagDefinition.has(MPConstants.Flags.EXPERIMENT_ID) && !flagDefinition.isNull(MPConstants.Flags.EXPERIMENT_ID)) {
                experimentID = flagDefinition.getString(MPConstants.Flags.EXPERIMENT_ID);
            }

            Boolean isExperimentActive = null;
            if (flagDefinition.has(MPConstants.Flags.IS_EXPERIMENT_ACTIVE) && !flagDefinition.isNull(MPConstants.Flags.IS_EXPERIMENT_ACTIVE)) {
                isExperimentActive = flagDefinition.getBoolean(MPConstants.Flags.IS_EXPERIMENT_ACTIVE);
            }

            Boolean isQATester = null;
            if (flagDefinition.has(MPConstants.Flags.IS_QA_TESTER) && !flagDefinition.isNull(MPConstants.Flags.IS_QA_TESTER)) {
                isQATester = flagDefinition.getBoolean(MPConstants.Flags.IS_QA_TESTER);
            }

            return new MixpanelFlagVariant(variantKey, variantValue, experimentID, isExperimentActive, isQATester);
        } catch (JSONException e) {
            MPLog.e(LOGTAG, "Error parsing flag variant", e);
            throw e;  // Rethrow instead of returning null
        }
    }

    /**
     * Parses the "flags" object from a /flags API response JSONObject.
     *
     * @param responseJson The root JSONObject from the API response.
     * @return A Map where keys are feature flag names (String) and values are FeatureFlagData objects.
     * Returns an empty map if parsing fails or the "flags" key is missing/invalid.
     */
    @NonNull
    public static Map<String, MixpanelFlagVariant> parseFlagsResponse(@Nullable JSONObject responseJson) {
        Map<String, MixpanelFlagVariant> flagsMap = new HashMap<>();
        if (responseJson == null) {
            MPLog.e(LOGTAG, "Cannot parse null flags response");
            return flagsMap;
        }

        JSONObject flagsObject = null;
        try {
            if (responseJson.has(MPConstants.Flags.FLAGS_KEY) && !responseJson.isNull(MPConstants.Flags.FLAGS_KEY)) {
                flagsObject = responseJson.getJSONObject(MPConstants.Flags.FLAGS_KEY);
            } else {
                MPLog.w(LOGTAG, "Flags response JSON does not contain 'flags' key or it's null.");
                return flagsMap; // No flags found
            }

            Iterator<String> keys = flagsObject.keys();
            while (keys.hasNext()) {
                String featureName = keys.next();
                try {
                    if (flagsObject.isNull(featureName)) {
                        MPLog.w(LOGTAG, "Flag definition is null for key: " + featureName);
                        continue; // Skip null flag definitions
                    }
                    JSONObject flagDefinition = flagsObject.getJSONObject(featureName);
                    MixpanelFlagVariant flagData = parseFlagVariant(flagDefinition);
                    flagsMap.put(featureName, flagData);

                } catch (JSONException e) {
                    MPLog.e(LOGTAG, "Error parsing individual flag definition for key: " + featureName, e);
                    // Continue parsing other flags
                }
            }
        } catch (JSONException e) {
            MPLog.e(LOGTAG, "Error parsing outer 'flags' object in response", e);
        }

        return flagsMap;
    }
}