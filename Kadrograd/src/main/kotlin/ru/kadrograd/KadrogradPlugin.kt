package ru.kadrograd

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class KadrogradPlugin : Plugin() {
    override fun load(context: Context) {
        CatalogLabels.bind(context)
        val prefs = context.getSharedPreferences("kadrograd_settings_v1", Context.MODE_PRIVATE)
        val defaults = linkedMapOf("zona" to "https://w1.zona.im", "vibe" to "https://kinovibe.cc", "libria" to "https://anilibria.top", "vost_web" to "https://v14.vost.pw", "rezka" to "https://hdrezka-home.tv", "filmix" to "https://filmix.gg")
        fun saved(key: String) = StreamTools.origin(prefs.getString(key, defaults.getValue(key)).orEmpty()) ?: defaults.getValue(key)
        val rezka = RezkaProvider(saved("rezka"))
        val filmix = FilmixProvider(saved("filmix"))
        val libria = LibriaProvider(saved("libria"))
        val vost = VostProvider(saved("vost_web"))
        val vibe = VibeProvider(saved("vibe"))
        val zona = ZonaProvider(saved("zona"))
        val ladybug = LadybugProvider()
        val mosfilm = MosfilmProvider()
        val badgePrefs = context.getSharedPreferences("kadrograd_verified_quality", Context.MODE_PRIVATE)
        zona.badges = QualityBadges(badgePrefs.getStringSet("uhd",emptySet()).orEmpty()) { entries ->
            badgePrefs.edit().putStringSet("uhd",entries).apply()
        }
        val catalog = UnifiedCatalogProvider(linkedMapOf("zona" to zona, "libria" to libria, "vost" to vost,
            "ladybug" to ladybug, "mosfilm" to mosfilm).apply {
            if (prefs.getBoolean("experimental_vibe", false)) put("vibe", vibe)
            if (prefs.getBoolean("experimental_rezka", false)) put("rezka", rezka)
            if (prefs.getBoolean("experimental_filmix", false)) put("filmix", filmix)
        })
        val providers = listOf(zona,vibe,libria,vost,rezka,filmix,ladybug,mosfilm,catalog)
        // Do not inherit the old 1080p-only mode when upgrading.
        val strictQualityKey = "restrict_to_full_hd"
        providers.forEach { it.fullHdOnly = prefs.getBoolean(strictQualityKey,false) }
        registerMainAPI(zona)
        if (prefs.getBoolean("experimental_vibe", false)) registerMainAPI(vibe)
        if (prefs.getBoolean("experimental_rezka", false)) registerMainAPI(rezka)
        if (prefs.getBoolean("experimental_filmix", false)) registerMainAPI(filmix)
        registerMainAPI(libria)
        registerMainAPI(vost)
        if (prefs.getBoolean("unified_catalog", false)) {
            registerMainAPI(catalog)
        } else {
            ladybug.searchThroughZona = true
            zona.ladybugSeries = ladybug
            registerMainAPI(ladybug)
        }

        openSettings = {
            val padding = (20 * context.resources.displayMetrics.density).toInt()
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, padding / 2, padding, padding / 2)
            }
            content.addView(TextView(context).apply {
                text = CatalogLabels.custom(
                    "Если сайт переехал, укажите его новый HTTPS-адрес без пути. После сохранения обновите главную страницу.",
                    "If a source has moved, enter its new HTTPS address without a path. Reload the home page after saving.",
                )
            })
            val labels = mapOf("zona" to "Zona (zona.im)", "rezka" to "HDRezka", "filmix" to "Filmix", "libria" to "AniLibria", "vost_web" to "AnimeVost", "vibe" to "KinoVibe")
            val inputs = defaults.mapValues { (key, _) ->
                content.addView(TextView(context).apply { text = labels.getValue(key) })
                EditText(context).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    setSingleLine(true)
                    setText(saved(key))
                    content.addView(this)
                }
            }
            val experimentalVibe = CheckBox(context).apply {
                text = CatalogLabels.custom(
                    "KinoVibe (доступность зависит от сети, требуется перезапуск)",
                    "KinoVibe (availability varies by network, restart required)",
                )
                isChecked = prefs.getBoolean("experimental_vibe", false)
                content.addView(this)
            }
            val fullHd = CheckBox(context).apply {
                text = CatalogLabels.custom("Только 1080p и выше", "1080p and above only")
                isChecked = prefs.getBoolean(strictQualityKey,false)
                content.addView(this)
            }
            val experimentalRezka = CheckBox(context).apply {
                text = CatalogLabels.custom(
                    "HDRezka (нестабильный источник, требуется перезапуск)",
                    "HDRezka (unreliable source, restart required)",
                )
                isChecked = prefs.getBoolean("experimental_rezka", false)
                content.addView(this)
            }
            val experimental = CheckBox(context).apply {
                text = CatalogLabels.custom(
                    "Filmix (экспериментальный источник, требуется перезапуск)",
                    "Filmix (experimental source, restart required)",
                )
                isChecked = prefs.getBoolean("experimental_filmix", false)
                content.addView(this)
            }
            val unified = CheckBox(context).apply {
                text = CatalogLabels.custom("Единый каталог (требуется перезапуск)", "Unified catalog (restart required)")
                isChecked = prefs.getBoolean("unified_catalog", false)
                content.addView(this)
            }
            val scroll = ScrollView(context).apply { addView(content) }
            val dialog = AlertDialog.Builder(context).setTitle("Кадроград · KG-RU-2026")
                .setView(scroll)
                .setPositiveButton(CatalogLabels.host("sort_save", "Сохранить", "Save"), null)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(CatalogLabels.host("reset_btn", "Сбросить", "Reset")) { _, _ ->
                    prefs.edit().clear().apply()
                    rezka.changeMirror(defaults.getValue("rezka"))
                    filmix.mainUrl = defaults.getValue("filmix")
                    libria.mainUrl = defaults.getValue("libria")
                    vost.mainUrl = defaults.getValue("vost_web")
                    vibe.mainUrl = defaults.getValue("vibe")
                    zona.mainUrl = defaults.getValue("zona")
                    providers.forEach { it.fullHdOnly = false }
                    Toast.makeText(context, CatalogLabels.custom(
                        "Настройки восстановлены. Перезапустите приложение.",
                        "Defaults restored. Restart the app.",
                    ), Toast.LENGTH_LONG).show()
                }.create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val values = inputs.mapValues { StreamTools.origin(it.value.text.toString()) }
                    if (values.values.any { it == null }) {
                        inputs.forEach { (key, input) ->
                            if (values[key] == null) input.error = CatalogLabels.custom(
                                "Укажите HTTPS-адрес без пути", "Enter an HTTPS address without a path",
                            )
                        }
                    } else {
                        val editor = prefs.edit()
                        editor.putBoolean("experimental_vibe", experimentalVibe.isChecked)
                        editor.putBoolean(strictQualityKey, fullHd.isChecked)
                        editor.putBoolean("experimental_filmix", experimental.isChecked)
                        editor.putBoolean("experimental_rezka", experimentalRezka.isChecked)
                        editor.putBoolean("unified_catalog", unified.isChecked)
                        values.forEach { (key, value) -> editor.putString(key, value) }
                        editor.apply()
                        rezka.changeMirror(values.getValue("rezka")!!)
                        filmix.mainUrl = values.getValue("filmix")!!
                        libria.mainUrl = values.getValue("libria")!!
                        vost.mainUrl = values.getValue("vost_web")!!
                        vibe.mainUrl = values.getValue("vibe")!!
                        zona.mainUrl = values.getValue("zona")!!
                        providers.forEach { it.fullHdOnly = fullHd.isChecked }
                        dialog.dismiss()
                    }
                }
            }
            dialog.show()
        }
    }
}
