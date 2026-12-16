package com.stremio.mobile.core.utils

data class ParsedStreamMetadata(
    val seeds: String?,
    val size: String?,
    val origin: String?,
    val cleanDescription: String
)

// Kaliplar bir kez derleniyor. Onceden her kaynak icin her seferinde 7 kalip bastan
// derleniyordu (Torrentio'da 100+ kaynak, her eklenti cevabinda yeniden).
private val seedsEmojiRegex = Regex("👤\\s*(\\d+)")
private val sizeEmojiRegex = Regex("💾\\s*([\\d\\.]+\\s*(?:GB|MB|KB|Bytes|B|gb|mb|kb|b))", RegexOption.IGNORE_CASE)
private val originEmojiRegex = Regex("⚙️\\s*([^\\n💾👤]+)")
private val seedsTextRegex = Regex("(?:seeds|peers):?\\s*(\\d+)", RegexOption.IGNORE_CASE)
private val sizeTextRegex = Regex("(?:size):?\\s*([\\d\\.]+\\s*(?:GB|MB|KB|Bytes|B|gb|mb|kb|b))", RegexOption.IGNORE_CASE)
private val emojiCharsRegex = Regex("[👤💾⚙️]")

fun parseStreamDescription(description: String?): ParsedStreamMetadata {
    val desc = description ?: ""
    var seeds: String? = null
    var size: String? = null
    var origin: String? = null

    seedsEmojiRegex.find(desc)?.let { seeds = it.groupValues[1] }
        ?: seedsTextRegex.find(desc)?.let { seeds = it.groupValues[1] }

    sizeEmojiRegex.find(desc)?.let { size = it.groupValues[1] }
        ?: sizeTextRegex.find(desc)?.let { size = it.groupValues[1] }

    originEmojiRegex.find(desc)?.let { origin = it.groupValues[1].trim() }

    var cleanDesc = desc
    cleanDesc = seedsEmojiRegex.replace(cleanDesc, "")
    cleanDesc = sizeEmojiRegex.replace(cleanDesc, "")
    cleanDesc = originEmojiRegex.replace(cleanDesc, "")
    cleanDesc = seedsTextRegex.replace(cleanDesc, "")
    cleanDesc = sizeTextRegex.replace(cleanDesc, "")
    cleanDesc = cleanDesc.replace(emojiCharsRegex, "")
    
    val cleanedText = cleanDesc.split("\n")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

    return ParsedStreamMetadata(seeds, size, origin, cleanedText)
}
