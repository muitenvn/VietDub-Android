package com.example.domain.model

enum class TranslationMode(
    val displayName: String,
    val shortLabel: String,
) {
    MULTI_API_FAST(
        displayName = "Đa API song song (Nhanh nhất)",
        shortLabel = "Đa API",
    ),
    DICTIONARY_ONLY_OFFLINE(
        displayName = "Chỉ từ điển ngoài (0 API · Offline)",
        shortLabel = "Từ điển",
    ),
    SINGLE_GOOGLE_FREE(
        displayName = "Chỉ Google Dịch miễn phí",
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
        displayName = "Google Dịch (GTX)",
        shortTag = "GTX",
        description = "Ổn định, hỗ trợ tự nhận diện ngôn ngữ",
    ),
    GOOGLE_CLIENTS5(
        id = "google_clients5",
        displayName = "Google Dịch (Clients5)",
        shortTag = "C5",
        description = "Cổng phụ tách luồng giúp chia tải song song, khớp 1-1 từng câu",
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
)
