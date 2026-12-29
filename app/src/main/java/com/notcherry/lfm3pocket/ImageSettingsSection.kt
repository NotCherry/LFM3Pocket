package com.notcherry.lfm3pocket

import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import java.util.Locale
import java.util.function.Consumer
import java.util.function.Supplier

/** Settings scroll section for chat image prepare / resize / JPEG quality. */
@Suppress("LongParameterList", "LongMethod", "TooGenericExceptionCaught", "UnusedParameter")
class ImageSettingsSection(
    private val host: MainActivitySettingsHost,
    private val store: ImageSettingsStore?,
    private val currentSettings: Supplier<ImageSettings>,
    private val onSettingsSaved: Consumer<ImageSettings>,
    private val chatStatus: Consumer<CharSequence>,
) {
    private var bindingImageSettings = false
    private var imagePrepareBox: CheckBox? = null
    private var imageCropBox: CheckBox? = null
    private var imageQualityField: EditText? = null
    private var imageMax384Button: Button? = null
    private var imageMax512Button: Button? = null
    private var imageMax768Button: Button? = null
    private var imageMax1024Button: Button? = null
    private var imageMaxOriginalButton: Button? = null

    fun mount(configuration: LinearLayout, ink: Int, inkMuted: Int) {
        val section = StillwaterUi.settingsCard(
            configuration,
            host.getString(R.string.settings_images_heading).uppercase(Locale.getDefault()),
        )
        section.id = R.id.settings_images

        val prepare = CheckBox(host.settingsActivity())
        imagePrepareBox = prepare
        prepare.id = R.id.settings_image_prepare
        prepare.setText(R.string.settings_image_prepare)
        StillwaterUi.styleCheck(prepare)
        prepare.setOnCheckedChangeListener { _, checked ->
            if (!bindingImageSettings) {
                val current = currentSettings.get()
                persist(
                    ImageSettings(checked, current.maxSide, current.cropToSquare, readImageQualityField()),
                    true,
                )
            }
        }
        section.addView(prepare)
        StillwaterUi.settingsHelp(section, host.getString(R.string.settings_image_prepare_help))

        StillwaterUi.settingsDivider(section)

        val maxTitle = host.label(host.getString(R.string.settings_image_max_size), 16, ink)
        maxTitle.typeface = StillwaterUi.sansMedium(host.settingsActivity())
        section.addView(maxTitle)
        StillwaterUi.settingsHelp(section, host.getString(R.string.settings_image_max_help))

        imageMax384Button = imageMaxChoice(ImageSettings.MaxSide.SIDE_384, R.id.settings_image_max_384)
        imageMax512Button = imageMaxChoice(ImageSettings.MaxSide.SIDE_512, R.id.settings_image_max_512)
        imageMax768Button = imageMaxChoice(ImageSettings.MaxSide.SIDE_768, R.id.settings_image_max_768)
        val maxRow1 = StillwaterReadable.addFlexibleButtonRow(
            section,
            host.settingsActivity(),
            48,
            imageMax384Button,
            imageMax512Button,
            imageMax768Button,
        )
        maxRow1.id = R.id.settings_image_max_size

        imageMax1024Button = imageMaxChoice(ImageSettings.MaxSide.SIDE_1024, R.id.settings_image_max_1024)
        imageMaxOriginalButton = imageMaxChoice(
            ImageSettings.MaxSide.ORIGINAL,
            R.id.settings_image_max_original,
        )
        StillwaterReadable.addFlexibleButtonRow(
            section,
            host.settingsActivity(),
            48,
            imageMax1024Button,
            imageMaxOriginalButton,
        )

        StillwaterUi.settingsDivider(section)

        val crop = CheckBox(host.settingsActivity())
        imageCropBox = crop
        crop.id = R.id.settings_image_crop
        crop.setText(R.string.settings_image_crop)
        StillwaterUi.styleCheck(crop)
        crop.setOnCheckedChangeListener { _, checked ->
            if (!bindingImageSettings) {
                val current = currentSettings.get()
                persist(
                    ImageSettings(current.enabled, current.maxSide, checked, readImageQualityField()),
                    true,
                )
            }
        }
        section.addView(crop)
        StillwaterUi.settingsHelp(section, host.getString(R.string.settings_image_crop_help))

        val quality = host.addSettingInput(
            section,
            host.getString(R.string.settings_image_quality),
            host.getString(R.string.settings_image_quality_help),
            currentSettings.get().jpegQuality,
            R.id.settings_image_quality,
            5,
            40,
            95,
        )
        imageQualityField = quality
        quality.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (bindingImageSettings) return
                val parsed = s?.toString()?.trim { it <= ' ' }?.toIntOrNull() ?: return
                val current = currentSettings.get()
                if (parsed in 40..95 && parsed != current.jpegQuality) {
                    persist(
                        ImageSettings(current.enabled, current.maxSide, current.cropToSquare, parsed),
                        true,
                    )
                }
            }
        })
        quality.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && !bindingImageSettings) {
                try {
                    val parsed = quality.text.toString().trim { it <= ' ' }.toInt()
                    val current = currentSettings.get()
                    persist(
                        ImageSettings(current.enabled, current.maxSide, current.cropToSquare, parsed),
                        true,
                    )
                } catch (invalid: RuntimeException) {
                    syncFields()
                    chatStatus.accept(invalid.message ?: "")
                }
            }
        }
        syncFields()
    }

    /** Matches MainActivity's bundled inference save (max side from stored model). */
    fun readForInlineInferenceSave(): ImageSettings {
        val current = currentSettings.get()
        return ImageSettings(
            imagePrepareBox?.isChecked ?: true,
            current.maxSide,
            imageCropBox?.isChecked == true,
            readImageQualityField(),
        )
    }

    fun syncFields() {
        val prepare = imagePrepareBox ?: return
        val settings = currentSettings.get()
        bindingImageSettings = true
        prepare.isChecked = settings.enabled
        imageCropBox?.isChecked = settings.cropToSquare
        imageQualityField?.setText(settings.jpegQuality.toString())
        highlightImageMax(settings.maxSide)
        bindingImageSettings = false
    }

    fun persist(next: ImageSettings, announce: Boolean) {
        val store = store ?: return
        try {
            val validated = ImageSettings(next.enabled, next.maxSide, next.cropToSquare, next.jpegQuality)
            store.save(
                validated,
                {
                    if (!host.isHostFinishing()) {
                        onSettingsSaved.accept(validated)
                        syncFields()
                        if (announce) chatStatus.accept(validated.summary())
                    }
                },
                { failure ->
                    if (!host.isHostFinishing()) {
                        chatStatus.accept(host.getString(R.string.status_image_settings_not_saved, failure))
                        syncFields()
                    }
                },
            )
        } catch (invalid: IllegalArgumentException) {
            chatStatus.accept(invalid.message ?: "")
            syncFields()
        }
    }

    private fun imageMaxChoice(side: ImageSettings.MaxSide, id: Int): Button {
        val choice = host.button(side.label)
        choice.id = id
        StillwaterUi.outlined(choice)
        choice.setOnClickListener {
            if (!bindingImageSettings) {
                val current = currentSettings.get()
                persist(
                    ImageSettings(current.enabled, side, current.cropToSquare, readImageQualityField()),
                    true,
                )
            }
        }
        return choice
    }

    private fun readImageQualityField(): Int {
        val field = imageQualityField ?: return currentSettings.get().jpegQuality
        return try {
            field.text.toString().trim { it <= ' ' }.toInt()
        } catch (ignored: NumberFormatException) {
            currentSettings.get().jpegQuality
        }
    }

    private fun highlightImageMax(selected: ImageSettings.MaxSide) {
        StillwaterUi.segmented(imageMax384Button, selected == ImageSettings.MaxSide.SIDE_384)
        StillwaterUi.segmented(imageMax512Button, selected == ImageSettings.MaxSide.SIDE_512)
        StillwaterUi.segmented(imageMax768Button, selected == ImageSettings.MaxSide.SIDE_768)
        StillwaterUi.segmented(imageMax1024Button, selected == ImageSettings.MaxSide.SIDE_1024)
        StillwaterUi.segmented(imageMaxOriginalButton, selected == ImageSettings.MaxSide.ORIGINAL)
    }
}
