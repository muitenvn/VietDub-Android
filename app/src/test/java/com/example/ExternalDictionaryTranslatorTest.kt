package com.example

import com.example.data.translation.ExternalDictionaryTranslator
import com.example.domain.model.SubtitleCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalDictionaryTranslatorTest {

    @Test
    fun parsesTxtTsvCsvAndJsonFormats() {
        val mixedText = """
            # Chú thích bị bỏ qua
            hello=xin chào/chào bạn
            good morning	chào buổi sáng
            "thank you","cảm ơn bạn"
            world|thế giới
        """.trimIndent()

        val parsed = ExternalDictionaryTranslator.parseDictionaryContent(mixedText)
        assertEquals("xin chào", parsed["hello"])
        assertEquals("chào buổi sáng", parsed["good morning"])
        assertEquals("cảm ơn bạn", parsed["thank you"])
        assertEquals("thế giới", parsed["world"])

        val jsonText = """{"good night":"chúc ngủ ngon","see you":"hẹn gặp lại"}"""
        val parsedJson = ExternalDictionaryTranslator.parseDictionaryContent(jsonText)
        assertEquals("chúc ngủ ngon", parsedJson["good night"])
        assertEquals("hẹn gặp lại", parsedJson["see you"])
    }

    @Test
    fun translatesEnglishLongestPhrasesAndPreservesPunctuationAndSpeaker() {
        val entries = ExternalDictionaryTranslator.parseDictionaryContent(
            """
            good morning=chào buổi sáng
            morning=buổi sáng
            my friend=bạn của tôi
            hello=xin chào
            """.trimIndent()
        )
        val dict = ExternalDictionaryTranslator.CompiledDictionary(entries)

        // Khớp chính xác câu có dấu chấm than
        assertEquals("Xin chào!", dict.translateExact("Hello!"))
        assertNull(dict.translateExact("Unmatched sentence"))

        // Ưu tiên cụm dài hơn ("good morning" thay vì chỉ "morning") + giữ tên nhân vật
        assertEquals(
            "Nam: Chào buổi sáng, bạn của tôi!",
            dict.translateOffline("Nam: Good morning, my friend!")
        )
    }

    @Test
    fun translatesCjkVietPhraseLongestPrefixOffline() {
        val entries = ExternalDictionaryTranslator.parseDictionaryContent(
            """
            你好=xin chào/chào
            世界=thế giới
            我爱你=tôi yêu bạn
            我=tôi
            """.trimIndent()
        )
        val dict = ExternalDictionaryTranslator.CompiledDictionary(entries)

        val cues = listOf(
            SubtitleCue(index = 1, startMs = 0L, endMs = 2000L, originalText = "你好世界！"),
            SubtitleCue(index = 2, startMs = 2000L, endMs = 4000L, originalText = "我爱你"),
        )
        val result = ExternalDictionaryTranslator.translateCuesOffline(cues, dict) { _, _, _ -> }
        assertEquals("xin chào thế giới!", result[0].translatedText)
        assertEquals("tôi yêu bạn", result[1].translatedText)
    }

    @Test
    fun parsesFvdpDictionaryFormatAndTranslatesOffline() {
        val fvdpSample = """
            @hello /hə'lou/
            * thán từ
            - (thông tục) chào, xin chào; alo
            =hello!+chào anh!

            @world /wə:ld/
            * danh từ
            - thế giới; hoàn cầu (nghĩa bóng: giới, ngành)

            @good morning /gud 'mɔ:niŋ/
            * thán từ
            - chào buổi sáng
        """.trimIndent()

        val parsed = ExternalDictionaryTranslator.parseDictionaryContent(fvdpSample)
        assertEquals("chào, xin chào", parsed["hello"])
        assertEquals("thế giới", parsed["world"])
        assertEquals("chào buổi sáng", parsed["good morning"])

        val dict = ExternalDictionaryTranslator.CompiledDictionary(parsed)
        assertEquals("Chào buổi sáng, thế giới!", dict.translateOffline("Good morning, world!"))
    }
}
