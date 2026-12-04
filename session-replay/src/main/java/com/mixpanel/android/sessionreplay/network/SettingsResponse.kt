package com.mixpanel.android.sessionreplay.network

import com.mixpanel.android.sessionreplay.models.RecordingEventTrigger
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder

@Serializable
internal data class SettingsResponse(
    val recording: RecordingSettings,
    @SerialName("sdk_config")
    val sdkConfig: SdkConfigWrapper? = null,
    /**
     * Server-side kill switch for wireframe capture. Only present in the response when the
     * SDK asked for it (`wireframe=1`), which it only does when
     * [com.mixpanel.android.sessionreplay.models.MPSessionReplayConfig.wireframesOptions] is set.
     */
    val wireframe: WireframeSettings? = null
)

@Serializable
internal data class RecordingSettings(
    @SerialName("is_enabled")
    val isEnabled: Boolean,
    val error: String? = null
)

/**
 * Wireframe kill switch, independent of [RecordingSettings]: replay keeps recording, only the
 * wireframe payload is dropped.
 */
@Serializable
internal data class WireframeSettings(
    @SerialName("is_enabled")
    val isEnabled: Boolean,
    val error: String? = null
)

@Serializable
internal data class SdkConfigWrapper(
    val config: SdkConfig? = null,
    val error: String? = null
)

@Serializable
internal data class SdkConfig(
    @SerialName("record_sessions_percent")
    val recordSessionsPercent: Double? = null,
    @SerialName("recording_event_triggers")
    val recordingEventTriggers: Map<String, RecordingEventTrigger>? = null,
    @SerialName("masking_rules")
    @Serializable(with = MaskingRulesSerializer::class)
    val maskingRules: List<MaskingRule>? = null
)

/**
 * A dashboard-managed rule that masks every view whose identifier matches [pattern]. `*` in the
 * pattern stands for any run of characters.
 */
@Serializable
internal data class MaskingRule(
    val id: String,
    val pattern: String,
    val enabled: Boolean
)

/**
 * Decodes the rules one by one so a malformed rule is skipped on its own. One bad entry, or a
 * value that is not a list, must not discard the other rules or the rest of the config.
 */
internal object MaskingRulesSerializer : KSerializer<List<MaskingRule>> {
    private val listSerializer = ListSerializer(MaskingRule.serializer())

    override val descriptor: SerialDescriptor = listSerializer.descriptor

    override fun serialize(encoder: Encoder, value: List<MaskingRule>) =
        listSerializer.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<MaskingRule> {
        val jsonDecoder = decoder as? JsonDecoder ?: return listSerializer.deserialize(decoder)
        val rules = jsonDecoder.decodeJsonElement() as? JsonArray ?: return emptyList()
        return rules.mapNotNull { element ->
            try {
                jsonDecoder.json.decodeFromJsonElement(MaskingRule.serializer(), element)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
