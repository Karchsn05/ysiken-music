package com.ysiken.music.domain.model

enum class RadioMode(val param: String, val titleTr: String) {
    STANDARD("wAEB", "Standart"),
    FAMILIAR("wAEB8gECGAE%3D", "Tanıdıklar"),
    DISCOVER("wAEB8gECGAI%3D", "Keşif"),
    POPULAR("wAEB8gECGAM%3D", "Popüler"),
    DEEP_CUTS("wAEB8gECGAQ%3D", "Derin Parçalar"),
    UPBEAT("wAEB8gECGAU%3D", "Hareketli"),
    CHILL("wAEB8gECGAY%3D", "Sakin");

    companion object {
        fun fromParam(param: String?): RadioMode =
            entries.firstOrNull { it.param == param } ?: STANDARD
    }
}
