package com.mixpanel.sessionreplaydemo.ui.maskingstandard

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.mixpanel.android.sessionreplay.MPSessionReplay
import com.mixpanel.sessionreplaydemo.R
import com.mixpanel.sessionreplaydemo.applyMpIdentifiers
import com.mixpanel.sessionreplaydemo.databinding.ActivityMaskingStandardXmlTestBinding

class MaskingStandardXmlActivity : ComponentActivity() {

    private lateinit var binding: ActivityMaskingStandardXmlTestBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityMaskingStandardXmlTestBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.root.applyMpIdentifiers(
            R.id.label_page_title to "label_page_title",
            R.id.label_page_hint to "label_page_hint",
            R.id.label_scenario_1_title to "label_scenario_1_title",
            R.id.label_scenario_1_subtitle to "label_scenario_1_subtitle",
            R.id.label_sensitive_container_name to "label_sensitive_container_name",
            R.id.image_sensitive_container_profile to "image_sensitive_container_profile",
            R.id.text_field_sensitive_container_email to "text_field_sensitive_container_email",
            R.id.label_scenario_2_title to "label_scenario_2_title",
            R.id.label_scenario_2_subtitle to "label_scenario_2_subtitle",
            R.id.label_insensitive_container_public to "label_insensitive_container_public",
            R.id.image_insensitive_container_profile to "image_insensitive_container_profile",
            R.id.label_insensitive_container_caption to "label_insensitive_container_caption",
            R.id.text_field_insensitive_container_password to "text_field_insensitive_container_password",
            R.id.label_scenario_3_title to "label_scenario_3_title",
            R.id.label_scenario_3_subtitle to "label_scenario_3_subtitle",
            R.id.label_overflow_inside to "label_overflow_inside",
            R.id.label_overflow_outside to "label_overflow_outside",
            R.id.label_scenario_4_title to "label_scenario_4_title",
            R.id.label_scenario_4_subtitle to "label_scenario_4_subtitle",
            R.id.label_mask_inner_unmask_header to "label_mask_inner_unmask_header",
            R.id.label_mask_inner_unmask_public_note to "label_mask_inner_unmask_public_note",
            R.id.label_mask_inner_unmask_footer to "label_mask_inner_unmask_footer",
            R.id.label_scenario_5_title to "label_scenario_5_title",
            R.id.label_scenario_5_subtitle to "label_scenario_5_subtitle",
            R.id.label_mask_unmask_overflow_masked to "label_mask_unmask_overflow_masked",
            R.id.label_mask_unmask_overflow_unmasked to "label_mask_unmask_overflow_unmasked",
            R.id.label_scenario_6_title to "label_scenario_6_title",
            R.id.label_scenario_6_subtitle to "label_scenario_6_subtitle",
            R.id.label_unmask_inner_mask_public to "label_unmask_inner_mask_public",
            R.id.label_unmask_inner_mask_private to "label_unmask_inner_mask_private",
            R.id.label_scenario_7_title to "label_scenario_7_title",
            R.id.label_scenario_7_subtitle to "label_scenario_7_subtitle",
            R.id.label_text_field_security_username_caption to "label_text_field_security_username_caption",
            R.id.text_field_security_username to "text_field_security_username",
            R.id.label_text_field_security_password_caption to "label_text_field_security_password_caption",
            R.id.text_field_security_password to "text_field_security_password",
            R.id.label_scenario_8_title to "label_scenario_8_title",
            R.id.label_scenario_8_subtitle to "label_scenario_8_subtitle",
            R.id.label_auto_mask_hello to "label_auto_mask_hello",
            R.id.image_auto_mask to "image_auto_mask",
            R.id.text_field_auto_mask_search to "text_field_auto_mask_search"
        )

        setupTestCases()
    }

    private fun setupTestCases() {
        val sessionReplay = MPSessionReplay.getInstance()

        // Unmask all headers so they remain visible as labels
        sessionReplay?.addSafeView(binding.pageHeader)
        sessionReplay?.addSafeView(binding.scenario1Header)
        sessionReplay?.addSafeView(binding.scenario2Header)
        sessionReplay?.addSafeView(binding.scenario3Header)
        sessionReplay?.addSafeView(binding.scenario4Header)
        sessionReplay?.addSafeView(binding.scenario5Header)
        sessionReplay?.addSafeView(binding.scenario6Header)
        sessionReplay?.addSafeView(binding.scenario7Header)
        sessionReplay?.addSafeView(binding.scenario8Header)

        // Scenario 1: Sensitive Container
        // All leaf children should be individually masked
        sessionReplay?.addSensitiveView(binding.sensitiveContainer)

        // Scenario 2: Insensitive Container
        // Text+Image NOT masked, EditText ALWAYS masked
        sessionReplay?.addSafeView(binding.insensitiveContainer)

        // Scenario 3: Sensitive Container with Overflow
        // Overflow child should still be masked (follows logical tree parent)
        sessionReplay?.addSensitiveView(binding.sensitiveOverflowContainer)

        // Scenario 4: MixpanelMask + MixpanelUnmask
        // Outer=sensitive, Inner=safe
        // Expected: Header masked, Public note UNmasked, Footer masked
        sessionReplay?.addSensitiveView(binding.maskWithInnerUnmaskContainer)
        sessionReplay?.addSafeView(binding.innerUnmaskContainer)

        // Scenario 5: MixpanelMask + MixpanelUnmask with Overflow
        // Outer=sensitive, Overflow child=safe
        // Expected: Container masked, overflow child escapes mask (not masked)
        sessionReplay?.addSensitiveView(binding.maskWithUnmaskOverflowContainer)
        sessionReplay?.addSafeView(binding.unmaskOverflowChild)

        // Scenario 6: MixpanelUnmask + MixpanelMask
        // Outer=safe, Inner=sensitive
        // "Public" text is visible, "Private" text is masked
        sessionReplay?.addSafeView(binding.unmaskWithInnerMaskContainer)
        sessionReplay?.addSensitiveView(binding.innerMaskContainer)

        // Scenario 7: MixpanelUnmask + TextEntry
        // Labels visible, ALL EditTexts ALWAYS masked (security)
        sessionReplay?.addSafeView(binding.textFieldSecurityContainer)

        // Scenario 8: Auto-masking (no directives)
        // No explicit calls - relies entirely on auto-masking defaults
    }
}
