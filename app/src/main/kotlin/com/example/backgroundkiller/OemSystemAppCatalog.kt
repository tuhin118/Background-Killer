package com.example.backgroundkiller

data class SystemAppCatalogEntry(
    val packageName: String,
    val oem: String,
    val defaultName: String
)

object OemSystemAppCatalog {

    const val APPROVED_COUNT = 95

    // Exactly 95 approved unique case-sensitive OEM system app package IDs.
    // Excludes Hard Blocklist, Core System Providers, unverified aliases, and Phase 2A.5 reserved packages.
    val entries: List<SystemAppCatalogEntry> = listOf(
        // Xiaomi / Shared AOSP (17)
        SystemAppCatalogEntry("com.android.deskclock", "Xiaomi / AOSP", "Clock"),
        SystemAppCatalogEntry("com.miui.gallery", "Xiaomi", "Gallery"),
        SystemAppCatalogEntry("com.android.providers.downloads.ui", "Xiaomi / AOSP", "Downloads"),
        SystemAppCatalogEntry("com.mi.android.globalFileexplorer", "Xiaomi", "File Manager"),
        SystemAppCatalogEntry("com.miui.player", "Xiaomi", "Mi Music"),
        SystemAppCatalogEntry("com.miui.videoplayer", "Xiaomi", "Mi Video"),
        SystemAppCatalogEntry("com.android.browser", "Xiaomi / AOSP", "Browser"),
        SystemAppCatalogEntry("com.miui.notes", "Xiaomi", "Notes"),
        SystemAppCatalogEntry("com.miui.calculator", "Xiaomi", "Calculator"),
        SystemAppCatalogEntry("com.android.calendar", "Xiaomi / AOSP", "Calendar"),
        SystemAppCatalogEntry("com.miui.weather2", "Xiaomi", "Weather"),
        SystemAppCatalogEntry("com.miui.weather", "Xiaomi", "Weather"),
        SystemAppCatalogEntry("com.android.soundrecorder", "Xiaomi / AOSP", "Recorder"),
        SystemAppCatalogEntry("com.miui.screenrecorder", "Xiaomi", "Screen Recorder"),
        SystemAppCatalogEntry("com.miui.compass", "Xiaomi", "Compass"),
        SystemAppCatalogEntry("com.miui.fm", "Xiaomi", "FM Radio"),
        SystemAppCatalogEntry("com.xiaomi.mipicks", "Xiaomi", "GetApps"),

        // Samsung (13)
        SystemAppCatalogEntry("com.sec.android.gallery3d", "Samsung", "Gallery"),
        SystemAppCatalogEntry("com.sec.android.app.clockpackage", "Samsung", "Clock"),
        SystemAppCatalogEntry("com.sec.android.app.myfiles", "Samsung", "My Files"),
        SystemAppCatalogEntry("com.sec.android.app.music", "Samsung", "Samsung Music"),
        SystemAppCatalogEntry("com.samsung.android.app.notes", "Samsung", "Samsung Notes"),
        SystemAppCatalogEntry("com.sec.android.app.sbrowser", "Samsung", "Samsung Internet"),
        SystemAppCatalogEntry("com.samsung.android.calendar", "Samsung", "Samsung Calendar"),
        SystemAppCatalogEntry("com.sec.android.app.popupcalculator", "Samsung", "Calculator"),
        SystemAppCatalogEntry("com.sec.android.app.voicenote", "Samsung", "Voice Recorder"),
        SystemAppCatalogEntry("com.sec.android.app.fm", "Samsung", "FM Radio"),
        SystemAppCatalogEntry("com.sec.android.app.samsungapps", "Samsung", "Galaxy Store"),
        SystemAppCatalogEntry("com.samsung.android.game.gamehome", "Samsung", "Gaming Hub"),
        SystemAppCatalogEntry("com.sec.android.app.shealth", "Samsung", "Samsung Health"),

        // OPPO / OnePlus / Realme (17)
        SystemAppCatalogEntry("com.coloros.gallery3d", "OPPO / Realme", "Photos"),
        SystemAppCatalogEntry("com.oneplus.gallery", "OnePlus", "Gallery"),
        SystemAppCatalogEntry("com.coloros.alarmclock", "OPPO / Realme", "Clock"),
        SystemAppCatalogEntry("com.oneplus.deskclock", "OnePlus", "Clock"),
        SystemAppCatalogEntry("com.coloros.filemanager", "OPPO / Realme", "File Manager"),
        SystemAppCatalogEntry("com.oneplus.filemanager", "OnePlus", "File Manager"),
        SystemAppCatalogEntry("com.heytap.music", "OPPO / Realme", "Music"),
        SystemAppCatalogEntry("com.coloros.video", "OPPO / Realme", "Videos"),
        SystemAppCatalogEntry("com.heytap.browser", "OPPO / Realme", "Browser"),
        SystemAppCatalogEntry("com.coloros.calculator", "OPPO / Realme", "Calculator"),
        SystemAppCatalogEntry("com.coloros.calendar", "OPPO / Realme", "Calendar"),
        SystemAppCatalogEntry("com.coloros.soundrecorder", "OPPO / Realme", "Recorder"),
        SystemAppCatalogEntry("com.oneplus.soundrecorder", "OnePlus", "Recorder"),
        SystemAppCatalogEntry("com.coloros.weather2", "OPPO / Realme", "Weather"),
        SystemAppCatalogEntry("com.oneplus.weather", "OnePlus", "Weather"),
        SystemAppCatalogEntry("com.oneplus.note", "OnePlus", "Notes"),
        SystemAppCatalogEntry("com.heytap.market", "OPPO / Realme", "App Market"),

        // vivo / iQOO (14)
        SystemAppCatalogEntry("com.vivo.gallery", "vivo / iQOO", "Albums"),
        SystemAppCatalogEntry("com.android.BBKClock", "vivo / iQOO", "Clock"),
        SystemAppCatalogEntry("com.android.filemanager", "vivo / iQOO", "File Manager"),
        SystemAppCatalogEntry("com.android.bbkmusic", "vivo / iQOO", "i Music"),
        SystemAppCatalogEntry("com.vivo.browser", "vivo / iQOO", "vivo Browser"),
        SystemAppCatalogEntry("com.android.notes", "vivo / iQOO", "Notes"),
        SystemAppCatalogEntry("com.vivo.calculator", "vivo / iQOO", "Calculator"),
        SystemAppCatalogEntry("com.android.bbkcalculator", "vivo / iQOO", "Calculator"),
        SystemAppCatalogEntry("com.vivo.weather", "vivo / iQOO", "Weather"),
        SystemAppCatalogEntry("com.vivo.compass", "vivo / iQOO", "Compass"),
        SystemAppCatalogEntry("com.vivo.FMRadio", "vivo / iQOO", "FM Radio"),
        SystemAppCatalogEntry("com.vivo.email", "vivo / iQOO", "Email"),
        SystemAppCatalogEntry("com.vivo.easyshare", "vivo / iQOO", "EasyShare"),
        SystemAppCatalogEntry("com.bbk.appstore", "vivo / iQOO", "V-Appstore"),

        // Huawei (13)
        SystemAppCatalogEntry("com.huawei.photos", "Huawei", "Gallery"),
        SystemAppCatalogEntry("com.android.gallery3d", "Huawei / AOSP", "Gallery"),
        SystemAppCatalogEntry("com.huawei.deskclock", "Huawei", "Clock"),
        SystemAppCatalogEntry("com.huawei.hidisk", "Huawei", "Files"),
        SystemAppCatalogEntry("com.huawei.music", "Huawei", "Huawei Music"),
        SystemAppCatalogEntry("com.huawei.browser", "Huawei", "Huawei Browser"),
        SystemAppCatalogEntry("com.huawei.notepad", "Huawei", "Notepad"),
        SystemAppCatalogEntry("com.example.android.notepad", "Huawei", "Notepad"),
        SystemAppCatalogEntry("com.huawei.calculator", "Huawei", "Calculator"),
        SystemAppCatalogEntry("com.android.calculator2", "Huawei / AOSP", "Calculator"),
        SystemAppCatalogEntry("com.huawei.calendar", "Huawei", "Calendar"),
        SystemAppCatalogEntry("com.huawei.soundrecorder", "Huawei", "Recorder"),
        SystemAppCatalogEntry("com.huawei.email", "Huawei", "Email"),

        // ASUS (5)
        SystemAppCatalogEntry("com.asus.gallery", "ASUS", "Gallery"),
        SystemAppCatalogEntry("com.asus.deskclock", "ASUS", "Clock"),
        SystemAppCatalogEntry("com.asus.filemanager", "ASUS", "File Manager"),
        SystemAppCatalogEntry("com.asus.calculator", "ASUS", "Calculator"),
        SystemAppCatalogEntry("com.asus.soundrecorder", "ASUS", "Sound Recorder"),

        // Motorola (2)
        SystemAppCatalogEntry("com.motorola.timeweatherwidget", "Motorola", "Moto Widget"),
        SystemAppCatalogEntry("com.motorola.gametime", "Motorola", "Moto Gametime"),

        // Sony (3)
        SystemAppCatalogEntry("com.sonyericsson.album", "Sony", "Album"),
        SystemAppCatalogEntry("com.sonyericsson.music", "Sony", "Music"),
        SystemAppCatalogEntry("com.sonymobile.xperiaweather", "Sony", "Weather"),

        // Google (11)
        SystemAppCatalogEntry("com.google.android.apps.photos", "Google", "Google Photos"),
        SystemAppCatalogEntry("com.google.android.apps.photosgo", "Google", "Gallery Go"),
        SystemAppCatalogEntry("com.google.android.deskclock", "Google", "Clock"),
        SystemAppCatalogEntry("com.google.android.apps.nbu.files", "Google", "Files by Google"),
        SystemAppCatalogEntry("com.google.android.calculator", "Google", "Calculator"),
        SystemAppCatalogEntry("com.google.android.calendar", "Google", "Google Calendar"),
        SystemAppCatalogEntry("com.google.android.apps.recorder", "Google", "Recorder"),
        SystemAppCatalogEntry("com.google.android.apps.weather", "Google", "Pixel Weather"),
        SystemAppCatalogEntry("com.google.android.apps.youtube.music", "Google", "YouTube Music"),
        SystemAppCatalogEntry("com.google.android.apps.docs", "Google", "Google Drive"),
        SystemAppCatalogEntry("com.google.android.apps.maps", "Google", "Google Maps")
    )

    // Case-sensitive exact package ID map (single entry per exact packageName)
    private val exactPackageMap: Map<String, SystemAppCatalogEntry> by lazy {
        val map = LinkedHashMap<String, SystemAppCatalogEntry>(entries.size)
        for (entry in entries) {
            map[entry.packageName] = entry
        }
        map
    }

    fun isApprovedSystemPackage(packageName: String): Boolean {
        return exactPackageMap.containsKey(packageName)
    }

    fun findEntry(packageName: String): SystemAppCatalogEntry? {
        return exactPackageMap[packageName]
    }
}
