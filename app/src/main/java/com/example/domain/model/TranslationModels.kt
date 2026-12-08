package com.example.domain.model

enum class TranslationMode(
    val displayName: String,
    val shortLabel: String,
) {
    GOOGLE_OFFLINE_MLKIT(
        displayName = "Google Dịch Offline (ML Kit · 0 giới hạn)",
        shortLabel = "G-Offline",
    ),
    MULTI_API_FAST(
        displayName = "Đa API song song (Nhanh + chống 429)",
        shortLabel = "Đa API",
    ),
    DICTIONARY_ONLY_OFFLINE(
        displayName = "Chỉ từ điển của app (0 API · Tức thì)",
        shortLabel = "Từ điển",
    ),
    SINGLE_GOOGLE_FREE(
        displayName = "Chỉ Google Dịch online (Xoay cổng)",
        shortLabel = "Google",
    ),
}

enum class TranslationApiEngine(
    val id: String,
    val displayName: String,
    val shortTag: String,
    val description: String,
) {
    GOOGLE_GTX(
        id = "google_gtx",
        displayName = "Google Dịch (GTX xoay tên miền)",
        shortTag = "GTX",
        description = "Gộp lô lớn + xoay 3 tên miền & client (gtx/at) để giảm mạnh lỗi 429",
    ),
    GOOGLE_CLIENTS5(
        id = "google_clients5",
        displayName = "Google Dịch (Clients5)",
        shortTag = "C5",
        description = "Cổng phụ tách hạn mức riêng, gửi nhiều câu khớp 1-1 tuyệt đối",
    ),
    GOOGLE_MOBILE_WEB(
        id = "google_mobile_web",
        displayName = "Google Dịch (Cổng Mobile /m)",
        shortTag = "M-Web",
        description = "Cổng trang di động có hạn mức riêng biệt, ít bị chặn hàng loạt",
    ),
    MICROSOFT_EDGE(
        id = "microsoft_edge",
        displayName = "Microsoft Edge Translator",
        shortTag = "Edge",
        description = "Miễn phí không cần key, gửi mảng nhiều câu chuẩn 1-1 rất nhanh",
    ),
    LINGVA(
        id = "lingva",
        displayName = "Lingva Translate",
        shortTag = "Lingva",
        description = "Máy chủ dịch công khai độc lập, hỗ trợ dự phòng khi Google/Edge bận",
    ),
    MYMEMORY(
        id = "mymemory",
        displayName = "MyMemory Free",
        shortTag = "MM",
        description = "Nguồn dịch miễn phí độc lập (chạy khi đã chọn ngôn ngữ nguồn cụ thể)",
    );

    companion object {
        val defaultEnabledIds: Set<String> = setOf(
            GOOGLE_GTX.id,
            GOOGLE_CLIENTS5.id,
            GOOGLE_MOBILE_WEB.id,
            MICROSOFT_EDGE.id,
            LINGVA.id,
            MYMEMORY.id,
        )
    }
}

data class ExternalDictionaryStats(
    val entryCount: Int = 0,
    val sourceName: String? = null,
    val isLoaded: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadStatusMessage: String? = null,
)

data class OnlineDictionaryPack(
    val id: String,
    val title: String,
    val subtitle: String,
    val urls: List<String>,
)

object BuiltinDictionaryCatalog {
    val packs: List<OnlineDictionaryPack> = listOf(
        OnlineDictionaryPack(
            id = "fvdp_en_vi_109k",
            title = "Từ điển Anh–Việt (109.000 từ · FVDP)",
            subtitle = "Nguồn mở phổ biến, tải 1 lần lưu sẵn trong máy để dịch offline tiếng Anh",
            urls = listOf(
                "https://raw.githubusercontent.com/yenthanh132/avdict-database-sqlite-converter/master/anhviet109K.txt",
                "https://raw.githubusercontent.com/yenthanh132/avdict-database-sqlite-converter/main/anhviet109K.txt",
            ),
        ),
        OnlineDictionaryPack(
            id = "vietphrase_zh_vi",
            title = "Từ điển Trung–Việt (VietPhrase)",
            subtitle = "Kho cụm từ Hán–Việt mã nguồn mở chuyên dịch nhanh phụ đề/phim tiếng Trung",
            urls = listOf(
                "https://raw.githubusercontent.com/truyencuatui/VietPhrase/master/VietPhrase.txt",
                "https://raw.githubusercontent.com/truyencuatui/VietPhrase/main/VietPhrase.txt",
            ),
        ),
    )
}

data class OfflineGoogleModelUiState(
    val downloadedLangCodes: Set<String> = emptySet(),
    val isDownloading: Boolean = false,
    val statusMessage: String? = null,
)
